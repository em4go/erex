package ly.anoma.hex.typing

import android.content.Context
import android.content.res.AssetManager
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor

/** Sentence-level neural language model used alongside [TypingModel] when enabled in Labs. */
internal interface NeuralLanguageModel {
    val language: String
    fun predict(contextWords: List<String>, prefix: String = "", limit: Int = 6): List<String>
    fun scoreWords(contextWords: List<String>, candidates: List<String>): FloatArray

    /**
     * Scores [words] in [contextWords] (first N entries) and [nextWord] after each `contextWords + words[i]`
     * (second N entries) in one pass, keeping the primary LSTM context snapshot at [contextWords].
     */
    fun scoreReplacements(
        contextWords: List<String>,
        words: List<String>,
        nextWord: String,
    ): FloatArray {
        val n = words.size
        val out = FloatArray(n * 2) { Float.NaN }
        if (n == 0) return out
        val left = scoreWords(contextWords, words)
        for (i in 0 until minOf(n, left.size)) out[i] = left[i]
        if (!out[0].isFinite()) return out
        val nextList = listOf(nextWord)
        for (i in 0 until n) {
            if (!out[i].isFinite()) continue
            val right = scoreWords(contextWords + words[i], nextList)
            if (right.isNotEmpty()) out[n + i] = right[0]
        }
        return out
    }
}

/** Sentence context extraction and log-probability blending shared across typing, disambiguation, and swipe. */
internal object NeuralContext {
    /** Extracts up to [maxWords] lowercase letter-only words in the current sentence before the cursor,
     * scanning backwards and stopping at sentence boundaries (`.`, `!`, `?`, or newlines). */
    fun words(before: String, maxWords: Int = 20): List<String> {
        if (before.isEmpty() || maxWords <= 0) return emptyList()
        val reversed = ArrayList<String>(minOf(maxWords, 16))
        var i = before.length - 1
        while (i >= 0 && reversed.size < maxWords) {
            val c = before[i]
            if (c == '\n' || c == '\r' || c == '.' || c == '!' || c == '?') break
            if (c.isLetter()) {
                val end = i + 1
                while (i > 0 && (before[i - 1].isLetter() || before[i - 1] == '\'' || before[i - 1] == '\u2019')) i--
                // Ignore tokens attached to digits or URLs/handles.
                val prev = if (i > 0) before[i - 1] else ' '
                val next = if (end < before.length) before[end] else ' '
                if (!prev.isDigit() && !next.isDigit() && prev !in "@/#_:-") {
                    val token = before.substring(i, end).lowercase(Locale.ROOT)
                        .replace("'", "").replace("\u2019", "")
                    if (token.isNotEmpty() && token.all { it.isLetter() }) {
                        reversed.add(token)
                    }
                }
            }
            i--
        }
        reversed.reverse()
        return reversed
    }

    /** Blends a [TypingModel] nats cost (`-ln P_ngram`) with a neural natural-log probability (`ln P_neural`).
     * Unknown neural words (`Float.NaN` or non-finite) keep [hextmCostNats] untouched. */
    fun blendedCost(hextmCostNats: Double, neuralLogProb: Float, weight: Double = 0.65): Double {
        if (!neuralLogProb.isFinite()) return hextmCostNats
        val neuralCost = -neuralLogProb.toDouble()
        return weight * neuralCost + (1.0 - weight) * hextmCostNats
    }
}

