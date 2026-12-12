#!/usr/bin/env python3
"""Gate a Spanish dictation candidate the way typing/quality-gate.py gates typing (no device).

    python3 quality-gate.py refs.tsv candidate.tsv [--baseline baseline.tsv] [--formatted formatted.tsv]
                            [--thresholds thresholds.json]

candidate/baseline are native.cpp TSVs (id, wall_ms, cpu_ms, load_ms, hwm_kib, text), scored through
score.py so the gate and the report always agree. Checks (thresholds.json):

1. Candidate WER and CER at or under the absolute caps.
2. With a baseline: at least min_error_reduction_pct_vs_baseline fewer errors, no clip worse by more
   than max_clip_regression_errors_vs_baseline errors, clips over the long-clip length keep almost
   all their words (the >30 s guard from the main benchmark).
3. With formatted hypotheses: the formatter damaged no (or at most max_damaged_words) correct words.
4. No clip's hypothesis is a repetition blow-up (> max_hypothesis_word_ratio x the reference words).

Exits 1 naming every failed check. Point estimates only: for a verdict between near-equal engines,
read score.py's bootstrap CI first (the Cohere criterion), this gate is the regression tripwire.
"""
import argparse, importlib.util, json, sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("es_score", HERE / "score.py")
score = importlib.util.module_from_spec(spec)
spec.loader.exec_module(score)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("refs")
    ap.add_argument("candidate")
    ap.add_argument("--baseline", default=None)
    ap.add_argument("--formatted", default=None, help="formatted hypotheses TSV (id<TAB>text) for the candidate")
    ap.add_argument("--thresholds", default=str(HERE / "thresholds.json"))
    args = ap.parse_args()

    cfg = json.loads(Path(args.thresholds).read_text(encoding="utf-8"))
    refs = score.read_refs(args.refs)
    formatted = score.read_formatted(args.formatted) if args.formatted else None
    cand = score.score_run(refs, score.read_run(args.candidate), formatted)
    cand_sum = score.summarize(cand)
    failures = []

    def check(ok, message):
        print(("ok   " if ok else "FAIL ") + message)
        if not ok:
            failures.append(message)

    # Coverage first: score.py already counts every missing clip's words as deleted, and a candidate
    # that produced no row for a clip at all is named here rather than silently absorbed by the WER.
    missing = [c["id"] for c in cand if not c.get("present", True)]
    check(not missing, f"every reference clip has a result (missing: {missing or 'none'})")
    check(cand and cand_sum["wer"] <= cfg["max_wer_pct"],
          f"WER {cand_sum.get('wer')} % <= {cfg['max_wer_pct']} %")
    check(cand and cand_sum["cer"] <= cfg["max_cer_pct"],
          f"CER {cand_sum.get('cer')} % <= {cfg['max_cer_pct']} %")

    if args.baseline:
        base = score.score_run(refs, score.read_run(args.baseline))
        base_sum = score.summarize(base)
        usable = bool(base) and base_sum.get("present_clips", 0) > 0
        check(usable, "baseline produced results (a baseline with no clips cannot pass vacuously)")
        if usable and base_sum.get("wer"):
            reduction = 100 * (base_sum["wer"] - cand_sum["wer"]) / base_sum["wer"]
            check(reduction >= cfg["min_error_reduction_pct_vs_baseline"],
                  f"error reduction vs baseline {reduction:.1f} % >= {cfg['min_error_reduction_pct_vs_baseline']} %")
        elif usable:
            # Baseline already perfect: only a perfect candidate matches it.
            check(cand_sum.get("wer", 1) == 0,
                  f"baseline WER is 0 % and candidate WER is {cand_sum.get('wer')} %")
        cand_by_id = {c["id"]: c for c in cand}
        worst = max(((c["errors"] - cand_by_id[c["id"]]["errors"], c["id"]) for c in base if c["id"] in cand_by_id),
                    default=(0, "-"))
        check(worst[0] <= cfg["max_clip_regression_errors_vs_baseline"],
              f"worst clip regression {worst[0]} errors ({worst[1]}) <= {cfg['max_clip_regression_errors_vs_baseline']}")

    for c in cand:
        if c["audio_s"] > cfg["long_clip_seconds"]:
            ratio = c["errors"] / max(1, c["ref_words"])
            check(ratio <= cfg["long_clip_max_error_ratio"],
                  f"long clip {c['id']} ({c['audio_s']} s) error ratio {ratio:.2f} <= {cfg['long_clip_max_error_ratio']}")

    # Delivered numbers: spoken number words still left in the text (the folded WER cannot see them).
    max_number_words = cfg.get("max_number_words_per_100_ref_words")
    if max_number_words is not None:
        delivered = cand_sum.get("number_words_formatted_per_100_ref", cand_sum.get("number_words_per_100_ref"))
        check(delivered is not None and delivered <= max_number_words,
              f"delivered number words {delivered} per 100 ref words <= {max_number_words}")

    if formatted is not None:
        missing_fmt = cand_sum.get("formatted_missing", 0)
        check(missing_fmt == 0,
              f"formatted hypotheses cover every clip (missing: {missing_fmt})")
        damaged = cand_sum.get("damaged_words", 0)
        check(damaged <= cfg["max_damaged_words"],
              f"formatted damaged words {damaged} <= {cfg['max_damaged_words']}")

    blown = [c["id"] for c in cand
             if len(score.cohere.tokens(c["hypothesis"])) > max(cfg["max_hypothesis_word_ratio"] * c["ref_words"], c["ref_words"] + 10)]
    check(not blown, f"no repetition blow-ups (ratio > {cfg['max_hypothesis_word_ratio']}): {blown or 'none'}")

    print("FAIL: " + "; ".join(failures) if failures else "PASS: dictation gate")
    sys.exit(1 if failures else 0)


if __name__ == "__main__":
    main()
