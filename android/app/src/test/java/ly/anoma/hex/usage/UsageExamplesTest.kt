package ly.anoma.hex.usage

import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageExamplesTest {
    @Test fun encodesASwipePathInPitchesAndMilliseconds() {
        val path = encodeSwipePath(doubleArrayOf(0.0, 20.0, 40.0), doubleArrayOf(0.0, 10.0, 20.0),
            doubleArrayOf(0.0, 0.1, 0.2), 3, 40.0, 50.0)
        assertEquals("0,0,0;0.5,0.2,100;1,0.4,200", path)
        assertNull(encodeSwipePath(doubleArrayOf(0.0, 1.0), doubleArrayOf(0.0, 1.0), null, 2, 40.0, 50.0))
    }

    @Test fun filesAndStatsStayInsideTheChosenDays() {
        val folder = Files.createTempDirectory("erex-examples").toFile()
        try {
            folder.mkdirs()
            File(folder, LocalDate.ofEpochDay(100).toString() + ".ndjson").writeText("a\nb\n")
            File(folder, LocalDate.ofEpochDay(101).toString() + ".ndjson").writeText("c\n")
            File(folder, LocalDate.ofEpochDay(50).toString() + ".ndjson").writeText("old\n")

            val files = UsageExamples.files(folder, days = 7, today = 101)
            assertEquals(2, files.size)
            val stats = UsageExamples.stats(folder, days = 7, today = 101)
            assertEquals(3L, stats.records)
            assertEquals(2, stats.files)
            assertTrue(stats.bytes > 0)
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun recentReturnsTheNewestLinesInOrder() {
        val folder = Files.createTempDirectory("erex-examples").toFile()
        try {
            folder.mkdirs()
            File(folder, LocalDate.ofEpochDay(100).toString() + ".ndjson").writeText("a\nb\n")
            File(folder, LocalDate.ofEpochDay(101).toString() + ".ndjson").writeText("c\n")
            assertEquals(listOf("b", "c"), UsageExamples.recent(folder, days = 7, limit = 2, today = 101))
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun flushAndCloseTerminateWorkerCleanlyWhenIdle() {
        val folder = Files.createTempDirectory("erex-examples").toFile()
        try {
            val examples = UsageExamples(folder)
            examples.flush()
            examples.close()
            assertEquals(0L, examples.dropped)
        } finally {
            folder.deleteRecursively()
        }
    }
}
