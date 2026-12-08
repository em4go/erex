#!/usr/bin/env python3
"""Build a keyboard language's capitals sidecar (<lang>.capitals) from Google Books Ngram v3
1-grams (2020-02-17, CC BY 3.0), the corpus its .hextm model was counted from.

    python3 build-capitals.py en MODEL.hextm WORKDIR OUTPUT.capitals scowl-2020.12.07.tar.gz
    python3 build-capitals.py {es|fr|it} MODEL.hextm WORKDIR OUTPUT.capitals
    python3 build-capitals.py pl MODEL.hextm WORKDIR OUTPUT.capitals ParlaMint-PL.tgz polimorf.tab.gz
    python3 build-capitals.py pt MODEL.hextm WORKDIR OUTPUT.capitals

Polish has no Google Books counts: its counts come from ParlaMint 5.0's Polish transcripts (CC BY
4.0, the corpus build-typing-model.py pl checks marks against), which keep case, leaving out each
sentence's first word, which any word can start. A word PoliMorf (BSD 2-Clause) lists in lowercase
is an ordinary word, held at 94% as SCOWL's are in English ("tom" is a volume, "Tom" a name).
Spanish also counts the 2021-2024 Leipzig news (spanish_news.py, CC BY 4.0 downloads): a model
word keeps the books' share (a B1 name uses its news share), a book name keeps its entry and takes
the higher of its books' and news' share, and a news-only name joins when the news capitalises it
at least 90% of the time in at least 100 non-sentence-initial uses on 10 sites.
Portuguese has no Google Books counts either: its case counts are the Brazilian news and parliament
build-layout-model.py pt counts (WORKDIR is its SOURCE_CACHE), each sentence's first word left out,
and it holds words as French and Italian do, with Hex's own chat words (pt-extra-words.tsv) held too.

Every shard is streamed (curl | gzip -dc, never stored) and its 1980-2019 counts of all-lowercase
tokens and of tokens with only the first letter capitalised are cached in WORKDIR, so a rerun
resumes and a rule change renders from WORKDIR/counts.tsv in seconds. Tagged tokens ("_") and
other casings are ignored.

Each line is word<TAB>percent (the capitalised share, rounded half up), lowercase, sorted by its
UTF-8 bytes, with a trailing newline, as German's de.capitals:
- a model word whose share is at least 50% over at least 40 uses (the keyboard capitalises
  it when typed in lowercase from 95%);
- a word of three letters or more outside the model that the books capitalise at least 90% of
  the time and use at least once per million words: names and places ("tom", "olivia",
  "tokio"), which the keyboard then takes for real words, as iOS's spelling dictionary does, and
  capitalises from 95%. Rarer ones ("goyo", "eby") are more often a typo of a common word. Two model
  words run together whose pair is ten times as common ("iwant", "apartir") are left out.

The keyboard capitalises a word typed in lowercase only where iOS's dictionary would know it only
with a capital, so a word that is also an ordinary lowercase word is held at 94% (listed, never
capitalised on its own): in English, one SCOWL (sizes through 70, the lists en.valid comes from)
spells in lowercase ("united", "jersey", "china"); in Spanish, French and Italian, a model word
under 98% ("lima", "granada", "san"). In French and Italian, a word whose accented spelling is a
commoner model word is held, so "ecole" isn't written "Ecole" (books drop accents on capitals:
"Ecole" is "école").
"""
import hashlib, math, multiprocessing, os, re, struct, subprocess, sys, tarfile, unicodedata
import spanish_news

BASE = "https://storage.googleapis.com/books/ngrams/books/20200217"
FILES = {"en": ("eng", 24), "es": ("spa", 3), "de": ("ger", 8), "fr": ("fre", 6), "it": ("ita", 2)}
LETTERS = {"en": "a-z", "es": "a-zñáéíóúü", "de": "a-zäöüß", "fr": "a-zàâçéèêëîïôùûüÿœæ", "it": "a-zàèéìíîòóùú"}
FIRST_YEAR, LAST_YEAR = 1980, 2019
MIN_TOTAL = 40
SOMETIMES = 50
NAME_SHARE = 90
NAME_PER_MILLION = 1
ALWAYS, HELD = 95, 94
JOINED = 10
MODEL_ALWAYS = {"en": 95, "es": 98, "fr": 98, "it": 98}
SCOWL_SHA256 = "5587667caa20c4891390c2d42dbb4d5c4c3f41bee77af1457ece3ba23fb859cc"
# build-typing-model.py's POLISH_INPUTS.
PARLAMINT_PL_SHA256 = "66739847c4454e21d524755cea17e41dd923c78cdefe03b6775e9f10720ba957"
POLIMORF_SHA256 = "2b1f07224c434c8710def382d497cf8221d5764e8d683d2ad34242810ab72746"
LETTERS["pl"] = "a-ząćęłńóśźż"
MODEL_ALWAYS["pl"] = 98
LETTERS["pt"] = "a-záàâãçéêíóôõú"
MODEL_ALWAYS["pt"] = 98


