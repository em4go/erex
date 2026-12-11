package ly.anoma.hex.typing

import java.io.File
import java.text.Normalizer
import java.util.Locale
import ly.anoma.hex.keyboard.KeyboardLetters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Bilingual (Spanish primary + English secondary) typing quality measured against the real models:
 * a fixed corpus of Spanish, English-on-Spanish-layout and code-switched sentences, typed letter by
 * letter at key centres (and with seeded offsets). Hard gate: zero wrong-language autocorrect flips.
 * Direct [TypingWord.letter] taps bypass the IME's likelier-key neighbour claim, so offset numbers are
 * a decoder-level lower bound, not the full keyboard. Thresholds are calibration-starting points
 * (ratchet only, like thresholds.json); the flip gate and the critical list need no calibration.
 * Note: next-word predictions() now merges the secondary under an English context; the EN next-word
 * rate is still reported separately from the hard ES threshold until it has a recorded baseline.
 */
class BilingualTypingQualityTest {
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

    private val grid by lazy { esGrid() }

    private fun bilingual() = TypingWord(SpatialDecoder(esModel), spatial = true)
        .apply { secondary = SpatialDecoder(enModel) }

    /** Accents typed as their base key, ñ kept (it has its own key). */
    private fun typedForm(word: String): String = word.lowercase(Locale.ROOT).map { c ->
        if (c == 'ñ') c else Normalizer.normalize(c.toString(), Normalizer.Form.NFD)
            .filterNot { Character.getType(it) == Character.NON_SPACING_MARK.toInt() }
    }.joinToString("")

    private fun fold(word: String): String = typedForm(word)

    private fun TypingWord.type(text: String, before: String = "", dx: Double = 0.0, dy: Double = 0.0) = also {
        reset(before)
        for (c in text) {
            val lower = c.lowercaseChar()
            val p = grid.centres[lower] ?: error("No key for $c")
            letter(c.toString(), p.x + dx, p.y + dy, grid)
        }
    }

    private enum class Lang { ES, EN }

    private data class Word(val text: String, val lang: Lang)

    private fun sentence(text: String, lang: Lang) = text.split(' ').map { Word(it, lang) }

    private val corpus: List<List<Word>> = listOf(
        sentence("mañana tenemos una reunión importante en la oficina", Lang.ES),
        sentence("el tren llega tarde por la lluvia de esta mañana", Lang.ES),
        sentence("gracias por tu ayuda con el trabajo de ayer", Lang.ES),
        sentence("necesito comprar pan leche y café para el desayuno", Lang.ES),
        sentence("dónde está la estación de tren más cercana", Lang.ES),
        sentence("mi hermana viene el viernes y se queda todo el fin de semana", Lang.ES),
        sentence("no puedo hablar ahora porque estoy en una reunión", Lang.ES),
        sentence("recibí tu correo esta mañana y ya lo leí", Lang.ES),
        sentence("vamos a cenar en casa de mis padres el sábado", Lang.ES),
        sentence("siempre desayuno café con tostadas antes de trabajar", Lang.ES),
        sentence("the meeting is tomorrow morning at nine", Lang.EN),
        sentence("can you send me the document after lunch", Lang.EN),
        sentence("we need to deploy the update before friday", Lang.EN),
        sentence("i will call you when i get home tonight", Lang.EN),
        sentence("thanks for your help with the project yesterday", Lang.EN),
        sentence("the train is late because of the rain today", Lang.EN),
        sentence("please check your email and let me know", Lang.EN),
        sentence("we should finish the report before the weekend", Lang.EN),
        sentence("she bought a new book about the history of spain", Lang.EN),
        sentence("it is very hot today and there is no wind", Lang.EN),
        listOf(
            Word("el", Lang.ES), Word("meeting", Lang.EN), Word("es", Lang.ES),
            Word("tomorrow", Lang.EN), Word("por", Lang.ES), Word("la", Lang.ES), Word("mañana", Lang.ES),
        ),
        listOf(
            Word("after", Lang.EN), Word("the", Lang.EN), Word("meeting", Lang.EN),
            Word("vamos", Lang.ES), Word("a", Lang.ES), Word("cenar", Lang.ES),
            Word("con", Lang.ES), Word("todo", Lang.ES), Word("el", Lang.ES), Word("team", Lang.EN),
        ),
        listOf(
            Word("necesito", Lang.ES), Word("terminar", Lang.ES), Word("the", Lang.EN),
            Word("report", Lang.EN), Word("antes", Lang.ES), Word("de", Lang.ES), Word("lunch", Lang.EN),
        ),
        listOf(
            Word("the", Lang.EN), Word("deadline", Lang.EN), Word("es", Lang.ES),
            Word("el", Lang.ES), Word("viernes", Lang.ES), Word("pero", Lang.ES),
            Word("todavía", Lang.ES), Word("no", Lang.ES), Word("está", Lang.ES), Word("ready", Lang.EN),
        ),
        listOf(
            Word("can", Lang.EN), Word("you", Lang.EN), Word("revisar", Lang.ES),
            Word("el", Lang.ES), Word("documento", Lang.ES), Word("before", Lang.EN),
            Word("we", Lang.EN), Word("send", Lang.EN), Word("it", Lang.EN), Word("tonight", Lang.EN),
        ),
        listOf(
            Word("i", Lang.EN), Word("left", Lang.EN), Word("my", Lang.EN), Word("charger", Lang.EN),
            Word("en", Lang.ES), Word("casa", Lang.ES), Word("de", Lang.ES),
            Word("mi", Lang.ES), Word("hermana", Lang.ES), Word("yesterday", Lang.EN),
        ),
    )

