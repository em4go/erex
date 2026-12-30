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
import java.io.OutputStream
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread
import ly.anoma.hex.BuildConfig
import org.json.JSONArray
import org.json.JSONObject

/** Builds the shareable bundle: counters, the text summary, the chosen examples and the phone's build facts. It
 * lives in the cache and leaves through the system share sheet only when the person taps Share. */
internal object UsageExport {
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm", Locale.ROOT)
    private val csvColumns = listOf(
        "schema", "event", "day", "session", "seq", "field", "language", "layout", "settingsMask", "appVersion",
        "id", "kind", "rank", "typed", "corrected", "picked", "category", "shown", "readings", "chosen", "decodeMs",
        "outcome", "previous", "points", "path",
    )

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

    /** The ids present in the selected examples, so outcomes without their fix/swipe are not exported. */
    private class ExampleKeys(val fixes: Set<Pair<String, Long>>, val swipes: Set<Pair<String, Long>>)

    fun build(context: Context, days: Int): File {
        val report = Usage.report(context, days)
        val files = Usage.examplesFiles(context, days)
        val keys = collectKeys(files)
        val folder = File(context.cacheDir, "usage-out").apply { mkdirs() }
        clean(folder)
        val part = File(folder, "erex-usage.zip.part")
        val target = File(folder, "erex-usage-" + LocalDateTime.now().format(stamp) + ".zip")
        ZipOutputStream(BufferedOutputStream(FileOutputStream(part))).use { zip ->
            entry(zip, "summary.json", report.json().toString(2).toByteArray(Charsets.UTF_8))
            entry(zip, "summary.txt", report.text().toByteArray(Charsets.UTF_8))
            entry(zip, "meta.json", meta(context).toString(2).toByteArray(Charsets.UTF_8))
            entry(zip, "README.txt", readme().toByteArray(Charsets.UTF_8))
            entry(zip, "examples.csv") { out -> writeCsv(out, files, keys) }
            for (file in files) {
                entry(zip, "examples/" + file.name) { out -> writeNormalised(out, file, keys) }
            }
        }
        if (!part.renameTo(target)) { target.delete(); if (!part.renameTo(target)) throw java.io.IOException() }
        return target
    }

    private fun collectKeys(files: List<File>): ExampleKeys {
        val fixes = HashSet<Pair<String, Long>>()
        val swipes = HashSet<Pair<String, Long>>()
        forEachRecord(files) { obj ->
            if (obj.optString("event") != "fix" && obj.optString("event") != "swipe") return@forEachRecord
            val key = obj.optString("session") to obj.optLong("id")
            if (obj.optString("event") == "fix") fixes.add(key) else swipes.add(key)
        }
        return ExampleKeys(fixes, swipes)
    }

    /** Outcome and path records must join a fix/swipe that is in the same export; legacy exports could be split. */
    private fun keep(obj: JSONObject, keys: ExampleKeys): Boolean {
        val key = obj.optString("session") to obj.optLong("id")
        return when (obj.optString("event")) {
            "fix_end" -> key in keys.fixes
            "swipe_end", "path" -> key in keys.swipes
            else -> true
        }
    }

