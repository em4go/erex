package ly.anoma.hex.speech

/** The model a dictation runs on: today's ([Standard]), Labs › Faster English dictation's ([English]), or Labs ›
 * multilingual dictation's Cohere Nano ([Ultra], named after the Parakeet Ultra it replaced). */
internal enum class Engine { Standard, English, Ultra }

/** Decides the engine from the options captured when the dictation started, so changing the language before it finishes
 * doesn't move it. Paste in English (translating Spanish) always stays with Whisper, which translates natively.
 * Cohere Nano handles English, Spanish, German, French, Italian, Dutch, Portuguese and Polish, including multi-language
 * Automatic when every candidate is supported. Norwegian, Russian, Hungarian, Swedish and Turkish stay on Whisper, as
 * does translation. Faster English dictation takes English only with a single language. */
internal fun engineFor(options: SpeechOptions): Engine {
    if (options.translate) return Engine.Standard
    if (options.parakeetUltra) {
        val allSupported = if (options.candidates.size > 1) options.candidates.all { it.supportedByParakeetUltra }
            else options.spoken.supportedByParakeetUltra
        if (allSupported) return Engine.Ultra
    }
    if (options.fastEnglish && options.spoken == DictationLanguage.English && options.candidates.size <= 1)
        return Engine.English
    return Engine.Standard
}

/** Why the faster model couldn't run: no verified file (missing, or failing its SHA-256), Android short of memory for
 * it (before loading it, or its load ran out), or a load that failed otherwise. */
internal enum class Unready { NoFile, LowMemory, LoadFailed }

/** What a Parakeet model did with a dictation. */
internal sealed interface EnglishResult {
    data class Text(val text: String) : EnglishResult
    data class Unavailable(val why: Unready) : EnglishResult
    /** It ran and failed, or the person discarded the dictation while it ran. */
    data object Failed : EnglishResult
}

/** The model that wrote a dictation, for Labs › Diagnostics' last dictation: today's, the faster English one, Cohere Nano,
 * or today's after a transcribe.cpp model couldn't run ([Unready] says why) or failed. */
internal enum class RanOn { Standard, Faster, Ultra, NoFile, LowMemory, LoadFailed, FasterFailed, UltraFailed }

/** What Labs › Automatic listens for the language chose for a dictation among [candidates] (the keyboard's language first):
 * the one it was written in ([chosen], an index), each candidate's probability among them and the choice's microseconds.
 * [probabilities] is null when there was one candidate, so nothing was chosen. */
internal class LanguageChoice(val candidates: List<DictationLanguage>, val chosen: Int, val probabilities: List<Double>?,
                              val micros: Long = 0) {
    val language get() = candidates[chosen]
}

/** A dictation's text (null when it failed), the model that wrote it and, with Labs › Automatic listens for the language,
 * what it chose. */
internal data class Decoded(val text: String?, val ran: RanOn = RanOn.Standard, val choice: LanguageChoice? = null) {
    /** A shortage of memory sent it to today's model. */
    val lowMemory get() = ran == RanOn.LowMemory
}

/** Runs the chosen Parakeet model on [pcm] when [engine] says so. When it can't, or it fails, the same audio goes to
 * today's model, so nothing said is lost; only a dictation the person discarded ([abandoned]) is not tried again. */
internal fun transcribe(engine: Engine, pcm: ShortArray, count: Int, abandoned: () -> Boolean,
                        english: (ShortArray, Int) -> EnglishResult, standard: (ShortArray, Int) -> String?): Decoded {
    if (engine == Engine.Standard) return Decoded(standard(pcm, count))
    val successRan = if (engine == Engine.Ultra) RanOn.Ultra else RanOn.Faster
    val failedRan = if (engine == Engine.Ultra) RanOn.UltraFailed else RanOn.FasterFailed
    return when (val result = english(pcm, count)) {
        is EnglishResult.Text -> Decoded(result.text, successRan)
        is EnglishResult.Unavailable -> Decoded(standard(pcm, count), when (result.why) {
            Unready.NoFile -> RanOn.NoFile
            Unready.LowMemory -> RanOn.LowMemory
            Unready.LoadFailed -> RanOn.LoadFailed
        })
        EnglishResult.Failed -> if (abandoned()) Decoded(null, successRan) else Decoded(standard(pcm, count), failedRan)
    }
}

/** Custom vocabulary for today's model: Whisper's initial prompt, as it has always been. The faster model takes the
 * terms themselves. */
internal fun whisperPrompt(vocabulary: List<String>) = vocabulary.takeIf { it.isNotEmpty() }?.joinToString(", ")

/** A dictation shows one note. The 1-minute stop ([recording]) explains words that are missing, so it wins. */
internal fun dictationNote(recording: String?, engine: String?) = recording ?: engine