/** JNI handle to `libhexnwp.so` reading quantized `SWKBNWP1` and `SWKBNWP2` LSTM models. */
internal class NativeNeuralLm private constructor(
    override val language: String,
    @Volatile private var handle: Long,
) : NeuralLanguageModel, AutoCloseable {
    private val callLock = Any()
    // The strip asks again with the same context while a word grows (early strip, delayed strip,
    // predictions), and each native call rescans the vocabulary under this lock. Results are a pure
    // function of (context, prefix/candidates, limit), so memoize boundedly; copies keep callers honest.
    private val predictMemo = object : LinkedHashMap<Triple<List<String>, String, Int>, List<String>>(16, 0.75f, true) {
        override fun removeEldestEntry(e: Map.Entry<Triple<List<String>, String, Int>, List<String>>?) = size > 64
    }
    private val scoreMemo = object : LinkedHashMap<Pair<List<String>, List<String>>, FloatArray>(16, 0.75f, true) {
        override fun removeEldestEntry(e: Map.Entry<Pair<List<String>, List<String>>, FloatArray>?) = size > 64
    }
    private val replaceMemo = object : LinkedHashMap<Triple<List<String>, List<String>, String>, FloatArray>(16, 0.75f, true) {
        override fun removeEldestEntry(e: Map.Entry<Triple<List<String>, List<String>, String>, FloatArray>?) = size > 32
    }

    override fun predict(contextWords: List<String>, prefix: String, limit: Int): List<String> {
        if (limit <= 0) return emptyList()
        synchronized(callLock) {
            val ptr = handle
            if (ptr == 0L) return emptyList()
            val key = Triple(contextWords.toList(), prefix, limit)
            predictMemo[key]?.let { return ArrayList(it) }
            val result = nativePredict(ptr, contextWords.toTypedArray(), prefix, limit).toList()
            predictMemo[key] = result
            return ArrayList(result)
        }
    }

    override fun scoreWords(contextWords: List<String>, candidates: List<String>): FloatArray {
        if (candidates.isEmpty()) return FloatArray(0)
        synchronized(callLock) {
            val ptr = handle
            if (ptr == 0L) return FloatArray(candidates.size) { Float.NaN }
            val key = contextWords.toList() to candidates.toList()
            scoreMemo[key]?.let { return it.clone() }
            val result = nativeScoreWords(ptr, contextWords.toTypedArray(), candidates.toTypedArray())
            scoreMemo[key] = result
            return result.clone()
        }
    }

    override fun scoreReplacements(
        contextWords: List<String>,
        words: List<String>,
        nextWord: String,
    ): FloatArray {
        if (words.isEmpty()) return FloatArray(0)
        synchronized(callLock) {
            val ptr = handle
            if (ptr == 0L) return FloatArray(words.size * 2) { Float.NaN }
            val key = Triple(contextWords.toList(), words.toList(), nextWord)
            replaceMemo[key]?.let { return it.clone() }
            val result = nativeScoreReplacements(ptr, contextWords.toTypedArray(), words.toTypedArray(), nextWord)
            replaceMemo[key] = result
            return result.clone()
        }
    }

    override fun close() {
        synchronized(callLock) {
            val ptr = handle
            if (ptr != 0L) {
                handle = 0L
                nativeClose(ptr)
            }
        }
    }

    companion object {
        private val libraryLoaded by lazy {
            runCatching { System.loadLibrary("hexnwp"); true }.getOrDefault(false)
        }

        fun openAsset(assets: AssetManager, language: String, assetPath: String): NativeNeuralLm? {
            if (!libraryLoaded) return null
            val ptr = runCatching { nativeLoadAsset(assets, assetPath) }.getOrDefault(0L)
            if (ptr == 0L) return null
            return NativeNeuralLm(language, ptr).also { loaded ->
                // Warm the first prediction's and scoring's code paths here, on the loader's thread,
                // so the first strip or swipe ranking after the model is ready does not pay for them.
                runCatching {
                    loaded.predict(emptyList(), "", 1)
                    loaded.scoreWords(emptyList(), listOf(""))
                }
            }
        }

        @JvmStatic private external fun nativeLoadAsset(assets: AssetManager, assetPath: String): Long
        @JvmStatic private external fun nativeLoadFile(filePath: String): Long
        @JvmStatic private external fun nativeClose(handle: Long)
        @JvmStatic private external fun nativePredict(
            handle: Long,
            contextWords: Array<String>,
            prefix: String,
            limit: Int,
        ): Array<String>
        @JvmStatic private external fun nativeScoreWords(
            handle: Long,
            contextWords: Array<String>,
            candidates: Array<String>,
        ): FloatArray
        @JvmStatic private external fun nativeScoreReplacements(
            handle: Long,
            contextWords: Array<String>,
            words: Array<String>,
            nextWord: String,
        ): FloatArray
    }
}

/** Process-shared lazy cache for on-device neural language models. */
internal object NeuralLmStore {
    private val assetByLanguage = mapOf("es" to "nwp/es.nwp.bin")
    private val models = ConcurrentHashMap<String, NativeNeuralLm>()
    private val loading = HashSet<String>()
    private val lock = Any()

    fun supports(language: String): Boolean = language in assetByLanguage

    fun getIfLoaded(language: String): NeuralLanguageModel? = models[language]

    /** Returns the cached neural model for [language], or schedules a background load and calls [onLoaded]. */
    fun getOrLoadAsync(
        context: Context,
        language: String,
        executor: Executor,
        onLoaded: () -> Unit,
    ): NeuralLanguageModel? {
        models[language]?.let { return it }
        val assetPath = assetByLanguage[language] ?: return null
        val app = context.applicationContext
        val startLoad = synchronized(lock) {
            models[language]?.let { return it }
            loading.add(language)
        }
        if (startLoad) {
            executor.execute {
                val loaded = NativeNeuralLm.openAsset(app.assets, language, assetPath)
                var notify = false
                synchronized(lock) {
                    loading.remove(language)
                    if (loaded != null) {
                        val existing = models.putIfAbsent(language, loaded)
                        if (existing != null) loaded.close() else notify = true
                    }
                }
                if (notify) onLoaded()
            }
        }
        return null
    }

    fun unload(language: String) {
        val removed = synchronized(lock) {
            loading.remove(language)
            models.remove(language)
        }
        removed?.close()
    }

    /** Releases every loaded neural LM under severe memory pressure; reloads lazily on next Spanish use. */
    fun unloadAll() {
        val removed = synchronized(lock) {
            loading.clear()
            models.values.toList().also { models.clear() }
        }
        removed.forEach(NativeNeuralLm::close)
    }
}
