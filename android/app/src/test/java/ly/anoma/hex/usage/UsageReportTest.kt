package ly.anoma.hex.usage

import ly.anoma.hex.speech.Spoken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageReportTest {
    @Test fun ratesComeFromTheirOwnDenominators() {
        val report = UsageReport.build(UsageSnapshot(mapOf(100L to data())), today = 100L, days = 30,
            examples = UsageExamplesStats(1_000L, 2, 10))
        assertEquals(100L, report.words)
        assertEquals(114L, report.wordsWritten)
        assertEquals(8.77, report.pickRate, 0.01)
        assertEquals(4.39, report.fixPer100, 0.01)
        assertEquals(5.0, report.fixPer100Typed, 0.01)
        assertEquals(20.0, report.fixUndoRate, 0.01)
        assertEquals(50.0, report.nextPickRate, 0.01)
        assertEquals(75.0, report.swipeKeptRate, 0.01)
        assertEquals(1L, report.fixUndoneDelete)
        assertEquals(0L, report.fixUndoneTool)
        assertEquals(8L, report.commitP50)
        assertEquals(100L, report.languages["es"])
        assertEquals(listOf("autocorrect", "swipe"), report.settings)
        assertTrue(report.text().contains("Words 100 typed"))
        assertTrue(report.text().contains("Picks 10"))
        assertTrue(report.text().contains("Settings ever enabled in period"))
    }


    @Test fun fixOutcomesStaySeparateAndCategoriesUseAllFixes() {
        val counters = LongArray(Counter.entries.size)
        counters[Counter.Fixes.ordinal] = 4L
        counters[Counter.FixesUndone.ordinal] = 2L
        val histograms = Array(Histogram.entries.size) { LongArray(Histogram.entries[it].buckets) }
        histograms[Histogram.FixOutcomes.ordinal][FixOutcome.Kept.ordinal] = 1L
        histograms[Histogram.FixOutcomes.ordinal][FixOutcome.UndoneDelete.ordinal] = 1L
        histograms[Histogram.FixOutcomes.ordinal][FixOutcome.UndoneTool.ordinal] = 1L
        histograms[Histogram.FixOutcomes.ordinal][FixOutcome.Abandoned.ordinal] = 1L
        histograms[Histogram.FixesByCategory.ordinal][FixCategory.Accent.ordinal] = 3L
        histograms[Histogram.FixesByCategory.ordinal][FixCategory.Space.ordinal] = 1L
        val report = UsageReport.build(UsageSnapshot(mapOf(100L to UsageDayData(counters, histograms, 0L))),
            today = 100L, days = 30, examples = UsageExamplesStats(0L, 0, 0))
        assertEquals(1L, report.fixKept)
        assertEquals(1L, report.fixUndoneDelete)
        assertEquals(1L, report.fixUndoneTool)
        assertEquals(1L, report.fixAbandoned)
        assertEquals(2L, report.fixesUndone)
        assertEquals(50.0, report.fixUndoRate, 0.01)
        val outcomes = report.json().getJSONObject("outcomes").getJSONObject("fix")
        assertEquals(1, outcomes.optInt("UndoneDelete"))
        assertEquals(1, outcomes.optInt("UndoneTool"))
        assertEquals(1, outcomes.optInt("Abandoned"))
        val text = report.text()
        assertTrue(text.contains("Accent 75.0%"))
        assertTrue(text.contains("Space 25.0%"))
    }

    @Test fun anEmptyPeriodReportsNoLatencyAndZeroRates() {
        val report = UsageReport.build(UsageSnapshot(emptyMap()), today = 100L, days = 30,
            examples = UsageExamplesStats(0L, 0, 0))
        assertEquals(0.0, report.pickRate, 0.0)
        assertEquals(-1L, report.commitP50)
        assertEquals(0, report.activeDays)
    }

    private fun data(): UsageDayData {
        val counters = LongArray(Counter.entries.size)
        counters[Counter.Sessions.ordinal] = 3L
        counters[Counter.Words.ordinal] = 100L
        counters[Counter.Keys.ordinal] = 500L
        counters[Counter.Picks.ordinal] = 10L
        counters[Counter.Fixes.ordinal] = 5L
        counters[Counter.FixesUndone.ordinal] = 1L
        counters[Counter.Swipes.ordinal] = 4L
        counters[Counter.SwipesStarted.ordinal] = 5L
        counters[Counter.NextShown.ordinal] = 20L
        counters[Counter.NextPicked.ordinal] = 10L
        val histograms = Array(Histogram.entries.size) { LongArray(Histogram.entries[it].buckets) }
        histograms[Histogram.WordsByLanguage.ordinal][Spoken.Spanish.ordinal] = 100L
        histograms[Histogram.FixOutcomes.ordinal][FixOutcome.Kept.ordinal] = 4L
        histograms[Histogram.FixOutcomes.ordinal][FixOutcome.UndoneDelete.ordinal] = 1L
        histograms[Histogram.SwipesByOutcome.ordinal][SwipeOutcome.Kept.ordinal] = 3L
        histograms[Histogram.SwipesByOutcome.ordinal][SwipeOutcome.Alternative.ordinal] = 1L
        histograms[Histogram.FixesByCategory.ordinal][FixCategory.Accent.ordinal] = 3L
        histograms[Histogram.FixesByCategory.ordinal][FixCategory.Space.ordinal] = 2L
        for (i in 0 until 10) histograms[Histogram.CommitMs.ordinal][3]++
        return UsageDayData(counters, histograms, 5L)
    }
}
