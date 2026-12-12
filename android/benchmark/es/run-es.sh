#!/usr/bin/env bash
# B3 runner unico del dictado en espanol (Fase 0). Modes:
#
#   es/run-es.sh native <corpus-dir> <out-dir>   # telefono/emulador: 2 rondas intercaladas -> raw/*.tsv + manifest.json
#   es/run-es.sh score  <refs.tsv> <raw-dir> [extra score.py flags]   # WER/CER/RTF, ambas rondas combinadas
#   es/run-es.sh gate   <refs.tsv> <candidate.tsv> [--baseline f] [--formatted f]
#
# native needs the app's own binaries and models on the device (same as cohere/README):
#   WHISPER_BIN, TS_BIN            device paths of whisperbench / tsbench
#   WHISPER_MODEL, COHERE_MODEL    local model files (SHA-256 goes into the manifest when present locally)
#   ENGINES="w c"                  engines to run (w=Whisper small, c=Cohere Nano); order alternates per round
#   THREADS=2 TASKSET=c0           as Whisper.threads/pinning choose on the bench phone
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
mode="${1:-}"; shift || true

write_manifest() {
  local out="$1" corpus="$2"
  local commit device android dirty
  commit="$(git -C "$HERE/../.." rev-parse --short HEAD 2>/dev/null || echo unknown)"
  device="$(adb shell getprop ro.product.model 2>/dev/null | tr -d '\r')"
  android="$(adb shell getprop ro.build.version.release 2>/dev/null | tr -d '\r')"
  dirty="$(git -C "$HERE/../.." status --porcelain 2>/dev/null | wc -l | tr -d ' ')"
  WHISPER_BIN_SHA="$(sha256sum "${WHISPER_BIN:-}" 2>/dev/null | cut -d' ' -f1)"
  TS_BIN_SHA="$(sha256sum "${TS_BIN:-}" 2>/dev/null | cut -d' ' -f1)"
  export MANIFEST_OUT="$out/manifest.json" MANIFEST_COMMIT="$commit" MANIFEST_CORPUS="$corpus"
  export MANIFEST_DEVICE="$device" MANIFEST_ANDROID="$android" MANIFEST_DIRTY="$dirty"
  export MANIFEST_THREADS="${THREADS:-2}" MANIFEST_TASKSET="${TASKSET:-c0}"
  export WHISPER_MODEL_SHA="$(sha256sum "${WHISPER_MODEL:-}" 2>/dev/null | cut -d' ' -f1)"
  export COHERE_MODEL_SHA="$(sha256sum "${COHERE_MODEL:-}" 2>/dev/null | cut -d' ' -f1)"
  export WHISPER_BIN_SHA TS_BIN_SHA
  python3 - <<'PY'
import json, os
data = {
    "commit": os.environ["MANIFEST_COMMIT"],
    "working_tree_dirty_files": int(os.environ["MANIFEST_DIRTY"] or 0),
    "corpus": os.environ["MANIFEST_CORPUS"],
    "device": os.environ["MANIFEST_DEVICE"],
    "android": os.environ["MANIFEST_ANDROID"],
    "threads": os.environ["MANIFEST_THREADS"],
    "taskset": os.environ["MANIFEST_TASKSET"],
    "whisper_model_sha256": os.environ.get("WHISPER_MODEL_SHA") or None,
    "cohere_model_sha256": os.environ.get("COHERE_MODEL_SHA") or None,
    "whisper_bin_sha256": os.environ.get("WHISPER_BIN_SHA") or None,
    "ts_bin_sha256": os.environ.get("TS_BIN_SHA") or None,
}
import datetime
data["measured_at"] = datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
with open(os.environ["MANIFEST_OUT"], "w", encoding="utf-8") as f:
    json.dump(data, f, indent=1)
    f.write("\n")
PY
}

run_engine() { # run_engine letter round outdir corpus [list-name]
  local letter="$1" round="$2" out="$3" corpus="$4" list="${5:-list.tsv}"
  local file="$out/raw/r${round}-${letter}.tsv"
  local q_taskset q_threads
  q_taskset="$(printf %q "${TASKSET:-c0}")"; q_threads="$(printf %q "${THREADS:-2}")"
  case "$letter" in
    w) adb shell "cd /data/local/tmp/hexbench && HEX_APP=1 HEX_SHORT_WINDOW=1 taskset $q_taskset $(printf %q "$WHISPER_BIN") $(printf %q "$(basename "$WHISPER_MODEL")") $q_threads $(printf %q "$list")" > "$file" ;;
    c) adb shell "cd /data/local/tmp/hexbench && taskset $q_taskset $(printf %q "$TS_BIN") $(printf %q "$(basename "$COHERE_MODEL")") $q_threads $(printf %q "$list")" > "$file" ;;
    *) echo "unknown engine $letter" >&2; exit 1 ;;
  esac
  echo "wrote $file"
}

case "$mode" in
  native)
    corpus="${1:?corpus dir}"; out="${2:?out dir}"
    : "${WHISPER_BIN:?set WHISPER_BIN}"; : "${TS_BIN:?set TS_BIN}"
    : "${WHISPER_MODEL:?set WHISPER_MODEL}"; : "${COHERE_MODEL:?set COHERE_MODEL}"
    engines="${ENGINES:-w c}"
    mkdir -p "$out/raw"
    rm -f "$out/raw"/r*.tsv
    adb push "$corpus/wavs/." /data/local/tmp/hexbench/wavs/ >/dev/null
    adb push "$corpus/list.tsv" /data/local/tmp/hexbench/list.tsv >/dev/null
    adb shell 'cd /data/local/tmp/hexbench && head -3 list.tsv > warm.tsv'
    # Warm-up: each selected engine once on 3 clips (output discarded), then two interleaved rounds.
    mkdir -p "$out/.warm/raw"
    for e in $engines; do run_engine "$e" 0 "$out/.warm" "$corpus" warm.tsv >/dev/null; done
    rm -rf "$out/.warm"
    round1=""; round2=""
    for e in $engines; do round1="$round1 $e"; done
    for e in $(echo "$engines" | tr ' ' '\n' | tac); do round2="$round2 $e"; done
    for e in $round1; do run_engine "$e" 1 "$out" "$corpus"; done
    for e in $round2; do run_engine "$e" 2 "$out" "$corpus"; done
    write_manifest "$out" "$corpus"
    echo "manifest: $out/manifest.json"
    ;;
  score)
    refs="${1:?refs.tsv}"; raw="${2:?raw dir}"; shift 2
    runs=()
    for f in "$raw"/r1-*.tsv; do
      [ -e "$f" ] || continue
      n="$(basename "$f" .tsv | cut -d- -f2)"
      pair="$f"; [ -e "$raw/r2-$n.tsv" ] && pair="$f,$raw/r2-$n.tsv"
      runs+=("$n=$pair")
    done
    [ ${#runs[@]} -gt 0 ] || { echo "no r1-*.tsv in $raw" >&2; exit 1; }
    python3 "$HERE/score.py" "$refs" "${runs[@]}" --tsv "${raw%/}/canonical.tsv" "$@"
    ;;
  gate)
    refs="${1:?refs.tsv}"; candidate="${2:?candidate.tsv}"; shift 2
    python3 "$HERE/quality-gate.py" "$refs" "$candidate" "$@"
    ;;
  *)
    echo "usage: run-es.sh native <corpus> <out> | score <refs> <raw-dir> [flags] | gate <refs> <candidate> [flags]" >&2
    exit 2 ;;
esac
