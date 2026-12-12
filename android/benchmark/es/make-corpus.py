#!/usr/bin/env python3
"""Build the held-out Spanish dictation corpus (layer B) from FLEURS es_419 test (CC BY 4.0).

Unlike cohere/make-corpus.py (the dev set), this one is for deciding between engines, so it:

- excludes every clip whose transcript is in the dev set (--exclude-refs, default ../cohere/refs.tsv),
- picks --n clips spread across the duration range with --seed (default 43, not the dev seed),
- can add labelled stress variants of each clip: pink-ish noise at a given SNR and a simple
  moving-average "telephone" low-pass. Variants share the reference; their ids carry the suffix
  (-n14, -n8, -tel) so per-clip tables stay comparable file by file.

Audio is never committed: this writes wavs/ under --out plus refs.tsv/list.tsv. Commit refs.tsv only.

    pip install pyarrow numpy soundfile
    python3 make-corpus.py --out corpus-b --seed 43 --n 24 --variants n14,n8,tel
"""
import argparse, io, json, os, random, sys, unicodedata, urllib.request

import numpy as np
import pyarrow.parquet as pq
import soundfile as sf

URL = "https://huggingface.co/datasets/google/fleurs/resolve/refs%2Fconvert%2Fparquet/es_419/test/0000.parquet"


def normalize_text(s):
    """Exclusion key: NFC, lowercase, punctuation to spaces, whitespace collapsed. Two transcripts
    differing only in a final period or spacing are the same clip for held-out purposes."""
    s = unicodedata.normalize("NFC", s).lower()
    chars = [c if not unicodedata.category(c).startswith("P") else " " for c in s]
    return " ".join("".join(chars).split())


def pink(rng, n):
    """Cheap pink-ish noise: white noise through a one-pole low-pass, then leaky-integrated."""
    white = rng.standard_normal(n)
    out = np.empty(n)
    acc = 0.0
    for i, x in enumerate(white):
        acc = 0.97 * acc + 0.03 * x
        out[i] = acc
    return out / (np.max(np.abs(out)) or 1.0)


def add_noise(data, rng, snr_db):
    rms = float(np.sqrt(np.mean(data ** 2))) or 1.0
    noise = pink(rng, len(data))
    noise_rms = float(np.sqrt(np.mean(noise ** 2))) or 1.0
    scaled = noise * (rms / noise_rms) * 10 ** (-snr_db / 20.0)
    return np.clip(data + scaled, -1, 1)


