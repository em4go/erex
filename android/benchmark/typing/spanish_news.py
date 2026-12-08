#!/usr/bin/env python3
"""Leipzig Corpora Collection Spanish news 2021-2024, counted for the Spanish validity and
capitals lists (Phase A: the HXTM model itself is not rebuilt here).

The four archives are pinned by URL, size and SHA-256; the build refuses any other bytes. Only
counts and the sites using each word are written to the cache, never a sentence; the archives
themselves live in WORK/news and may be deleted after they are counted. The collection's downloads are
CC BY 4.0 (https://wortschatz-leipzig.de/en/usage); its website and API are CC BY-NC and are not
used. See android/benchmark/typing/README.md.

A word is a whole space-separated token of a-z and Spanish accents/ñ, NFC-normalised and
lowercased. Tokens with digits, hyphens, slashes, apostrophes or any other letter (Catalan
"valència", for example) are skipped whole, not split. Each sentence's first token is counted
apart: it says nothing about whether the word is normally capitalised. Sites are the distinct
hosts (less "www.") whose articles use the word, so one outlet's repeated copy counts once.

    spanish_news.counts(work)  # word -> (uses, lowercase, capitalised, sentence-first, sites)

The cache is WORK/news-counts-es-v2.tsv; delete it to recount.
"""
import collections
import hashlib
import io
import os
import re
import subprocess
import sys
import tarfile
import unicodedata
from pathlib import Path
from urllib.parse import urlsplit

SPANISH_NEWS = {
    "spa_news_2021_1M.tar.gz": (
        "https://downloads.wortschatz-leipzig.de/corpora/spa_news_2021_1M.tar.gz",
        "2026-12-08", 298690153,
        "eb16987f15d1109279bac2e280065100c3d660e71f23d50623f6bb84eff0f1b4"),
    "spa_news_2022_1M.tar.gz": (
        "https://downloads.wortschatz-leipzig.de/corpora/spa_news_2022_1M.tar.gz",
        "2026-12-08", 294917631,
        "039da88bf4ff48d97915f13b92a9254ba0df4fb07d6242266c3197359c00689c"),
    "spa_news_2023_1M.tar.gz": (
        "https://downloads.wortschatz-leipzig.de/corpora/spa_news_2023_1M.tar.gz",
        "2026-12-08", 292700730,
        "6a720452204673e44e16e129c49a9815291b6664e1585763b25adcf5c1d8b25b"),
    "spa_news_2024_1M.tar.gz": (
        "https://downloads.wortschatz-leipzig.de/corpora/spa_news_2024_1M.tar.gz",
        "2026-12-08", 291477587,
        "4666b54caad54cd46cdfea80e7cb727663b220c2ead871b4ccf6285df0599090"),
}
HEREDIR = Path(__file__).resolve().parent
TOKEN = re.compile(r"[a-zñáéíóúü]+")
RAW = re.compile(r"\S+", re.UNICODE)
EDGES = "¿?¡!.,;:()[]{}\"'«»“”…—-/"
CACHE = "news-counts-es-v2.tsv"
SITE_MIN_USES, SITE_MAX_USES = 10, 200_000


def fetch(url, path):
    if not path.exists():
        path.parent.mkdir(parents=True, exist_ok=True)
        subprocess.run(["curl", "-sSfL", "--http1.1", "--retry", "8", "--retry-all-errors",
                        "-o", str(path) + ".part", url], check=True)
        os.replace(str(path) + ".part", path)


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def archive(name, work):
    """NAME from SPANISH_NEWS in WORK/news, fetched once and checked against its size and SHA-256."""
    url, _, size, digest = SPANISH_NEWS[name]
    path = Path(work) / "news" / name
    fetch(url, path)
    if path.stat().st_size != size or sha256(path) != digest:
        sys.exit(f"{path}: {path.stat().st_size} bytes, SHA-256 {sha256(path)}; expected {size}, {digest}")
    return path


def tokens(text):
    """Whole space-separated tokens with their outer punctuation removed. A token with a digit,
    hyphen, apostrophe, slash or any other letter inside is yielded whole and then rejected by
    TOKEN.fullmatch, never split ("covid-19" and "Newell's" are not "covid"+"19" or "Newell"+"s")."""
    for raw in RAW.findall(unicodedata.normalize("NFC", text)):
        word = raw.strip(EDGES)
        if word:
            yield word


