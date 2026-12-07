#!/usr/bin/env python3
"""Combines the two rounds and prints the paired comparison.

    python3 compare.py refs.tsv raw

`raw` holds r1-w.tsv, r1-c.tsv, r1-p.tsv, r2-*.tsv (native.cpp's columns: id, wall_ms, cpu_ms,
load_ms, hwm_kib, text).
"""
import math, random, statistics, sys

import score

MODELS = {"Whisper small": ("r1-w.tsv", "r2-w.tsv"),
          "Cohere Nano": ("r1-c.tsv", "r2-c.tsv"),
          "Parakeet Ultra": ("r1-p.tsv", "r2-p.tsv")}

def rows(path):
    d = {}
    for line in open(path):
        x = line.rstrip("\n").split("\t")
        if len(x) >= 6:
            d[x[0]] = {"wall": float(x[1]), "hwm": int(x[4]), "load": float(x[3]),
                       "text": "\t".join(x[5:]).strip()}
    return d

def main():
    refs = {}
    for line in open(sys.argv[1]):
        p = line.rstrip("\n").split("\t")
        refs[p[0]] = {"text": p[2], "dur": float(p[3])}
    raw = sys.argv[2]
    runs = {name: [rows(raw + "/" + a), rows(raw + "/" + b)] for name, (a, b) in MODELS.items()}
    comb = {name: {cid: {"wall": statistics.median(r[cid]["wall"] for r in rs),
                         "hwm": max(r[cid]["hwm"] for r in rs),
                         "load": min(r[cid]["load"] for r in rs),
                         "text": rs[0][cid]["text"]} for cid in refs}
            for name, rs in runs.items()}

    print(f"{'model':16s} {'WER':>6s} {'RTFmed':>7s} {'RTFp95':>7s} {'wallp50':>8s} {'wallp95':>8s} {'RSS':>6s} {'load':>5s}")
    for name, clips in comb.items():
        e = w = 0
        rtf, walls = [], []
        for cid, v in clips.items():
            r = score.tokens(refs[cid]["text"])
            e += score.wer(r, score.tokens(v["text"]))
            w += len(r)
            rtf.append(v["wall"] / 1000 / refs[cid]["dur"])
            walls.append(v["wall"])
        rtf.sort(); walls.sort()
        p95 = lambda xs: xs[min(len(xs) - 1, math.ceil(.95 * len(xs)) - 1)]
        print(f"{name:16s} {100*e/w:6.2f} {statistics.median(rtf):7.3f} {p95(rtf):7.3f} "
              f"{statistics.median(walls):8.0f} {p95(walls):8.0f} "
              f"{max(v['hwm'] for v in clips.values())//1024:5d}M {min(v['load'] for v in clips.values()):5.0f}")

    ids = sorted(refs)
    ratio = [comb["Cohere Nano"][i]["wall"] / comb["Parakeet Ultra"][i]["wall"] for i in ids]
    rnd = random.Random(11)
    boots = sorted(statistics.median(rnd.choice(ratio) for _ in ratio) for _ in range(5000))
    print(f"\npaired time Cohere/Parakeet: median {statistics.median(ratio):.3f} "
          f"[{boots[125]:.3f}, {boots[-126]:.3f}]")

if __name__ == "__main__":
    main()
