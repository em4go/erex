#!/usr/bin/env python3
"""Validity lists (<lang>.valid): spellings outside a keyboard model that are still real words, so the
decoder never splits them into words (iOS asks its spelling dictionary, UITextChecker). One lowercase
word per line, sorted by UTF-8 bytes, with a trailing newline; only words the model lacks. English's
lines are the word alone; the others add a tab and the word's cost in eighths of a nat,
round(8 ln(corpus / count)), as the model stores its words', so a rare word costs what it is.

    python3 build-valid-words.py en scowl-2020.12.07.tar.gz en.hextm en.valid
    python3 build-valid-words.py {es|de|fr|it} MODEL.hextm WORKDIR OUTPUT.valid [MIN_COUNT]
    python3 build-valid-words.py nb MODEL.hextm WORKDIR OUTPUT.valid [MIN_COUNT]
    python3 build-valid-words.py pt MODEL.hextm WORKDIR OUTPUT.valid [MIN_COUNT]

English: SCOWL spellings, sizes through 70. Spanish, German, French and Italian: Google Books Ngram
v3 1-grams (2020-02-17, CC BY 3.0), 1980-2019, as build-capitals.py counts them into
WORKDIR/counts.tsv: every spelling of two letters or more the books use at least MIN_COUNT times,
in lowercase or with a capital. Left out: two model words run together whose pair is ten times as
common ("apartir", scanned books join them as typists do), in French and Italian an elision
without its apostrophe that the model has with it ("cest"), so space still puts it back, and in every
language a spelling that is a model word with an accent changed or left out ("volvere", "brulant"),
which books misspell as typists do.
Spanish also takes the 2021-2024 Leipzig news (spanish_news.py, CC BY 4.0 downloads): every
word outside the model that 50 uses on 5 sites have, every name the news capitalises, Hex's own
es-valid-extra.tsv (enclitics and everyday verb forms) and the words of es-spellings.tsv. A plain
name does not compete with the accented model word it folds onto ("maria" beside "maría"); an
accented keep name does join ("tomás" beside "tomas"). The names and English literals in
es-name-exclude.tsv are left out, except the spellings list and the caps/valid exceptions.
Bokmål: Norsk ordbank's standard full forms (2022 release, CC BY 4.0) that the NB N-gram 2026
books (language nob, CC0) use at least MIN_COUNT times, 1980-2019.
Portuguese (Brazil): the spellings build-layout-model.py pt counts (WORKDIR is its SOURCE_CACHE) in
Brazil's news and parliament at least MIN_COUNT times, less what its model leaves out; then
Portugal's own spellings, from Portugal's news and parliament (at least PT_PORTUGAL_COUNT times), so
a Portuguese typist's correct "facto", "acção" or "económico" is a word and stays as typed: one that
is a model word with other accents only when Portugal writes it that way more than any other, each
at the cost of its count among Portugal's words.
"""
import collections, csv, hashlib, importlib, io, math, os, re, sys, tarfile, unicodedata
from pathlib import Path

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
capitals = importlib.import_module("build-capitals")
import spanish_news

SPANISH_RETIRED = {"sólo", "éste", "ésta", "ésto", "éstos", "éstas", "aquél", "aquélla", "aquéllo", "aquéllos", "aquéllas", "vé", "ó"}
SPANISH_VALID_KEEP = {"qatar", "manchester", "oscar", "martin", "christian",
                      "generalitat", "comunitat", "xunta"}

SCOWL_SHA256 = "5587667caa20c4891390c2d42dbb4d5c4c3f41bee77af1457ece3ba23fb859cc"
# English function words the Spanish news carries (mostly quoted English text). They are not
# Spanish words, so they must not become listed literals that protect a typing slip.
ENGLISH_STOPWORDS = set("""
the and of to in for on with by from is are was were be been being it its this that these
those they them their we us our you your yours who whom whose which what when where why how
his him her hers my mine she had
all any both each few more most other some such only own same than too very can will just
should now would could may might must shall does did done have was were not but
""".split())
# The fewest uses that make a spelling a word, chosen per language on the typing benchmark
# against both the rare words it keeps and the typos it lets stand (README.md).
MIN_COUNT = {"es": 3000, "de": 10000, "fr": 3000, "it": 3000, "nb": 1000, "pt": 10}
PT_PORTUGAL_COUNT = 20
ELISIONS = {
    "fr": ["c", "d", "j", "l", "m", "n", "s", "t", "qu", "jusqu", "lorsqu", "puisqu", "quoiqu", "presqu"],
    "it": ["c", "d", "l", "m", "n", "s", "t", "v", "un", "all", "dall", "dell", "nell", "sull", "coll",
           "quest", "quell", "bell", "sant", "tutt", "nessun", "buon"],
}


