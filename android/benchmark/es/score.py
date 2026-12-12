#!/usr/bin/env python3
"""Score Spanish dictation runs: WER (raw and after SpokenText.format), plain WER, CER, latency, RSS.

Reuses cohere/score.py's tokenizer (Spanish number words folded to digits on both sides) so figures
compare with the Cohere study. Extensions over it:

- CER (character edit rate) and accent-plain CER, on the normalized character stream.
- An optional formatted-hypothesis TSV (--formatted name=path, columns id<TAB>text, one per run):
  the text after SpokenText.format, i.e. WER-delivered, plus words the formatter damaged
  (correct raw, wrong formatted) counted on a minimum-edit alignment.
- A canonical per-clip TSV out (--tsv path) with the columns run-es.sh and quality-gate.py share.

Runs use native.cpp's format: id, wall_ms, cpu_ms, load_ms, hwm_kib, text.
Refs: id, lang, text, duration_s.
"""
import argparse, importlib.util, json, math, random, statistics, sys, unicodedata
from pathlib import Path

HERE = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("cohere_score", HERE.parent / "cohere" / "score.py")
cohere = importlib.util.module_from_spec(spec)
spec.loader.exec_module(cohere)


def norm_chars(s, accents=True):
    s = unicodedata.normalize("NFC", s).lower()
    if not accents:
        s = cohere.strip_accents(s)
    out, last_space = [], True
    for ch in s:
        if ch.isalnum():
            out.append(ch); last_space = False
        elif not last_space:
            out.append(" "); last_space = True
    return "".join(out).strip()


def lev(a, b):
    if len(a) < len(b):
        a, b = b, a
    prev = list(range(len(b) + 1))
    for i, ca in enumerate(a, 1):
        cur = [i]
        for j, cb in enumerate(b, 1):
            cur.append(min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (ca != cb)))
        prev = cur
    return prev[-1]


def align(ref, hyp):
    """Minimum word edits plus, per reference word, the hypothesis index it pairs with (or None)."""
    n, m = len(ref), len(hyp)
    scores = [[0] * (m + 1) for _ in range(n + 1)]
    move = [[None] * (m + 1) for _ in range(n + 1)]
    for i in range(1, n + 1):
        scores[i][0], move[i][0] = i, "delete"
    for j in range(1, m + 1):
        scores[0][j], move[0][j] = j, "insert"
    for i in range(1, n + 1):
        for j in range(1, m + 1):
            same = ref[i - 1] == hyp[j - 1]
            cand = [(scores[i - 1][j - 1] + (not same), "pair"), (scores[i - 1][j] + 1, "delete"), (scores[i][j - 1] + 1, "insert")]
            scores[i][j], move[i][j] = min(cand, key=lambda c: c[0])
    paired = [None] * n
    i, j = n, m
    while i or j:
        step = move[i][j]
        if step == "pair":
            paired[i - 1] = j - 1
        i -= step != "insert"
        j -= step != "delete"
    return scores[n][m], paired


def read_refs(path):
    refs = {}
    for line in open(path, encoding="utf-8"):
        p = line.rstrip("\n").split("\t")
        if len(p) >= 4:
            refs[p[0]] = {"text": p[2], "dur": float(p[3])}
    return refs


def read_run(path):
    """One native TSV, or several comma-separated rounds combined (median wall/cpu per clip, max hwm,
    min load, first round's text) as run-es.sh's two interleaved rounds require."""
    if "," in path:
        per_round = [read_run(p) for p in path.split(",")]
        rows = {}
        for cid in set().union(*[r.keys() for r in per_round]):
            present = [r[cid] for r in per_round if cid in r]
            rows[cid] = {"wall": statistics.median(r["wall"] for r in present),
                         "cpu": statistics.median(r["cpu"] for r in present),
                         "load": min(r["load"] for r in present),
                         "hwm": max(r["hwm"] for r in present), "text": present[0]["text"]}
        return rows
    rows = {}
    for line in open(path, encoding="utf-8"):
        p = line.rstrip("\n").split("\t")
        if len(p) >= 5:
            # A hypothesis of empty text may arrive without its trailing tab: it is an empty result,
            # not a missing clip (missing clips are accounted in score_run, over every reference).
            rows[p[0]] = {"wall": float(p[1]), "cpu": float(p[2]), "load": float(p[3]),
                          "hwm": int(p[4]), "text": "\t".join(p[5:]).strip()}
    return rows


def read_formatted(path):
    out = {}
    for line in open(path, encoding="utf-8"):
        p = line.rstrip("\n").split("\t", 1)
        if len(p) == 2:
            out[p[0]] = p[1].strip()
    return out