def scowl_lowercase(path):
    """SCOWL's lowercase spellings, sizes through 70."""
    assert hashlib.sha256(open(path, "rb").read()).hexdigest() == SCOWL_SHA256
    words = set()
    with tarfile.open(path) as archive:
        for entry in archive:
            m = re.fullmatch(r".*/final/(english|british|american)-(words|contractions|proper-names|upper|abbreviations)\.(\d+)", entry.name)
            if m and int(m[3]) <= 70:
                words.update(w for w in archive.extractfile(entry).read().decode("latin-1").split() if w == w.lower())
    return words


def model_words(path):
    """The model's words with -ln P(word), and its stored pairs (first, second) with -ln P(second | first)."""
    data = open(path, "rb").read()
    version, words, pairs, blob, alphabet = struct.unpack_from("<IIIII", data, 4)
    assert data[:4] == b"HXTM" and version == 3
    letters = {}
    for i in range(alphabet):
        scalar, code, _, _ = struct.unpack_from("<IBBH", data, 28 + 8 * i)
        letters[code] = chr(scalar)
    offsets_at = 28 + 8 * alphabet
    rows_at = offsets_at + 4 * (words + 1) + words
    rows_at += -rows_at % 4
    blob_at = rows_at + 4 * (words + 1) + 4 * pairs + pairs
    assert blob_at + blob == len(data)
    offsets = struct.unpack_from(f"<{words + 1}I", data, offsets_at)
    spelled = ["".join(letters[b] for b in data[blob_at + offsets[i]:blob_at + offsets[i + 1]]) for i in range(words)]
    unigram = {spelled[i]: data[offsets_at + 4 * (words + 1) + i] / 8 for i in range(words)}
    rows = struct.unpack_from(f"<{words + 1}I", data, rows_at)
    seconds_at = rows_at + 4 * (words + 1)
    seconds = struct.unpack_from(f"<{pairs}I", data, seconds_at)
    costs_at = seconds_at + 4 * pairs
    pair = {(spelled[a], spelled[seconds[k]]): data[costs_at + k] / 8 for a in range(words) for k in range(rows[a], rows[a + 1])}
    return unigram, pair


def joined(word, share, unigram, pair):
    """Whether `word` is two model words run together, as scanned books (and typists) do ("Iwant",
    "apartir"): the stored pair is at least JOINED times as common as the word itself (`share` of
    the corpus). Those are no names."""
    best = 0.0
    for k in range(1, len(word)):
        a, b = word[:k], word[k:]
        if (a, b) in pair:
            best = max(best, math.exp(-unigram[a] - pair[(a, b)]))
    return best >= JOINED * share


def count_shard(job):
    lang, index, url, work = job
    out = os.path.join(work, os.path.basename(url) + ".tsv")
    if os.path.exists(out):
        return out
    letters = LETTERS[lang]
    token_re = re.compile(f"^[{letters.upper()}{letters}]?[{letters}]+$".encode("utf-8"))
    download = subprocess.Popen(["curl", "-sSfL", "--http1.1", "--retry", "8", "--retry-all-errors", url], stdout=subprocess.PIPE)
    unzip = subprocess.Popen(["gzip", "-dc"], stdin=download.stdout, stdout=subprocess.PIPE, bufsize=1 << 20)
    download.stdout.close()
    counts = {}
    for line in unzip.stdout:
        tab = line.find(b"\t")
        token = line[:tab]
        if b"_" in token or not token_re.match(token):
            continue
        total = 0
        for field in line[tab + 1:].split(b"\t"):
            year, count, _ = field.split(b",", 2)
            if FIRST_YEAR <= int(year) <= LAST_YEAR:
                total += int(count)
        if total >= 4:
            counts[token] = counts.get(token, 0) + total
    unzip.wait(); download.wait()
    if unzip.returncode or download.returncode:
        raise RuntimeError(f"{url}: curl {download.returncode}, gzip {unzip.returncode}")
    with open(out + ".part", "wb") as f:
        for token, count in counts.items():
            f.write(token + b"\t" + str(count).encode() + b"\n")
    os.replace(out + ".part", out)
    print(f"[{index}] {os.path.basename(url)}: {len(counts):,} tokens", flush=True)
    return out


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def polimorf_lowercase(path):
    """The forms PoliMorf lists in lowercase."""
    import gzip
    assert sha256(path) == POLIMORF_SHA256, path
    with gzip.open(path, "rt", encoding="utf-8") as f:
        return {form for form in (line.split("\t", 1)[0] for line in f if "\t" in line)
                if form == form.lower()}


