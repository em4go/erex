package ly.anoma.hex.usage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageCountersTest {
    @Test fun incrementsAndSnapshotsItsDay() {
        var today = 100L
        val counters = UsageCounters { today }
        counters.inc(Counter.Words)
        counters.inc(Counter.Words)
        counters.hist(Histogram.WordsByLanguage, 1)
        counters.settings(5L)

        val snapshot = counters.snapshot()
        val day = snapshot.days.getValue(100L)
        assertEquals(2L, day.counters[Counter.Words.ordinal])
        assertEquals(1L, day.histograms[Histogram.WordsByLanguage.ordinal][1])
        assertEquals(5L, day.settings)
    }

    @Test fun mergeAddsStoredDaysAndKeepsNewerOnACollision() {
        var today = 190L
        val counters = UsageCounters { today }
        counters.inc(Counter.Sessions)
        val stored = UsageSnapshot(mapOf(
            100L to data(words = 7L),
            190L to data(words = 99L),
        ))
        counters.merge(stored)
        val snapshot = counters.snapshot()
        assertEquals(1L, snapshot.days.getValue(190L).counters[Counter.Sessions.ordinal])
        assertEquals(99L, snapshot.days.getValue(190L).counters[Counter.Words.ordinal])
        assertNull(snapshot.days[100L])
    }

    @Test fun retentionDropsDaysOlderThanNinety() {
        var today = 100L
        val counters = UsageCounters { today }
        counters.inc(Counter.Words)
        assertTrue(counters.snapshot(now = 200L).days.isEmpty())
    }

    @Test fun aNewDayReusesTheSlotWithoutKeepingTheOldOne() {
        var today = 100L
        val counters = UsageCounters { today }
        counters.inc(Counter.Words)
        today = 190L
        counters.inc(Counter.Sessions)
        val snapshot = counters.snapshot()
        assertNull(snapshot.days[100L])
        assertEquals(1L, snapshot.days.getValue(190L).counters[Counter.Sessions.ordinal])
    }

    @Test fun clearAndHasData() {
        val counters = UsageCounters { 100L }
        assertFalse(counters.hasData())
        counters.inc(Counter.Keys)
        assertTrue(counters.hasData())
        counters.clear()
        assertFalse(counters.hasData())
    }

    private fun data(words: Long): UsageDayData {
        val counters = LongArray(Counter.entries.size)
        counters[Counter.Words.ordinal] = words
        return UsageDayData(counters, Array(Histogram.entries.size) { LongArray(Histogram.entries[it].buckets) }, 0L)
    }
}
