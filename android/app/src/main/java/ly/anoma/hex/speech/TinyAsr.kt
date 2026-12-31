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
 * available and the utterance has >= 3 words, combines `ac - 0.12 * ilm + 0.18 * (elm + 8.0 * wc) - 1.8 * oov`
 * (with anti-inflation guard, coverage rescue, and compound-join allowlist) followed by Minimum Bayes Risk (MBR)
 * word-edit-distance consensus (`tau = 2.0`). When a warm [ly.anoma.hex.typing.NeuralLanguageModel] is provided,
 * runs an extra single-word tie-breaker (`OOV->IV` and bidirectional `IV->IV`) over close runner-ups.
 * For short 1-2 word utterances or predicate-only callers, runs guarded OOV + coverage rescoring with
 * anti-inflation protection (preventing 1 OOV from splitting into 2 IV words). */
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
    neuralLm: ly.anoma.hex.typing.NeuralLanguageModel? = null,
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

    val selectedText = if (!useIlmeMbr) {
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
        bestText
    } else {
        // Exact Mean-Encoder ILME (alpha = 0.12) + Bilingual Bigram ELM (beta = 0.18, wb = 8.0) + MBR (tau = 2.0).
        // Guard: an OOV candidate can never beat top-1 when it has >= top-1 OOVs (prevents BPE-fertility inflation
        // like "aliaciones" -> "saliaciones" receiving a larger -alpha * ilm bonus solely from extra subword pieces).
        var baseOovs = 0
        for (tok in baseWords) {
            if (!tok[0].isDigit() && !isKnownNbestToken(tok.lowercase(Locale.ROOT), lm, knownTerms)) baseOovs++
        }
        val baseJoined = baseWords.joinToString("") { it.lowercase(Locale.ROOT) }
        val scored = ArrayList<Pair<Double, String>>(parsed.size)
        val scoredTokens = ArrayList<List<String>>(parsed.size)
        for ((idx, cand) in parsed.withIndex()) {
            if (base.score - cand.score > 4.5) continue
            val words = extractNbestWords(cand.text)
            val wc = words.size
            val lowerWords = words.map { it.lowercase(Locale.ROOT) }
            val isCompoundJoin = wc == baseCount - 1 && lowerWords.joinToString("") == baseJoined
            if (wc < baseCount && !isCompoundJoin) continue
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
            if (isCompoundJoin && oovs > baseOovs) continue
            val lenBonus = if (baseCount <= 3 && wc >= baseCount + 3) 4.0 else 0.0
            // If runner-up still has OOVs and didn't reduce OOV count (nor rescue coverage), keep acoustic score only.
            if (idx > 0 && oovs > 0 && oovs >= baseOovs && lenBonus == 0.0) continue
            val ilm = cand.ilm ?: 0.0
            val inflatePen = if (lenBonus == 0.0 && wc > baseCount) 1.5 * (wc - baseCount) else 0.0
            val total = cand.score - 0.12 * ilm + 0.18 * (elmLogp + 8.0 * wc) - 1.8 * oovs + lenBonus - inflatePen
            scored += total to cand.text
            scoredTokens += lowerWords
        }
        if (scored.isEmpty()) base.text
        else if (scored.size == 1) scored[0].second
        else {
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
            if (z <= 0.0 || !z.isFinite()) scored.maxBy { it.first }.second
            else {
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
                scored[bestIdx].second
            }
        }
    }

    if (neuralLm == null || parsed.size < 2) return selectedText
    return neuralTieBreak(
        selectedText = selectedText,
        parsedTexts = parsed.map { it.text to it.score },
        knownTerms = knownTerms,
        neuralLm = neuralLm,
    )
}

/** Single-word neural tie-breaker over close runner-ups using the warm Faro NWP ES LSTM.
 * Rule A (`OOV -> IV`): rescues words missing from `es.nwp.bin` (`len >= 4`, `dac <= 2.2`, `lp1 > -11.5`,
 * never overriding `knownTerms` or `NBEST_EXTRA_TECH`).
 * Rule B (`IV -> IV`): bidirectional `scoreReplacements` (`0.6 * (dcur + dnxt) - dac > 2.0`). */
