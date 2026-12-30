package ly.anoma.hex.usage

import ly.anoma.hex.speech.DictationOutcome
import ly.anoma.hex.speech.Spoken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fase 0 measurements (2026-12 swarm, agent 10): dictation outcomes, changed words, decode latency and
 * per-language dictation counts, all numbers-only and append-only in the stored snapshot. */
class UsageDictationTest {
    @Test fun decodeBucketsAreInSeconds() {
        assertEquals(0, decodeBucket(0L))
        assertEquals(0, decodeBucket(250L))
        assertEquals(1, decodeBucket(251L))
        assertEquals(1, decodeBucket(500L))
        assertEquals(2, decodeBucket(501L))
        assertEquals(7, decodeBucket(32_000L))
        assertEquals(7, decodeBucket(999_999L))
    }

    @Test fun dictationRatesComeFromSettledOutcomesAndDecodePercentiles() {
        val report = UsageReport.build(UsageSnapshot(mapOf(100L to data())), today = 100L, days = 30,
            examples = UsageExamplesStats(0L, 0, 0))
        assertEquals(10L, report.dictations)
        assertEquals(10L, report.dictationSettled)
        assertEquals(30.0, report.dictationEditedRate, 0.01)
        assertEquals(0.7, report.dictationChangedWordsPerSettled, 0.01)
        assertEquals(7L, report.dictationChangedWords)
        assertEquals(8L, report.dictationsByLanguage["es"])
        assertEquals(2L, report.dictationsByLanguage["en"])
        assertEquals(1_000L, report.decodeP50)
        assertEquals(8_000L, report.decodeP95)
        assertTrue(report.text().contains("Dictation 10 inserted, 10 settled (0 unsettled), 30.0% modified (20.0% edited), 7 words changed"))
    }

    @Test fun emptyDictationHistoryReportsNoDecodeLatency() {
        val report = UsageReport.build(UsageSnapshot(emptyMap()), today = 100L, days = 30,
            examples = UsageExamplesStats(0L, 0, 0))
        assertEquals(0L, report.dictationSettled)
        assertEquals(0.0, report.dictationEditedRate, 0.0)
        assertEquals(-1L, report.decodeP50)
        assertEquals(-1L, report.decodeP95)
    }

    @Test fun aPreFase0SnapshotReadsWithZeroDictationNumbers() {
        // Stored days from before the dictation counters/histograms existed have shorter arrays:
        // append-only means they read back as zeros, never shifted or crashing.
        val counters = LongArray(Counter.entries.size - 1)
        counters[Counter.Dictations.ordinal] = 4L
        val histograms = Array(Histogram.entries.size - 1) { LongArray(Histogram.entries[it].buckets) }
        val report = UsageReport.build(
            UsageSnapshot(mapOf(100L to UsageDayData(counters, histograms, 0L))),
            today = 100L, days = 30, examples = UsageExamplesStats(0L, 0, 0))
        assertEquals(4L, report.dictations)
        assertEquals(0L, report.dictationChangedWords)
        assertEquals(-1L, report.decodeP50)
    }

    private fun data(): UsageDayData {
        val counters = LongArray(Counter.entries.size)
        counters[Counter.Dictations.ordinal] = 10L
        counters[Counter.DictationChangedWords.ordinal] = 7L
        val histograms = Array(Histogram.entries.size) { LongArray(Histogram.entries[it].buckets) }
        histograms[Histogram.DictationsByLanguage.ordinal][Spoken.Spanish.ordinal] = 8L
        histograms[Histogram.DictationsByLanguage.ordinal][Spoken.English.ordinal] = 2L
        histograms[Histogram.DictationOutcomes.ordinal][DictationOutcome.Kept.ordinal] = 6L
        histograms[Histogram.DictationOutcomes.ordinal][DictationOutcome.Edited.ordinal] = 2L
        histograms[Histogram.DictationOutcomes.ordinal][DictationOutcome.Rewritten.ordinal] = 1L
        histograms[Histogram.DictationOutcomes.ordinal][DictationOutcome.Deleted.ordinal] = 1L
        // 8 decodes at the 1 s bucket, 2 at the 8 s bucket.
        histograms[Histogram.DecodeMs.ordinal][2] = 8L
        histograms[Histogram.DecodeMs.ordinal][5] = 2L
        return UsageDayData(counters, histograms, 0L)
    }
}
