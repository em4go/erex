package ly.anoma.hex.usage

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageStoreTest {
    @Test fun savesAndLoadsEveryDayAndCell() {
        val folder = Files.createTempDirectory("erex-usage").toFile()
        try {
            val file = File(folder, "summary.bin")
            val snapshot = UsageSnapshot(mapOf(100L to data(words = 12L, settings = 5L),
                101L to data(words = 3L, settings = 0L)))
            UsageStore.save(file, snapshot)
            val loaded = UsageStore.load(file)!!
            assertEquals(2, loaded.days.size)
            assertEquals(12L, loaded.days.getValue(100L).counters[Counter.Words.ordinal])
            assertEquals(1L, loaded.days.getValue(100L).histograms[Histogram.WordsByLanguage.ordinal][2])
            assertEquals(5L, loaded.days.getValue(100L).settings)
            assertEquals(3L, loaded.days.getValue(101L).counters[Counter.Words.ordinal])
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun anEmptySnapshotDeletesTheFile() {
        val folder = Files.createTempDirectory("erex-usage").toFile()
        try {
            val file = File(folder, "summary.bin")
            UsageStore.save(file, UsageSnapshot(mapOf(100L to data(1L, 0L))))
            assertTrue(file.isFile)
            UsageStore.save(file, UsageSnapshot(emptyMap()))
            assertFalse(file.exists())
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun aCorruptFileIsIgnored() {
        val folder = Files.createTempDirectory("erex-usage").toFile()
        try {
            val file = File(folder, "summary.bin")
            file.writeText("not a usage store")
            assertNull(UsageStore.load(file))
        } finally {
            folder.deleteRecursively()
        }
    }

    private fun data(words: Long, settings: Long): UsageDayData {
        val counters = LongArray(Counter.entries.size)
        counters[Counter.Words.ordinal] = words
        val histograms = Array(Histogram.entries.size) { LongArray(Histogram.entries[it].buckets) }
        histograms[Histogram.WordsByLanguage.ordinal][2] = 1L
        return UsageDayData(counters, histograms, settings)
    }
}
