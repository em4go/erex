package ly.anoma.hex.typing

import java.io.File
import ly.anoma.hex.keyboard.KeyboardLetters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpanishGrammarTest {
    private val esModel by lazy { TypingModel.file(File("src/main/assets/typing/es.hextm"), "es") }

    private fun esGrid(): KeyGrid {
        val rows = KeyboardLetters.rows("es")
        val columns = rows.maxOf { it.length }
        return KeyGrid(buildMap {
            for ((row, letters) in rows.withIndex()) for ((i, c) in letters.withIndex())
                if (c.isLetter()) put(c, KeyPoint(((columns - letters.length) / 2.0 + i + 0.5) * 40.0, (row + 0.5) * 56.0))
        }, 40.0, 56.0, KeyRect(64.76, 212.0, 303.1, 257.0))
    }

    private fun baseKey(c: Char): Char = when (c.lowercaseChar()) {
        'á', 'à', 'ä', 'â' -> 'a'
        'é', 'è', 'ë', 'ê' -> 'e'
        'í', 'ì', 'ï', 'î' -> 'i'
        'ó', 'ò', 'ö', 'ô' -> 'o'
        'ú', 'ù', 'ü', 'û' -> 'u'
        else -> c.lowercaseChar()
    }

    private fun tapToken(w: TypingWord, token: String, grid: KeyGrid) {
        for (c in token) {
            val lower = c.lowercaseChar()
            val explicit = lower !in grid.centres
            val p = grid.centres[if (explicit) baseKey(c) else lower] ?: error("No key for $c")
            if (explicit) w.explicit(c.toString()) else w.letter(c.toString(), p.x, p.y, grid)
        }
    }

    private fun simulateSentence(
        sentence: String,
        grid: KeyGrid = esGrid(),
        ending: Char = ' ',
    ): String {
        val repair = RetroactiveRepair()
        val policy = RetroactiveRepair.Policy(allowed = true, selection = false, after = "", field = repair.fieldEpoch, now = 1_000L)
        val w = TypingWord(SpatialDecoder(esModel), spatial = true).apply { repairMemory = repair }
        val out = StringBuilder()
        val parts = sentence.split(' ')
        for ((idx, token) in parts.withIndex()) {
            val endChar = if (idx == parts.lastIndex) ending else ' '
            w.reset(out.toString())
            tapToken(w, token, grid)
            val fix = w.finish(endChar, grid = grid, repair = policy)
            if (fix != null) {
                val trimLen = (fix.original.length - token.length).coerceAtLeast(0)
                if (trimLen > 0) out.setLength(out.length - trimLen)
                out.append(fix.replacement)
            } else {
                out.append(token)
            }
            if (idx < parts.lastIndex || endChar != ' ') out.append(endChar)
        }
        return out.toString()
    }

    @Test fun indirectInterrogativesAndGuards() {
        val grid = esGrid()
        assertEquals("no sé qué hacer", simulateSentence("no se que hacer", grid))
        assertEquals("dime dónde estás", simulateSentence("dime donde estas", grid))
        assertEquals("no entiendo por qué", simulateSentence("no entiendo por que", grid))
        assertEquals("dime cuándo vienes", simulateSentence("dime cuando vienes", grid))
        assertEquals("a ver quién viene", simulateSentence("a ver quien viene", grid))
        assertEquals("no entiendo cómo ocurrió", simulateSentence("no entiendo como ocurrio", grid))

        // False-positive guards
        assertEquals("dice que vienes", simulateSentence("dice que vienes", grid))
        assertEquals("creo que hacer", simulateSentence("creo que hacer", grid))
        assertEquals("no se puede", simulateSentence("no se puede", grid))
        assertEquals("no se ve", simulateSentence("no se ve", grid))
        assertEquals("lloro porque", simulateSentence("lloro por que", grid))
    }

    @Test fun diacriticsAndClassicConfusionsWithGuards() {
        val grid = esGrid()
        assertEquals("yo sé", simulateSentence("yo se", grid))
        assertEquals("lo sé", simulateSentence("lo se", grid))
        assertEquals("que me dé", simulateSentence("que me de", grid))
        assertEquals("un té", simulateSentence("un te", grid))
        assertEquals("té verde", simulateSentence("te verde", grid))
        assertEquals("a mí me", simulateSentence("a mi me", grid))
        assertEquals("para mí.", simulateSentence("para mi", grid, ending = '.'))
        assertEquals("con él.", simulateSentence("con el", grid, ending = '.'))
        assertEquals("él dijo", simulateSentence("el dijo", grid))
        assertEquals("tú sabes", simulateSentence("tu sabes", grid))
        assertEquals("y tú?", simulateSentence("y tu", grid, ending = '?'))
        assertEquals("creo que sí.", simulateSentence("creo que si", grid, ending = '.'))
        assertEquals("aún no", simulateSentence("aun no", grid))
        assertEquals("A ver si vienes", simulateSentence("Haber si vienes", grid))
        assertEquals("he hecho", simulateSentence("he echo", grid))
        assertEquals("no hay", simulateSentence("no ay", grid))
        assertEquals("el porqué", simulateSentence("el porque", grid))
        assertEquals("para ti", simulateSentence("para tí", grid))

        // Guards
        assertEquals("el tren", simulateSentence("el tren", grid))
        assertEquals("el mismo día", simulateSentence("el mismo dia", grid))
        assertEquals("tu casa", simulateSentence("tu casa", grid))
        assertEquals("para mi madre", simulateSentence("para mi madre", grid))
        assertEquals("puede haber problemas", simulateSentence("puede haber problemas", grid))
        assertEquals("te quiero", simulateSentence("te quiero", grid))
    }

    @Test fun spanishEuphony() {
        val grid = esGrid()
        assertEquals("padres e hijos", simulateSentence("padres y hijos", grid))
        assertEquals("español e inglés", simulateSentence("espanol y ingles", grid))
        assertEquals("uno u otro", simulateSentence("uno o otro", grid))
        assertEquals("ayer u hoy", simulateSentence("ayer o hoy", grid))
        assertEquals("siete u ocho", simulateSentence("siete o ocho", grid))

        // Guards: diphthong "hie-" stays "y"; sentence start keeps "Y", and the name is accented
        assertEquals("agua y hielo", simulateSentence("agua y hielo", grid))
        assertEquals("Y Inés", simulateSentence("Y Ines", grid))
    }

    @Test fun heldAccentNamesKeepTheirCapital() {
        // A name typed with a held accent keeps that accent and still takes its capital.
        assertEquals("José", simulateSentence("josé").trim())
        assertEquals("Tomás", simulateSentence("tomás").trim())
        // The name cue resolves "tomas" against the verb.
        assertEquals("mi amigo Tomás", simulateSentence("mi amigo tomas").trim())
        assertEquals("tú tomas", simulateSentence("tú tomas").trim())
    }

    @Test fun firstPersonPresentAndNounKeepTheirSpelling() {
        assertEquals("construyo", ContextWords.choice(esModel, "construyo", "yo", null, false))
        assertEquals("autentico", ContextWords.choice(esModel, "autentico", "yo", null, false))
        assertEquals("soluciono", ContextWords.choice(esModel, "soluciono", "yo", null, false))
        assertEquals("actualizo", ContextWords.choice(esModel, "actualizo", "yo", null, false))
        assertEquals("tenia", ContextWords.choice(esModel, "tenia", "la", null, false))
        assertEquals("venia", ContextWords.choice(esModel, "venia", "la", null, false))
        assertEquals("órdenes", ContextWords.choice(esModel, "ordenes", "las", null, false))
        assertEquals("ordenes", ContextWords.choice(esModel, "ordenes", "los", null, false))
        assertEquals("tenias", ContextWords.choice(esModel, "tenias", "las", null, false))
        assertEquals("tenías", ContextWords.choice(esModel, "tenias", "los", null, false))
        assertEquals("frío", ContextWords.choice(esModel, "frio", "yo", null, false))
        assertEquals("frío", ContextWords.choice(esModel, "frio", null, null, false))
        assertEquals("construyó", ContextWords.choice(esModel, "construyo", "él", null, false))
    }

    @Test fun expandedSpanishFixesWithoutAmbiguousHomographs() {
        val grid = esGrid()
        val w = TypingWord(SpatialDecoder(esModel), spatial = true)
        fun fixOf(word: String): String? {
            w.reset("")
            tapToken(w, word, grid)
            return w.replacement()
        }

        assertEquals("había", fixOf("habia"))
        assertEquals("fútbol", fixOf("futbol"))
        assertEquals("añadir", fixOf("anadir"))
        assertEquals("cigüeña", fixOf("ciguena"))
        assertEquals("ti", fixOf("tí"))

        // Ambiguous words remain uncorrected in isolation (null or the same spelling).
        fun assertKeeps(word: String) {
            val got = fixOf(word)
            assertTrue("$word became $got", got == null || got == word)
        }
        assertKeeps("seria")
        assertKeeps("cayo")
        assertFalse(spanishFixes.any { (k, v) -> k == v })
        assertTrue(spanishFixes.none { it.key in setOf("seria", "cayo", "sueno", "ultimo",
            "tenia", "tenias", "venia", "construyo", "incluyo", "autentico", "autentica",
            "debito", "credito", "creditos", "merito", "triangulo", "angulo", "angulos",
            "frio", "ordenes") })
    }

    @Test fun extendedPreviousWordRulesAndGuards() {
        fun prev(text: String, previous: String?, next: String, starts: Boolean = false) =
            SpanishGrammar.revisePrevious(text, previous, null, next, starts, esModel)
        assertEquals("él", prev("el", null, "invitó"))
        assertEquals("él", prev("el", null, "siempre"))
        assertNull(prev("el", null, "recién"))
        assertNull(prev("el", null, "dominó"))
        assertEquals("sé", prev("se", null, "que", starts = true))
        assertEquals("sé", prev("se", "no", "mucho"))
        assertEquals("dé", prev("de", "te", "miedo"))
        assertEquals("té", prev("te", "tomar", "algo"))
        assertEquals("perro", prev("pero", "el", "ladra"))
        assertEquals("tú", prev("tu", null, "has"))
        assertEquals("sí", prev("si", null, "que", starts = true))
        assertEquals("está", prev("esta", null, "bien"))
        assertEquals("está", prev("esta", null, "en"))
        // Guards: valid unaccented readings must stay.
        assertNull(prev("aun", "y", "así"))
        assertNull(prev("esta", null, "casa"))
        assertNull(prev("el", null, "tren"))
        assertNull(prev("tu", null, "casa"))
    }

    @Test fun explicitAccentedWordsStayAsTyped() {
        assertEquals("de qué color", simulateSentence("de qué color").trim())
        assertEquals("el césped esté cortado", simulateSentence("el césped esté cortado").trim())
        assertEquals("por cuánto tiempo", simulateSentence("por cuánto tiempo").trim())
    }



}
