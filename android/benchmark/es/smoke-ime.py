#!/usr/bin/env python3
"""B7 smoke: dictate real clips through the full IME in the emulator and assert the text lands.

The native harness (run-es.sh) bypasses MicCapture's trimming, the queue and the editor. This does
not: it injects WAVs through the emulator's guest microphone (../inject.py), waits for the expected
words to appear in the focused EditText (read back with uiautomator), and times tap-to-text.

    android/scripts/emulator.sh start && android/scripts/emulator.sh install   # AVD hex-func
    # focus an EditText in the test field, keep the Erex keyboard up, then:
    python3 smoke-ime.py --wavs corpus-b/wavs --refs corpus-b/refs.tsv --limit 6
    python3 smoke-ime.py --wavs corpus-b/wavs --refs corpus-b/refs.tsv --dry-run

Exit 1 if any clip's expected words never appear within --timeout or land after --max-ms.
The emulator's microphone is the host's via passthrough: this tests plumbing (queue, insertion,
field guards), never acoustic quality. --dry-run prints the plan and touches no device.
"""
import argparse, html, re, subprocess, sys, time, unicodedata
from pathlib import Path

HERE = Path(__file__).resolve().parent


def norm(s):
    s = unicodedata.normalize("NFC", s).lower()
    return "".join(c if c.isalnum() else " " for c in s).split()


def adb(*args, timeout=30):
    done = subprocess.run(["adb", *args], capture_output=True, text=True, timeout=timeout)
    if done.returncode != 0:
        raise RuntimeError(f"adb {' '.join(args)} failed: {done.stderr.strip()[:200]}")
    return done.stdout


def editor_text():
    """Text of the focused EditText only (suggestions and other fields' text must never satisfy a clip)."""
    adb("shell", "uiautomator", "dump", "/sdcard/window_dump.xml")
    xml = adb("exec-out", "cat", "/sdcard/window_dump.xml")
    for node in re.findall(r"<node\b[^>]*>", xml):
        cls = re.search(r'class="([^"]*)"', node)
        focused = re.search(r'focused="(true|false)"', node)
        if cls and cls.group(1).endswith("EditText") and focused and focused.group(1) == "true":
            m = re.search(r'text="([^"]*)"', node)
            return html.unescape(m.group(1)) if m else ""
    return ""


def clear_field():
    """Select nothing, delete everything: end-of-text, then repeated DEL on the device shell."""
    adb("shell", "input", "keyevent", "123")
    adb("shell", "for i in $(seq 1 400); do input keyevent 67; done", timeout=120)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--wavs", required=True)
    ap.add_argument("--refs", required=True)
    ap.add_argument("--limit", type=int, default=6)
    ap.add_argument("--timeout", type=float, default=30.0, help="seconds to wait per clip after injection")
    ap.add_argument("--max-ms", type=float, default=None, help="fail if text lands slower than this after the audio ends")
    ap.add_argument("--dry-run", action="store_true")
    args = ap.parse_args()

    refs = {}
    for line in open(args.refs, encoding="utf-8"):
        p = line.rstrip("\n").split("\t")
        if len(p) >= 3:
            refs[p[0]] = p[2]
    clips = [(cid, Path(args.wavs) / f"{cid}.wav") for cid in refs
             if (Path(args.wavs) / f"{cid}.wav").exists()][: args.limit]
    if not clips:
        sys.exit(f"no clips from {args.refs} found in {args.wavs}")

    if args.dry_run:
        print(f"plan: {len(clips)} clips through the IME, timeout {args.timeout}s each")
        for cid, wav in clips:
            print(f"  {cid}  {wav}  expect: {refs[cid][:60]}…")
        return

    sys.path.insert(0, str(HERE.parent))
    try:
        import inject as inject_module  # ../inject.py (gRPC guest microphone; needs grpc + a running AVD)
    except Exception as e:
        sys.exit(f"cannot import the emulator injector ({e}); install grpc and start the AVD first "
                 "(on Linux, inject.py also needs HEX_GRPC_TOKEN/HEX_GRPC_PORT from the running emulator)")

    failures = 0
    for cid, wav in clips:
        expected = norm(refs[cid])[:4]  # first words: robust to trailing punctuation changes
        try:
            clear_field()
            started = time.monotonic()
            inject_module.inject(str(wav))
            audio_end = started + wav.stat().st_size / 32000.0  # ~16 kHz PCM16 bytes/s, only for --max-ms
            landed_ms = None
            while time.monotonic() - started < args.timeout + (audio_end - started):
                if all(w in norm(editor_text()) for w in expected):
                    landed_ms = (time.monotonic() - audio_end) * 1000
                    break
                time.sleep(0.5)
        except Exception as e:
            print(f"FAIL {cid}: {e}")
            failures += 1
            continue
        ok = landed_ms is not None and landed_ms >= -1000 and (args.max_ms is None or landed_ms <= args.max_ms)
        print(f"{'ok  ' if ok else 'FAIL'} {cid}: " +
              (f"text landed {landed_ms:.0f} ms after audio end" if landed_ms is not None else "expected words never appeared"))
        failures += 0 if ok else 1
    sys.exit(1 if failures else 0)


if __name__ == "__main__":
    main()
