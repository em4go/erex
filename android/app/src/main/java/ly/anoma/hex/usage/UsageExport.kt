package ly.anoma.hex.usage

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.FileProvider
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread
import ly.anoma.hex.BuildConfig
import org.json.JSONObject

/** Builds the shareable bundle: counters, the text summary, the chosen examples and the phone's build facts. It
 * lives in the cache and leaves through the system share sheet only when the person taps Share. */
internal object UsageExport {
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm", Locale.ROOT)

    /** Builds the ZIP in the background and opens the share sheet, reporting `true` once it was offered. */
    fun share(context: Context, days: Int, result: (Boolean) -> Unit = {}) {
        thread(name = "hex-usage-export") {
            val file = runCatching { build(context, days) }.getOrNull()
            main.post {
                if (file == null) { result(false); return@post }
                val ok = runCatching { send(context, file) }.isSuccess
                result(ok)
            }
        }
    }

    fun build(context: Context, days: Int): File {
        val report = Usage.report(context, days)
        val folder = File(context.cacheDir, "usage-out").apply { mkdirs() }
        clean(folder)
        val part = File(folder, "erex-usage.zip.part")
        val target = File(folder, "erex-usage-" + LocalDateTime.now().format(stamp) + ".zip")
        ZipOutputStream(BufferedOutputStream(FileOutputStream(part))).use { zip ->
            entry(zip, "summary.json", report.json().toString(2).toByteArray(Charsets.UTF_8))
            entry(zip, "summary.txt", report.text().toByteArray(Charsets.UTF_8))
            entry(zip, "meta.json", meta(context).toString(2).toByteArray(Charsets.UTF_8))
            entry(zip, "README.txt", readme().toByteArray(Charsets.UTF_8))
            val today = LocalDate.now().toEpochDay()
            for (file in UsageExamples.files(File(context.filesDir, "usage/examples"), days, today)) {
                entry(zip, "examples/" + file.name, file.readBytes())
            }
        }
        if (!part.renameTo(target)) { target.delete(); if (!part.renameTo(target)) throw java.io.IOException() }
        return target
    }

    private fun send(context: Context, file: File) {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".usage", file)
        val send = Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(null, uri)
        val chooser = Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or
            Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(chooser)
    }

    private fun entry(zip: ZipOutputStream, name: String, bytes: ByteArray) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(bytes)
        zip.closeEntry()
    }

    private fun clean(folder: File) {
        val before = System.currentTimeMillis() - 86_400_000L
        folder.listFiles()?.forEach { if (it.lastModified() < before) it.delete() }
    }

    private fun meta(context: Context) = JSONObject()
        .put("app", "Erex")
        .put("package", context.packageName)
        .put("version", BuildConfig.VERSION_NAME)
        .put("versionCode", BuildConfig.VERSION_CODE)
        .put("buildType", BuildConfig.BUILD_TYPE)
        .put("manufacturer", Build.MANUFACTURER)
        .put("model", Build.MODEL)
        .put("android", Build.VERSION.RELEASE)
        .put("sdk", Build.VERSION.SDK_INT)
        .put("locale", Locale.getDefault().toLanguageTag())
        .put("exportedAt", LocalDateTime.now().toString())

    private fun readme() = """
        Erex local usage export
        =======================

        This folder was made on the phone by Erex's Labs > Local usage. It was not uploaded anywhere.

        summary.json   Counters and rates for the chosen period. Numbers only, no text.
        summary.txt    The same summary as plain text.
        examples/      One .ndjson file per day. Each line is one decision the keyboard made: a correction, a
                       pick from the suggestion strip, a swipe, or the outcome of one of those. Only present if
                       "Save examples" was on.
        meta.json      Build, phone model, Android version and language. No identifiers.

        Example fields
        --------------
        e   event: session, pick, fix, fix_end, swipe, swipe_end, path
        d   day (epoch day)
        s   random session id, new every time the keyboard opens (no install id, no user id)
        n   sequence number inside the session, for ordering
        f   field kind: Text, Email, Url or Other. Password and private fields are never recorded.
        l   typing language code
        y   keyboard layout code
        g   settings bit mask; summary.json names the switches that were on
        t   typed text, c corrected text, p picked text, o shown or readings, b previous word
        i   fix or swipe id, used by fix_end and swipe_end
        r   rank or alternative position
        m   decode time in milliseconds
        path records hold "p" as x,y,t;x,y,t in key pitches and milliseconds, and "n" as the point count.
        Only swipes that ended in another reading, were deleted or read nothing keep their path.

        No dictated text, audio, app names or window titles are kept. A plain text example can contain a word that
        looks like a URL; URL and email fields keep no examples. Password fields, Incognito and fields that ask
        Android not to learn from them record nothing at all.
    """.trimIndent()
}