private fun neuralTieBreak(
    selectedText: String,
    parsedTexts: List<Pair<String, Double>>,
    knownTerms: Set<String>,
    neuralLm: ly.anoma.hex.typing.NeuralLanguageModel,
): String {
    val selWords = extractNbestWords(selectedText)
    if (selWords.isEmpty()) return selectedText
    val baseLp = parsedTexts.firstOrNull { it.first == selectedText }?.second ?: parsedTexts[0].second
    data class DiffCand(val text: String, val w1Lower: String, val dac: Double)
    val byPos = LinkedHashMap<Int, ArrayList<DiffCand>>()
    for ((candText, candLp) in parsedTexts) {
        if (candText == selectedText) continue
        val dac = baseLp - candLp
        if (dac < -0.5 || dac > 2.5) continue
        val cWords = extractNbestWords(candText)
        if (cWords.size != selWords.size) continue
        var diffIdx = -1
        var multi = false
        for (k in selWords.indices) {
            if (!selWords[k].equals(cWords[k], ignoreCase = true)) {
                if (diffIdx >= 0) { multi = true; break }
                diffIdx = k
            }
        }
        if (multi || diffIdx < 0) continue
        val w0 = selWords[diffIdx]
        val w1 = cWords[diffIdx]
        if (w0[0].isDigit() || w1[0].isDigit()) continue
        if ('-' in w0 || '\'' in w0 || '\u2019' in w0 || '/' in w0) continue
        byPos.getOrPut(diffIdx) { ArrayList(2) } += DiffCand(candText, w1.lowercase(Locale.ROOT), dac)
    }
    if (byPos.isEmpty()) return selectedText

    var bestText = selectedText
    var bestGain = Double.NEGATIVE_INFINITY
    for ((di, candsAtDi) in byPos) {
        val w0Lower = selWords[di].lowercase(Locale.ROOT)
        val ctx = selWords.subList(maxOf(0, di - 20), di).map { it.lowercase(Locale.ROOT) }
        val nextLower = selWords.getOrNull(di + 1)?.lowercase(Locale.ROOT).orEmpty()
        val words = ArrayList<String>(candsAtDi.size + 1)
        words += w0Lower
        for (c in candsAtDi) words += c.w1Lower
        val n = words.size
        val scores = if (nextLower.isNotEmpty()) {
            neuralLm.scoreReplacements(ctx, words, nextLower)
        } else {
            neuralLm.scoreWords(ctx, words)
        }
        if (scores.size < n) continue
        val lp0 = scores[0]
        val lpNext0 = if (scores.size >= n * 2) scores[n] else Float.NaN
        for (i in candsAtDi.indices) {
            val c = candsAtDi[i]
            val lp1 = scores[i + 1]
            if (!lp1.isFinite()) continue
            val lpNext1 = if (scores.size >= n * 2) scores[n + i + 1] else Float.NaN
            val gain = when {
                // Rule A: OOV -> IV in Faro NWP ES (preserves knownTerms & curated tech words).
                !lp0.isFinite() -> {
                    if (w0Lower.length >= 4 && c.dac <= 2.2 && lp1 > -11.5f &&
                        w0Lower !in knownTerms && w0Lower !in NBEST_EXTRA_TECH) {
                        (lp1.toDouble() + 11.5) - 0.5 * c.dac
                    } else Double.NEGATIVE_INFINITY
                }
                // Rule B: bidirectional IV -> IV tie-breaker.
                c.dac in 0.0..2.5 -> {
                    val dcur = (lp1 - lp0).toDouble()
                    val dnxt = if (lpNext0.isFinite() && lpNext1.isFinite()) (lpNext1 - lpNext0).toDouble() else 0.0
                    val g = 0.6 * (dcur + dnxt) - c.dac
                    if (g > 2.0) g else Double.NEGATIVE_INFINITY
                }
                else -> Double.NEGATIVE_INFINITY
            }
            if (gain > bestGain && gain.isFinite()) {
                bestGain = gain
                bestText = c.text
            }
        }
    }
    return bestText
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
    neuralLm: ly.anoma.hex.typing.NeuralLanguageModel? = null,
): List<String> = parts.map {
    selectTinyAsrCandidate(it.decodeToString(), lm, knownTerms, neuralLm)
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
    neuralLm: ly.anoma.hex.typing.NeuralLanguageModel? = null,
): String {
    val knownTerms = if (lm == null) emptySet() else buildSet {
        for (term in options.vocabulary + options.recognitionHints) {
            for (m in NBEST_WORD_RE.findAll(term)) add(m.value.lowercase(Locale.ROOT))
        }
    }
    return joinedSegments(tinyAsrPieces(parts, lm, knownTerms, neuralLm).map(::Heard), options).trim()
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