def score_run(refs, rows, formatted=None):
    # Every reference clip is scored: a clip with no row deletes all its words (the benchmark-wide rule),
    # so omitting clips can never improve a figure. Latency summaries use present clips only.
    per_clip = []
    for cid in sorted(refs):
        present = cid in rows
        row = rows.get(cid, {"wall": 0.0, "cpu": 0.0, "load": 0.0, "hwm": 0, "text": ""})
        ref_tok = cohere.tokens(refs[cid]["text"])
        ref_plain = cohere.tokens(refs[cid]["text"], accents=False)
        hyp_tok = cohere.tokens(row["text"])
        hyp_plain = cohere.tokens(row["text"], accents=False)
        ref_chars = norm_chars(refs[cid]["text"])
        entry = {
            "id": cid, "audio_s": refs[cid]["dur"], "present": present,
            "wall_ms": row["wall"], "cpu_ms": row["cpu"], "load_ms": row["load"],
            "hwm_kib": row["hwm"],
            "rtf": row["wall"] / 1000 / refs[cid]["dur"] if refs[cid]["dur"] else 0.0,
            "ref_words": len(ref_tok), "ref_words_plain": len(ref_plain),
            "errors": cohere.wer(ref_tok, hyp_tok),
            "errors_plain": cohere.wer(ref_plain, hyp_plain),
            "char_edits": lev(ref_chars, norm_chars(row["text"])),
            "ref_chars": len(ref_chars),
            "number_words": count_number_words(row["text"]),
            "hypothesis": row["text"],
        }
        if formatted is not None:
            entry["formatted_missing"] = cid not in formatted
        if formatted is not None and cid in formatted:
            fmt_tok = cohere.tokens(formatted[cid])
            entry["formatted"] = formatted[cid]
            entry["number_words_formatted"] = count_number_words(formatted[cid])
            entry["errors_formatted"] = cohere.wer(ref_tok, fmt_tok)
            # Words the formatter damaged: paired correctly in raw, paired wrongly (or not at all) formatted.
            _, paired_raw = align(ref_tok, hyp_tok)
            _, paired_fmt = align(ref_tok, fmt_tok)
            entry["damaged_words"] = sum(
                1 for k, w in enumerate(ref_tok)
                if paired_raw[k] is not None and hyp_tok[paired_raw[k]] == w
                and not (paired_fmt[k] is not None and fmt_tok[paired_fmt[k]] == w))
        per_clip.append(entry)
    return per_clip


NUMBER_WORDS_ES = {
    "cero", "uno", "una", "un", "dos", "tres", "cuatro", "cinco", "seis", "siete", "ocho", "nueve",
    "diez", "once", "doce", "trece", "catorce", "quince", "dieciseis", "diecisiete", "dieciocho",
    "diecinueve", "veinte", "veintiuno", "veintidos", "veintitres", "veinticuatro", "veinticinco",
    "veintiseis", "veintisiete", "veintiocho", "veintinueve", "treinta", "cuarenta", "cincuenta",
    "sesenta", "setenta", "ochenta", "noventa", "cien", "ciento", "doscientos", "trescientos",
    "cuatrocientos", "quinientos", "seiscientos", "setecientos", "ochocientos", "novecientos",
    "mil", "millon", "millones",
}


def count_number_words(text):
    """Spoken-number words left in a hypothesis, accent-folded. The WER tokenizer folds these to digits
    on both sides (so the headline WER cannot see them); this is the delivered-text metric that can."""
    folded = "".join(c if c.isalnum() else " " for c in unicodedata.normalize("NFC", text).lower())
    folded = "".join(c for c in unicodedata.normalize("NFD", folded) if unicodedata.category(c) != "Mn")
    return sum(1 for tok in folded.split() if tok in NUMBER_WORDS_ES)


def variant_of(cid):
    for suffix in ("-n14", "-n8", "-tel"):
        if cid.endswith(suffix):
            return suffix[1:]
    return "clean"


