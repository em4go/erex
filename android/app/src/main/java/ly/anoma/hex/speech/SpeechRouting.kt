package ly.anoma.hex.speech

/** The model a dictation runs on: Cohere Nano ([Ultra], the default for its supported languages), Labs › Faster
 * English dictation's Parakeet ([English]) when that lab is on for a single English language, Labs › Fast Spanish
 * dictation's TinyASR ([TinyAsr]) when that lab is on for a single Spanish language, or Whisper small/tiny
 * ([Standard]) for languages Cohere doesn't cover and for translation. */
internal enum class Engine { Standard, English, Ultra, TinyAsr }

/** Decides the engine from the options captured when the dictation started, so changing the language before it finishes
 * doesn't move it. Paste in English (translating Spanish) always stays with Whisper, which translates natively.
 * Cohere Nano handles English, Spanish, German, French, Italian, Dutch, Portuguese and Polish, including multi-language
 * Automatic when every candidate is supported. Norwegian, Russian, Hungarian, Swedish and Turkish stay on Whisper, as
 * does translation. Faster English dictation and TinyASR Spanish each take their single language only. */
internal fun engineFor(options: SpeechOptions): Engine {
    if (options.translate) return Engine.Standard
    if (options.fastEnglish && options.spoken == DictationLanguage.English && options.candidates.size <= 1)
        return Engine.English
    if (options.tinyAsrSpanish && options.spoken == DictationLanguage.Spanish && options.candidates.size <= 1)
        return Engine.TinyAsr
    val cohere = if (options.candidates.size > 1) options.candidates.all { it.supportedByCohereNano }
        else options.spoken.supportedByCohereNano
    if (cohere) return Engine.Ultra
    return Engine.Standard
}

/** Why the faster model couldn't run: no verified file (missing, or failing its SHA-256), Android short of memory for
 * it (before loading it, or its load ran out), or a load that failed otherwise. */
internal enum class Unready { NoFile, LowMemory, LoadFailed }

/** What a transcribe.cpp model did with a dictation. */
internal sealed interface EnglishResult {
    data class Text(val text: String) : EnglishResult
    data class Unavailable(val why: Unready) : EnglishResult
    /** It ran and failed, or the person discarded the dictation while it ran. */
    data object Failed : EnglishResult
}

/** The model that wrote a dictation, for Labs › Diagnostics' last dictation: Whisper, faster English, Cohere Nano,
 * TinyASR, or why the chosen optional model couldn't run or failed. */
internal enum class RanOn { Standard, Faster, Ultra, TinyAsr, NoFile, LowMemory, LoadFailed, FasterFailed, UltraFailed,
    UltraNoFile, UltraLowMemory, UltraLoadFailed, TinyAsrNoFile, TinyAsrLowMemory, TinyAsrLoadFailed, TinyAsrFailed }

/** What Labs › Automatic listens for the language chose for a dictation among [candidates] (the keyboard's language first):
 * the one it was written in ([chosen], an index), each candidate's probability among them and the choice's microseconds.
 * [probabilities] is null when there was one candidate, so nothing was chosen. */
internal class LanguageChoice(val candidates: List<DictationLanguage>, val chosen: Int, val probabilities: List<Double>?,
                              val micros: Long = 0) {
    val language get() = candidates[chosen]
}

/** A dictation's text (null when it failed), the model that wrote it and, with Labs › Automatic listens for the language,
 * what it chose. */
internal data class Decoded(val text: String?, val ran: RanOn = RanOn.Standard, val choice: LanguageChoice? = null,
                            /** The user-facing reason Cohere Nano failed, if this was a Cohere decode. */
                            val note: String? = null) {
    /** A shortage of memory sent an English dictation to Whisper. */
    val lowMemory get() = ran == RanOn.LowMemory && text != null
}

/** Runs the chosen model on [pcm]. Faster English (Parakeet 110M) and TinyASR Spanish fall back to Whisper when they
 * can't run or fail; Cohere Nano never falls back to Whisper (it would be slower and worse in its languages): an
 * unavailable or failed Cohere decode is reported as a failure with its reason, so the surface can say what happened.
 * Only a discarded dictation ([abandoned]) is never retried. */
internal fun transcribe(engine: Engine, pcm: ShortArray, count: Int, abandoned: () -> Boolean,
                        english: (ShortArray, Int) -> EnglishResult, standard: (ShortArray, Int) -> String?): Decoded {
    if (engine == Engine.Standard) return Decoded(standard(pcm, count))
    val ultra = engine == Engine.Ultra
    val tiny = engine == Engine.TinyAsr
    val successRan = when {
        ultra -> RanOn.Ultra
        tiny -> RanOn.TinyAsr
        else -> RanOn.Faster
    }
    val failedRan = when {
        ultra -> RanOn.UltraFailed
        tiny -> RanOn.TinyAsrFailed
        else -> RanOn.FasterFailed
    }
    fun unready(why: Unready) = when {
        tiny -> when (why) {
            Unready.NoFile -> RanOn.TinyAsrNoFile
            Unready.LowMemory -> RanOn.TinyAsrLowMemory
            Unready.LoadFailed -> RanOn.TinyAsrLoadFailed
        }
        else -> when (why) {
            Unready.NoFile -> RanOn.NoFile
            Unready.LowMemory -> RanOn.LowMemory
            Unready.LoadFailed -> RanOn.LoadFailed
        }
    }
    return when (val result = english(pcm, count)) {
        is EnglishResult.Text -> Decoded(result.text, successRan)
        is EnglishResult.Unavailable -> if (ultra) {
            val ran = when (result.why) {
                Unready.NoFile -> RanOn.UltraNoFile
                Unready.LowMemory -> RanOn.UltraLowMemory
                Unready.LoadFailed -> RanOn.UltraLoadFailed
            }
            val note = when (result.why) {
                Unready.NoFile -> COHERE_MISSING_NOTE
                Unready.LowMemory -> COHERE_LOW_MEMORY_NOTE
                Unready.LoadFailed -> COHERE_LOAD_FAILED_NOTE
            }
            Decoded(null, ran, note = note)
        } else Decoded(standard(pcm, count), unready(result.why))
        EnglishResult.Failed -> if (abandoned()) Decoded(null, successRan)
            else if (ultra) Decoded(null, failedRan, note = COHERE_FAILED_NOTE)
            else Decoded(standard(pcm, count), failedRan)
    }
}

/** Custom vocabulary for Whisper: its initial prompt, as it has always been. */
internal fun whisperPrompt(vocabulary: List<String>) = vocabulary.takeIf { it.isNotEmpty() }?.joinToString(", ")

/** A dictation shows one note. The 1-minute stop ([recording]) explains words that are missing, so it wins. */
internal fun dictationNote(recording: String?, engine: String?) = recording ?: engine
