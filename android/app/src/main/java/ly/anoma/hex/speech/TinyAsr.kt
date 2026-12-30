package ly.anoma.hex.speech

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.zip.GZIPInputStream
import kotlin.math.exp

/** Labs › Fast Spanish dictation (TinyASR): Telegram's INT4 Zipformer model through libhextinyasr.so,
 * which detects i8mm/dotprod/NEON at runtime and is loaded only when that lab is on and downloaded. */
internal object TinyAsr {
    init { System.loadLibrary("hextinyasr") }

    /** Loads an uncompressed `.tzf` model and Silero VAD `.onnx` from disk, returning a handle or 0 on failure. */
    external fun load(modelFile: String, vadFile: String, threads: Int, fastCores: Long): Long
    external fun free(handle: Long)
    /** UTF-8 sentence pieces for 16 kHz mono PCM, or null when it failed or [abort] stopped it. */
    external fun decode(handle: Long, pcm: ShortArray, count: Int, vocabulary: Array<String>?,
                        language: String, job: Long): Array<ByteArray>?
    external fun abort(job: Long)
    /** Opens an incremental `tinyasr_file` stream using the loaded model handle, or 0 on failure. */
    external fun streamOpen(handle: Long, vocabulary: Array<String>?, language: String): Long
    /** Feeds 16 kHz mono PCM into an open stream; false on failure or [abort]. */
    external fun streamPush(stream: Long, pcm: ShortArray, count: Int, job: Long): Boolean
    /** Flushes remaining audio and returns the UTF-8 sentence pieces, or null on failure or [abort]. */
    external fun streamFinish(stream: Long, job: Long): Array<ByteArray>?
    /** Frees an open stream handle; safe to call with 0. */
    external fun streamClose(stream: Long)
}

private const val NBEST_RECORD_SEP = '\u001E'
private const val NBEST_FIELD_SEP = '\u001F'
private val NBEST_WORD_RE = Regex("[\\p{L}]+(?:['’\\-][\\p{L}]+)*|\\d+(?:[.,:]\\d+)*")

/** High-frequency modern tech/domain words missing from both standard ES and EN keyboard lexicons. */
private val NBEST_EXTRA_TECH = setOf(
    "middleware", "webhook", "webhooks", "protobuf", "cloudflare", "numpy", "tokenizer",
    "grafana", "tooltip", "tooltips", "standup", "hotfix", "oauth", "fullstack", "devops",
    "wireframe", "wireframes", "moodboard", "localhost", "dropdown", "gradle", "ndk", "erex",
    "backend", "frontend", "kubernetes", "typescript", "javascript", "postgresql", "fastapi",
)

/** On-device bilingual language-model scorer for TinyASR N-best rescoring (lock-free mmap lookup). */
internal interface TinyAsrLm {
    fun isKnown(word: String): Boolean
    /** Negative log-probability cost (half-nat scaled to match Zipformer beam scores) for [word] given [prev],
     * or null when [word] is out of vocabulary in both Spanish and English lexicons. */
    fun bilingualCost(prev: String?, word: String): Double? = null
}

/** Selects the highest-scoring hypothesis from a TinyASR piece carrying either plain UTF-8 text,
 * `score\u001Ftext\u001E...`, or `score\u001Film_mean\u001Ftext\u001E...` N-best beam candidates.
 *
 * When mean-encoder ILM scores (Meng et al., SLT 2021) and bigram LM costs (`es.hextm` + `en.hextm`) are
 * available and the utterance has >= 3 words, combines `ac - 0.15 * ilm + 0.20 * (elm + 8.0 * wc) - 1.8 * oov`
 * (with anti-inflation guard and coverage rescue) followed by Minimum Bayes Risk (MBR) word-edit-distance
 * consensus (`tau = 2.0`). For short 1-2 word utterances or predicate-only callers, runs guarded OOV +
 * coverage rescoring with anti-inflation protection (preventing 1 OOV from splitting into 2 IV words). */
internal fun selectTinyAsrCandidate(
    rawPiece: String,
    isKnownWord: ((String) -> Boolean)? = null,
    knownTerms: Set<String> = emptySet(),
): String = selectTinyAsrCandidate(
    rawPiece = rawPiece,
    lm = isKnownWord?.let { fn -> object : TinyAsrLm { override fun isKnown(word: String) = fn(word) } },
    knownTerms = knownTerms,
)

