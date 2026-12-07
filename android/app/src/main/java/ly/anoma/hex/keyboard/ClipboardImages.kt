package ly.anoma.hex.keyboard

import android.content.ClipDescription
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.AtomicFile
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest

/** On-device storage and MIME helpers for copied images in Clipboard history.
 * Images are kept in `filesDir/clipboard-images/` (shared via FileProvider on commitContent, never backed up because
 * `allowBackup="false"`) and orphaned files are pruned whenever items are evicted, deleted, or cleared. */
internal object ClipboardImages {
    const val DIR = "clipboard-images"
    const val MAX_BYTES = 10 * 1024 * 1024 // 10 MiB per copied image
    const val KEY_PREFIX = "image:"

    private val SUPPORTED = listOf("image/png", "image/jpeg", "image/webp", "image/gif")

    data class Saved(val key: String, val fileName: String, val mimeType: String)

    fun dir(context: Context): File = File(context.applicationContext.filesDir, DIR)

    fun file(context: Context, fileName: String): File = File(dir(context), fileName)

    /** Best supported image MIME type declared by [description], or null if none. */
    fun mimeType(description: ClipDescription): String? {
        for (mime in SUPPORTED) {
            if (description.hasMimeType(mime)) return mime
        }
        for (i in 0 until description.mimeTypeCount) {
            val m = description.getMimeType(i)
            if (m.startsWith("image/", ignoreCase = true) && m != "image/*") return m.lowercase()
        }
        return if (description.hasMimeType("image/*")) "image/png" else null
    }

    /** Whether a target field's [accepted] MIME patterns allow inserting [mimeType]. */
    fun accepts(accepted: Array<out String>?, mimeType: String): Boolean {
        if (accepted.isNullOrEmpty()) return false
        val target = mimeType.lowercase()
        val targetType = target.substringBefore('/')
        return accepted.any { raw ->
            val pattern = raw.trim().lowercase()
            pattern == "*/*" || pattern == target || (pattern.endsWith("/*") && pattern.substringBefore('/') == targetType)
        }
    }

    fun extension(mimeType: String): String = when (mimeType.lowercase()) {
        "image/jpeg", "image/jpg" -> "jpg"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        else -> "png"
    }

    /** Reads [uri] up to [MAX_BYTES], hashes its contents, and writes it atomically into [dir].
     * Returns null if unreadable, empty, not a decodable image, or larger than [MAX_BYTES]. */
    fun saveFromUri(context: Context, uri: Uri, declaredMime: String?): Saved? {
        val resolver = context.applicationContext.contentResolver
        val resolvedMime = resolver.getType(uri)?.takeIf { it.startsWith("image/", ignoreCase = true) && it != "image/*" }
            ?: declaredMime?.takeIf { it.startsWith("image/", ignoreCase = true) }
            ?: return null
        val bytes = readBounded(resolver, uri) ?: return null
        if (bytes.isEmpty()) return null
        // Verify it is actually a decodable image header before storing.
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val mime = bounds.outMimeType?.takeIf { it.startsWith("image/") } ?: resolvedMime.lowercase()
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val hex = digest.take(8).joinToString("") { "%02x".format(it) }
        val fileName = "img-$hex.${extension(mime)}"
        val folder = dir(context).apply { mkdirs() }
        val target = File(folder, fileName)
        if (!target.isFile) {
            val atomic = AtomicFile(target)
            val ok = runCatching {
                val out = atomic.startWrite()
                try {
                    out.write(bytes)
                    atomic.finishWrite(out)
                    true
                } catch (t: Throwable) {
                    atomic.failWrite(out)
                    false
                }
            }.getOrDefault(false)
            if (!ok) return null
        }
        return Saved(key = "$KEY_PREFIX$hex", fileName = fileName, mimeType = mime)
    }

    private fun readBounded(resolver: android.content.ContentResolver, uri: Uri): ByteArray? = runCatching {
        resolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                total += n
                if (total > MAX_BYTES) return null
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
    }.getOrNull()

    /** Decodes a downsampled thumbnail so the clipboard list stays light on RAM. */
    fun decodeThumbnail(file: File, maxWidth: Int, maxHeight: Int): Bitmap? {
        if (!file.isFile) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return null
        var sample = 1
        while (w / (sample * 2) >= maxWidth && h / (sample * 2) >= maxHeight) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return runCatching { BitmapFactory.decodeFile(file.absolutePath, opts) }.getOrNull()
    }

    /** Deletes any cached image files no longer referenced by [keepFiles]. */
    fun prune(context: Context, keepFiles: Set<String>) {
        val folder = dir(context)
        val files = folder.listFiles() ?: return
        for (f in files) {
            if (f.name !in keepFiles) runCatching { f.delete() }
        }
    }

    /** Deletes all cached clipboard images. */
    fun deleteAll(context: Context) {
        val folder = dir(context)
        folder.listFiles()?.forEach { runCatching { it.delete() } }
    }
}