def parlamint_counts(path):
    """ParlaMint-PL's lowercase and capitalised counts per lowercase spelling, each sentence's first
    word left out."""
    import tarfile as tf
    assert sha256(path) == PARLAMINT_PL_SHA256, path
    seg = re.compile(r"<seg\b[^>]*>(.*?)</seg>", re.S)
    sentence = re.compile(r"(?<=[.!?…])\s+")
    word = re.compile(f"[{LETTERS['pl'].upper()}{LETTERS['pl']}]+")
    low, cap = {}, {}
    with tf.open(path) as t:
        for m in t:
            if not (m.isfile() and re.search(r"/\d{4}/ParlaMint-PL_[^/]+\.xml$", m.name)):
                continue
            text = t.extractfile(m).read().decode("utf-8")
            for body in seg.findall(text):
                body = unicodedata.normalize("NFC", re.sub(r"<[^>]+>", " ", body).replace("&amp;", "&"))
                for s in sentence.split(body):
                    for token in word.findall(s)[1:]:
                        key = token.lower()
                        if token == key:
                            low[key] = low.get(key, 0) + 1
                        elif token[0].isupper() and token[1:] == key[1:]:
                            cap[key] = cap.get(key, 0) + 1
    return low, cap


def merged_counts(lang, work):
    """WORK/counts.tsv: each lowercase spelling with its 1980-2019 lowercase and capitalised counts,
    counted once from the language's 1-gram shards. build-valid-words.py reads it too."""
    os.makedirs(work, exist_ok=True)
    merged = os.path.join(work, "counts.tsv")
    if lang == "pt":
        import importlib
        sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
        layout = importlib.import_module("build-layout-model")
        folder = layout.portuguese_counts(work)
        merged = os.path.join(folder, "counts.tsv")
        with open(merged + ".part", "w", encoding="utf-8") as f:
            for key, (_, lo, ca) in sorted(layout.pt_uni(folder, "br").items()):
                f.write(f"{key}\t{lo}\t{ca}\n")
        os.replace(merged + ".part", merged)
    if not os.path.exists(merged) and lang == "pl":
        low, cap = parlamint_counts(sys.argv[5])
        with open(merged + ".part", "w", encoding="utf-8") as f:
            for key in sorted(set(low) | set(cap)):
                f.write(f"{key}\t{low.get(key, 0)}\t{cap.get(key, 0)}\n")
        os.replace(merged + ".part", merged)
    if not os.path.exists(merged):
        code, n = FILES[lang]
        jobs = [(lang, i, f"{BASE}/{code}/1-{i:05d}-of-{n:05d}.gz", work) for i in range(n)]
        with multiprocessing.Pool(4) as pool:
            paths = pool.map(count_shard, jobs, chunksize=1)
        low, cap = {}, {}
        for path in paths:
            for line in open(path, "rb"):
                token, count = line.rstrip(b"\n").split(b"\t")
                word = token.decode("utf-8")
                key = word.lower()
                target = low if word == key else cap
                target[key] = target.get(key, 0) + int(count)
        with open(merged + ".part", "w", encoding="utf-8") as f:
            for key in set(low) | set(cap):
                f.write(f"{key}\t{low.get(key, 0)}\t{cap.get(key, 0)}\n")
        os.replace(merged + ".part", merged)
    return merged


