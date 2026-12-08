#!/usr/bin/env python3
"""Write a keyboard's spellings sidecar (<lang>.spellings) from a reviewed word<TAB>spelling TSV.

    python3 build-spellings.py es es-spellings.tsv es.spellings [MODEL.hextm VALID]

One lowercase word per line, then a tab and the spelling the keyboard writes ("whatsapp" ->
"WhatsApp"). Sorted by the word's UTF-8 bytes, trailing newline, as Capitals.kt's Spellings
searches it in place. With MODEL and VALID, every word must be known (a model word or a listed
validity word), so a spelling can never point at a word the keyboard cannot type.
"""
import hashlib
import importlib
import os
import re
import sys
from pathlib import Path

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
capitals = importlib.import_module("build-capitals")


def main():
    if len(sys.argv) not in (4, 6):
        sys.exit(__doc__)
    lang, source, output = sys.argv[1:4]
    rows = []
    seen = set()
    for line in open(source, encoding="utf-8"):
        line = line.rstrip("\n")
        if not line or line.startswith("#"):
            continue
        parts = line.split("\t")
        if len(parts) != 2:
            sys.exit(f"{source}: expected word<TAB>spelling, got {line!r}")
        word, spelling = parts
        if word in seen:
            sys.exit(f"{source}: duplicate {word!r}")
        if not re.fullmatch("[" + capitals.LETTERS[lang] + "]+", word) or word != word.lower():
            sys.exit(f"{source}: {word!r} is not a lowercase {lang} word")
        if spelling.lower() != word or spelling == word or any(c in spelling for c in "\t\r\n"):
            sys.exit(f"{source}: {spelling!r} is not a different spelling of {word!r}")
        seen.add(word)
        rows.append((word, spelling))
    if len(sys.argv) == 6:
        model, valid = sys.argv[4], sys.argv[5]
        known = set(capitals.model_words(model)[0])
        with open(valid, encoding="utf-8") as f:
            known |= {line.split("\t", 1)[0].rstrip("\n") for line in f}
        missing = [word for word, _ in rows if word not in known]
        if missing:
            sys.exit(f"{output}: not in the model or validity list: {' '.join(missing)}")
    data = "".join(f"{word}\t{spelling}\n" for word, spelling in sorted(rows, key=lambda r: r[0].encode("utf-8"))).encode("utf-8")
    Path(output).write_bytes(data)
    print(f"{output}: {len(rows)} spellings, {len(data):,} bytes; {hashlib.sha256(data).hexdigest()}")


if __name__ == "__main__":
    main()