internal fun selectTinyAsrCandidate(
    rawPiece: String,
    lm: TinyAsrLm?,
    knownTerms: Set<String> = emptySet(),
): String {
    if (NBEST_FIELD_SEP !in rawPiece) return rawPiece
    data class Cand(val score: Double, val ilm: Double?, val text: String)
    val parsed = ArrayList<Cand>(8)
    for (entry in rawPiece.split(NBEST_RECORD_SEP)) {
        val sep1 = entry.indexOf(NBEST_FIELD_SEP)
        if (sep1 < 0) continue
        val score = entry.substring(0, sep1).toDoubleOrNull() ?: continue
        val sep2 = entry.indexOf(NBEST_FIELD_SEP, sep1 + 1)
        val ilm: Double?
        val text: String
        if (sep2 > sep1) {
            ilm = entry.substring(sep1 + 1, sep2).toDoubleOrNull()
            text = entry.substring(sep2 + 1).trim()
        } else {
            ilm = null
            text = entry.substring(sep1 + 1).trim()
        }
        if (text.isNotEmpty()) parsed += Cand(score, ilm, text)
    }
    if (parsed.isEmpty()) return ""
    if (parsed.size == 1 || lm == null) return parsed[0].text

    val base = parsed[0]
    val baseWords = extractNbestWords(base.text)
    val baseCount = baseWords.size
    val useIlmeMbr = baseCount >= 3 && parsed.any { it.ilm != null } && lm.bilingualCost(null, "de") != null

    if (!useIlmeMbr) {
        var bestText = base.text
        var bestScore = Double.NEGATIVE_INFINITY
        for (cand in parsed) {
            if (base.score - cand.score > 4.0) continue
            val words = extractNbestWords(cand.text)
            val wc = words.size
            if (wc < baseCount) continue
            var oov = 0
            for (tok in words) {
                if (tok[0].isDigit()) continue
                if (!isKnownNbestToken(tok.lowercase(Locale.ROOT), lm, knownTerms)) oov++
            }
            val lenBonus = if (baseCount <= 3 && wc >= baseCount + 3) 4.0 else 0.0
            val inflatePen = if (lenBonus == 0.0 && wc > baseCount) 2.0 * (wc - baseCount) else 0.0
            val total = cand.score - 2.0 * oov + lenBonus - inflatePen
            if (total > bestScore) {
                bestScore = total
                bestText = cand.text
            }
        }
        return bestText
    }

    // Exact Mean-Encoder ILME (alpha = 0.12) + Bilingual Bigram ELM (beta = 0.18, wb = 8.0) + MBR (tau = 2.0).
    // Guard: an OOV candidate can never beat top-1 when it has >= top-1 OOVs (prevents BPE-fertility inflation
    // like "aliaciones" -> "saliaciones" receiving a larger -alpha * ilm bonus solely from extra subword pieces).
    var baseOovs = 0
    for (tok in baseWords) {
        if (!tok[0].isDigit() && !isKnownNbestToken(tok.lowercase(Locale.ROOT), lm, knownTerms)) baseOovs++
    }
    val scored = ArrayList<Pair<Double, String>>(parsed.size)
    val scoredTokens = ArrayList<List<String>>(parsed.size)
    for ((idx, cand) in parsed.withIndex()) {
        if (base.score - cand.score > 4.5) continue
        val words = extractNbestWords(cand.text)
        val wc = words.size
        if (wc < baseCount) continue
        var elmLogp = 0.0
        var oovs = 0
        var prev: String? = null
        for (tok in words) {
            if (tok[0].isDigit()) { prev = null; continue }
            val lower = tok.lowercase(Locale.ROOT)
            val bi = lm.bilingualCost(prev, lower)
            if (bi != null) {
                elmLogp -= bi
                prev = lower
            } else if (lower in knownTerms || lower in NBEST_EXTRA_TECH) {
                elmLogp -= 9.5
                prev = null
            } else if ('-' in lower && isKnownHyphenParts(lower, lm, knownTerms)) {
                elmLogp -= 12.5
                prev = null
            } else {
                elmLogp -= 16.0
                oovs++
                prev = null
            }
        }
        val lenBonus = if (baseCount <= 3 && wc >= baseCount + 3) 4.0 else 0.0
        // If runner-up still has OOVs and didn't reduce OOV count (nor rescue coverage), keep acoustic score only.
        if (idx > 0 && oovs > 0 && oovs >= baseOovs && lenBonus == 0.0) continue
        val ilm = cand.ilm ?: 0.0
        val inflatePen = if (lenBonus == 0.0 && wc > baseCount) 1.5 * (wc - baseCount) else 0.0
        val total = cand.score - 0.12 * ilm + 0.18 * (elmLogp + 8.0 * wc) - 1.8 * oovs + lenBonus - inflatePen
        scored += total to cand.text
        scoredTokens += words.map { it.lowercase(Locale.ROOT) }
    }
    if (scored.isEmpty()) return base.text
    if (scored.size == 1) return scored[0].second

    // Minimum Bayes Risk consensus over surviving candidates (O(K^2 * L), K <= 8 -> < 0.05 ms).
    var maxScore = Double.NEGATIVE_INFINITY
    for ((s, _) in scored) if (s > maxScore) maxScore = s
    val probs = DoubleArray(scored.size)
    var z = 0.0
    for (i in scored.indices) {
        val p = exp((scored[i].first - maxScore) / 2.0)
        probs[i] = p
        z += p
    }
    if (z <= 0.0 || !z.isFinite()) return scored.maxBy { it.first }.second
    for (i in probs.indices) probs[i] /= z

    var bestIdx = 0
    var bestRisk = Double.POSITIVE_INFINITY
    for (i in scored.indices) {
        var risk = 0.0
        val ti = scoredTokens[i]
        for (j in scored.indices) {
            if (i != j) risk += probs[j] * wordEditDistance(scoredTokens[j], ti)
        }
        if (risk < bestRisk - 1e-9 || (kotlin.math.abs(risk - bestRisk) <= 1e-9 && scored[i].first > scored[bestIdx].first)) {
            bestRisk = risk
            bestIdx = i
        }
    }
    return scored[bestIdx].second
}

