package ly.anoma.hex.backup

import android.content.Context
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import ly.anoma.hex.BuildConfig
import ly.anoma.hex.typing.AdaptiveTouchStore
import ly.anoma.hex.typing.PersonalLanguageStore
import ly.anoma.hex.usage.Usage

/** One-file backup of everything Erex keeps on this phone that a reinstall would otherwise lose:
 * every setting, the learned phrases, your words, remembered details, blocked suggestions and the
 * local-usage counters. The clipboard (history and images) is deliberately not in it: it is transient
 * and was never backed up by design. The person picks where the file goes (and later, where it comes
 * from) through the system file picker, so it survives an uninstall when kept outside the app.
 *
 * Format v1 (a zip): `manifest.txt`, one `prefs/<name>.txt` per allowlisted preferences file and the
 * allowlisted data files under `files/`. Import validates the manifest and every entry name before
 * applying anything, and replaces (never merges) each stored file. */
internal object ErexBackup {
    private const val FORMAT = "ErexBackup1"
    private const val MAX_ENTRY_BYTES = 16L * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 64L * 1024 * 1024

    /** Preferences files worth carrying over, by the names the app already stores them under. */
    private val PREFS = listOf(
        "typing", "speech", "setup", "adaptiveTouch", "personalLanguage", "bilingualConfidence",
        "modelChoice", "models", "blockedSuggestions", "remembered_emails", "feedback",
        "emoji_kitchen_recent", "kaomoji_recent", "androidx.emoji2.emojipicker.preferences",
    )

    /** Data files under filesDir carried verbatim, plus the usage examples directory. */
    private val FILES = listOf("imported-words.txt", "usage/summary.bin", "personal-language.bin")
    private const val EXAMPLES_DIR = "usage/examples"
    private val SAFE_NAME = Regex("[A-Za-z0-9._-]+")

    /** True when [name] is an entry an Erex backup may carry (used to bound what import writes). */
    internal fun allowedEntry(name: String): Boolean = when {
        name == "manifest.txt" -> true
        name.startsWith("prefs/") && name.endsWith(".txt") ->
            name.removePrefix("prefs/").removeSuffix(".txt") in PREFS
        name.startsWith("files/usage/examples/") ->
            name.removePrefix("files/usage/examples/").let { it !in listOf("", ".", "..") && SAFE_NAME.matches(it) }
        else -> name.removePrefix("files/") in FILES
    }

    fun export(context: Context, out: OutputStream) {
        flush(context)
        val app = context.applicationContext
        ZipOutputStream(BufferedOutputStream(out)).use { zip ->
            entry(zip, "manifest.txt", manifest().toByteArray(Charsets.UTF_8))
            for (name in PREFS) {
                val all = app.getSharedPreferences(name, Context.MODE_PRIVATE).all
                entry(zip, "prefs/$name.txt", encodePrefs(all))
            }
            for (rel in FILES) {
                val file = File(app.filesDir, rel)
                if (file.isFile) entry(zip, "files/$rel", file.readBytes())
            }
            val examples = File(app.filesDir, EXAMPLES_DIR)
            examples.listFiles()?.filter { it.isFile && SAFE_NAME.matches(it.name) }?.forEach { file ->
                entry(zip, "files/$EXAMPLES_DIR/${file.name}", file.readBytes())
            }
        }
    }

    /** Applies the backup in [input]: preferences are replaced wholesale (and committed before this
     * returns), data files land via a temp file and rename. Returns how many preferences files were
     * applied. Throws [IOException] on anything that is not a well-formed Erex backup. */
    fun import(context: Context, input: InputStream): Int {
        val entries = LinkedHashMap<String, ByteArray>()
        var total = 0L
        ZipInputStream(input).use { zip ->
            var next = zip.nextEntry
            while (next != null) {
                val name = next.name
                if (!name.endsWith("/")) {
                    if (!allowedEntry(name)) throw IOException("Unexpected entry in backup: $name")
                    val bytes = zip.readBytesCapped(MAX_ENTRY_BYTES)
                    total += bytes.size
                    if (total > MAX_TOTAL_BYTES) throw IOException("Backup is too large")
                    entries[name] = bytes
                }
                next = zip.nextEntry
            }
        }
        val manifest = entries["manifest.txt"]?.toString(Charsets.UTF_8)
            ?.lineSequence()?.mapNotNull { line ->
                val at = line.indexOf('=')
                if (at <= 0) null else line.substring(0, at) to line.substring(at + 1)
            }?.toMap()
        if (manifest?.get("format") != FORMAT) throw IOException("Not an Erex backup")

        val app = context.applicationContext
        var applied = 0
        for (name in PREFS) {
            val bytes = entries["prefs/$name.txt"] ?: continue
            val editor = app.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear()
            for ((key, value) in decodePrefs(bytes)) when (value) {
                is String -> editor.putString(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Float -> editor.putFloat(key, value)
                is Boolean -> editor.putBoolean(key, value)
                is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
            }
            if (!editor.commit()) throw IOException("Could not write preferences $name")
            applied++
        }
        for (rel in FILES) {
            val bytes = entries["files/$rel"] ?: continue
            writeAtomic(File(app.filesDir, rel), bytes)
        }
        val prefix = "files/$EXAMPLES_DIR/"
        for ((name, bytes) in entries) {
            if (name.startsWith(prefix)) writeAtomic(File(File(app.filesDir, EXAMPLES_DIR), name.removePrefix(prefix)), bytes)
        }
        return applied
    }

    /** Best-effort flush of the stores that save on a timer, so the export reads their latest state
     * instead of whatever reached disk last. Never fails the export. */
    private fun flush(context: Context) {
        runCatching { PersonalLanguageStore.get(context).save() }
        runCatching { AdaptiveTouchStore.get(context).save() }
        runCatching { Usage.flush() }
    }

    private fun manifest(): String = buildString {
        append("format=").append(FORMAT).append('\n')
        append("created=").append(System.currentTimeMillis()).append('\n')
        append("versionName=").append(BuildConfig.VERSION_NAME).append('\n')
        append("versionCode=").append(BuildConfig.VERSION_CODE).append('\n')
    }

    private fun entry(zip: ZipOutputStream, name: String, bytes: ByteArray) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(bytes)
        zip.closeEntry()
    }