def spanish_rows(merged, work, unigram, pair, lowercase, skip=(), names=()):
    """Spanish capitals from the books' counts plus the 2021-2024 news' case counts.

    A model word keeps the books-only rule (at least half its uses capitalised; held at 94 unless
    the books write it capitalised at least 98% of the time), except a B1 name from the names file
    or es-keep-names.tsv, which uses its news share even when the books only have its lowercase form.
    The news never re-cases an ordinary word the books write in lowercase ("asad" is an imperative
    and a name; its 94% stays 94%).
    A word outside the model is a name when the books' rule holds (90%, one per million book uses),
    keeping its entry and taking the higher of its books' and news' share, or when the news
    capitalises it at least 90% of the time in at least 100 non-sentence-initial uses on at least
    10 sites (a news-only name uses the news' share). A plain news name whose accented form
    is a model word is left out ("darias" beside "darías", "dragon" beside "dragón"), so the model's
    accented word still wins. Hex's own spellings and extras are held at 94, so "whatsapp" is never
    written "Whatsapp" by the capitals rule; its es.spellings line writes it. Names in skip
    (brands, English headline words, foreign variants) get no entry at all.
    """
    book_low, book_cap, book_corpus = {}, {}, 0
    for line in open(merged, encoding="utf-8"):
        key, lo, ca = line.rstrip("\n").split("\t")
        lo, ca = int(lo), int(ca)
        book_low[key], book_cap[key] = lo, ca
        book_corpus += lo + ca
    news = spanish_news.counts(work)
    news_total = sum(v[0] for v in news.values())
    def folded(w):
        return "".join(c for c in unicodedata.normalize("NFD", w) if not unicodedata.combining(c))
    accented_model = {folded(w) for w in unigram if w != folded(w)}
    rows = []
    for key in set(book_low) | set(book_cap) | set(news):
        if key in skip:
            continue
        blo, bca = book_low.get(key, 0), book_cap.get(key, 0)
        nlo, nca = (news[key][1], news[key][2]) if key in news else (0, 0)
        if key in unigram:
            lo, ca = blo, bca
            total = lo + ca
            if len(key) < 2:
                continue
            if total < MIN_TOTAL:
                # A name that entered the model from the news has no book counts; its caps
                # come from the news' name rule. Other new model words need no caps entry.
                ntotal = nlo + nca
                nshare = (200 * nca + ntotal) // (2 * ntotal) if ntotal else 0
                if not (nca >= 100 and nshare >= NAME_SHARE and news[key][4] >= 10):
                    continue
                share = nshare
            else:
                share = (200 * ca + total) // (2 * total)
                ntotal = nlo + nca
                nshare = (200 * nca + ntotal) // (2 * ntotal) if ntotal else 0
                # A B1 name enters the model from the news; the books may only have its
                # lowercase form, so its news share decides its capital, not the books' share.
                if key in names and key in news and nca >= 100 and nshare >= NAME_SHARE and news[key][4] >= 10:
                    share = nshare
                else:
                    if share < SOMETIMES:
                        # A keep/B1 name the books write mostly in lowercase still becomes a
                        # listed name, held below auto-capitalisation ("irán" beside "irán").
                        if key in names:
                            share = HELD
                        else:
                            continue
                    if share < MODEL_ALWAYS["es"]:
                        share = min(share, HELD)
        else:
            btotal = blo + bca
            ntotal = nlo + nca
            total = btotal + ntotal
            if len(key) < 2 or total < MIN_TOTAL:
                continue
            bshare = (200 * bca + btotal) // (2 * btotal) if btotal else 0
            nshare = (200 * nca + ntotal) // (2 * ntotal) if ntotal else 0
            book_name = (len(key) >= 3 and bshare >= NAME_SHARE
                         and btotal * 1_000_000 >= NAME_PER_MILLION * book_corpus)
            news_name = (len(key) >= 3 and nca >= 100 and nshare >= NAME_SHARE
                         and news[key][4] >= 10)
            if not (book_name or news_name):
                continue
            if key == folded(key) and key in accented_model:
                continue
            if btotal:
                if joined(key, btotal / book_corpus, unigram, pair):
                    continue
            elif joined(key, total / (book_corpus + news_total), unigram, pair):
                continue
            share = max(bshare, nshare) if (book_name and news_name) else nshare if news_name else bshare
        if key in lowercase:
            share = min(share, HELD)
        rows.append((key, share))
    return rows