def lowpass(data, taps=4):
    if taps <= 1 or len(data) < taps:
        return data
    kernel = np.ones(taps) / taps
    return np.convolve(np.pad(data, (taps // 2, taps - 1 - taps // 2), mode="edge"), kernel, mode="valid")[: len(data)]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default="corpus-b")
    ap.add_argument("--seed", type=int, default=43)
    ap.add_argument("--n", type=int, default=24)
    ap.add_argument("--exclude-refs", action="append", default=None,
                    help="refs.tsv to exclude (repeatable); default: cohere refs + hard refs. "
                         "Held-out is the point of this script: a missing file is an error, "
                         "pass --allow-no-exclude to override consciously")
    ap.add_argument("--allow-no-exclude", action="store_true")
    ap.add_argument("--variants", default="", help="comma list: n14,n8 (SNR dB) and/or tel (low-pass)")
    ap.add_argument("--parquet", default=None, help="local fleurs-es.parquet (downloaded to --out when absent)")
    args = ap.parse_args()

    os.makedirs(os.path.join(args.out, "wavs"), exist_ok=True)
    parquet = args.parquet or os.path.join(args.out, "fleurs-es.parquet")
    if not os.path.exists(parquet):
        # Pin to the dataset's current main commit when the API answers, download atomically:
        # a partial file must never be cached as if it were the dataset.
        url = URL
        try:
            with urllib.request.urlopen("https://huggingface.co/api/datasets/google/fleurs", timeout=30) as r:
                sha = json.load(r).get("sha")
            if sha:
                url = URL.replace("refs%2Fconvert%2Fparquet", sha + "%2Fparquet%2Fes_419%2Ftest")
                url = f"https://huggingface.co/datasets/google/fleurs/resolve/{sha}/parquet/es_419/test/0000.parquet"
        except Exception:
            pass
        tmp = parquet + ".part"
        with urllib.request.urlopen(url, timeout=300) as r, open(tmp, "wb") as f:
            while chunk := r.read(1 << 20):
                f.write(chunk)
        os.replace(tmp, parquet)

    here = os.path.dirname(os.path.abspath(__file__))
    exclude_files = args.exclude_refs or [
        os.path.join(here, "..", "cohere", "refs.tsv"),
        os.path.join(here, "..", "cohere", "hard_refs.tsv"),
    ]
    excluded = set()
    for path in exclude_files:
        if not os.path.exists(path):
            if args.allow_no_exclude:
                continue
            sys.exit(f"exclude file missing: {path} (held-out needs it; or pass --allow-no-exclude)")
        for line in open(path, encoding="utf-8"):
            parts = line.rstrip("\n").split("\t")
            if len(parts) >= 3:
                excluded.add(normalize_text(parts[2]))

    rows = pq.ParquetFile(parquet).read(columns=["id", "num_samples", "raw_transcription"]).to_pylist()
    for r in rows:
        r["dur"] = r["num_samples"] / 16000
    cand = [r for r in rows
            if 2.5 <= r["dur"] <= 10.0 and 6 <= len(r["raw_transcription"].split()) <= 35
            and normalize_text(r["raw_transcription"]) not in excluded]
    cand.sort(key=lambda r: r["dur"])
    if len(cand) < args.n:
        sys.exit(f"only {len(cand)} candidates left after exclusions, need {args.n}")

    rng = random.Random(args.seed)
    picked, used, used_texts = [], set(), set()
    bin_size = max(1, len(cand) // args.n)
    for b in range(args.n):
        def available(pool):
            return [r for r in pool if r["id"] not in used and normalize_text(r["raw_transcription"]) not in used_texts]
        bucket = available(cand[b * bin_size:(b + 1) * bin_size]) or available(cand)
        choice = rng.choice(bucket)
        used.add(choice["id"])
        used_texts.add(normalize_text(choice["raw_transcription"]))
        picked.append(choice)
    picked.sort(key=lambda r: r["dur"])
    wanted = {r["id"]: n for n, r in enumerate(picked)}

    audio = {}
    pf = pq.ParquetFile(parquet)
    for i in range(pf.metadata.num_row_groups):
        for row in pf.read_row_group(i, columns=["id", "audio"]).to_pylist():
            if row["id"] in wanted:
                audio[row["id"]] = row["audio"]["bytes"]

    variants = [v.strip() for v in args.variants.split(",") if v.strip()]
    refs = []
    skipped = 0
    for n, r in enumerate(picked):
        cid = f"esb{n:02d}"
        data, sr = sf.read(io.BytesIO(audio[r["id"]]), dtype="float32")
        if data.ndim > 1:
            data = data[:, 0]
        assert sr == 16000
        data = np.clip(data, -1, 1)
        dur = round(len(data) / 16000, 2)
        # num_samples in the parquet understates some clips' real length; the nominal 2.5-10 s
        # range is enforced on the audio itself, dropping the pick rather than mislabelling it.
        if not 2.5 <= dur <= 10.0:
            skipped += 1
            continue
        sf.write(os.path.join(args.out, "wavs", cid + ".wav"), data, 16000, subtype="PCM_16")
        refs.append((cid, r["raw_transcription"], dur))
        vrng = np.random.default_rng(args.seed * 1000 + n)
        for v in variants:
            if v == "tel":
                out, suffix = lowpass(data), "-tel"
            elif v.startswith("n") and v[1:].isdigit():
                out, suffix = add_noise(data, vrng, int(v[1:])), "-" + v
            else:
                sys.exit(f"unknown variant {v!r} (want n<db> or tel)")
            sf.write(os.path.join(args.out, "wavs", cid + suffix + ".wav"), np.clip(out, -1, 1), 16000, subtype="PCM_16")
            refs.append((cid + suffix, r["raw_transcription"], dur))

    with open(os.path.join(args.out, "refs.tsv"), "w", encoding="utf-8") as f:
        for cid, text, dur in refs:
            f.write(f"{cid}\tes\t{text}\t{dur}\n")
    with open(os.path.join(args.out, "list.tsv"), "w", encoding="utf-8") as f:
        for cid, _, _ in refs:
            f.write(f"{cid} es\n")
    words = sum(len(t.split()) for _, t, _ in refs)
    print(f"{len(refs)} clips ({len(picked) - skipped} base kept, {skipped} dropped on real duration), "
          f"{words} reference words, seed {args.seed}, excluded {len(excluded)} dev transcripts")


if __name__ == "__main__":
    main()