def write(output, words):
    """`words`: a set of spellings, or a dict of spelling to cost."""
    line = (lambda w: f"{w}\t{words[w]}\n") if isinstance(words, dict) else (lambda w: w + "\n")
    data = "".join(line(w) for w in sorted(words, key=lambda w: w.encode("utf-8"))).encode("utf-8")
    Path(output).write_bytes(data)
    print(f"{len(words):,} spellings outside the model, {len(data):,} bytes; {hashlib.sha256(data).hexdigest()}")


def folded(w):
    return "".join(c for c in unicodedata.normalize("NFD", w) if not unicodedata.combining(c))


def cost(count, corpus):
    return min(255, round(8 * math.log(corpus / count)))


def english(source, model, output):
    assert hashlib.sha256(Path(source).read_bytes()).hexdigest() == SCOWL_SHA256
    scored = set(capitals.model_words(model)[0])
    valid = set()
    with tarfile.open(source) as archive:
        for entry in archive:
            m = re.fullmatch(r".*/final/(english|british|american)-(words|contractions|proper-names|upper|abbreviations)\.(\d+)", entry.name)
            if m and int(m[3]) <= 70:
                for w in archive.extractfile(entry).read().decode("latin-1").lower().split():
                    if re.fullmatch("[a-z]{2,32}", w) and w not in scored:
                        valid.add(w)
    write(output, valid)


def books(lang, model, work, output, least):
    unigram, pair = capitals.model_words(model)
    merged = capitals.merged_counts(lang, work)
    letters = re.compile(f"[{capitals.LETTERS[lang]}]{{2,32}}").fullmatch
    rows, corpus, book = [], 0, {} if lang == "es" else None
    for line in open(merged, encoding="utf-8"):
        key, lo, ca = line.rstrip("\n").split("\t")
        total = int(lo) + int(ca)
        corpus += total
        if book is not None:
            book[key] = total
        if total >= least and key not in unigram and letters(key):
            rows.append((key, total))
    def elided(word, share):
        return any(word.startswith(p) and len(word) > len(p) and p + "'" + word[len(p):] in unigram
                   and math.exp(-unigram[p + "'" + word[len(p):]]) >= 10 * share for p in ELISIONS.get(lang, []))
    twins = {folded(w) for w in unigram}
    keep_names = set()
    if lang == "es":
        here = os.path.dirname(os.path.abspath(__file__))
        keep_names = {line.strip().split("\t")[0] for line in open(os.path.join(here, "es-keep-names.tsv"), encoding="utf-8")
                      if line.strip() and not line.startswith("#")}
    valid = {k: cost(n, corpus) for k, n in rows if not capitals.joined(k, n / corpus, unigram, pair)
             and not elided(k, n / corpus)
             and (folded(k) not in twins or k in SPANISH_RETIRED or (k != folded(k) and k in keep_names))}
    print(f"{lang}: {len(rows) - len(valid):,} run-together or misaccented spellings left out", flush=True)
    if lang == "es":
        # Phase A: a book word the news uses at least 50 times on 5 sites takes the lower news cost
        # (its modern frequency); the news also adds names and everyday words the 1980-2019 books
        # barely have, at the count their share of the news stands for. A name the news capitalises
        # at least 90% of the time is listed with its accent even when the plain spelling is a model
        # word ("tomás" beside "tomas"), which is the whole point of the validity list here.
        news = spanish_news.counts(work)
        news_total = sum(n[0] for n in news.values())
        added = 0
        for key, (uses, lo, ca, first, sites) in news.items():
            if key in unigram or not letters(key) or uses < 50 or sites < 5:
                continue
            name = ca >= 100 and 100 * ca / max(ca + lo, 1) >= 90
            # A plain name must not compete with the accented model word it folds onto
            # ("maria" beside "maría", "latin" beside "latín"); an accented name does join
            # ("tomás" beside "tomas"). Two words run together stay out, names included ("demi").
            if folded(key) in twins and not (name and key != folded(key) and key in keep_names):
                continue
            if capitals.joined(key, uses / news_total, unigram, pair):
                continue
            effective = book.get(key, 0) + round(corpus * uses / news_total)
            value = max(1, min(255, round(8 * math.log(corpus / max(effective, 1)))))
            if key in valid:
                valid[key] = min(valid[key], value)
            else:
                valid[key] = value
                added += 1
        extras = 0
        for key, value in spanish_news.extra_words().items():
            if not letters(key) or not 0 < value <= 255:
                sys.exit(f"es-valid-extra.tsv: {key!r} costs {value}; expected a Spanish word costing 1..255")
            if key not in unigram and key not in valid:
                valid[key] = value
                extras += 1
        spelled = 0
        for key in spanish_news.spelling_words():
            if not letters(key):
                sys.exit(f"es-spellings.tsv: {key!r} is not a Spanish word")
            if key not in unigram and key not in valid:
                valid[key] = 100
                spelled += 1
        here = os.path.dirname(os.path.abspath(__file__))
        excluded = {line.strip().split("\t")[0] for line in open(os.path.join(here, "es-name-exclude.tsv"), encoding="utf-8")
                    if line.strip() and not line.startswith("#")}
        excluded -= set(spanish_news.spelling_words()) | SPANISH_VALID_KEEP
        before = len(valid)
        valid = {w: c for w, c in valid.items() if w not in ENGLISH_STOPWORDS and w not in excluded}
        # One-letter retired accents are below the books' 2-letter filter; keep the old
        # conjunction as a literal so it does not become an unknown word.
        valid.setdefault("ó", 100)
        print(f"es: +{added:,} news spellings, +{extras} extras, +{spelled} spelling words, "
              f"-{before - len(valid)} English function words and excluded spellings", flush=True)
    write(output, valid)


