package ly.anoma.hex.speech

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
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

/** Decodes the native UTF-8 sentence pieces into non-blank text pieces. */
internal fun tinyAsrPieces(parts: Array<ByteArray>): List<String> =
    parts.map { it.decodeToString() }.filter { it.isNotBlank() }

/** Joins TinyASR's sentence pieces with the same seam repair used by the pause-segmented engines: a dangling
 * full stop at a split is removed and a capital that only opened a separate piece is lowered, preserving names,
 * acronyms and vocabulary terms. Pure string work; no second model pass. */
internal fun joinTinyAsrPieces(parts: Array<ByteArray>, options: SpeechOptions): String =
    joinedSegments(tinyAsrPieces(parts).map(::Heard), options).trim()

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
