#!/usr/bin/env python3
"""Builds the Spanish benchmark corpus from FLEURS es_419 test (CC BY 4.0).

Downloads the test parquet once, keeps 24 clips of 2.5-10 s with 6-35 words each, spread across
durations, and writes wavs/ (16 kHz mono PCM16) plus refs.tsv and list.tsv.

    pip install pyarrow numpy soundfile
    python3 make-corpus.py [outdir]
"""
import io, os, random, sys, urllib.request

import numpy as np
import pyarrow.parquet as pq
import soundfile as sf

URL = "https://huggingface.co/datasets/google/fleurs/resolve/refs%2Fconvert%2Fparquet/es_419/test/0000.parquet"
OUT = sys.argv[1] if len(sys.argv) > 1 else "."

def main():
    parquet = "fleurs-es.parquet"
    if not os.path.exists(parquet):
        urllib.request.urlretrieve(URL, parquet)
    os.makedirs(os.path.join(OUT, "wavs"), exist_ok=True)

    rows = pq.ParquetFile(parquet).read(columns=["id", "num_samples", "raw_transcription"]).to_pylist()
    for r in rows:
        r["dur"] = r["num_samples"] / 16000
    cand = [r for r in rows if 2.5 <= r["dur"] <= 10.0 and 6 <= len(r["raw_transcription"].split()) <= 35]
    cand.sort(key=lambda r: r["dur"])

    random.seed(7)
    picked, total, step = [], 0.0, max(1, len(cand) // 40)
    for r in cand[::step]:
        if total + r["dur"] > 185:
            continue
        picked.append(r)
        total += r["dur"]
        if len(picked) >= 36:
            break
    picked.sort(key=lambda r: r["dur"])
    wanted = {r["id"]: n for n, r in enumerate(picked)}

    audio = {}
    pf = pq.ParquetFile(parquet)
    for i in range(pf.metadata.num_row_groups):
        for row in pf.read_row_group(i, columns=["id", "audio"]).to_pylist():
            if row["id"] in wanted:
                audio[row["id"]] = row["audio"]["bytes"]

    refs = []
    for n, r in enumerate(picked):
        cid = f"es{n:02d}"
        data, sr = sf.read(io.BytesIO(audio[r["id"]]), dtype="float32")
        if data.ndim > 1:
            data = data[:, 0]
        assert sr == 16000
        sf.write(os.path.join(OUT, "wavs", cid + ".wav"), np.clip(data, -1, 1), 16000, subtype="PCM_16")
        refs.append((cid, "es", r["raw_transcription"], round(len(data) / 16000, 2)))

    with open(os.path.join(OUT, "refs.tsv"), "w") as f:
        for cid, lang, text, dur in refs:
            f.write(f"{cid}\t{lang}\t{text}\t{dur}\n")
    with open(os.path.join(OUT, "list.tsv"), "w") as f:
        for cid, lang, _ in refs:
            f.write(f"{cid} {lang}\n")
    print(f"{len(refs)} clips, {sum(r[3] for r in refs):.1f} s")

if __name__ == "__main__":
    main()
