package ly.anoma.hex.typing

import java.io.File
import ly.anoma.hex.keyboard.KeyboardLetters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpanishSplitJoinTest {
    private val esModel by lazy { TypingModel.file(File("src/main/assets/typing/es.hextm"), "es") }

    private fun esGrid(): KeyGrid {
        val rows = KeyboardLetters.rows("es")
        val columns = rows.maxOf { it.length }
        return KeyGrid(buildMap {
            for ((row, letters) in rows.withIndex()) for ((i, c) in letters.withIndex())
                if (c.isLetter()) put(c, KeyPoint(((columns - letters.length) / 2.0 + i + 0.5) * 40.0, (row + 0.5) * 56.0))
        }, 40.0, 56.0, KeyRect(64.76, 212.0, 303.1, 257.0))
    }

    private fun TypingWord.type(grid: KeyGrid, text: String, before: String = "") = also {
        reset(before)
        for (c in text) {
            val p = grid.centres[c.lowercaseChar()] ?: error("No key for $c")
            letter(c.toString(), p.x, p.y, grid)
        }
    }

    @Test fun splitsCuratedAndBigramValidatedSpanishFusions() {
        val grid = esGrid()
        val w = TypingWord(SpatialDecoder(esModel), spatial = true)
        assertEquals("por favor", w.type(grid, "porfavor").replacement())
        assertEquals("a lo mejor", w.type(grid, "alomejor").replacement())
        assertEquals("o sea", w.type(grid, "osea").replacement())
        assertEquals("sin embargo", w.type(grid, "sinembargo").replacement())
        assertEquals("buenos días", w.type(grid, "buenosdias").replacement())
        assertEquals("Muy bien", w.type(grid, "Muybien").replacement())
        assertEquals("muy bien", w.type(grid, "muybien").replacement())
        // Does not false-split short gibberish or valid words
        assertNull(w.type(grid, "vaxes").replacement())
        assertNull(w.type(grid, "trabaja").replacement())
    }

    @Test fun joinsAccidentallySplitSpanishWordsRetroactively() {
        val grid = esGrid()
        val repair = RetroactiveRepair()
        val w = TypingWord(SpatialDecoder(esModel), spatial = true).apply { repairMemory = repair }
        val policy = RetroactiveRepair.Policy(allowed = true, selection = false, after = "", field = 1L, now = 1_000L)

        w.type(grid, "tam", "")
        assertNull(w.finish(' ', repair = policy))
        w.type(grid, "bien", "tam ")
        val joined = w.finish(' ', repair = policy)
        assertEquals("tam bien", joined?.original)
        assertEquals("también", joined?.replacement)
    }

    @Test fun joinsPorQueOutsideQuestionsButKeepsInQuestions() {
        val repair = RetroactiveRepair()
        assertEquals("porque", repair.reviseJoin(esModel, "por", "que", beforePrevious = "lloro", inQuestion = false))
        assertNull(repair.reviseJoin(esModel, "por", "que", beforePrevious = null, inQuestion = false))
        assertNull(repair.reviseJoin(esModel, "por", "que", beforePrevious = "pero", inQuestion = false))
        assertNull(repair.reviseJoin(esModel, "por", "que", beforePrevious = "y", inQuestion = false))
        assertNull(repair.reviseJoin(esModel, "por", "que", beforePrevious = null, inQuestion = true))
        assertNull(repair.reviseJoin(esModel, "por", "que", beforePrevious = "dime", inQuestion = false))
        // Protects real bigrams
        assertNull(repair.reviseJoin(esModel, "sobre", "todo", beforePrevious = null, inQuestion = false))
        assertNull(repair.reviseJoin(esModel, "por", "favor", beforePrevious = null, inQuestion = false))
    }
}