def counts(work):
    """Word -> (uses, lowercase, capitalised, sentence-first, sites), cached in WORK/."""
    work = Path(work)
    cache = work / CACHE
    if cache.exists():
        rows = {}
        with open(cache, encoding="utf-8") as f:
            header = f.readline()
            if header.strip() != "# spanish-news-v2":
                sys.exit(f"{cache}: unknown header {header.strip()!r}")
            for line in f:
                w, uses, low, cap, first, sites = line.rstrip("\n").split("\t")
                rows[w] = (int(uses), int(low), int(cap), int(first), int(sites))
        return rows
    uses = collections.Counter()
    first = collections.Counter()
    low = collections.Counter()
    cap = collections.Counter()
    for name in SPANISH_NEWS:
        path = archive(name, work)
        with tarfile.open(path) as t:
            member = next(m for m in t.getmembers() if m.name.endswith("-sentences.txt"))
            for line in io.TextIOWrapper(t.extractfile(member), encoding="utf-8", errors="replace"):
                _, _, text = line.rstrip("\n").partition("\t")
                for i, token in enumerate(tokens(text)):
                    key = token.lower()
                    if not TOKEN.fullmatch(key):
                        continue
                    uses[key] += 1
                    if i == 0:
                        first[key] += 1
                    elif token == key:
                        low[key] += 1
                    elif token[0].isupper() and token[1:] == token[1:].lower():
                        cap[key] += 1
    candidates = {w for w, n in uses.items() if SITE_MIN_USES <= n <= SITE_MAX_USES}
    sites = collections.defaultdict(set)
    site_ids = {}
    for name in SPANISH_NEWS:
        path = archive(name, work)
        with tarfile.open(path) as t:
            files = {m.name.rsplit("-", 1)[-1]: m for m in t.getmembers() if m.isfile()}
            def text(kind):
                return io.TextIOWrapper(t.extractfile(files[kind]), encoding="utf-8", errors="replace")
            host = {}
            for line in text("sources.txt"):
                parts = line.rstrip("\n").split("\t")
                if len(parts) < 2:
                    continue
                h = (urlsplit(parts[1]).hostname or "").lower()
                host[parts[0]] = site_ids.setdefault(h[4:] if h.startswith("www.") else h, len(site_ids))
            site_of = {}
            for line in text("inv_so.txt"):
                parts = line.rstrip("\n").split("\t")
                if len(parts) >= 2:
                    site_of[parts[0]] = host.get(parts[1], -1)
            for line in text("sentences.txt"):
                sid, _, body = line.rstrip("\n").partition("\t")
                site = site_of.get(sid, -1)
                if site < 0:
                    continue
                seen = set()
                for token in tokens(body):
                    key = token.lower()
                    if key in seen or key not in candidates or not TOKEN.fullmatch(key):
                        continue
                    seen.add(key)
                    sites[key].add(site)
    rows = {w: (n, low.get(w, 0), cap.get(w, 0), first.get(w, 0), len(sites.get(w, ()))) for w, n in uses.items()}
    with open(cache.with_suffix(".part"), "w", encoding="utf-8") as f:
        f.write("# spanish-news-v2\n")
        for w in sorted(rows, key=lambda w: w.encode("utf-8")):
            f.write(f"{w}\t" + "\t".join(map(str, rows[w])) + "\n")
    os.replace(cache.with_suffix(".part"), cache)
    print(f"{cache}: {len(rows):,} words, {sum(uses.values()):,} tokens", flush=True)
    return rows


def _tsv(name, columns):
    """The non-comment rows of the TSV beside this script, split into COLUMNS fields."""
    path = HEREDIR / name
    if not path.exists():
        return []
    rows = []
    for line in open(path, encoding="utf-8"):
        line = line.rstrip("\n")
        if not line or line.startswith("#"):
            continue
        parts = line.split("\t")
        if len(parts) != columns:
            sys.exit(f"{path}: expected {columns} tab-separated fields, got {line!r}")
        rows.append(parts)
    return rows


def extra_words():
    """ES_VALID_EXTRA: word -> cost in eighths of a nat, for the validity list."""
    return {w: int(c) for w, c in _tsv("es-valid-extra.tsv", 2)}


def spelling_words():
    """The lowercase words of ES_SPELLINGS, which the validity list must know."""
    return [w for w, _ in _tsv("es-spellings.tsv", 2)]
