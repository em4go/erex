package ly.anoma.hex.typing

import java.io.File
import ly.anoma.hex.keyboard.KeyboardLetters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccentPrefixCompletionTest {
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
            val lower = c.lowercaseChar()
            val p = grid.centres[lower] ?: error("No key for $c")
            letter(c.toString(), p.x, p.y, grid)
        }
    }

    private fun completionsFor(prefix: String, swears: Boolean = false, previous: Int = -1): List<String> =
        esModel.completions(prefix, swears, previous).map { esModel.text(it) }

    @Test fun typingModelCompletionsFoldAccentsAndEnye() {
        assertTrue("película" in completionsFor("pelic"))
        assertTrue("teléfono" in completionsFor("telef"))
        assertTrue("rápidamente" in completionsFor("rapida"))
        assertTrue("español" in completionsFor("espan"))
        assertTrue("mañana" in completionsFor("manan"))
        assertTrue("miércoles" in completionsFor("mierc"))
    }

    @Test fun explicitAccentsAndEnyeStayStrict() {
        val manan = completionsFor("mañ")
        assertTrue(manan.isNotEmpty())
        assertTrue(manan.all { it.startsWith("mañ") })
        assertFalse(manan.any { it.startsWith("man") })

        val tele = completionsFor("telé")
        assertTrue(tele.isNotEmpty())
        assertTrue(tele.all { it.startsWith("telé") })
        assertFalse(tele.any { it.startsWith("tele") })
    }

    @Test fun exactDictionaryIndexLookupIsUnchanged() {
        assertEquals(-1, esModel.index("telefono"))
        assertEquals(-1, esModel.index("manana"))
        assertTrue(esModel.index("teléfono") >= 0)
        assertTrue(esModel.index("mañana") >= 0)
    }

    @Test fun completionsAfterIncludesAccentedMatchesWithContext() {
        val la = esModel.index("la")
        val pel = esModel.completionsAfter("pel", la, swears = false).map { esModel.text(it) }
        assertTrue("Expected película in $pel", "película" in pel)

        val el = esModel.index("el")
        val tel = esModel.completionsAfter("tel", el, swears = false).map { esModel.text(it) }
        assertTrue("Expected teléfono in $tel", "teléfono" in tel)
    }

    @Test fun continuationsIncludeFoldedAccentPaths() {
        val mass = esModel.continuations("peli")!!
        val cCode = esModel.code('c')
        assertTrue("Expected positive continuation mass for 'c' after 'peli'", mass[cCode] > 0.0)
    }

    @Test fun typingWordStripSurfacesAccentedCompletionsImmediately() {
        val grid = esGrid()
        val w = TypingWord(SpatialDecoder(esModel), spatial = true)
        for ((typed, expected) in listOf("pelic" to "película", "telef" to "teléfono", "espan" to "español")) {
            val strip = w.type(grid, typed).strip(autocorrect = false).map { it.text }
            assertTrue("Expected $expected in strip for '$typed': $strip", expected in strip)
        }
    }

    @Test fun personalLanguageModelCompletionsFoldAccentsAndKeepExplicitStrict() {
        val plm = PersonalLanguageModel { 100L * 86_400_000L }
        repeat(4) {
            plm.record("es", "mis", "teléfonos")
            plm.record("es", "muy", "rápidamente")
            plm.record("es", "hasta", "mañana")
            plm.record("es", "una", "manada")
        }
        assertTrue("teléfonos" in plm.completions("es", "telef", "mis", limit = 3))
        assertTrue("rápidamente" in plm.completions("es", "rapida", "muy", limit = 3))
        assertTrue("mañana" in plm.completions("es", "manan", "hasta", limit = 3))

        val strict = plm.completions("es", "mañ", "hasta", limit = 3)
        assertEquals(listOf("mañana"), strict)
        assertFalse("manada" in strict)
    }

    @Test fun personalWordsCompletionsFoldAccentsAndKeepExplicitStrict() {
        val personal = PersonalWords(esModel, listOf("Álvaro", "Íñigo", "Mónica", "Ñoquis", "Manada"), emptyMap())
        assertEquals(listOf("Álvaro"), personal.completions("alvar", 4))
        assertEquals(listOf("Íñigo"), personal.completions("inig", 4))
        assertEquals(listOf("Mónica"), personal.completions("monic", 4))
        assertEquals(listOf("Ñoquis"), personal.completions("noqu", 4))
        assertEquals(listOf("Íñigo"), personal.completions("íñ", 4))
    }
}
