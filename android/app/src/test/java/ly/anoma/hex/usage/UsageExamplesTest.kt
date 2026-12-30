package ly.anoma.hex.usage

import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import org.json.JSONObject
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


    @Test fun recordsUseSchemaTwoWithoutOverloadedKeys() {
        val path = UsageRecord.SwipePath(day = 100, session = "abc", seq = 7, id = 5, points = 3,
            path = "0,0,0;1,1,10;2,2,20").json()
        assertEquals(2, path.getInt("schema"))
        assertEquals("path", path.getString("event"))
        assertEquals("1970-04-11", path.getString("day"))
        assertEquals(7L, path.getLong("seq"))
        assertEquals(3, path.getInt("points"))
        assertEquals(5L, path.getLong("id"))
        val fix = UsageRecord.Fix(day = 100, session = "abc", seq = 8, id = 9, typed = "dia",
            corrected = "día", previous = "que", category = FixCategory.Accent, language = "es",
            field = UsageField.Text).json()
        assertEquals("Accent", fix.getString("category"))
        assertEquals("que", fix.getString("previous"))
        val pick = UsageRecord.Pick(day = 100, session = "abc", seq = 9, kind = PickKind.Fix, rank = 2,
            shown = listOf("dia", "día"), typed = "dia", picked = "día", previous = null, language = "es",
            field = UsageField.Text).json()
        assertEquals("Fix", pick.getString("kind"))
        assertEquals(2, pick.getJSONArray("shown").length())
    }

    @Test fun legacySchemaOneLinesUpgradeForExport() {
        val old = """{"e":"fix","d":20797,"s":"99c79a6e","n":30,"i":12,"t":"falra","c":"falta","g":"Substitution","l":"es","f":"Text","b":"haga"}"""
        val upgraded = UsageExport.normaliseExampleLine(old)!!
        assertEquals(2, upgraded.getInt("schema"))
        assertEquals("fix", upgraded.getString("event"))
        assertEquals("2026-12-10", upgraded.getString("day"))
        assertEquals("99c79a6e", upgraded.getString("session"))
        assertEquals(30L, upgraded.getLong("seq"))
        assertEquals("Substitution", upgraded.getString("category"))
        assertEquals("haga", upgraded.getString("previous"))
        val oldPath = """{"e":"path","d":20797,"s":"99c79a6e","n":117,"i":50,"p":"0,0,0;1,1,10"}"""
        val path = UsageExport.normaliseExampleLine(oldPath)!!
        assertEquals("path", path.getString("event"))
        assertEquals(117, path.getInt("points"))
        assertEquals("0,0,0;1,1,10", path.getString("path"))
        assertTrue(!path.has("seq"))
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
