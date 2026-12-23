package ly.anoma.hex.speech

/** Faster English dictation (Labs) and the default Cohere Nano: NVIDIA's Parakeet TDT-CTC 110M and Cohere Transcribe
 * 2.0 Nano through transcribe.cpp, in libhexenglish.so, which is loaded the first time this is used, so never while
 * both models are unused. */
internal object Parakeet {
    init { CpuFeatures.loadSpeechLibrary("hexenglish") }
    /** A session, or 0 when it failed ([outOfMemory] says whether memory was why). [fastCores] has a bit per
     * performance core to keep worker threads on (0: no restriction), matching [Whisper.threadPool].
     * [packWeights] selects Cohere's CPU Q8_0 repack (faster, more anonymous RSS) or leaves the file mapping. */
    external fun load(file: String, threads: Int, fastCores: Long, packWeights: Boolean): Long
    external fun outOfMemory(): Boolean
    external fun free(handle: Long)
    /** UTF-8: the text, then one "start\tend\tword" line per word (ms), or null when it failed or [abort] stopped it.
     * [vocabulary] is the person's own words, in order, for Parakeet's rescoring (Cohere ignores it); [language] is the
     * dictation language for Cohere (Parakeet 110M has no language input), or null when Automatic chooses among several.
     * [timestamps] asks for the word lines, which only SentenceEnds reads; Cohere's pass costs half the decode again. */
    external fun decode(handle: Long, pcm: ShortArray, count: Int, vocabulary: Array<String>?, language: String?,
                        timestamps: Boolean, job: Long): ByteArray?
    external fun abort(job: Long)
}
