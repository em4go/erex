package ly.anoma.hex.usage

import java.time.LocalDate
import java.util.Locale
import ly.anoma.hex.speech.DictationOutcome
import ly.anoma.hex.speech.Spoken
import org.json.JSONArray
import org.json.JSONObject

/** One period's numbers, already summed across days. Nothing here is text: the words live only in the examples
 * the person chose to keep. */
internal class UsageReport(
    val days: Int,
    val fromDay: Long,
    val toDay: Long,
    val activeDays: Int,
    val sessions: Long,
    val words: Long,
    val keys: Long,
    val picks: Long,
    val fixes: Long,
    val swipes: Long,
    val swipesStarted: Long,
    val nextShown: Long,
    val nextPicked: Long,
    val nextDismissed: Long,
    val dictations: Long,
    val dictationUndos: Long,
    val dictationChangedWords: Long,
    val dictationOutcomes: Map<DictationOutcome, Long>,
    val dictationsByLanguage: Map<String, Long>,
    val decodeP50: Long,
    val decodeP95: Long,
    val fixKept: Long,
    val fixUndoneDelete: Long,
    val fixUndoneTool: Long,
    val fixAbandoned: Long,
    val swipeKept: Long,
    val swipeAlternative: Long,
    val swipeDeleted: Long,
    val swipeAbandoned: Long,
    val swipeNoReading: Long,
    val swipeCancelled: Long,
    val commitP50: Long,
    val commitP95: Long,
    val stripP50: Long,
    val stripP95: Long,
    val swipeP50: Long,
    val swipeP95: Long,
    val wordsByLanguage: Map<String, Long>,
    val picksByLanguage: Map<String, Long>,
    val fixesByLanguage: Map<String, Long>,
    val swipesByLanguage: Map<String, Long>,
    val pickKinds: Map<PickKind, Long>,
    val pickRanks: LongArray,
    val fixCategories: Map<FixCategory, Long>,
    val settings: List<String>,
    val examples: UsageExamplesStats,
    val dropped: Long,
    val pathsDropped: Long,
) {
    /** Typed words, picked words and swiped words: the denominator for overall rates. */
    val wordsWritten: Long get() = words + swipes + picks
    val fixesUndone: Long get() = fixUndoneDelete + fixUndoneTool

    /** Typed words, picks and swipes by language: one count per word, not one per correction. */
    val languages: Map<String, Long>
        get() = buildMap {
            for (map in listOf(wordsByLanguage, picksByLanguage, swipesByLanguage)) {
                for ((code, count) in map) put(code, (get(code) ?: 0L) + count)
            }
        }

    private val fixSettled get() = fixKept + fixUndoneDelete + fixUndoneTool + fixAbandoned
    private val swipeSettled get() = swipeKept + swipeAlternative + swipeDeleted + swipeAbandoned
    private val swipeOpen get() = maxOf(0L, swipes - swipeSettled)

    val pickRate get() = percent(picks, wordsWritten)
    val fixPer100 get() = if (wordsWritten == 0L) 0.0 else fixes * 100.0 / wordsWritten
    val fixPer100Typed get() = if (words == 0L) 0.0 else fixes * 100.0 / words
    val fixUndoRate get() = percent(fixesUndone, fixSettled)
    val fixKeptRate get() = percent(fixKept, fixSettled)
    val nextPickRate get() = percent(nextPicked, nextShown)
    val swipeKeptRate get() = percent(swipeKept, swipeSettled)
    val swipeAlternativeRate get() = percent(swipeAlternative, swipeSettled)
    val swipeDeletedRate get() = percent(swipeDeleted, swipeSettled)
    val swipeAbandonedRate get() = percent(swipeAbandoned, swipeSettled)
    val swipeNoReadingRate get() = percent(swipeNoReading, swipesStarted)
    val dictationUndoRate get() = percent(dictationUndos, dictationSettled)

    /** Dictations the tracker settled (some were never followed: switched fields, opt-out fields, resets). */
    val dictationSettled get() = dictationOutcomes.values.sum()
    val dictationUnsettled get() = maxOf(0L, dictations - dictationSettled)
    private val dictationEditedOnly get() = dictationOutcomes[DictationOutcome.Edited] ?: 0L
    private val dictationRewritten get() = dictationOutcomes[DictationOutcome.Rewritten] ?: 0L
    private val dictationRedictated get() = dictationOutcomes[DictationOutcome.Redictated] ?: 0L
    private val dictationModified get() = dictationEditedOnly + dictationRewritten + dictationRedictated
    /** Settled dictations the person then changed, rewrote or redid: the closest thing here to "it came out wrong". */
    val dictationEditedRate get() = percent(dictationModified, dictationSettled)
    val dictationEditedOnlyRate get() = percent(dictationEditedOnly, dictationSettled)
    val dictationChangedWordsPerSettled get() = if (dictationSettled == 0L) 0.0 else dictationChangedWords * 1.0 / dictationSettled

    fun json(): JSONObject = JSONObject()
        .put("v", 2)
        .put("days", days)
        .put("from", LocalDate.ofEpochDay(fromDay).toString())
        .put("to", LocalDate.ofEpochDay(toDay).toString())
        .put("activeDays", activeDays)
        .put("totals", JSONObject()
            .put("sessions", sessions).put("words", words).put("wordsWritten", wordsWritten).put("keys", keys)
            .put("picks", picks).put("fixes", fixes).put("fixesUndone", fixesUndone)
            .put("swipesStarted", swipesStarted).put("swipesCommitted", swipes).put("swipesSettled", swipeSettled)
            .put("swipesOpen", swipeOpen)
            .put("nextShown", nextShown).put("nextPicked", nextPicked)
            .put("dictations", dictations).put("dictationSettled", dictationSettled)
            .put("dictationUnsettled", dictationUnsettled).put("dictationUndos", dictationUndos)
            .put("dictationChangedWords", dictationChangedWords))
        .put("rates", JSONObject()
            .put("pickRate", round(pickRate)).put("fixPer100Words", round(fixPer100))
            .put("fixPer100TypedWords", round(fixPer100Typed))
            .put("fixUndoRate", round(fixUndoRate)).put("nextPickRate", round(nextPickRate))
            .put("swipeKeptRate", round(swipeKeptRate)).put("swipeAlternativeRate", round(swipeAlternativeRate))
            .put("swipeDeletedRate", round(swipeDeletedRate)).put("swipeAbandonedRate", round(swipeAbandonedRate))
            .put("swipeNoReadingRate", round(swipeNoReadingRate))
            .put("dictationUndoRate", round(dictationUndoRate))
            .put("dictationEditedRate", round(dictationEditedRate))
            .put("dictationEditedOnlyRate", round(dictationEditedOnlyRate))
            .put("dictationChangedWordsPerSettled", round(dictationChangedWordsPerSettled)))
        .put("outcomes", JSONObject()
            .put("fix", counts(listOf(
                FixOutcome.Kept.name to fixKept,
                FixOutcome.UndoneDelete.name to fixUndoneDelete,
                FixOutcome.UndoneTool.name to fixUndoneTool,
                FixOutcome.Abandoned.name to fixAbandoned,
            )))
            .put("swipe", counts(listOf(
                SwipeOutcome.Kept.name to swipeKept,
                SwipeOutcome.Alternative.name to swipeAlternative,
                SwipeOutcome.Deleted.name to swipeDeleted,
                SwipeOutcome.Abandoned.name to swipeAbandoned,
                SwipeOutcome.NoReading.name to swipeNoReading,
                SwipeOutcome.Cancelled.name to swipeCancelled,
            )))
            .put("dictation", counts(dictationOutcomes.entries.map { it.key.name to it.value })))
        .put("languages", counts(languages.entries.map { it.key to it.value }))
        .put("dictationsByLanguage", counts(dictationsByLanguage.entries.map { it.key to it.value }))
        .put("wordsByLanguage", counts(wordsByLanguage.entries.map { it.key to it.value }))
        .put("picksByLanguage", counts(picksByLanguage.entries.map { it.key to it.value }))
        .put("fixesByLanguage", counts(fixesByLanguage.entries.map { it.key to it.value }))
        .put("swipesByLanguage", counts(swipesByLanguage.entries.map { it.key to it.value }))
        .put("pickKinds", counts(pickKinds.entries.map { it.key.name to it.value }))
        .put("pickRanks", JSONArray(pickRanks.toList()))
        .put("fixCategories", counts(fixCategories.entries.map { it.key.name to it.value }))
        .put("latencyMs", JSONObject()
            .put("commitP50", commitP50).put("commitP95", commitP95)
            .put("stripP50", stripP50).put("stripP95", stripP95)
            .put("swipeP50", swipeP50).put("swipeP95", swipeP95)
            .put("decodeP50", decodeP50).put("decodeP95", decodeP95))
        .put("settingsScope", "anyEnabledInPeriod")
        .put("settings", JSONArray(settings))
        .put("examples", JSONObject()
            .put("bytes", examples.bytes).put("files", examples.files).put("records", examples.records)
            .put("dropped", dropped).put("pathsDropped", pathsDropped))

    /** A stable English text for the exported bundle, the same in every language like Diagnostics' report. */
    fun text(): String = buildString {
        append("Erex local usage (schema 2)\n")
        append(LocalDate.ofEpochDay(fromDay)).append(" to ").append(LocalDate.ofEpochDay(toDay))
        append(" (").append(days).append(" days, ").append(activeDays).append(" with use)\n")
        append("Words ").append(words).append(" typed, ").append(swipes).append(" swiped, ").append(picks)
        append(" picked (").append(wordsWritten).append(" written), keys ").append(keys)
        append(", sessions ").append(sessions).append('\n')
        append("Picks ").append(picks).append(", ").append(n(pickRate)).append("% of written words")
        append("; next words ").append(n(nextPickRate)).append("% of ").append(nextShown).append(" shown\n")
        append("Autocorrect ").append(fixes).append(" fixes, ").append(n(fixPer100)).append(" per 100 written words")
        append(" (").append(n(fixPer100Typed)).append(" per 100 typed words), ")
        append(n(fixUndoRate)).append("% undone of ").append(fixSettled).append(" settled\n")
        if (fixCategories.isNotEmpty()) {
            append("  ").append(fixCategories.entries.sortedByDescending { it.value }.take(5)
                .joinToString(", ") { it.key.name + " " + n(percent(it.value, fixes)) + "%" }).append('\n')
        }
        append("Swipes ").append(swipes).append(" committed, ").append(swipeSettled).append(" settled: kept ")
        append(n(swipeKeptRate)).append("%, alternative ").append(n(swipeAlternativeRate)).append("%, deleted ")
        append(n(swipeDeletedRate)).append("%, abandoned ").append(n(swipeAbandonedRate))
        append("%; open ").append(swipeOpen).append("; ").append(swipesStarted).append(" started, no reading ")
        append(n(swipeNoReadingRate)).append("% of started\n")
        append("  swipe decode p50 ").append(swipeP50).append(" ms, p95 ").append(swipeP95)
        append(" ms; commit p50 ").append(commitP50).append(" ms, p95 ").append(commitP95).append(" ms\n")
        if (dictations > 0L) {
            append("Dictation ").append(dictations).append(" inserted, ").append(dictationSettled)
                .append(" settled (").append(dictationUnsettled).append(" unsettled), ")
                .append(n(dictationEditedRate)).append("% modified (")
                .append(n(dictationEditedOnlyRate)).append("% edited), ")
                .append(dictationChangedWords).append(" words changed; speech decode p50 ")
                .append(decodeP50).append(" ms, p95 ").append(decodeP95).append(" ms\n")
        }
        if (languages.isNotEmpty()) {
            append("Languages ").append(languages.entries.sortedByDescending { it.value }
                .joinToString(", ") { it.key + " " + n(percent(it.value, languages.values.sum())) + "%" }).append('\n')
        }
        if (settings.isNotEmpty()) {
            append("Settings ever enabled in period: ").append(settings.joinToString(", ")).append('\n')
        }
        append("Examples ").append(examples.records).append(" records, ").append(examples.files).append(" files, ")
        append(String.format(Locale.ROOT, "%.1f", examples.bytes / 1_000_000.0)).append(" MB")
        if (dropped + pathsDropped > 0) append("; ").append(dropped).append(" examples dropped, ")
            .append(pathsDropped).append(" paths dropped")
        append('\n')
    }

    companion object {
        fun build(snapshot: UsageSnapshot, today: Long, days: Int, examples: UsageExamplesStats,
                  droppedExamples: Long = 0L, droppedPaths: Long = 0L): UsageReport {
            val span = days.coerceIn(1, USAGE_RETENTION_DAYS)
            val from = today - span + 1
            val counters = LongArray(Counter.entries.size)
            val histograms = Array(Histogram.entries.size) { LongArray(Histogram.entries[it].buckets) }
            var settings = 0L
            var active = 0
            for ((day, data) in snapshot.days) {
                if (day < from || day > today) continue
                for (i in 0 until minOf(counters.size, data.counters.size)) counters[i] += data.counters[i]
                for (h in Histogram.entries) {
                    val stored = data.histograms.getOrNull(h.ordinal) ?: continue
                    for (i in 0 until minOf(h.buckets, stored.size)) histograms[h.ordinal][i] += stored[i]
                }
                settings = settings or data.settings
                if ((data.counters.getOrElse(Counter.Sessions.ordinal) { 0 }) > 0 ||
                    (data.counters.getOrElse(Counter.Words.ordinal) { 0 }) > 0) active++
            }
            fun counter(counter: Counter) = counters.getOrElse(counter.ordinal) { 0 }
            fun histogram(histogram: Histogram) = histograms[histogram.ordinal]
            fun outcome(histogram: Histogram, ordinal: Int) = histogram(histogram).getOrElse(ordinal) { 0 }
            fun byLanguage(histogram: Histogram) = Spoken.entries.mapIndexedNotNull { i, language ->
                histogram(histogram).getOrNull(i)?.takeIf { it > 0 }?.let { language.code to it }
            }.toMap()
            val wordsByLanguage = byLanguage(Histogram.WordsByLanguage)
            val picksByLanguage = byLanguage(Histogram.PicksByLanguage)
            val fixesByLanguage = byLanguage(Histogram.FixesByLanguage)
            val swipesByLanguage = byLanguage(Histogram.SwipesByLanguage)
            val pickKinds = PickKind.entries.mapIndexedNotNull { i, kind ->
                histogram(Histogram.PicksByKind).getOrNull(i)?.takeIf { it > 0 }?.let { kind to it }
            }.toMap()
            val fixCategories = FixCategory.entries.mapIndexedNotNull { i, category ->
                histogram(Histogram.FixesByCategory).getOrNull(i)?.takeIf { it > 0 }?.let { category to it }
            }.toMap()
            return UsageReport(
                days = span, fromDay = from, toDay = today, activeDays = active,
                sessions = counter(Counter.Sessions), words = counter(Counter.Words), keys = counter(Counter.Keys),
                picks = counter(Counter.Picks), fixes = counter(Counter.Fixes),
                swipes = counter(Counter.Swipes), swipesStarted = counter(Counter.SwipesStarted),
                nextShown = counter(Counter.NextShown), nextPicked = counter(Counter.NextPicked),
                nextDismissed = counter(Counter.NextDismissed), dictations = counter(Counter.Dictations),
                dictationUndos = counter(Counter.DictationUndos),
                dictationChangedWords = counter(Counter.DictationChangedWords),
                dictationOutcomes = DictationOutcome.entries.mapIndexedNotNull { i, outcome ->
                    histogram(Histogram.DictationOutcomes).getOrNull(i)?.takeIf { it > 0 }?.let { outcome to it }
                }.toMap(),
                dictationsByLanguage = byLanguage(Histogram.DictationsByLanguage),
                decodeP50 = percentile(histogram(Histogram.DecodeMs), 0.50, DECODE_MS),
                decodeP95 = percentile(histogram(Histogram.DecodeMs), 0.95, DECODE_MS),
                fixKept = outcome(Histogram.FixOutcomes, FixOutcome.Kept.ordinal),
                fixUndoneDelete = outcome(Histogram.FixOutcomes, FixOutcome.UndoneDelete.ordinal),
                fixUndoneTool = outcome(Histogram.FixOutcomes, FixOutcome.UndoneTool.ordinal),
                fixAbandoned = outcome(Histogram.FixOutcomes, FixOutcome.Abandoned.ordinal),
                swipeKept = outcome(Histogram.SwipesByOutcome, SwipeOutcome.Kept.ordinal),
                swipeAlternative = outcome(Histogram.SwipesByOutcome, SwipeOutcome.Alternative.ordinal),
                swipeDeleted = outcome(Histogram.SwipesByOutcome, SwipeOutcome.Deleted.ordinal),
                swipeAbandoned = outcome(Histogram.SwipesByOutcome, SwipeOutcome.Abandoned.ordinal),
                swipeNoReading = outcome(Histogram.SwipesByOutcome, SwipeOutcome.NoReading.ordinal),
                swipeCancelled = outcome(Histogram.SwipesByOutcome, SwipeOutcome.Cancelled.ordinal),
                commitP50 = percentile(histogram(Histogram.CommitMs), 0.50),
                commitP95 = percentile(histogram(Histogram.CommitMs), 0.95),
                stripP50 = percentile(histogram(Histogram.StripMs), 0.50),
                stripP95 = percentile(histogram(Histogram.StripMs), 0.95),
                swipeP50 = percentile(histogram(Histogram.SwipeMs), 0.50),
                swipeP95 = percentile(histogram(Histogram.SwipeMs), 0.95),
                wordsByLanguage = wordsByLanguage, picksByLanguage = picksByLanguage,
                fixesByLanguage = fixesByLanguage, swipesByLanguage = swipesByLanguage,
                pickKinds = pickKinds, pickRanks = histogram(Histogram.PickRanks),
                fixCategories = fixCategories, settings = UsageSettings.names(settings), examples = examples,
                dropped = maxOf(counter(Counter.ExamplesDropped), droppedExamples),
                pathsDropped = maxOf(counter(Counter.PathsDropped), droppedPaths),
            )
        }

        private fun percentile(histogram: LongArray, p: Double, edges: LongArray = LATENCY_MS): Long {
            val total = histogram.sum()
            if (total <= 0L) return -1
            val target = maxOf(1L, (total * p).toLong())
            var seen = 0L
            for (i in histogram.indices) {
                seen += histogram[i]
                if (seen >= target) return edges.getOrElse(i) { edges.last() }
            }
            return edges.last()
        }

        private fun percent(value: Long, total: Long) = if (total <= 0L) 0.0 else value * 100.0 / total
        private fun round(value: Double) = String.format(Locale.ROOT, "%.1f", value).toDouble()
        private fun n(value: Double) = String.format(Locale.ROOT, "%.1f", value)
        private fun counts(entries: List<Pair<String, Long>>): JSONObject =
            JSONObject().also { out -> entries.forEach { (key, value) -> if (value > 0) out.put(key, value) } }
    }
}