    private fun writeAtomic(target: File, bytes: ByteArray) {
        val parent = target.parentFile ?: throw IOException("Bad backup path: ${target.path}")
        parent.mkdirs()
        val temp = File(parent, target.name + ".import-tmp")
        try {
            temp.writeBytes(bytes)
            if (!temp.renameTo(target)) {
                target.writeBytes(bytes)
                temp.delete()
            }
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    private fun InputStream.readBytesCapped(cap: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var remaining = cap
        while (true) {
            val read = read(buffer)
            if (read < 0) break
            remaining -= read
            if (remaining < 0) throw IOException("Backup entry is too large")
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    // One preferences file: one line per entry, base64(key) TAB type TAB payload. Types: S string,
    // I int, L long, F float (raw bits), B boolean, SS string set ("count:item,item", items base64).
    internal fun encodePrefs(all: Map<String, Any?>): ByteArray {
        val encoder = Base64.getEncoder()
        val lines = ArrayList<String>(all.size)
        for ((key, value) in all) {
            val k = encoder.encodeToString(key.toByteArray(Charsets.UTF_8))
            when (value) {
                is String -> lines.add("$k\tS\t${encoder.encodeToString(value.toByteArray(Charsets.UTF_8))}")
                is Int -> lines.add("$k\tI\t$value")
                is Long -> lines.add("$k\tL\t$value")
                is Float -> lines.add("$k\tF\t${java.lang.Float.floatToRawIntBits(value)}")
                is Boolean -> lines.add("$k\tB\t${if (value) 1 else 0}")
                is Set<*> -> {
                    val items = value.filterIsInstance<String>()
                    lines.add("$k\tSS\t${items.size}:" + items.joinToString(",") { encoder.encodeToString(it.toByteArray(Charsets.UTF_8)) })
                }
                else -> Unit // SharedPreferences holds no other types; skip rather than corrupt.
            }
        }
        return lines.joinToString("\n").toByteArray(Charsets.UTF_8)
    }

    internal fun decodePrefs(bytes: ByteArray): Map<String, Any> {
        if (bytes.isEmpty()) return emptyMap()
        val decoder = Base64.getDecoder()
        fun dec(text: String): String = String(decoder.decode(text), Charsets.UTF_8)
        val out = LinkedHashMap<String, Any>()
        for (line in bytes.toString(Charsets.UTF_8).lineSequence()) {
            if (line.isEmpty()) continue
            val parts = line.split('\t')
            if (parts.size != 3) continue
            val key = runCatching { dec(parts[0]) }.getOrNull() ?: continue
            val value: Any? = when (parts[1]) {
                "S" -> runCatching { dec(parts[2]) }.getOrNull()
                "I" -> parts[2].toIntOrNull()
                "L" -> parts[2].toLongOrNull()
                "F" -> parts[2].toIntOrNull()?.let(java.lang.Float::intBitsToFloat)
                "B" -> if (parts[2] == "1") true else if (parts[2] == "0") false else null
                "SS" -> {
                    val at = parts[2].indexOf(':')
                    val count = if (at > 0) parts[2].substring(0, at).toIntOrNull() else null
                    if (count == null) null else if (count == 0) emptySet<String>()
                    else parts[2].substring(at + 1).split(',').take(count).mapNotNull { runCatching { dec(it) }.getOrNull() }.toSet()
                }
                else -> null
            }
            if (value != null) out[key] = value
        }
        return out
    }
}