    private fun forEachRecord(files: List<File>, action: (JSONObject) -> Unit) {
        for (file in files) {
            file.bufferedReader().useLines { lines ->
                for (line in lines) normaliseExampleLine(line)?.let(action)
            }
        }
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

    private fun entry(zip: ZipOutputStream, name: String, write: (OutputStream) -> Unit) {
        zip.putNextEntry(ZipEntry(name))
        write(zip)
        zip.closeEntry()
    }

    private fun writeNormalised(out: OutputStream, file: File, keys: ExampleKeys) {
        file.bufferedReader().useLines { lines ->
            for (line in lines) {
                val record = normaliseExampleLine(line) ?: continue
                if (!keep(record, keys)) continue
                out.write(record.toString().toByteArray(Charsets.UTF_8))
                out.write('\n'.code)
            }
        }
    }

    private fun writeCsv(out: OutputStream, files: List<File>, keys: ExampleKeys) {
        out.write((csvColumns.joinToString(",") + "\n").toByteArray(Charsets.UTF_8))
        forEachRecord(files) { record ->
            if (!keep(record, keys)) return@forEachRecord
            val row = csvColumns.joinToString(",") { csv(record.opt(it)) }
            out.write((row + "\n").toByteArray(Charsets.UTF_8))
        }
    }

    private fun csv(value: Any?): String {
        val text = when (value) {
            null, JSONObject.NULL -> ""
            is JSONArray -> value.toString()
            else -> value.toString()
        }
        return if (text.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
            "\"" + text.replace("\"", "\"\"") + "\""
        } else text
    }

    /** New records are already schema 2; legacy v1 lines are upgraded on export so the bundle has one schema. */
    internal fun normaliseExampleLine(line: String): JSONObject? {
        val obj = runCatching { JSONObject(line) }.getOrNull() ?: return null
        if (obj.optInt("schema", 1) >= USAGE_EXAMPLES_SCHEMA) return obj
        val event = obj.optString("e")
        if (event.isEmpty()) return null
        val base = JSONObject().put("schema", USAGE_EXAMPLES_SCHEMA).put("event", event)
            .put("day", LocalDate.ofEpochDay(obj.optLong("d")).toString())
            .put("session", obj.optString("s"))
        if (event != "path") base.put("seq", obj.optLong("n"))
        fun previous(target: JSONObject) {
            val p = obj.optString("b")
            if (p.isNotEmpty()) target.put("previous", p)
        }
        return when (event) {
            "session" -> base.put("field", obj.optString("f")).put("language", obj.optString("l"))
                .put("layout", obj.optString("y")).put("settingsMask", obj.optLong("g"))
                .put("appVersion", obj.optString("v"))
            "pick" -> base.put("kind", obj.optString("k")).put("rank", obj.optInt("r"))
                .put("shown", obj.optJSONArray("o") ?: JSONArray()).put("typed", obj.optString("t"))
                .put("picked", obj.optString("p")).put("language", obj.optString("l"))
                .put("field", obj.optString("f")).also(::previous)
            "fix" -> base.put("id", obj.optLong("i")).put("typed", obj.optString("t"))
                .put("corrected", obj.optString("c")).put("category", obj.optString("g"))
                .put("language", obj.optString("l")).put("field", obj.optString("f")).also(::previous)
            "fix_end" -> base.put("id", obj.optLong("i")).put("outcome", obj.optString("o"))
            "swipe" -> base.put("id", obj.optLong("i"))
                .put("readings", obj.optJSONArray("o") ?: JSONArray()).put("chosen", obj.optString("c"))
                .put("decodeMs", obj.optLong("m")).put("language", obj.optString("l"))
                .put("field", obj.optString("f")).also(::previous)
            "swipe_end" -> base.put("id", obj.optLong("i")).put("outcome", obj.optString("o"))
                .put("rank", obj.optInt("r"))
            "path" -> base.put("id", obj.optLong("i")).put("points", obj.optInt("n"))
                .put("path", obj.optString("p"))
            else -> null
        }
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
        Erex local usage export (schema 2)
        ==================================

        This folder was made on the phone by Erex's Labs > Local usage. It was not uploaded anywhere.

        summary.json     Counters, rates and outcomes for the chosen period. No text.
        summary.txt      The same summary as plain text.
        examples/*.ndjson One .ndjson file per day, schema 2, one JSON object per line.
        examples.csv     The same events flattened to a CSV table for spreadsheets.
        meta.json        Build, phone model, Android version and language. No identifiers.
        README.txt       This file.

        Schema 2
        --------
        Every NDJSON object starts with:
          schema      2
          event       session, pick, fix, fix_end, swipe, swipe_end or path
          day         ISO date, YYYY-MM-DD
          session     random id for one field/editor session (new every time the keyboard opens a field)
          seq         event sequence number in the running app process; resets after a restart
        (Legacy schema 1 records are upgraded to schema 2 when exported; old path records lost their seq
        because schema 1 stored the point count under n, but keep their points and path.)

        session:
          field, language, layout, settingsMask, appVersion
        pick:
          kind (Typed, Fix, Word, Next, Emoji, Unknown), rank (1-based strip slot or 0), shown (array),
          typed, picked, language, field, previous (optional)
        fix:
          id, typed, corrected, category (Accent, Case, Apostrophe, Space, Transposition, ExtraLetter,
          MissingLetter, Substitution, Multiple, Other), language, field, previous (optional)
        fix_end:
          id, outcome (Kept, UndoneDelete, UndoneTool, Abandoned)
        swipe:
          id, readings (array, best first), chosen, decodeMs, language, field, previous (optional)
        swipe_end:
          id, outcome (Kept, Alternative, Deleted, Abandoned, NoReading, Cancelled), rank (1-based alternative
          slot tapped, or 0)
        path:
          id, points (number of points), path ("x,y,t;x,y,t" in key pitches and milliseconds from the first
          point). Only failed swipes (Alternative/Deleted/NoReading) keep a path.

        Pairing
        -------
        fix/fix_end and swipe/swipe_end pair by (session, id). A fix_end or swipe_end is only written when its
        corresponding fix/swipe record was written; non-Text fields keep no examples. Session metadata is
        written once for every session while examples are on. Events and their outcome stay in the session
        and day where the fix or swipe happened. On export, legacy fix_end/swipe_end/path records whose
        fix/swipe is not among the selected days are dropped, so the bundle is self-contained.

        Summary denominators
        --------------------
        - totals.words is words typed and ended by the keyboard; totals.wordsWritten also includes swiped
          words (swipesCommitted) and picked words (picks). pickRate and fixPer100Words use wordsWritten;
          fixPer100TypedWords uses words.
        - Swipe outcome rates use settled swipes (Kept + Alternative + Deleted + Abandoned); noReading uses
          swipesStarted; totals.swipesOpen counts committed swipes still waiting for an outcome.
        - Fix categories are percentages of fixes (not of settled fixes).
        - Dictation outcome rates use settled dictations; dictationUnsettled = dictations - settled.
          dictationEditedRate means Edited + Rewritten + Redictated; dictationEditedOnlyRate means Edited only.
        - settings lists every switch enabled at any point during the period (settingsScope =
          anyEnabledInPeriod), not necessarily at the same time; per-session masks are in session records.
        - Latency percentiles are upper bounds of histogram buckets, not exact samples.
        - examples.dropped and examples.pathsDropped count dropped records and paths separately.
        - summary.json, summary.txt and meta.json are produced by the current app; examples store the appVersion
          of the build that wrote each session.

        Privacy
        -------
        No dictated text, audio, app names, window titles, password-field text or incognito text is kept.
        A plain-text example can contain a word that looks like a URL; URL and email fields keep no word
        examples (session metadata may still record field Url/Email). Password fields, Incognito and fields
        that ask Android not to learn from them record nothing at all.
    """.trimIndent()
}