def main():
    lang, model, work, output = sys.argv[1:5]
    names = set()
    if lang == "es":
        here = os.path.dirname(os.path.abspath(__file__))
        names = {line.strip().split("\t")[0] for line in open(os.path.join(here, "es-keep-names.tsv"), encoding="utf-8")
                 if line.strip() and not line.startswith("#")}
        names_path = model + ".names.tsv"
        if os.path.exists(names_path):
            names |= {line.split("\t")[0].strip() for line in open(names_path, encoding="utf-8")
                      if line.strip() and not line.startswith("#")}
    lowercase = scowl_lowercase(sys.argv[5]) if lang == "en" else polimorf_lowercase(sys.argv[6]) if lang == "pl" else set()
    if lang in ("en", "pt"):
        # Hex's own chat and tech words (en-extra-words.tsv, which build-typing-model.py adds to the
        # model) are lowercase words: "plz" and "okie", capitalised in books, are held too.
        extra = os.path.join(os.path.dirname(os.path.abspath(__file__)), lang + "-extra-words.tsv")
        lowercase |= {line.split("\t")[0] for line in open(extra, encoding="utf-8") if line.strip() and not line.startswith("#")}
    skip = set()
    if lang == "es":
        # Held at 94: Hex's spellings ("whatsapp" -> "WhatsApp"), the validity extras, common
        # words the news only names inside English titles ("new", "bank", "white", "filarmónica"),
        # and the model's common readings of country/place names.
        lowercase |= set(spanish_news.extra_words()) | set(spanish_news.spelling_words())
        lowercase |= {"filarmónica", "new", "bank", "white"}
        here = os.path.dirname(os.path.abspath(__file__))
        for line in open(os.path.join(here, "es-name-common.tsv"), encoding="utf-8"):
            if line.strip() and not line.startswith("#"):
                lowercase.add(line.strip().split("\t")[0])
        # No caps entry for brands, English headline words and plain spellings that compete with
        # an accented model word. Countries and institutions live in caps/valid, not the model.
        caps_ok = {"qatar", "manchester", "oscar", "martin", "christian",
                   "generalitat", "comunitat", "xunta"}
        for line in open(os.path.join(here, "es-name-exclude.tsv"), encoding="utf-8"):
            if line.strip() and not line.startswith("#"):
                skip.add(line.strip().split("\t")[0])
        skip -= caps_ok
    merged = merged_counts(lang, work)
    unigram, pair = model_words(model)
    words = set(unigram)
    def folded(w):
        return "".join(c for c in unicodedata.normalize("NFD", w) if not unicodedata.combining(c))
    accented_twin = set()
    if lang in ("fr", "it", "pt"):
        twins = {}
        for w in words:
            twins.setdefault(folded(w), []).append(w)
        accented_twin = {w for group in twins.values() if len(group) > 1 for w in group
                         if w == folded(w) and any(o != w and unigram[o] < unigram[w] for o in group)}
    corpus = 0
    for line in open(merged, encoding="utf-8"):
        _, lo, ca = line.rstrip("\n").split("\t")
        corpus += int(lo) + int(ca)
    rows = []
    for line in open(merged, encoding="utf-8"):
        key, lo, ca = line.rstrip("\n").split("\t")
        lo, ca = int(lo), int(ca)
        total = lo + ca
        if len(key) < 2 or total < MIN_TOTAL:
            continue
        share = (200 * ca + total) // (2 * total)
        if key in words:
            if share < SOMETIMES:
                continue
            if share < MODEL_ALWAYS[lang]:
                share = min(share, HELD)
        elif (len(key) < 3 or share < NAME_SHARE or total * 1_000_000 < NAME_PER_MILLION * corpus
              or joined(key, total / corpus, unigram, pair)):
            continue
        if key in lowercase or key in accented_twin:
            share = min(share, HELD)
        rows.append((key, share))
    if lang == "es":
        rows = spanish_rows(merged, work, unigram, pair, lowercase, skip, names)
        have = {w for w, _ in rows}
        for extra in (("áfrica", 100),):
            if extra[0] not in have:
                rows.append(extra)
    rows.sort(key=lambda r: r[0].encode("utf-8"))
    data = "".join(f"{k}\t{p}\n" for k, p in rows).encode("utf-8")
    open(output, "wb").write(data)
    inside = sum(1 for k, _ in rows if k in words)
    print(f"{len(rows):,} words ({inside:,} in the model, {len(rows) - inside:,} names outside it), "
          f"{len(data):,} bytes; {hashlib.sha256(data).hexdigest()}")


if __name__ == "__main__":
    main()
