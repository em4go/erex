package ly.anoma.hex.typing

import java.io.File
import ly.anoma.hex.keyboard.KeyboardLetters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpanishIntelligenceTest {
    private val esModel by lazy { TypingModel.file(File("src/main/assets/typing/es.hextm"), "es") }
    private val enModel by lazy { TypingModel.file(File("src/main/assets/typing/en.hextm"), "en") }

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

    @Test fun spanishContextWordsDecidesDiacritics() {
        assertTrue(ContextWords.decides("es"))
        assertTrue(ContextWords.keepsTypedAccent("es", "sí"))
        assertFalse(ContextWords.keepsTypedAccent("es", "si"))
        // "no esta bien" -> "está"
        assertEquals("está", ContextWords.choice(esModel, "esta", "no", "bien", startsSentence = false))
        // "esta casa" stays "esta" (null)
        assertNull(ContextWords.choice(esModel, "esta", "en", "casa", startsSentence = false))
        // "para el" vs "el perro": "el perro" stays "el"
        assertNull(ContextWords.choice(esModel, "el", null, "perro", startsSentence = true))
        // "con el" followed by "y" or similar where él is strongly preferred
        assertEquals("más", ContextWords.choice(esModel, "mas", "mucho", "grande", startsSentence = false))
    }

    @Test fun spanishFixesAndShorthand() {
        val grid = esGrid()
        val w = TypingWord(SpatialDecoder(esModel), spatial = true)
        assertEquals("también", w.type(grid, "tambien").replacement())
        assertEquals("porque", w.type(grid, "poruqe").replacement())
        assertEquals("español", w.type(grid, "espanol").replacement())
        assertEquals("España", w.type(grid, "espana").replacement())
        // Shorthand stays untouched
        assertNull(w.type(grid, "jajaja").replacement())
        assertNull(w.type(grid, "porfa").replacement())
        assertNull(w.type(grid, "finde").replacement())
        // Brands take their spelling from es.spellings; the shorthand no longer holds them.
        assertEquals("Bizum", w.type(grid, "bizum").replacement())
        assertEquals("WhatsApp", w.type(grid, "whatsapp").replacement())
        assertEquals("TikTok", w.type(grid, "tiktok").replacement())
        // No identity entries in spanishFixes
        for ((k, v) in spanishFixes) assertFalse("Identity fix for $k", k == v)
    }

    /** A news name without its accent must not make the keyboard capitalise it over the model's
     * accented word ("darias" beside "darías"); "asad" is an imperative, not the name Asad. */
    @Test fun spanishCapitalisationGuardKeepsAccentedModelWords() {
        val grid = esGrid()
        val w = TypingWord(SpatialDecoder(esModel), spatial = true)
        val wants = mapOf("darias" to "darías", "conte" to "conté", "mori" to "morí",
            "rei" to "reí", "dean" to "deán", "dragon" to "dragón",
            "guardian" to "guardián", "mali" to "malí")
        for ((typed, want) in wants) assertEquals(want, w.type(grid, typed).replacement())
        assertNull(w.type(grid, "asad").replacement())
        for (typed in listOf("falcon", "inter")) {
            assertNotEquals(typed.replaceFirstChar { it.uppercase() }, w.type(grid, typed).replacement())
        }
    }

    /** B1 puts the accented names in the model, so typing the plain form restores the accent and
     * capital instead of only capitalising the plain spelling. */
    @Test fun accentedModelNamesRestoreTheirAccent() {
        val grid = esGrid()
        val w = TypingWord(SpatialDecoder(esModel), spatial = true)
        // "tomas"/"tomás" stay ambiguous: the verb is a model word too.
        for ((typed, want) in mapOf("mexico" to "México", "bogota" to "Bogotá",
            "medellin" to "Medellín", "jose" to "José",
            "lopez" to "López", "america" to "América", "alvarez" to "Álvarez",
            "oscar" to "Óscar", "abalos" to "Ábalos", "angela" to "Ángela",
            "avila" to "Ávila", "alex" to "Álex")) {
            assertEquals(want, w.type(grid, typed).replacement())
        }
    }

    @Test fun startsSentenceHandlesSpanishInvertedPunctuation() {
        assertTrue(TypingWord.startsSentence("¿"))
        assertTrue(TypingWord.startsSentence("¡"))
        assertTrue(TypingWord.startsSentence("Hola. ¿"))
        assertTrue(TypingWord.startsSentence("Hola\n¡"))
        assertFalse(TypingWord.startsSentence("Oye, ¿"))
        assertFalse(TypingWord.startsSentence("Dime ¡"))
    }

    @Test fun spanishEmojiSuggestionsAndSearch() {
        val enLines = File("src/main/assets/emoji/suggestions-en.txt").readLines()
        val esLines = File("src/main/assets/emoji/suggestions-es.txt").readLines()
        val keywords = EmojiKeywords.parseMulti(mapOf("en" to enLines.asSequence(), "es" to esLines.asSequence()))
        assertEquals("❤️", keywords.match("corazón", "es"))
        assertEquals("❤️", keywords.match("corazon", "es"))
        assertEquals("☕", keywords.match("café", "es"))
        assertEquals("😂", keywords.match("jajaja", "es"))
        assertEquals("🔥", keywords.match("fuego", "es"))
        assertEquals("❤️", keywords.match("heart", "en"))
        assertNull(keywords.match("heart", "es"))

        val searchEn = File("src/main/assets/emoji/search-en.txt").readLines()
        val searchEs = File("src/main/assets/emoji/search-es.txt").readLines()
        val search = EmojiSearch.parse(searchEn.asSequence()).withExtraKeywords(searchEs.asSequence())
        assertTrue("🔥" in search.search("fuego"))
        assertTrue("🐶" in search.search("perro"))
        assertTrue("❤️" in search.search("corazón"))
        assertTrue("🍺" in search.search("cerveza"))
        assertTrue("🔥" in search.search("fire"))
        // Emoji 17.0 (Android 16) coverage in Spanish search, suggestions, and picker category CSV
        assertTrue("🫪" in search.search("deformada"))
        assertTrue("🫪" in search.search("distorsionada"))
        assertTrue("🫍" in search.search("orca"))
        assertEquals("🫍", keywords.match("orca", "es"))
        assertTrue(File("src/main/res/raw/emoji_category_emotions.csv").readText().contains("🫪"))
    }

    @Test fun personalLanguageModelLearnsAndRoundTrips() {
        val model = PersonalLanguageModel()
        repeat(3) {
            model.record("es", "buenos", "días")
            model.record("es", "qué", "tal")
        }
        assertEquals(listOf("días"), model.nextWords("es", "buenos"))
        assertEquals(listOf("tal"), model.nextWords("es", "qué"))
        assertTrue("días" in model.completions("es", "dí", "buenos"))

        val restored = PersonalLanguageModel.deserialize(model.serialize())
        assertEquals(listOf("días"), restored.nextWords("es", "buenos"))
        assertEquals(listOf("tal"), restored.nextWords("es", "qué"))

        // Integrated in TypingWord.predictions
        val w = TypingWord(SpatialDecoder(esModel), spatial = true).apply { personalLanguage = restored }
        val preds = w.predictions("buenos ")
        assertEquals("días", preds.firstOrNull())
    }

    @Test fun bilingualEnglishAlongsideSpanish() {
        val grid = esGrid()
        val w = TypingWord(SpatialDecoder(esModel), spatial = true).apply {
            secondary = SpatialDecoder(enModel)
        }
        // English words stay recognized and uncorrected in Spanish layout
        assertTrue(w.knows("meeting"))
        assertTrue(w.knows("deploy"))
        assertTrue(w.knows("weekend"))
        assertNull(w.type(grid, "meeting").replacement())
        assertNull(w.type(grid, "deploy").replacement())
        assertNull(w.type(grid, "weekend").replacement())
        // English contractions fix when not a Spanish word
        assertEquals("don't", w.type(grid, "dont").replacement())
        // Spanish words still work normally
        assertEquals("también", w.type(grid, "tambien").replacement())
        assertNotNull(w.type(grid, "meeti").strip().firstOrNull { it.text == "meeting" })
        // A word the Spanish model already knows — core ("momento") or listed spelling ("realmen") —
        // gets no English fix, and Spanish completions win the strip on cost: "momentos" ranks ahead of
        // the English "momentous" (language cost plus the switch penalty), never the other way round.
        assertNull(w.type(grid, "momento").replacement())
        val momentoStrip = w.type(grid, "momento").strip().map { it.text }
        assertTrue(
            momentoStrip.none { it.equals("momentous", ignoreCase = true) } ||
                momentoStrip.indexOfFirst { it.equals("momentos", ignoreCase = true) } <
                    momentoStrip.indexOfFirst { it.equals("momentous", ignoreCase = true) },
        )
        assertTrue(w.type(grid, "realmen").replacement() != "real men")
        // After an English word the switch penalty drops, so English completions compete on cost alone.
        assertTrue(w.type(grid, "meeti", before = "the ").strip().any { it.text == "meeting" })
        // Spanish grammar fixes do not fire in an English context: "menu" stays "menu" after "the",
        // and "meeti" is not Spanish-corrected away from the English reading.
        assertNull(w.type(grid, "menu", before = "the ").replacement())
        assertNotEquals("metí", w.type(grid, "meeti", before = "the ").replacement())
        // Next words after an English word are English, not Spanish starters.
        val afterThe = w.type(grid, "the", before = "").predictions("the ")
        assertTrue(afterThe.none { it in setOf("yo", "el", "la", "de", "que") })
        // Three English-only commits make the context strongly secondary: a listed Spanish spelling
        // ("album") is then vetoed rather than accent-fixed, until Spanish words take the margin back.
        val conf = BilingualConfidence(monotonicMs = { 0L }, wallMs = { 0L }).apply { attach("es") }
        val strong = TypingWord(SpatialDecoder(esModel), spatial = true).apply {
            secondary = SpatialDecoder(enModel)
            bilingualConfidence = conf
        }
        repeat(3) { strong.noteBilingualCommit("meeting", BilingualMode.SPACE) }
        assertTrue(strong.stronglySecondary)
        assertNull(strong.type(grid, "album", before = "the meeting is ").replacement())
        repeat(2) { strong.noteBilingualCommit("gracias", BilingualMode.SPACE) }
        assertFalse(strong.stronglySecondary)
    }

    @Test fun bilingualEnglishSwipeAlongsideSpanish() {
        val grid = esGrid()
        val esDecoder = SpatialDecoder(esModel)
        val enDecoder = SpatialDecoder(enModel)
        val reader = esDecoder.swipe.apply { prepare(swears = false, secondaryDecoder = enDecoder) }

        fun swipe(word: String, previous: String? = null): List<String> {
            val pts = ArrayList<Pair<Double, Double>>()
            val keys = word.map { grid.centres[it]!! }
            for (i in 0 until keys.size - 1) {
                val p0 = keys[i]
                val p1 = keys[i + 1]
                for (step in 0..4) {
                    val t = step / 5.0
                    pts.add((p0.x + (p1.x - p0.x) * t) to (p0.y + (p1.y - p0.y) * t))
                }
            }
            pts.add(keys.last().x to keys.last().y)
            val xs = DoubleArray(pts.size) { pts[it].first }
            val ys = DoubleArray(pts.size) { pts[it].second }
            return reader.ranked(reader.decode(xs, ys, null, pts.size, grid, previous, 5).candidates)
        }

        // Spanish swipes remain #1
        assertEquals("hola", swipe("hola").first())
        assertEquals("gracias", swipe("gracias").first())
        assertEquals("porque", swipe("porque").first())

        // English swipes decode cleanly on the Spanish layout
        assertEquals("tomorrow", swipe("tomorrow").first())
        assertEquals("meeting", swipe("meeting").first())
        assertEquals("weekend", swipe("weekend").first())
        assertEquals("awesome", swipe("awesome").first())

        // Proper casing for swiped English words
        val w = TypingWord(esDecoder, spatial = true).apply { secondary = enDecoder }
        assertEquals("I'm", w.swiped("i'm", null))
        assertEquals("Friday", w.swiped("friday", null))
    }
}