    private fun modelOf(lang: Lang) = if (lang == Lang.ES) esModel else enModel

    private fun knownIn(model: TypingModel, word: String): Boolean {
        val lower = word.lowercase(Locale.ROOT)
        return model.index(lower) >= 0 || model.known(lower)
    }

    private data class Report(
        var words: Int = 0,
        var fullCorrect: Int = 0,
        var flips: MutableList<String> = ArrayList(),
        var correctChanged: Int = 0,
        var correctTotal: Int = 0,
        var stripWords: Int = 0,
        var stripTop1: Int = 0,
        var stripTop3: Int = 0,
        var nextEsTotal: Int = 0,
        var nextEsHit: Int = 0,
        var nextEnTotal: Int = 0,
        var nextEnHit: Int = 0,
    )

    private fun runProbes(dx: Double, dy: Double, label: String): Report {
        val report = Report()
        for (words in corpus) {
            for ((i, word) in words.withIndex()) {
                val before = words.subList(0, i).joinToString(" ") { it.text } +
                    if (i > 0) " " else ""
                val typed = typedForm(word.text)
                val expected = modelOf(word.lang)
                val other = modelOf(if (word.lang == Lang.ES) Lang.EN else Lang.ES)
                // Full-word probe.
                val w = bilingual().type(typed, before, dx, dy)
                val replacement = w.replacement()
                report.words++
                val replLower = replacement?.lowercase(Locale.ROOT)
                val correct = replacement == word.text ||
                    (replacement == null && typed == word.text.lowercase(Locale.ROOT))
                if (correct) report.fullCorrect++
                if (replacement != null && replLower != word.text.lowercase(Locale.ROOT) &&
                    knownIn(other, replLower!!) && !knownIn(expected, replLower)) {
                    report.flips.add("$label '${word.text}' (${word.lang}) before='$before' -> '$replacement'")
                }
                if (typed == word.text.lowercase(Locale.ROOT)) {
                    report.correctTotal++
                    if (replacement != null && replLower != word.text.lowercase(Locale.ROOT) &&
                        replacement != word.text) report.correctChanged++
                }
                // Prefix strip probe.
                if (typed.length >= 4) {
                    val strip = bilingual().type(typed.dropLast(1), before, dx, dy).strip()
                        .map { it.text }
                    val candidates = strip.filterNot { fold(it) == typed.dropLast(1) }
                    report.stripWords++
                    if (candidates.firstOrNull()?.let { fold(it) } == fold(word.text)) report.stripTop1++
                    if (candidates.any { fold(it) == fold(word.text) }) report.stripTop3++
                }
                // Next-word probe.
                if (i + 1 < words.size) {
                    val preds = bilingual().type("", before + word.text + " ")
                        .predictions(before + word.text + " ")
                    val hit = preds.any { fold(it) == fold(words[i + 1].text) }
                    if (word.lang == Lang.ES) {
                        report.nextEsTotal++
                        if (hit) report.nextEsHit++
                    } else {
                        report.nextEnTotal++
                        if (hit) report.nextEnHit++
                    }
                }
            }
        }
        return report
    }

