package ly.anoma.hex.typing

import java.io.File
import ly.anoma.hex.keyboard.KeyboardLetters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpanishEncliticsTest {
    private val esModel by lazy { TypingModel.file(File("src/main/assets/typing/es.hextm"), "es") }

    private fun esGrid(): KeyGrid {
        val rows = KeyboardLetters.rows("es")
        val columns = rows.maxOf { it.length }
        return KeyGrid(buildMap {
            for ((row, letters) in rows.withIndex()) for ((i, c) in letters.withIndex())
                if (c.isLetter()) put(c, KeyPoint(((columns - letters.length) / 2.0 + i + 0.5) * 40.0, (row + 0.5) * 56.0))
        }, 40.0, 56.0, KeyRect(64.76, 212.0, 303.1, 257.0))
    }

    @Test fun fixesGerundsWithEnclitics() {
        assertEquals("hablándole", SpanishEnclitics.fix("hablandole", esModel))
        assertEquals("dándoselo", SpanishEnclitics.fix("dandoselo", esModel))
        assertEquals("haciéndolo", SpanishEnclitics.fix("haciendolo", esModel))
        assertEquals("diciéndome", SpanishEnclitics.fix("diciendome", esModel))
        assertEquals("oyéndolo", SpanishEnclitics.fix("oyendolo", esModel))
    }

    @Test fun fixesInfinitivesWithTwoEncliticsOrHiatus() {
        assertEquals("decírmelo", SpanishEnclitics.fix("decirmelo", esModel))
        assertEquals("dárselo", SpanishEnclitics.fix("darselo", esModel))
        assertEquals("hacértelo", SpanishEnclitics.fix("hacertelo", esModel))
        // 1 clitic on normal infinitive keeps no accent
        assertNull(SpanishEnclitics.fix("hablarme", esModel))
        assertNull(SpanishEnclitics.fix("hacerlo", esModel))
        // Hiatus infinitive -ír takes accent even with 1 clitic
        assertEquals("oírme", SpanishEnclitics.fix("oirme", esModel))
        assertEquals("reírse", SpanishEnclitics.fix("reirse", esModel))
    }

    @Test fun fixesImperativesAndMonos() {
        assertEquals("cuéntamelo", SpanishEnclitics.fix("cuentamelo", esModel))
        assertEquals("cuéntame", SpanishEnclitics.fix("cuentame", esModel))
        assertEquals("pásamelo", SpanishEnclitics.fix("pasamelo", esModel))
        assertEquals("mándame", SpanishEnclitics.fix("mandame", esModel))
        assertEquals("dímelo", SpanishEnclitics.fix("dimelo", esModel))
        assertEquals("dámelo", SpanishEnclitics.fix("damelo", esModel))
        assertEquals("házmelo", SpanishEnclitics.fix("hazmelo", esModel))
        assertEquals("pónmelo", SpanishEnclitics.fix("ponmelo", esModel))
        assertEquals("tráeme", SpanishEnclitics.fix("traeme", esModel))
        assertEquals("escríbeme", SpanishEnclitics.fix("escribeme", esModel))
        assertEquals("espérame", SpanishEnclitics.fix("esperame", esModel))
        assertEquals("vámonos", SpanishEnclitics.fix("vamonos", esModel))
        assertEquals("sentémonos", SpanishEnclitics.fix("sentemonos", esModel))
        // Ambiguous noun/imperative already in core lexicon stays untouched
        assertNull(SpanishEnclitics.fix("tomate", esModel))
    }

    @Test fun leavesTwoSyllableLlanaCliticsAndNonVerbsAlone() {
        assertNull(SpanishEnclitics.fix("dime", esModel))
        assertNull(SpanishEnclitics.fix("dame", esModel))
        assertNull(SpanishEnclitics.fix("hazme", esModel))
        assertNull(SpanishEnclitics.fix("estate", esModel))
        assertNull(SpanishEnclitics.fix("perolo", esModel))
        // Already accented words stay untouched
        assertNull(SpanishEnclitics.fix("cuéntamelo", esModel))
    }

    @Test fun typingWordAppliesSpanishEnclitics() {
        val grid = esGrid()
        val w = TypingWord(SpatialDecoder(esModel), spatial = true)
        w.reset("")
        for (c in "dandoselo") {
            val p = grid.centres[c]!!
            w.letter(c.toString(), p.x, p.y, grid)
        }
        assertEquals("dándoselo", w.replacement())
    }
}
