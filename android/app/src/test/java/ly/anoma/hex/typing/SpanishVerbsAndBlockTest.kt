package ly.anoma.hex.typing

import java.io.File
import ly.anoma.hex.keyboard.KeyboardLetters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpanishVerbsAndBlockTest {
    private val esModel by lazy { TypingModel.file(File("src/main/assets/typing/es.hextm"), "es") }

    private fun esGrid(): KeyGrid {
        val rows = KeyboardLetters.rows("es")
        val columns = rows.maxOf { it.length }
        return KeyGrid(buildMap {
            for ((row, letters) in rows.withIndex()) for ((i, c) in letters.withIndex())
                if (c.isLetter()) put(c, KeyPoint(((columns - letters.length) / 2.0 + i + 0.5) * 40.0, (row + 0.5) * 56.0))
        }, 40.0, 56.0, KeyRect(64.76, 212.0, 303.1, 257.0))
    }

    @Test fun spanishPastVsPresentVerbCues() {
        assertEquals("pasó", ContextWords.choice(esModel, "paso", "ayer", null, startsSentence = false))
        assertEquals("llamó", ContextWords.choice(esModel, "llamo", "anoche", null, startsSentence = false))
        assertEquals("llegó", ContextWords.choice(esModel, "llego", "él", null, startsSentence = false))
        assertEquals("habló", ContextWords.choice(esModel, "hablo", "ella", null, startsSentence = false))
        assertEquals("terminó", ContextWords.choice(esModel, "termino", "se", null, startsSentence = false))
        assertEquals("contestó", ContextWords.choice(esModel, "contesto", "nadie", null, startsSentence = false))
        assertEquals("olvidó", ContextWords.choice(esModel, "olvido", "se", null, startsSentence = false))

        assertNull(ContextWords.choice(esModel, "paso", "yo", null, startsSentence = false))
        assertNull(ContextWords.choice(esModel, "llego", "ahora", null, startsSentence = false))
        assertNull(ContextWords.choice(esModel, "trabajo", "siempre", null, startsSentence = false))

        // Determiner + noun stays unaccented
        assertNull(ContextWords.choice(esModel, "paso", "el", null, startsSentence = false))
        assertNull(ContextWords.choice(esModel, "cambio", "un", null, startsSentence = false))
        assertNull(ContextWords.choice(esModel, "trabajo", "mi", null, startsSentence = false))

        // sab\u00eda / hac\u00eda cues vs preposition "hacia"
        assertEquals("sabía", ContextWords.choice(esModel, "sabia", "no", null, startsSentence = false))
        assertEquals("hacía", ContextWords.choice(esModel, "hacia", "yo", null, startsSentence = false))
        assertNull(ContextWords.choice(esModel, "hacia", "caminaba", "la", startsSentence = false))
    }

    @Test fun blockedWordSetNormalizesAndSeparatesLanguages() {
        val blocked = BlockedWordSet()
        assertTrue(blocked.block("es", " Cómputo "))
        assertFalse(blocked.block("es", "cómputo"))
        assertTrue(blocked.isBlocked("es", "cómputo"))
        assertFalse(blocked.isBlocked("en", "cómputo"))

        blocked.clear()
        assertFalse(blocked.isBlocked("es", "cómputo"))
    }

    @Test fun typingWordAndSwipeReaderHideUserBlockedSuggestions() {
        val grid = esGrid()
        val blocked = BlockedWordSet().apply { block("es", "también") }
        val w = TypingWord(SpatialDecoder(esModel), spatial = true).apply {
            userBlocked = { blocked.isBlocked("es", it) }
        }
        w.reset("")
        for (c in "tambien") {
            val p = grid.centres[c]!!
            w.letter(c.toString(), p.x, p.y, grid)
        }
        assertNull(w.replacement())
        assertTrue(w.strip().none { it.text.equals("también", ignoreCase = true) })

        // Predictions also skip blocked words
        val blockedPred = BlockedWordSet().apply { block("es", "días") }
        val personal = PersonalLanguageModel().apply {
            repeat(4) { record("es", "buenos", "días") }
        }
        val wp = TypingWord(SpatialDecoder(esModel), spatial = true).apply {
            personalLanguage = personal
            userBlocked = { blockedPred.isBlocked("es", it) }
        }
        assertFalse("días" in wp.predictions("buenos "))

        // SwipeReader omits blocked candidates from ranked output
        val swipeBlocked = BlockedWordSet().apply { block("es", "hola") }
        val reader = SpatialDecoder(esModel).swipe.apply {
            prepare(swears = false, blocked = { swipeBlocked.isBlocked("es", it) })
        }
        val keys = "hola".map { grid.centres[it]!! }
        val pts = ArrayList<Pair<Double, Double>>()
        for (i in 0 until keys.size - 1) {
            val p0 = keys[i]; val p1 = keys[i + 1]
            for (step in 0..4) {
                val t = step / 5.0
                pts.add((p0.x + (p1.x - p0.x) * t) to (p0.y + (p1.y - p0.y) * t))
            }
        }
        pts.add(keys.last().x to keys.last().y)
        val xs = DoubleArray(pts.size) { pts[it].first }
        val ys = DoubleArray(pts.size) { pts[it].second }
        val ranked = reader.ranked(reader.decode(xs, ys, null, pts.size, grid, null, 5).candidates)
        assertTrue(ranked.none { it.equals("hola", ignoreCase = true) })
    }
}
