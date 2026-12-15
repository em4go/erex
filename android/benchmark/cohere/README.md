# Cohere Nano vs Parakeet Ultra vs Whisper small, on a Redmi Note 13 Pro+

Measured 7 December 2026, before switching the multilingual lab from Parakeet Ultra to Cohere
Transcribe 2.0 Nano (`ModelStore.ultra`). The question: does Cohere write Spanish as well as Parakeet
Ultra, and is it worth the 528 MB download and 800 MB memory gate?

## Criterion, fixed before measuring

Replace Parakeet Ultra only if Cohere:

1. writes Spanish at least as well (WER difference's 95 % CI includes 0, or Cohere is better), and
2. takes at most 75 % of Parakeet's median decode time per second of speech, and
3. keeps its p95 decode time per second at most 80 % of Parakeet's, and
4. peaks below 900 MB of native RSS.

Whisper small is not a candidate; it is the fallback for Norwegian, Russian, Hungarian, Swedish,
Turkish and translation, and the baseline.

## Device and state

| | |
|---|---|
| Phone | Xiaomi Redmi Note 13 Pro+ 5G (`23090RA98G`), MediaTek MT6886 (Dimensity 7200-Ultra) |
| CPU | 2× Cortex-A715 @ 2.8 GHz + 6× Cortex-A510 @ 2.0 GHz, `cpu_capacity` 1024 / 236 |
| Memory | 8 GB (7.55 GB reported), Android 16 (API 36) |
| State | airplane mode, screen kept on, 100 % and plugged in (USB/AC), battery 30.8 → 33.9 °C, thermal status 0 throughout |
| Threads | 2, pinned to the two A715s (`taskset c0`), as `Whisper.threads` chooses on this phone |

The phone stayed plugged in, so absolute times are optimistic for a phone on battery; the
interleaved design keeps that bias equal across engines.

## Corpus

**Main set**: [FLEURS](https://huggingface.co/datasets/google/fleurs) `es_419` test, CC BY 4.0.
24 clips of 2.5–10 s (188.3 s total, 361 reference words), picked across the duration range with
a fixed seed. Real read speech, transcripts with punctuation, accents and proper nouns.
Regenerate with `make-corpus.py`.

**Hard set**, reported separately: the 7 synthetic Spanish clips used while porting (80 s total),
with names, numbers, corrections and a 54 s dictation split by the models themselves. Synthetic
voices are not a WER benchmark; they check names and numbers, where FLEURS is thin.

## Protocol

- Each engine warm once on 3 clips, then the full list, twice, alternating order
  (round 1: Whisper, Cohere, Parakeet; round 2: Parakeet, Cohere, Whisper).
- Per-clip figures are the median of the two rounds' wall times; WER is the same in both rounds.
- The engines are the app's own binaries: whisper.cpp at the app's pin with `HEX_APP=1
  HEX_SHORT_WINDOW=1` (window sized to the speech), and transcribe.cpp 0.6.0 for Cohere Nano Q8_0
  and Parakeet Ultra Q4_K_M, language `es`, **word timestamps off** (the app's new path for both;
  Cohere's timestamp pass costs about half the decode again and nothing reads it).
- WER: case, punctuation and symbols ignored; Spanish number words folded to digits on both sides;
  accents kept for the main figure, and an accent-insensitive figure beside it. 95 % CIs bootstrap
  over clips (5,000 resamples).

## Results — FLEURS `es_419`, 24 clips, 188.3 s

| Engine | WER | 95 % CI | No accents | RTF median | RTF p95 | Wall p50 | Wall p95 | Peak RSS | Load |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| **Cohere Nano Q8_0** | **1.66 %** | 0.52–3.29 | 1.39 % | **0.231** | **0.259** | **1,790 ms** | **2,325 ms** | **602 MB** | **56 ms** |
| Parakeet Ultra Q4_K_M | 1.66 % | 0.51–3.32 | 1.39 % | 0.395 | 0.451 | 3,057 ms | 4,278 ms | 950 MB | 316 ms |
| Whisper small Q5_1 | 5.82 % | 3.13–9.51 | 5.26 % | 0.826 | 1.214 | 6,829 ms | 10,685 ms | 478 MB | 219 ms |

- **Paired time**, Cohere ÷ Parakeet per clip: median **0.588**, 95 % CI 0.574–0.603. Cohere takes
  ~41 % less time on every kind of clip, not on average over a mix.
- **WER difference**, Cohere − Parakeet: **0.00 pt**, 95 % CI −1.71 to +1.75. The sample cannot
  tell them apart, and both are far ahead of Whisper small.
- Cohere's peak RSS is 348 MB below Parakeet's and 124 MB above Whisper's; its model loads 5.6×
  faster from a warm page cache.

## Results — hard set, 7 clips, 80 s

| Engine | WER | RTF median | RTF p95 | Wall p50 | Wall p95 | Peak RSS |
|---|---:|---:|---:|---:|---:|---:|
| Cohere Nano | **0.00 %** | **0.237** | **0.285** | 1,275 ms | 7,483 ms | 745 MB |
| Parakeet Ultra | **0.00 %** | 0.372 | 0.405 | 2,074 ms | 11,528 ms | 1,039 MB |
| Whisper small | 0.76 % | 0.842 | 0.984 | 4,639 ms | 30,317 ms | 488 MB |

Both multilingual engines wrote every name and number correctly here; Whisper missed one word.
The 54 s clip is decoded by the engines themselves (transcribe.cpp splits it at 35 s).

## The in-app speed test's clip (11 s JFK)

The Diagnostics speed test runs the same 11 s clip. Measured on this phone, 2 threads pinned to
cpu 6–7, cool (battery 31.9 °C), three interleaved pairs:

| Engine | Decodes (ms) | Median |
|---|---:|---:|
| Cohere Nano (app today: no word timestamps) | 2,122 / 2,107 / 1,849 | **2,107 ms** |
| Parakeet Ultra (old app: word timestamps on) | 3,366 / 3,522 / 4,454 | **3,522 ms** |

Cohere takes 0.598 of Parakeet's time here (40 % less), the same as the corpus's paired 0.588. The
app itself measured Cohere at 2,201 and 2,074 ms for this clip, so the native harness reproduces the
in-app number; the old app's speed test would have shown Parakeet at about 3.5 s. Without word
timestamps Parakeet is ~3.4 s and Cohere with them ~2.3 s, so the timestamp pass is small for
Parakeet and ~13 % for Cohere.

## What each engine got wrong (FLEURS)

The 1.66 % is 6 edits over 361 words for both engines, but not the same 6:

| Clip | Reference | Cohere | Parakeet |
|---|---|---|---|
| es01 | Por **ello** | Por **eso** | Por ello |
| es02 | **Aerosmith** | Aerosmith | **Iron Smith** |
| es06 | **Guiza** | Giza | Giza |
| es10 | **M16** | M-16 | M16 |
| es17 | **inversiones** | inversiones | **inmersiones** |
| es18 | Todo **en el Universo** | Todo **el universo** | Todo **el universo** |
| es23 | **Chişinău** | Chisinau | Chisinau |

Cohere keeps «» quotes and title case; Parakeet drops the quotes. Neither restores diacritics
inside foreign names. Whisper small made 21 edits, e.g. "habladuría" → "habladoría".

## Decision

All four conditions hold: equal WER, 41 % less paired time (limit 25 %), p95 at 57 % of
Parakeet's (limit 80 %), and 602 MB of RSS (limit 900 MB). **Switched to Cohere Nano** for the lab,
with Whisper kept for Norwegian, Russian, Hungarian, Swedish, Turkish and translation, and the English 110M lab untouched.

## Limits

- 24 clips and 361 words: the WER CI spans 0.5–3.3 %, so this shows "not worse", not "better".
- FLEURS is read, Latin American Spanish. Spontaneous dictation, background noise, accents from
  Spain and telephone audio are not covered; the hard set is synthetic.
- **Custom vocabulary is not tested.** Parakeet rescores the person's own terms; Cohere ignores
  them (`TRANSCRIBE_FEATURE_VOCABULARY` is off for `cohere_v2`). A heaviness on custom names is a
  real reason Parakeet could still suit someone, and a follow-up measurement.
- The phone was charging; no battery-only or thermal-soak run. Thermal status stayed 0.
- The benchmark runs a native binary, not the IME process; the keyboard's UI and Android's
  scheduling around the app are not in these numbers.

## Reproduction

Models (all verified by SHA-256 before use):

| Engine | File | SHA-256 |
|---|---|---|
| Whisper small Q5_1 | `ggml-small-q5_1.bin`, 190,085,487 B | `ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb` |
| Cohere Nano Q8_0 | `cohere-transcribe-2.0-nano-Q8_0.gguf`, 527,797,280 B | `2afb16bce03e75f2c25aefc3dbc0eaba8734a98a6ddb3bba50147d6b6fcbcd89` |
| Parakeet Ultra Q4_K_M | `parakeet-ultra-Q4_K_M.gguf`, 486,280,096 B | `c69b7a5f9071a7afd8a1818ef7ae542c386c4b01ed0cac380c19a99947646bf9` |

`native.cpp` from this folder's parent, compiled for arm64 with transcribe.cpp 0.6.0
(`5c01a045f55ba0068b61f1a82a2628aa7bf8919f`), `rp.language` taken from the list and
`rp.timestamps = TRANSCRIBE_TIMESTAMPS_NONE`; and with whisper.cpp's app pin for the whisper
binary. On the phone:

    python3 make-corpus.py corpus
    adb push corpus/wavs/. /data/local/tmp/hexbench/wavs/       # binary reads wavs/<id>.wav
    adb push corpus/list.tsv /data/local/tmp/hexbench/list.tsv
    adb shell 'cd /data/local/tmp/hexbench && head -3 list.tsv > warm.tsv'
    adb shell 'cd /data/local/tmp/hexbench && HEX_APP=1 HEX_SHORT_WINDOW=1 taskset c0 \
        ./whisperbench ggml-small-q5_1.bin 2 warm.tsv >/dev/null'
    adb shell 'cd /data/local/tmp/hexbench && HEX_APP=1 HEX_SHORT_WINDOW=1 taskset c0 \
        ./whisperbench ggml-small-q5_1.bin 2 list.tsv' > raw/r1-w.tsv
    adb shell 'cd /data/local/tmp/hexbench && taskset c0 ./tsbench cohere-nano.gguf 2 list.tsv' > raw/r1-c.tsv
    adb shell 'cd /data/local/tmp/hexbench && taskset c0 ./tsbench parakeet-ultra-q4.gguf 2 list.tsv' > raw/r1-p.tsv

Repeat with the order reversed for round 2, then:

    python3 score.py refs.tsv Cohere=raw/r1-c.tsv Parakeet=raw/r1-p.tsv Whisper=raw/r1-w.tsv
    python3 compare.py refs.tsv raw

`score.py` prints WER (accented and plain), RTF median/p95, wall p50/p95, peak RSS and load;
`compare.py` combines both rounds and prints the paired time ratio.

## Files

- `refs.tsv` — clip id, language, reference, duration.
- `per-clip.tsv`, `per-clip-hard.tsv` — every transcript and wall time.
- `raw/` — the six round files and the three hard-set runs, as the binary wrote them.
- `score.py`, `compare.py`, `make-corpus.py`.

## Licence

FLEURS audio and transcripts are CC BY 4.0 (Google). The models keep their own licences:
Whisper MIT, Parakeet CC BY 4.0, Cohere Apache 2.0. No audio or model is committed here.
