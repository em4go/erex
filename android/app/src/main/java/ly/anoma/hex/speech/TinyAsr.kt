package ly.anoma.hex.speech

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.zip.GZIPInputStream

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

/** Selects the highest-scoring hypothesis from a TinyASR piece carrying either plain UTF-8 text or
 * `score\u001Ftext\u001E...` N-best beam candidates. Guarded OOV + coverage rescoring (`oovWeight = 2.0`,
 * `maxDeltaLogp = 4.0`, never truncating below the top-1 word count) turns acoustic beam runner-ups like
 * `egocéntricos`, `GitHub`, `backend`, `sprint`, `benchmark`, `release` into top-1 with zero regressions. */
internal fun selectTinyAsrCandidate(
    rawPiece: String,
    isKnownWord: ((String) -> Boolean)? = null,
    knownTerms: Set<String> = emptySet(),
): String {
    if (NBEST_FIELD_SEP !in rawPiece) return rawPiece
    val parsed = ArrayList<Pair<Double, String>>(8)
    for (entry in rawPiece.split(NBEST_RECORD_SEP)) {
        val sep = entry.indexOf(NBEST_FIELD_SEP)
        if (sep < 0) continue
        val score = entry.substring(0, sep).toDoubleOrNull() ?: continue
        val text = entry.substring(sep + 1).trim()
        if (text.isNotEmpty()) parsed += score to text
    }
    if (parsed.isEmpty()) return ""
    if (parsed.size == 1 || isKnownWord == null) return parsed[0].second

    val (baseScore, baseText) = parsed[0]
    val baseWords = countNbestWords(baseText)
    var bestText = baseText
    var bestScore = Double.NEGATIVE_INFINITY
    for ((acScore, text) in parsed) {
        if (baseScore - acScore > 4.0) continue
        var wordCount = 0
        var oovCount = 0
        for (m in NBEST_WORD_RE.findAll(text)) {
            wordCount++
            val token = m.value
            if (token[0].isDigit()) continue
            val lower = token.lowercase(Locale.ROOT)
            if (isKnownNbestToken(lower, isKnownWord, knownTerms)) continue
            oovCount++
        }
        // Guard against picking a shorter/truncated hypothesis just because it has fewer OOVs.
        if (wordCount < baseWords) continue
        val lenBonus = if (baseWords <= 3 && wordCount >= baseWords + 3) 4.0 else 0.0
        val total = acScore - 2.0 * oovCount + lenBonus
        if (total > bestScore) {
            bestScore = total
            bestText = text
        }
    }
    return bestText
}

private fun countNbestWords(text: String): Int {
    var count = 0
    for (@Suppress("UNUSED_VARIABLE") m in NBEST_WORD_RE.findAll(text)) count++
    return count
}

private fun isKnownNbestToken(lower: String, isKnownWord: (String) -> Boolean, knownTerms: Set<String>): Boolean {
    if (lower in knownTerms || isKnownWord(lower)) return true
    if ('-' in lower) {
        val parts = lower.split('-').filter(String::isNotEmpty)
        if (parts.isNotEmpty() && parts.all { it in knownTerms || isKnownWord(it) }) return true
    }
    return false
}

/** Decodes the native UTF-8 sentence pieces into non-blank text pieces (resolving N-best candidates when present). */
internal fun tinyAsrPieces(
    parts: Array<ByteArray>,
    isKnownWord: ((String) -> Boolean)? = null,
    knownTerms: Set<String> = emptySet(),
): List<String> = parts.map {
    selectTinyAsrCandidate(it.decodeToString(), isKnownWord, knownTerms)
}.filter { it.isNotBlank() }

/** Joins TinyASR's sentence pieces with the same seam repair used by the pause-segmented engines: a dangling
 * full stop at a split is removed and a capital that only opened a separate piece is lowered, preserving names,
 * acronyms and vocabulary terms. Pure string work; no second model pass. */
internal fun joinTinyAsrPieces(
    parts: Array<ByteArray>,
    options: SpeechOptions,
    isKnownWord: ((String) -> Boolean)? = null,
): String {
    val knownTerms = if (isKnownWord == null) emptySet() else buildSet {
        for (term in options.vocabulary + options.recognitionHints) {
            for (m in NBEST_WORD_RE.findAll(term)) add(m.value.lowercase(Locale.ROOT))
        }
    }
    return joinedSegments(tinyAsrPieces(parts, isKnownWord, knownTerms).map(::Heard), options).trim()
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