    private fun pct(part: Int, total: Int) = if (total == 0) 0 else part * 100 / total

    @Test fun bilingualQualityAtCentres() {
        val r = runProbes(0.0, 0.0, "centre")
        println(
            "BILINGUAL centre: words=${r.words} full=${pct(r.fullCorrect, r.words)}% " +
                "flips=${r.flips.size} correctChanged=${r.correctChanged}/${r.correctTotal} " +
                "stripTop1=${pct(r.stripTop1, r.stripWords)}% stripTop3=${pct(r.stripTop3, r.stripWords)}% " +
                "nextEs=${pct(r.nextEsHit, r.nextEsTotal)}% nextEn=${pct(r.nextEnHit, r.nextEnTotal)}%"
        )
        r.flips.forEach { println("BILINGUAL flip: $it") }
        assertTrue("wrong-language flips: ${r.flips}", r.flips.isEmpty())
        assertTrue("full accuracy ${pct(r.fullCorrect, r.words)}%", pct(r.fullCorrect, r.words) >= 85)
        assertTrue("strip top3 ${pct(r.stripTop3, r.stripWords)}%", pct(r.stripTop3, r.stripWords) >= 70)
        assertTrue("correct changed ${r.correctChanged}/${r.correctTotal}", r.correctChanged * 20 <= r.correctTotal)
        assertTrue("next ES ${pct(r.nextEsHit, r.nextEsTotal)}%", r.nextEsTotal == 0 || pct(r.nextEsHit, r.nextEsTotal) >= 25)
    }

    @Test fun bilingualQualityWithOffsetsHasNoFlips() {
        val plus = runProbes(6.0, 5.6, "offset+")
        val minus = runProbes(-6.0, -5.6, "offset-")
        println(
            "BILINGUAL offset+: full=${pct(plus.fullCorrect, plus.words)}% flips=${plus.flips.size}; " +
                "offset-: full=${pct(minus.fullCorrect, minus.words)}% flips=${minus.flips.size}"
        )
        (plus.flips + minus.flips).forEach { println("BILINGUAL flip: $it") }
        assertTrue("offset flips: ${plus.flips + minus.flips}", plus.flips.isEmpty() && minus.flips.isEmpty())
    }

    @Test fun bilingualCriticalCases() {
        fun w() = bilingual()
        assertNull(w().type("momento").replacement())
        assertNull(w().type("momento", "en el ").replacement())
        assertNotEqualsReplacement("metí", w().type("meeti", "the "))
        assertNull(w().type("meeting", "the ").replacement())
        for (word in listOf("meeting", "deploy", "weekend", "tomorrow")) {
            assertNull("$word must stay as typed", w().type(word).replacement())
        }
        assertEquals("don't", w().type("dont").replacement())
        assertEquals("también", w().type("tambien").replacement())
        assertTrue(w().type("realmen").replacement() != "real men")
        assertEquals("porque", w().type("poruqe").replacement())
        for (word in listOf("casa", "mesa", "para")) {
            assertNull("$word must stay as typed", w().type(word).replacement())
        }
        assertNull(w().type("menu", "the ").replacement())
        assertEquals("álbum", w().type("album", "el ").replacement())
        assertNull(w().type("weekend", "el ").replacement())
    }

    private fun assertNotEqualsReplacement(unexpected: String, word: TypingWord) {
        val actual = word.replacement()
        if (actual == unexpected) fail("replacement must not be '$unexpected'")
    }
}
