package ly.anoma.hex.usage

import android.os.Handler
import android.os.Looper
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.util.Locale
import kotlin.concurrent.thread
import ly.anoma.hex.Action
import ly.anoma.hex.Card
import ly.anoma.hex.Entry
import ly.anoma.hex.Label
import ly.anoma.hex.R
import ly.anoma.hex.Rule
import ly.anoma.hex.Toggle
import ly.anoma.hex.inter
import ly.anoma.hex.typing.TypingPreferences
import org.json.JSONObject

/** Labs | Local usage: the switches, the period's numbers, the recent examples and the share and delete actions.
 * The page never writes anything until a switch is turned on, and deleting always asks first. */
@Composable
internal fun UsagePage(typing: TypingPreferences) {
    val context = LocalContext.current
    val study = typing.usageStudy
    val examples = typing.usageExamples
    val paths = typing.usageSwipePaths
    var days by rememberSaveable { mutableIntStateOf(30) }
    var refresh by remember { mutableIntStateOf(0) }
    var report by remember { mutableStateOf<UsageReport?>(null) }
    var loading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var confirmingDelete by remember { mutableStateOf(false) }
    var confirmingExamples by remember { mutableStateOf(false) }
    var confirmingShare by remember { mutableStateOf(false) }
    var shareFailed by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<List<String>?>(null) }
    var previewLoading by remember { mutableStateOf(false) }
    val main = remember { Handler(Looper.getMainLooper()) }

    LaunchedEffect(refresh, days) {
        loading = true; failed = false; preview = null
        thread(name = "hex-usage-report") {
            val next = runCatching { Usage.report(context, days) }.getOrNull()
            main.post { report = next; failed = next == null; loading = false }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Label(stringResource(R.string.usage_detail), muted = true, size = 14, lines = Int.MAX_VALUE)
        Card {
            Toggle(stringResource(R.string.usage_study), stringResource(R.string.usage_study_detail), study) {
                typing.usageStudy = it
                Usage.sync(typing)
                refresh++
            }
            if (study) {
                Rule()
                Toggle(stringResource(R.string.usage_examples), stringResource(R.string.usage_examples_detail), examples) {
                    typing.usageExamples = it
                    Usage.sync(typing)
                    refresh++
                }
                if (examples) {
                    Rule()
                    Toggle(stringResource(R.string.usage_paths), stringResource(R.string.usage_paths_detail), paths) {
                        typing.usageSwipePaths = it
                        Usage.sync(typing)
                        refresh++
                    }
                }
            }
        }
        if (!study) Label(stringResource(R.string.usage_off), muted = true, size = 14, lines = Int.MAX_VALUE)

        Label(stringResource(R.string.usage_period), muted = true, size = 14, mod = Modifier.padding(start = 16.dp))
        Card {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                listOf(7, 30, 90).forEach { value ->
                    val label = stringResource(R.string.usage_days, value)
                    Action(if (value == days) "• " + label else label) { days = value }
                }
            }
        }

        when {
            loading -> Label(stringResource(R.string.usage_loading), muted = true, size = 14)
            failed -> Label(stringResource(R.string.usage_report_error), muted = true, size = 14, lines = Int.MAX_VALUE)
            report == null || (report!!.sessions == 0L && report!!.words == 0L && report!!.examples.records == 0L) ->
                Label(stringResource(R.string.usage_empty), muted = true, size = 14)
            else -> {
                val r = report!!
                val percent = { value: Double -> String.format(Locale.getDefault(), "%.1f", value) }
                val share = { value: Long, total: Long -> if (total <= 0L) "0.0" else percent(value * 100.0 / total) }
                val summary = listOfNotNull(
                    stringResource(R.string.usage_coverage, LocalDate.ofEpochDay(r.fromDay).toString(),
                        LocalDate.ofEpochDay(r.toDay).toString(), r.activeDays),
                    stringResource(R.string.usage_words, r.words, r.wordsWritten, r.keys, r.sessions),
                    stringResource(R.string.usage_suggestions, r.picks, percent(r.pickRate), percent(r.nextPickRate)),
                    stringResource(R.string.usage_fixes, r.fixes, percent(r.fixPer100), percent(r.fixPer100Typed),
                        percent(r.fixUndoRate)),
                    stringResource(R.string.usage_swipes, r.swipeKept + r.swipeAlternative + r.swipeDeleted +
                        r.swipeAbandoned, percent(r.swipeKeptRate), percent(r.swipeAlternativeRate),
                        percent(r.swipeDeletedRate), percent(r.swipeAbandonedRate)),
                    r.dictations.takeIf { it > 0L }?.let {
                        stringResource(R.string.usage_dictations, r.dictations, r.dictationSettled,
                            percent(r.dictationEditedRate), r.dictationChangedWords)
                    },
                    stringResource(R.string.usage_latency, ms(r.commitP50), ms(r.swipeP50)),
                    stringResource(R.string.usage_examples_stats,
                        Formatter.formatFileSize(context, r.examples.bytes), r.examples.records, r.examples.files),
                    r.languages.takeIf { it.isNotEmpty() }?.let { languages ->
                        stringResource(R.string.usage_languages, languages.entries.sortedByDescending { it.value }.take(4)
                            .joinToString(", ") { it.key + " " + share(it.value, languages.values.sum()) + "%" })
                    },
                    r.settings.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.usage_settings, it.joinToString(", ")) },
                )
                Card {
                    SelectionContainer {
                        BasicText(summary.joinToString("\n"), Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            style = TextStyle(fontFamily = inter, fontSize = 14.sp, lineHeight = 21.sp,
                                color = colorResource(R.color.ink)))
                    }
                }
                Card {
                    when {
                        confirmingShare -> {
                            Label(stringResource(R.string.usage_share_warning), size = 14, lines = Int.MAX_VALUE,
                                mod = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                Action(stringResource(R.string.usage_cancel)) { confirmingShare = false }
                                Action(stringResource(R.string.usage_share_confirm)) {
                                    confirmingShare = false; shareFailed = false; sharing = true
                                    UsageExport.share(context, days) { ok ->
                                        sharing = false; shareFailed = !ok
                                    }
                                }
                            }
                        }
                        confirmingExamples -> {
                            Label(stringResource(R.string.usage_delete_examples_confirm), size = 14, lines = Int.MAX_VALUE,
                                mod = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                Action(stringResource(R.string.usage_cancel)) { confirmingExamples = false }
                                Action(stringResource(R.string.usage_delete_action)) {
                                    Usage.deleteExamples(context)
                                    confirmingExamples = false; preview = null; refresh++
                                }
                            }
                        }
                        confirmingDelete -> {
                            Label(stringResource(R.string.usage_delete_confirm), size = 14, lines = Int.MAX_VALUE,
                                mod = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                Action(stringResource(R.string.usage_cancel)) { confirmingDelete = false }
                                Action(stringResource(R.string.usage_delete_action)) {
                                    Usage.deleteAll(context)
                                    confirmingDelete = false; preview = null; refresh++
                                }
                            }
                        }
                        else -> {
                            Entry(stringResource(R.string.usage_share), value = "", action = {
                                shareFailed = false
                                confirmingShare = true
                            })
                            if (examples) {
                                Rule()
                                Entry(stringResource(R.string.usage_delete_examples), value = "",
                                    action = { confirmingExamples = true })
                            }
                            Rule()
                            Entry(stringResource(R.string.usage_delete), value = "",
                                action = { confirmingDelete = true })
                        }
                    }
                }
                if (sharing) Label(stringResource(R.string.usage_share_working), muted = true, size = 14)
                if (shareFailed) Label(stringResource(R.string.usage_share_error), muted = true, size = 14, lines = Int.MAX_VALUE)
                if (r.examples.records > 0 || examples) {
                    Card {
                        Entry(stringResource(R.string.usage_view_examples), value = "", action = {
                            previewLoading = true
                            thread(name = "hex-usage-preview") {
                                val lines = Usage.recentExamples(context, days, 80).mapNotNull(::previewLine)
                                main.post { preview = lines; previewLoading = false }
                            }
                        })
                    }
                    if (previewLoading) Label(stringResource(R.string.usage_loading), muted = true, size = 14)
                    preview?.let { lines ->
                        if (lines.isEmpty()) Label(stringResource(R.string.usage_examples_empty), muted = true, size = 14)
                        else Card {
                            SelectionContainer {
                                BasicText(lines.joinToString("\n"), Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                    style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 17.sp,
                                        color = colorResource(R.color.ink)))
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun ms(value: Long) = if (value < 0) "-" else "$value ms"

/** One example line, compact and readable: the words are the point; the enum names stay as codes.
 * Accepts schema 2 records and legacy schema 1 lines still on disk after an update. */
private fun previewLine(line: String): String? {
    val obj = runCatching { JSONObject(line) }.getOrNull() ?: return null
    val v2 = obj.optInt("schema", 1) >= USAGE_EXAMPLES_SCHEMA
    fun text(key: String, legacy: String) = obj.optString(if (v2) key else legacy)
    fun long(key: String, legacy: String) = obj.optLong(if (v2) key else legacy)
    fun int(key: String, legacy: String) = obj.optInt(if (v2) key else legacy)
    fun list(key: String, legacy: String) = obj.optJSONArray(if (v2) key else legacy)?.let { array ->
        (0 until array.length()).joinToString(" / ") { array.optString(it) }
    }.orEmpty()
    return when (val event = text("event", "e")) {
        "session" -> "· " + text("language", "l") + " " + text("field", "f") + " " + text("layout", "y")
        "fix" -> "fix " + text("typed", "t") + " → " + text("corrected", "c") + " (" + text("category", "g") + ")"
        "fix_end" -> "  → " + text("outcome", "o")
        "pick" -> "pick " + text("typed", "t") + " → " + text("picked", "p") + " [" + text("kind", "k") + " " +
            int("rank", "r") + "]"
        "swipe" -> "swipe " + text("chosen", "c") + " (" + list("readings", "o") + ") " +
            long("decodeMs", "m") + " ms"
        "swipe_end" -> "  → " + text("outcome", "o")
        "path" -> "  path " + int("points", "n") + " points"
        else -> null
    }
}
