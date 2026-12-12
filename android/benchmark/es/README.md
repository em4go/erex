# Dictado en español: corpus, runner y gate (Fase 0)

El estudio de Cohere (`../cohere/`) midió motores en laboratorio con el único corpus español serio
del repo (24 clips FLEURS leídos, 361 palabras). Esto añade lo que faltaba para decidir mejoras de
dictado en español con evidencia: un conjunto **held-out**, variantes con ruido, el **WER entregado**
(tras `SpokenText.format`), un gate de regresión estilo typing y la medición en la IME completa.

## Capas

| Capa | Qué es | Dónde vive |
|---|---|---|
| A. Dev | Corpus principal (6 frases), clips largos y conjunto «duro» de Cohere (7) | `../corpus.tsv`, `../long.tsv`, `../cohere/hard_refs.tsv` |
| B. Held-out | 24 clips FLEURS `es_419` nuevos (semilla 43, excluye los transcripts del dev set) + variantes `-n14`, `-n8` (ruido rosa a 14/8 dB SNR) y `-tel` (paso-baja tipo teléfono) | `refs.tsv` commiteado aquí; audio en `corpus-b/` (no commiteado) |
| C. Guion ES-ES | 13 frases propias: nombres/lugares ES, números, autocorrecciones dichas, dictado largo y voz baja | `script-c.txt` (solo texto; el audio se graba con consentimiento y no se commitea) |

Regla micro-WER como en el resto del benchmark: un clip sin resultado borra todas sus palabras.

## Generar la capa B

    python3 -m venv .venv && .venv/bin/pip install numpy pyarrow soundfile   # o uv venv + uv pip install …
    .venv/bin/python make-corpus.py --out corpus-b --seed 43 --n 24 --variants n14,n8,tel

`refs.tsv` se commitea (texto y duraciones); los WAV no (FLEURS es CC BY 4.0 y se regenera igual).

## Runner (B3)

    WHISPER_BIN=./whisperbench TS_BIN=./tsbench \
    WHISPER_MODEL=ggml-small-q5_1.bin COHERE_MODEL=cohere-transcribe-2.0-nano-Q8_0.gguf \
      ./run-es.sh native corpus-b out-b        # 2 rondas intercaladas, warm-up de 3 clips, manifest.json
    ./run-es.sh score corpus-b/refs.tsv out-b/raw
    ./run-es.sh gate corpus-b/refs.tsv out-b/raw/r1-c.tsv --baseline out-b/raw/r1-w.tsv

`manifest.json` guarda commit, SHA-256 de modelos, dispositivo/Android, hilos/taskset y fecha por
corrida. `score` escribe además `canonical.tsv` (columnas compartidas con el gate) y acepta
`--formatted name=path` (hipótesis tras `SpokenText.format`, `id<TAB>texto`) para el **WER entregado**
y las palabras dañadas por el formateo.

## Gate (B8)

`quality-gate.py` + `thresholds.json`: topes absolutos de WER/CER, reducción mínima frente a baseline,
regresión máxima por clip (2 errores), guarda de clips >30 s, palabras dañadas por el formateo y
guarda anti-repetición (hipótesis >1,5× la referencia). Sale con código 1 nombrando cada fallo.
Es un tripwire de regresión sobre estimaciones puntuales: para veredictos entre motores cercanos se
lee primero el IC bootstrap de `score.py` (el criterio prefijado del estudio Cohere).

## Smoke en la IME (B7)

    android/scripts/emulator.sh start && android/scripts/emulator.sh install
    python3 smoke-ime.py --wavs corpus-b/wavs --refs corpus-b/refs.tsv --limit 6 --dry-run
    python3 smoke-ime.py --wavs corpus-b/wavs --refs corpus-b/refs.tsv --limit 6 --max-ms 8000

Inyecta por el micrófono invitado del emulador y comprueba que las palabras esperadas llegan al
`EditText`. Prueba fontanería (cola, inserción, guardas de campo), no acústica: el mic del AVD es
el del host por passthrough.

## Límites

- FLEURS es leído latinoamericano: sin dictado espontáneo, ruido de sala real ni acentos de España.
  La capa C y las variantes sintéticas tapan huecos, no son un corpus de campo.
- El binario nativo no es la IME; `smoke-ime.py` cubre ese camino sin aserciones acústicas.
- Vocabulario personalizado sin medir en ES (Cohere lo ignora; Parakeet re-puntúa): pendiente.

## Licencias

FLEURS CC BY 4.0 (Google). Modelos: Whisper MIT, Cohere Apache 2.0. Sin audio ni modelos commiteados.