private fun extractNbestWords(text: String): List<String> {
    val out = ArrayList<String>(16)
    for (m in NBEST_WORD_RE.findAll(text)) out += m.value
    return out
}

private fun isKnownHyphenParts(lower: String, lm: TinyAsrLm, knownTerms: Set<String>): Boolean {
    val parts = lower.split('-').filter(String::isNotEmpty)
    return parts.isNotEmpty() && parts.all { it in knownTerms || it in NBEST_EXTRA_TECH || lm.isKnown(it) }
}

private fun isKnownNbestToken(lower: String, lm: TinyAsrLm, knownTerms: Set<String>): Boolean {
    if (lower in knownTerms || lower in NBEST_EXTRA_TECH || lm.isKnown(lower)) return true
    if ('-' in lower && isKnownHyphenParts(lower, lm, knownTerms)) return true
    return false
}

private fun wordEditDistance(a: List<String>, b: List<String>): Int {
    val m = a.size
    val n = b.size
    if (m == 0) return n
    if (n == 0) return m
    val dp = IntArray(n + 1) { it }
    for (i in 1..m) {
        var prev = dp[0]
        dp[0] = i
        val ai = a[i - 1]
        for (j in 1..n) {
            val cur = dp[j]
            val cost = if (ai == b[j - 1]) 0 else 1
            dp[j] = minOf(dp[j] + 1, dp[j - 1] + 1, prev + cost)
            prev = cur
        }
    }
    return dp[n]
}

/** Decodes the native UTF-8 sentence pieces into non-blank text pieces (resolving N-best candidates when present). */
internal fun tinyAsrPieces(
    parts: Array<ByteArray>,
    isKnownWord: ((String) -> Boolean)? = null,
    knownTerms: Set<String> = emptySet(),
): List<String> = parts.map {
    selectTinyAsrCandidate(it.decodeToString(), isKnownWord, knownTerms)
}.filter { it.isNotBlank() }

internal fun tinyAsrPieces(
    parts: Array<ByteArray>,
    lm: TinyAsrLm?,
    knownTerms: Set<String> = emptySet(),
): List<String> = parts.map {
    selectTinyAsrCandidate(it.decodeToString(), lm, knownTerms)
}.filter { it.isNotBlank() }

/** Joins TinyASR's sentence pieces with the same seam repair used by the pause-segmented engines: a dangling
 * full stop at a split is removed and a capital that only opened a separate piece is lowered, preserving names,
 * acronyms and vocabulary terms. Pure string work; no second model pass. */
internal fun joinTinyAsrPieces(
    parts: Array<ByteArray>,
    options: SpeechOptions,
    isKnownWord: ((String) -> Boolean)? = null,
): String = joinTinyAsrPieces(
    parts = parts,
    options = options,
    lm = isKnownWord?.let { fn -> object : TinyAsrLm { override fun isKnown(word: String) = fn(word) } },
)