def summarize(per_clip):
    if not per_clip:
        return {"clips": 0}
    def rate(key, total_key, clips=None):
        clips = per_clip if clips is None else clips
        total = sum(c[total_key] for c in clips)
        return round(100 * sum(c[key] for c in clips) / total, 2) if total else 0.0
    present = [c for c in per_clip if c.get("present", True)] or per_clip
    rtf = sorted(c["rtf"] for c in present)
    p95 = lambda xs: xs[min(len(xs) - 1, math.ceil(.95 * len(xs)) - 1)]
    walls = sorted(c["wall_ms"] for c in present)
    rnd = random.Random(3)
    bw = []
    for _ in range(5000):
        sample = [rnd.choice(per_clip) for _ in per_clip]
        bw.append(sum(c["errors"] for c in sample) / max(1, sum(c["ref_words"] for c in sample)))
    bw.sort()
    # Per-variant WER: variants of one base clip are correlated, so the pooled bootstrap CI above is
    # optimistic; the breakdown keeps a clean-vs-noise regression from hiding in the headline figure.
    by_variant = {}
    for variant in sorted({variant_of(c["id"]) for c in per_clip}):
        clips = [c for c in per_clip if variant_of(c["id"]) == variant]
        by_variant[variant] = {"clips": len(clips), "wer": rate("errors", "ref_words", clips)}
    out = {
        "clips": len(per_clip), "present_clips": sum(1 for c in per_clip if c.get("present", True)),
        "audio_s": round(sum(c["audio_s"] for c in per_clip), 2),
        "wer": rate("errors", "ref_words"), "wer_ci": [round(100 * bw[125], 2), round(100 * bw[-126], 2)],
        "wer_plain": rate("errors_plain", "ref_words_plain"), "cer": rate("char_edits", "ref_chars"),
        "number_words_per_100_ref": round(100 * sum(c["number_words"] for c in per_clip) / max(1, sum(c["ref_words"] for c in per_clip)), 2),
        "by_variant": by_variant,
        "rtf_median": round(statistics.median(rtf), 3), "rtf_p95": round(p95(rtf), 3),
        "wall_p50_ms": round(statistics.median(walls), 1), "wall_p95_ms": round(p95(walls), 1),
        "rss_max_mb": round(max(c["hwm_kib"] for c in present) / 1024),
        "load_ms": round(max(c["load_ms"] for c in present), 1),
    }
    if any("errors_formatted" in c for c in per_clip):
        formatted_clips = [c for c in per_clip if "errors_formatted" in c]
        out["wer_formatted"] = rate("errors_formatted", "ref_words", formatted_clips)
        out["number_words_formatted_per_100_ref"] = round(
            100 * sum(c.get("number_words_formatted", 0) for c in formatted_clips)
            / max(1, sum(c["ref_words"] for c in formatted_clips)), 2)
        out["damaged_words"] = sum(c.get("damaged_words", 0) for c in formatted_clips)
        out["formatted_missing"] = sum(1 for c in per_clip if c.get("formatted_missing"))
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("refs")
    ap.add_argument("runs", nargs="+", help="name=path (native.cpp TSV)")
    ap.add_argument("--formatted", action="append", default=[], metavar="name=path",
                    help="formatted hypotheses TSV for the named run (id<TAB>text); repeatable")
    ap.add_argument("--json", action="store_true")
    ap.add_argument("--tsv", default=None, help="write the canonical per-clip TSV here (one block per run, name column first)")
    args = ap.parse_args()

    refs = read_refs(args.refs)
    formatted = dict(spec.split("=", 1) for spec in args.formatted)
    fmt_by_run = {name: read_formatted(path) for name, path in formatted.items()}

    report, tsv_lines = {}, []
    for spec_arg in args.runs:
        name, path = spec_arg.split("=", 1)
        per_clip = score_run(refs, read_run(path), fmt_by_run.get(name))
        report[name] = {**summarize(per_clip), "per_clip": per_clip}
        for c in per_clip:
            tsv_lines.append("\t".join(map(str, [
                name, c["id"], c["audio_s"], c["wall_ms"], c["cpu_ms"], c["load_ms"], c["hwm_kib"],
                round(c["rtf"], 4), c["ref_words"], c["errors"], c["errors_plain"],
                c["char_edits"], c["ref_chars"], c["hypothesis"].replace("\t", " ").replace("\n", " "),
                c.get("formatted", "").replace("\t", " ").replace("\n", " "), c.get("errors_formatted", ""), c.get("damaged_words", "")])))

    if args.tsv:
        with open(args.tsv, "w", encoding="utf-8") as f:
            f.write("engine\tid\taudio_s\twall_ms\tcpu_ms\tload_ms\thwm_kib\trtf\tref_words\terrors\terrors_plain\t"
                    "char_edits\tref_chars\thypothesis\thypothesis_formatted\terrors_formatted\tdamaged_words\n")
            f.write("\n".join(tsv_lines) + ("\n" if tsv_lines else ""))

    if args.json:
        print(json.dumps(report, ensure_ascii=False, indent=1))
    else:
        for name, r in report.items():
            if not r.get("clips"):
                print(name, "no clips"); continue
            extra = f"  entregado {r['wer_formatted']:.2f}% (dañadas {r['damaged_words']})" if "wer_formatted" in r else ""
            if r.get("present_clips", r["clips"]) < r["clips"]:
                extra += f"  AUSENTES {r['clips'] - r['present_clips']}"
            print(f"{name:12s} WER {r['wer']:5.2f}% [{r['wer_ci'][0]:.2f},{r['wer_ci'][1]:.2f}]  plano {r['wer_plain']:5.2f}%  "
                  f"CER {r['cer']:5.2f}%{extra}  RTF med {r['rtf_median']:.3f} p95 {r['rtf_p95']:.3f}  "
                  f"pared {r['wall_p50_ms']:.0f}/{r['wall_p95_ms']:.0f} ms  RSS {r['rss_max_mb']} MB  audio {r['audio_s']:.0f} s")


if __name__ == "__main__":
    main()
