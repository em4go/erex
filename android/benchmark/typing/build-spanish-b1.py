#!/usr/bin/env python3
"""B1: rebuild es.hextm with the same 110,000 words, changing only the vocabulary composition.

The book model's pairs are kept, and existing word costs too except that the reviewed everyday
forms take their cheaper tier cost; names, the everyday forms and the ContextWords members are
added, retired accents and old English function words removed, and the rarest book words dropped to
keep the same size. No news pairs are counted: B1 isolates vocabulary from frequency/pair changes.

    python3 build-spanish-b1.py WORKDIR BASE.hextm OUTPUT.hextm [WORDS]
"""
import importlib, math, struct, sys, unicodedata
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import spanish_news
capitals = importlib.import_module("build-capitals")

HERE = Path(__file__).resolve().parent
LETTERS = set("abcdefghijklmnopqrstuvwxyzñáéíóúü")
RETIRED = {"sólo", "éste", "ésta", "ésto", "éstos", "éstas", "aquél", "aquélla", "aquéllo", "aquéllos", "aquéllas", "vé", "ó"}
DROP = {"aaron", "in", "to", "is", "are", "be", "can", "her", "mine", "more", "too", "done"}
TIER = {"1": 10.0, "2": 12.0, "3": 13.5}
TARGET = 110_000


def load_model(path):
    d = open(path, "rb").read()
    magic, ver, nw, np_, blob, alpha = struct.unpack_from("<4sIIIII", d, 0)
    letters, entries = {}, []
    for i in range(alpha):
        sc, code, base, _ = struct.unpack_from("<IBBH", d, 28 + 8 * i)
        letters[code] = chr(sc); entries.append((sc, code, base))
    off_at = 28 + 8 * alpha
    offs = struct.unpack_from(f"<{nw+1}I", d, off_at)
    costs = list(d[off_at + 4 * (nw + 1):off_at + 4 * (nw + 1) + nw])
    rows = off_at + 4 * (nw + 1) + nw; rows += -rows % 4
    blob_at = rows + 4 * (nw + 1) + 4 * np_ + np_
    words = ["".join(letters[b] for b in d[blob_at + offs[i]:blob_at + offs[i + 1]]) for i in range(nw)]
    r = struct.unpack_from(f"<{nw+1}I", d, rows)
    sec = rows + 4 * (nw + 1); seconds = struct.unpack_from(f"<{np_}I", d, sec); pc = sec + 4 * np_
    pairs = [(words[a], words[seconds[k]], d[pc + k]) for a in range(nw) for k in range(r[a], r[a + 1])]
    return words, costs, pairs, letters, entries, d[24:28]


def write_model(path, words, costs, pairs, letters, entries, lang):
    code = {chr(sc): c for sc, c, _ in entries}
    def enc(w): return bytes(code[c] for c in w)
    order = sorted(range(len(words)), key=lambda i: enc(words[i]))
    newwords = [words[i] for i in order]; newcosts = [costs[i] for i in order]
    index = {w: i for i, w in enumerate(newwords)}
    rows = [[] for _ in newwords]
    for a, b, c in pairs:
        if a in index and b in index:
            rows[index[a]].append((index[b], c))
    for r in rows: r.sort()
    blob = b"".join(enc(w) for w in newwords)
    offs, at = [], 0
    for w in newwords:
        offs.append(at); at += len(enc(w))
    offs.append(at)
    flat = [(b, c) for r in rows for b, c in r]
    out = bytearray(b"HXTM"); out += struct.pack("<IIIII", 3, len(newwords), len(flat), len(blob), len(entries)); out += lang
    for sc, c, b in entries: out += struct.pack("<IBBH", sc, c, b, 0)
    out += struct.pack(f"<{len(offs)}I", *offs); out += bytes(newcosts); out += b"\0" * (-len(out) % 4)
    r0 = [0]
    for r in rows: r0.append(r0[-1] + len(r))
    out += struct.pack(f"<{len(r0)}I", *r0)
    out += struct.pack(f"<{len(flat)}I", *(b for b, c in flat))
    out += bytes(c for b, c in flat); out += blob
    Path(path).write_bytes(out)


def tsv(name):
    return [l.strip() for l in open(HERE / name, encoding="utf-8") if l.strip() and not l.startswith("#")]