internal fun joinTinyAsrPieces(
    parts: Array<ByteArray>,
    options: SpeechOptions,
    lm: TinyAsrLm?,
): String {
    val knownTerms = if (lm == null) emptySet() else buildSet {
        for (term in options.vocabulary + options.recognitionHints) {
            for (m in NBEST_WORD_RE.findAll(term)) add(m.value.lowercase(Locale.ROOT))
        }
    }
    return joinedSegments(tinyAsrPieces(parts, lm, knownTerms).map(::Heard), options).trim()
}

/** Wraps the mmap'd Spanish and English [ly.anoma.hex.typing.TypingModel]s into a [TinyAsrLm] using half-nat
 * bigram/unigram costs (0.0625 per byte + 1.5 backoff) calibrated against Zipformer acoustic + ILM log-probs. */
internal fun typingModelTinyAsrLm(
    es: ly.anoma.hex.typing.TypingModel,
    en: ly.anoma.hex.typing.TypingModel?,
): TinyAsrLm = object : TinyAsrLm {
    private fun modelCost(model: ly.anoma.hex.typing.TypingModel, prev: String?, word: String): Double? {
        val idx = model.index(word)
        if (idx >= 0) {
            if (prev != null) {
                val pIdx = model.index(prev)
                if (pIdx >= 0) {
                    val pCost = model.pairCost(pIdx, idx)
                    if (pCost >= 0.0) return 0.92 + pCost * 0.5
                }
            }
            return 0.92 + model.unigramCost(idx) * 0.5 + 1.5
        }
        if (model.validLiteral(word)) return (model.validCost(word) ?: 13.5) + 1.5
        if ((model.capitals?.percent(word) ?: -1) >= 0 || model.spellings?.of(word) != null) return 14.5
        return null
    }

    override fun isKnown(word: String): Boolean =
        es.index(word) >= 0 || es.known(word) || es.spellings?.of(word) != null ||
            (en != null && (en.index(word) >= 0 || en.known(word) || en.spellings?.of(word) != null))

    override fun bilingualCost(prev: String?, word: String): Double? =
        modelCost(es, prev, word) ?: en?.let { modelCost(it, prev, word) }
}

/** TinyASR's EOU head appends ASCII "..." at EOF when speech stops mid-sentence. Strip only that
 * synthetic suffix so SpokenText applies the user's punctuation style; Unicode '…' from spoken
 * punctuation ("puntos suspensivos") stays untouched. */
internal fun stripTrailingTinyAsrEllipsis(text: String): String =
    if (text.endsWith("...")) text.removeSuffix("...").trimEnd() else text

/** Pure file helpers for TinyASR, kept separate from [TinyAsr] so unit tests and Settings Delete don't load the .so. */
internal object TinyAsrFiles {
    private const val VAD_ASSET = "tinyasr/silero_vad.onnx"
    private const val VAD_FILE = "tinyasr-silero-vad.onnx"

    fun unpackedModelFile(gzFile: File): File = File(gzFile.parentFile, gzFile.name.removeSuffix(".gz"))

    /** Atomically unpacks [source] (.gz) to [target], reusing [target] when it is already up to date. */
    fun unpackGzip(source: File, target: File): File {
        if (target.isFile && target.length() > 0 && target.lastModified() >= source.lastModified()) return target
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        try {
            GZIPInputStream(source.inputStream().buffered()).use { input ->
                FileOutputStream(tmp).use { output ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                    output.fd.sync()
                }
            }
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            return target
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
    }

    /** Unpacks the bundled Silero VAD asset once into noBackupFilesDir. */
    fun ensureVadFile(context: Context): File {
        val target = File(context.noBackupFilesDir, VAD_FILE)
        if (target.isFile && target.length() > 0) return target
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        try {
            context.assets.open(VAD_ASSET).use { input ->
                FileOutputStream(tmp).use { output ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                    output.fd.sync()
                }
            }
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            return target
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
    }

    /** Removes the unpacked `.tzf` copy and any leftover `.tmp` file beside [ModelStore.tinyAsr]. */
    fun deleteUnpacked(context: Context) {
        val unpacked = unpackedModelFile(File(context.noBackupFilesDir, ModelStore.tinyAsr.fileName))
        unpacked.delete()
        File(unpacked.parentFile, "${unpacked.name}.tmp").delete()
    }
}
