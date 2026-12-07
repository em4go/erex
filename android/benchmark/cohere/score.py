#!/usr/bin/env python3
"""Score per-clip benchmark output against references: WER, latency, memory.

Inputs: a TSV per model run with id, wall_ms, cpu_ms, load_ms, hwm_kib, text (native.cpp's format),
and a refs TSV with id, lang, text, duration_s.
"""
import argparse, json, math, random, statistics, sys, unicodedata
from collections import defaultdict

UNIT = ["cero","uno","dos","tres","cuatro","cinco","seis","siete","ocho","nueve","diez","once","doce","trece",
        "catorce","quince","dieciseis","diecisiete","dieciocho","diecinueve","veinte","veintiuno","veintidos",
        "veintitres","veinticuatro","veinticinco","veintiseis","veintisiete","veintiocho","veintinueve"]
TENS = {"treinta":30,"cuarenta":40,"cincuenta":50,"sesenta":60,"setenta":70,"ochenta":80,"noventa":90}
NUM = {w:i for i,w in enumerate(UNIT)}
NUM.update({w:v for w,v in TENS.items()})
NUM["cien"] = 100

def strip_accents(s):
    return "".join(c for c in unicodedata.normalize("NFD", s) if unicodedata.category(c) != "Mn")

def tokens(s, accents=True):
    s = unicodedata.normalize("NFC", s).lower()
    if not accents: s = strip_accents(s)
    out, cur = [], []
    for ch in s:
        if ch.isalnum(): cur.append(ch)
        else:
            if cur: out.append("".join(cur)); cur=[]
    if cur: out.append("".join(cur))
    # numbers: words -> digits, digits -> canonical digits; "treinta y uno" -> 31
    res, i = [], 0
    while i < len(out):
        w = out[i]
        if w == "y" and i+1 < len(out) and out[i+1] in NUM and res and res[-1].isdigit() and int(res[-1]) >= 30:
            res[-1] = str(int(res[-1]) + NUM[out[i+1]]); i += 2; continue
        if w in NUM and not (w == "un"):
            res.append(str(NUM[w])); i += 1; continue
        if w.isdigit():
            res.append(str(int(w))); i += 1; continue
        res.append(w); i += 1
    return res

def wer(ref, hyp):
    d = list(range(len(hyp)+1))
    for i, r in enumerate(ref, 1):
        prev, d[0] = d[0], i
        for j, h in enumerate(hyp, 1):
            cur = min(d[j]+1, d[j-1]+1, prev + (r != h))
            prev, d[j] = d[j], cur
    return d[-1]

def bootstrap(vals, n=10000, seed=1):
    rnd = random.Random(seed)
    xs = sorted(rnd.choice(vals) for _ in range(n) for _ in [0])  # placeholder
    meds=[]
    for _ in range(n):
        s=[rnd.choice(vals) for _ in vals]
        meds.append(sum(s)/len(s))
    meds.sort()
    return meds[int(.025*n)], meds[int(.975*n)]

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("refs")
    ap.add_argument("runs", nargs="+", help="name=path")
    ap.add_argument("--json", action="store_true")
    args = ap.parse_args()

    refs = {}
    for line in open(args.refs):
        p = line.rstrip("\n").split("\t")
        refs[p[0]] = {"text": p[2], "dur": float(p[3])}
    ref_tok = {k: tokens(v["text"]) for k, v in refs.items()}
    ref_tok_plain = {k: tokens(v["text"], accents=False) for k, v in refs.items()}

    report = {}
    for spec in args.runs:
        name, path = spec.split("=", 1)
        rows = {}
        for line in open(path):
            p = line.rstrip("\n").split("\t")
            if len(p) < 6: continue
            rows[p[0]] = {"wall": float(p[1]), "cpu": float(p[2]), "load": float(p[3]),
                          "hwm": int(p[4]), "text": "\t".join(p[5:]).strip()}
        common = sorted(set(rows) & set(refs))
        if not common:
            report[name] = {"clips": 0}; continue
        edits = edits_plain = words = words_plain = 0
        per_clip = []
        for cid in common:
            hyp = tokens(rows[cid]["text"])
            n = len(ref_tok[cid]); e = wer(ref_tok[cid], hyp)
            hyp_p = tokens(rows[cid]["text"], accents=False)
            np_ = len(ref_tok_plain[cid]); ep = wer(ref_tok_plain[cid], hyp_p)
            edits += e; words += n; edits_plain += ep; words_plain += np_
            per_clip.append({"id": cid, "dur": refs[cid]["dur"], "wall": rows[cid]["wall"],
                             "rtf": rows[cid]["wall"]/1000/refs[cid]["dur"], "edits": e, "words": n,
                             "text": rows[cid]["text"], "ref": refs[cid]["text"]})
        rtf = [c["rtf"] for c in per_clip]
        rtf_sorted = sorted(rtf)
        p95 = rtf_sorted[min(len(rtf_sorted)-1, int(math.ceil(.95*len(rtf_sorted)))-1)]
        # bootstrap WER and median RTF over clips
        rnd = random.Random(3)
        bw, br = [], []
        for _ in range(5000):
            sample = [rnd.choice(per_clip) for _ in per_clip]
            bw.append(sum(c["edits"] for c in sample)/max(1, sum(c["words"] for c in sample)))
            br.append(statistics.median(c["rtf"] for c in sample))
        bw.sort(); br.sort()
        report[name] = {
            "clips": len(common), "audio_s": round(sum(c["dur"] for c in per_clip), 2),
            "wer": round(100*edits/words, 2), "wer_ci": [round(100*bw[125], 2), round(100*bw[-126], 2)],
            "wer_plain": round(100*edits_plain/words_plain, 2),
            "rtf_median": round(statistics.median(rtf), 3),
            "rtf_ci": [round(br[125], 3), round(br[-126], 3)],
            "rtf_p95": round(p95, 3),
            "wall_p50_ms": round(statistics.median(c["wall"] for c in per_clip), 1),
            "wall_p95_ms": round(sorted(c["wall"] for c in per_clip)[min(len(per_clip)-1, int(math.ceil(.95*len(per_clip)))-1)], 1),
            "rss_max_mb": round(max(rows[c]["hwm"] for c in common)/1024),
            "load_ms": round(max(rows[c]["load"] for c in common), 1),
            "per_clip": per_clip,
        }
    if args.json:
        print(json.dumps(report, ensure_ascii=False, indent=1))
    else:
        for name, r in report.items():
            if not r.get("clips"): print(name, "no clips"); continue
            print(f"{name:10s} WER {r['wer']:5.2f}% [{r['wer_ci'][0]:.2f},{r['wer_ci'][1]:.2f}]  "
                  f"plano {r['wer_plain']:5.2f}%  RTF med {r['rtf_median']:.3f} [{r['rtf_ci'][0]:.3f},{r['rtf_ci'][1]:.3f}] "
                  f"p95 {r['rtf_p95']:.3f}  pared {r['wall_p50_ms']:.0f}/{r['wall_p95_ms']:.0f} ms  "
                  f"RSS {r['rss_max_mb']} MB  carga {r['load_ms']:.0f} ms  audio {r['audio_s']:.0f} s")

if __name__ == "__main__":
    main()