def main():
    work, model, output = sys.argv[1:4]
    target = int(sys.argv[4]) if len(sys.argv) > 4 else TARGET
    work = Path(work)
    words, costs, pairs, letters, entries, lang = load_model(model)
    old = {w: c for w, c in zip(words, costs)}
    book, total = {}, 0
    merged = capitals.merged_counts("es", str(work))
    for line in open(merged, encoding="utf-8"):
        k, lo, ca = line.rstrip("\n").split("\t"); c = int(lo) + int(ca)
        book[k] = c; total += c
    news = spanish_news.counts(work)
    news_total = sum(v[0] for v in news.values())
    keep, exclude, common = set(tsv("es-keep-names.tsv")), set(tsv("es-name-exclude.tsv")), set(tsv("es-name-common.tsv"))
    def fold(w):
        return "".join(c for c in unicodedata.normalize("NFD", w) if not unicodedata.combining(c))
    context = tsv("es-context-words.tsv")
    extras = {}
    for line in open(HERE / "es-extra-words.tsv", encoding="utf-8"):
        line = line.rstrip("\n")
        if not line or line.startswith("#"): continue
        w, tier = line.split("\t"); extras[w] = max(1, min(255, round(TIER[tier] * 8)))
    # Every accented name that will be added, whether it comes from the keep list or the news,
    # blocks its plain twin before the loop starts; otherwise news order decides the winner
    # ("alex" before "álex", "vladimir" before "vladímir").
    accented_forms = {fold(w) for w in set(old) | set(keep) | set(extras) | set(context) if w != fold(w)}
    for w, (u, lo, ca, fi, si) in news.items():
        if (w != fold(w) and len(w) >= 4 and ca >= 100 and si >= 10 and w not in exclude
                and w not in common and 100 * ca / max(ca + lo, 1) >= 90
                and (w in keep or (ca >= 300 and si >= 20))):
            accented_forms.add(fold(w))
    vocab = {w: old[w] for w in words if w not in RETIRED and w not in DROP}
    freq = {w: book.get(w, max(1, round(total * math.exp(-old[w] / 8)))) for w in words if w not in RETIRED and w not in DROP}
    added_names = []
    def add_name(w, c):
        if w not in vocab and all(ch in LETTERS for ch in w):
            vocab[w] = max(1, min(255, round(8 * math.log(total / max(c, 1)))))
            freq[w] = c
            if w != fold(w):
                accented_forms.add(fold(w))
            added_names.append((w, c))
    for w, (u, lo, ca, fi, si) in news.items():
        if len(w) < 4 or ca < 100 or si < 10: continue
        share = 100 * ca / max(ca + lo, 1)
        if share < 90 or w in old or w in exclude or w in common: continue
        # A plain name the model already has with an accent would compete with that word
        # ("dragon" beside "dragón", "darias" beside "darías").
        if w == fold(w) and w in accented_forms: continue
        if w not in keep and (ca < 300 or si < 20): continue
        add_name(w, max(1, round(total * u / news_total)))
    for w in keep:
        if w not in old and w in news:
            u, lo, ca, fi, si = news[w]
            add_name(w, max(1, round(total * u / news_total)))
    override = {}
    for w, cost in extras.items():
        if all(ch in LETTERS for ch in w):
            # An everyday form already in the books' model takes the cheaper tier cost; a common
            # word that is already cheaper keeps its books' cost.
            cost = min(cost, vocab.get(w, cost))
            vocab[w] = cost
            freq[w] = max(freq.get(w, 0), total * math.exp(-cost / 8))
            override[w] = cost
    for w in context:
        if w not in vocab:
            vocab[w] = max(1, min(255, round(8 * math.log(total / max(book.get(w, 1), 1)))))
            freq[w] = book.get(w, max(1, round(total * math.exp(-vocab[w] / 8))))
    forced = set(extras) | set(context) | keep | {w for w, _ in added_names}
    chosen = set(sorted(vocab, key=lambda w: (-freq.get(w, 0), w))[:target])
    for w in forced:
        if w in vocab: chosen.add(w)
    if len(chosen) > target:
        removable = sorted((w for w in chosen if w not in forced), key=lambda w: (freq.get(w, 0), w))
        for w in removable[:len(chosen) - target]: chosen.remove(w)
    dropped = sorted((w for w in old if w not in chosen), key=lambda w: (freq.get(w, 0), w))
    # Costs: old model words keep theirs; new names/extras/context take the computed cost.
    newwords = list(chosen)
    newcosts = [override.get(w, old.get(w, vocab[w])) for w in newwords]
    newpairs = [(a, b, c) for a, b, c in pairs if a in chosen and b in chosen]
    write_model(output, newwords, newcosts, newpairs, letters, entries, lang)
    if added_names or not Path(str(output) + ".names.tsv").exists():
        with open(str(output) + ".names.tsv", "w", encoding="utf-8") as f:
            for w, c in sorted(added_names, key=lambda x: -x[1]): f.write(f"{w}\t{c}\n")
    if dropped or not Path(str(output) + ".dropped.tsv").exists():
        with open(str(output) + ".dropped.tsv", "w", encoding="utf-8") as f:
            for w in dropped: f.write(f"{w}\t{book.get(w, 0)}\n")
    print(f"{output}: {len(newwords)} words, {len(newpairs)} pairs, {len(dropped)} dropped, {len(added_names)} names")


if __name__ == "__main__":
    main()
