package ly.anoma.hex.typing

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Keyboard › Swipe typing reads your own words beside the model's, so a word you kept from the strip (Android's
 * personal dictionary, written by Labs › Keyboard › Learn new words) can be swiped. */
class PersonalSwipeTest {
    private val esModel by lazy { TypingModel.file(File("src/main/assets/typing/es.hextm"), "es") }
    private val enModel by lazy { TypingModel.file(File("src/main/assets/typing/en.hextm"), "en") }

    private fun swipeGrid(language: String): KeyGrid {
        val rows = ly.anoma.hex.keyboard.KeyboardLetters.rows(language)
        val columns = maxOf(rows[0].length, rows[1].length)
        return KeyGrid(buildMap {
            for ((r, row) in rows.withIndex()) for ((i, c) in row.withIndex())
                if (c.isLetter()) put(c, KeyPoint(((columns - row.length) / 2.0 + i + 0.5) * 107.2, (r + 0.5) * 155.0))
        }, 107.2, 155.0)
    }

    private fun swipe(word: String, grid: KeyGrid, step: Double = 16.0): Triple<DoubleArray, DoubleArray, DoubleArray?> {
        val keys = ArrayList<KeyPoint>()
        for (c in word.lowercase()) {
            val letters = grid.centres[c]?.let { c.toString() }
                ?: java.text.Normalizer.normalize(c.toString(), java.text.Normalizer.Form.NFD).take(1)
            for (l in letters) grid.centres[l]?.let { if (keys.lastOrNull() != it) keys.add(it) }
        }
        val xs = ArrayList<Double>(); val ys = ArrayList<Double>(); val ts = ArrayList<Double>()
        xs.add(keys[0].x); ys.add(keys[0].y); ts.add(0.0)
        for (k in 1 until keys.size) {
            val a = keys[k - 1]; val b = keys[k]
            val n = maxOf(1, kotlin.math.ceil(Math.hypot(b.x - a.x, b.y - a.y) / step).toInt())
            for (i in 1..n) {
                xs.add(a.x + (b.x - a.x) * i / n); ys.add(a.y + (b.y - a.y) * i / n)
                ts.add(ts.last() + step / 750)
            }
        }
        return Triple(xs.toDoubleArray(), ys.toDoubleArray(), ts.toDoubleArray())
    }

    private fun SwipeReader.read(word: String, grid: KeyGrid): List<String> {
        val (xs, ys, ts) = swipe(word, grid)
        return ranked(decode(xs, ys, ts, xs.size, grid, null, 4).candidates)
    }

    @Test fun aWordYouTaughtByTappingCanBeSwiped() {
        val grid = swipeGrid("es")
        val spatial = SpatialDecoder(esModel)
        spatial.personal = PersonalWords(esModel, listOf("zorblax"), emptyMap())
        val reader = spatial.swipe.apply { prepare(swears = false) }
        assertEquals("zorblax", reader.read("zorblax", grid).first())
    }

    @Test fun aBrandWithItsOwnSpellingCanBeSwiped() {
        val grid = swipeGrid("es")
        val reader = SpatialDecoder(esModel).swipe.apply { prepare(swears = false) }
        assertEquals("GitHub", reader.read("github", grid).first())
    }

    /** Labs › Keyboard › Tolerant swipes: the lab selects the wider parameter set, and off selects the
     * decoder's benchmark-tuned defaults. */
    @Test fun theTolerantLabSelectsTheLenientParameters() {
        val reader = SpatialDecoder(esModel).swipe
        reader.prepare(false, lenient = true)
        assertEquals(SwipeDecoder.Parameters.Lenient, reader.parameters)
        reader.prepare(false)
        assertEquals(SwipeDecoder.Parameters(), reader.parameters)
    }

    /** A sentence's first word has no word before it, but it still has the neural model's score: "El"
     * (article) and "Él" (pronoun) share a path, and the model tells them apart at a sentence's start. */
    @Test fun aSentenceStartUsesTheNeuralModelToo() {
        val grid = swipeGrid("es")
        val reader = SpatialDecoder(esModel).swipe
        reader.prepare(false, null, object : NeuralLanguageModel {
            override val language = "es"
            override fun predict(contextWords: List<String>, prefix: String, limit: Int) = emptyList<String>()
            override fun scoreWords(contextWords: List<String>, candidates: List<String>) =
                FloatArray(candidates.size) { if (candidates[it] == "él") 0f else -10f }
        }, null)
        val (xs, ys, ts) = swipe("el", grid)
        val reading = reader.decode(xs, ys, ts, xs.size, grid, null, 8)
        assertEquals("él", reader.ranked(reading.candidates, emptyList()).first())
    }

    /** Labs › Keyboard › Learn your phrases (on by default in Erex): a word you keep committing with the
     * keys ("subagentes", absent from the model) joins the swipe candidates beside your own words, priced
     * by habit — before this it completed in the tap strip but could never be swiped. */
    @Test fun aWordLearnedFromYourPhrasesCanBeSwiped() {
        val grid = swipeGrid("es")
        val learned = PersonalLanguageModel { 100L * 86_400_000L }.apply {
            repeat(5) { record("es", "los", "subagentes") }
        }
        val reader = SpatialDecoder(esModel).swipe.apply { prepare(false, null, null, learned) }
        assertEquals("subagentes", reader.read("subagentes", grid).first())
    }

    @Test fun learnedWordsRebuildWhenTheModelChanges() {
        val grid = swipeGrid("es")
        val learned = PersonalLanguageModel { 100L * 86_400_000L }
        val reader = SpatialDecoder(esModel).swipe.apply { prepare(false, null, null, learned) }
        assertTrue("subagentes" !in reader.read("subagentes", grid))
        repeat(5) { learned.record("es", "los", "subagentes") }
        reader.prepare(false, null, null, learned)
        assertEquals("subagentes", reader.read("subagentes", grid).first())
    }

    @Test fun bilingualSwipeFindsEnglishWordsLearnedInEnglishContext() {
        val grid = swipeGrid("es")
        val learned = PersonalLanguageModel { 100L * 86_400_000L }.apply {
            repeat(5) { record("en", "the", "Zorbex", sentenceStart = false) }
        }
        val reader = SpatialDecoder(esModel).swipe.apply {
            prepare(false, secondaryDecoder = SpatialDecoder(enModel), personalLanguage = learned)
        }
        val (xs, ys, ts) = swipe("zorbex", grid)
        val reading = reader.decode(xs, ys, ts, xs.size, grid, "the", 8)
        val ranked = reader.ranked(reading.candidates, listOf("the"))
        assertTrue("Expected Zorbex in $ranked", ranked.any { it.equals("Zorbex", ignoreCase = true) })
    }

    @Test fun withoutYourWordsTheSameSwipeDoesNotReadIt() {
        val grid = swipeGrid("es")
        val reader = SpatialDecoder(esModel).swipe.apply { prepare(swears = false) }
        assertTrue("zorblax" !in reader.read("zorblax", grid))
    }
}
