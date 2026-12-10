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
        assertEquals(9.09, report.pickRate, 0.01)
        assertEquals(5.0, report.fixPer100, 0.01)
        assertEquals(20.0, report.fixUndoRate, 0.01)
        assertEquals(50.0, report.nextPickRate, 0.01)
        assertEquals(75.0, report.swipeKeptRate, 0.01)
        assertEquals(8L, report.commitP50)
        assertEquals(100L, report.languages["es"])
        assertEquals(listOf("autocorrect", "swipe"), report.settings)
        assertTrue(report.text().contains("Words 100"))
        assertTrue(report.text().contains("Picks 10"))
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