def norwegian(model, work, output, least):
    layout = importlib.import_module("build-layout-model")
    work = Path(work)
    work.mkdir(parents=True, exist_ok=True)
    bank = work / "ordbank-2022.tar.gz"
    layout.builder.fetch(layout.ORDBANK, str(bank))
    if hashlib.sha256(bank.read_bytes()).hexdigest() != "57d91cb3f17b85befa50a3b56fcaed9800ca665b39486fe97b668add914d5f60":
        raise ValueError("Unexpected Norsk ordbank 2022 release")
    with tarfile.open(bank, "r:gz") as archive, archive.extractfile("fullformsliste.txt") as entry:
        rows = csv.DictReader(io.TextIOWrapper(entry, encoding="latin-1"), delimiter="\t", quoting=csv.QUOTE_NONE)
        forms = {layout.normalize(r["OPPSLAG"]) for r in rows if r["NORMERING"] == "normert" and r["TILDATO"] == "4000"}
    counts = work / "counts.tsv"
    if not counts.exists():
        path = work / "digibok-unigram.jsonl.zst"
        layout.download_nb(layout.NB + "unigram.jsonl.zst", path, 1_269_473_951)
        uni = layout.nb_counts(path, False, layout.WORD.fullmatch)
        counts.with_suffix(".part").write_text("".join(f"{w}\t{n}\n" for w, n in uni.items()), encoding="utf-8")
        counts.with_suffix(".part").replace(counts)
    scored = set(capitals.model_words(model)[0])
    twins = {folded(w) for w in scored}
    rows = [line.rstrip("\n").split("\t") for line in open(counts, encoding="utf-8")]
    corpus = sum(int(n) for _, n in rows)
    valid = {w: cost(int(n), corpus) for w, n in rows
             if int(n) >= least and len(w) >= 2 and w in forms and w not in scored and folded(w) not in twins}
    write(output, valid)


def portuguese(model, work, output, least):
    layout = importlib.import_module("build-layout-model")
    folder = layout.portuguese_counts(work)
    unigram, pair = capitals.model_words(model)
    twins = {folded(w) for w in unigram}
    valid = {}
    # Only spellings written in lowercase at least half the time: not acronyms ("aaualg") or names.
    lowercase = {r: {w for w, (n, low, _) in layout.pt_uni(folder, r).items() if 2 * low >= n} for r in ("br", "pt")}
    brazil, corpus, _, _ = layout.pt_words(folder, "br")
    for w, n in brazil.items():
        if n >= least * layout.PT_WEIGHT["leipzig"] and len(w) >= 2 and w in lowercase["br"] and w not in unigram \
                and folded(w) not in twins \
                and not capitals.joined(w, n / corpus, unigram, pair):
            valid[w] = cost(n, corpus)
    brazilian = len(valid)
    portugal, corpus, _, _ = layout.pt_words(folder, "pt")
    best = {}
    for w, n in portugal.items():
        if n > portugal.get(best.get(folded(w), ""), 0):
            best[folded(w)] = w
    for w, n in portugal.items():
        if n >= PT_PORTUGAL_COUNT * layout.PT_WEIGHT["leipzig"] and len(w) >= 2 and w in lowercase["pt"] \
                and w not in unigram and w not in valid \
                and (folded(w) not in twins or best[folded(w)] == w) \
                and not capitals.joined(w, n / corpus, unigram, pair):
            valid[w] = cost(n, corpus)
    print(f"pt: {brazilian:,} Brazilian and {len(valid) - brazilian:,} Portuguese spellings", flush=True)
    write(output, valid)


if __name__ == "__main__":
    lang = sys.argv[1] if len(sys.argv) > 1 else ""
    if lang == "en" and len(sys.argv) == 5:
        english(*sys.argv[2:5])
    elif lang in ("es", "de", "fr", "it", "nb", "pt") and len(sys.argv) in (5, 6):
        least = int(sys.argv[5]) if len(sys.argv) == 6 else MIN_COUNT[lang]
        if lang == "nb":
            norwegian(sys.argv[2], sys.argv[3], sys.argv[4], least)
        elif lang == "pt":
            portuguese(sys.argv[2], sys.argv[3], sys.argv[4], least)
        else:
            books(lang, sys.argv[2], sys.argv[3], sys.argv[4], least)
    else:
        sys.exit(__doc__)
