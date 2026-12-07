package ly.anoma.hex.typing

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RetroactiveRepairTest {
    private val model by lazy { TypingModel.file(File("src/main/assets/typing/en.hextm"), "en") }
    private val decoder by lazy { SpatialDecoder(model) }
    private val repair by lazy { RetroactiveRepair() }

    private fun taps(word: String): List<SpatialDecoder.Tap> = word.map { letter ->
        val costs = DoubleArray(model.alphabet + 1) { Double.POSITIVE_INFINITY }
        val code = model.code(letter)
        costs[code] = 0.0
        SpatialDecoder.Tap(costs, intArrayOf(code), belowLetters = false, missedSpaceCost = 99.0)
    }

    private fun snapshot(typed: String, before: String, previous: String? = null, at: Long = 1_000): RetroactiveRepair.Snapshot? =
        repair.snapshot(
            typed = typed, taps = taps(typed), decoder = decoder, before = before,
            previous = previous, startsSentence = previous == null, after = "", at = at,
            suggestSwearWords = false,
        )

    private fun policy(now: Long = 2_000, allowed: Boolean = true, selection: Boolean = false,
                       after: String? = "", field: Long = 0) =
        RetroactiveRepair.Policy(allowed, selection, after, field, now)

    @Test fun keepsATranspositionAsARunnerUp() {
        val s = snapshot("form", before = "read ", previous = "read")!!
        assertTrue(s.candidates.any { it.word == "from" && it.kind == RetroactiveRepair.Kind.Transposition })
    }

    @Test fun repairsTheWordBeforeWhenTheNextWordDecides() {
        val s = snapshot("form", before = "read ", previous = "read")!!
        val revision = repair.revise(s, "the", policy(), decoder, neural = null, suggestSwearWords = false)
        assertEquals(RetroactiveRepair.Revision("form", "from"), revision)
    }

    @Test fun aFieldThatMayNotCorrectKeepsItsWords() {
        val s = snapshot("form", before = "read ", previous = "read")!!
        assertNull(repair.revise(s, "the", policy(allowed = false), decoder, null, false))
        assertNull(repair.revise(s, "the", policy(selection = true), decoder, null, false))
    }

    @Test fun staleOrChangedTextIsLeftAlone() {
        val s = snapshot("form", before = "read ", previous = "read", at = 1_000)!!
        assertNull(repair.revise(s, "the", policy(now = 7_000), decoder, null, false))
        assertNull(repair.revise(s, "the", policy(after = " "), decoder, null, false))
        assertNull(repair.revise(s, "the", policy(field = 2), decoder, null, false))
    }

    @Test fun anUndoneRepairDoesNotComeBack() {
        val s = snapshot("form", before = "read ", previous = "read")!!
        repair.undone("en", "form", "from")
        assertNull(repair.revise(s, "the", policy(), decoder, null, false))
    }

    @Test fun theNeuralModelIsReadWhenTheLanguageHasOne() {
        var calls = 0
        val neural = object : NeuralLanguageModel {
            override val language = "en"
            override fun predict(contextWords: List<String>, prefix: String, limit: Int): List<String> = emptyList()
            override fun scoreWords(contextWords: List<String>, candidates: List<String>): FloatArray {
                calls++
                return FloatArray(candidates.size) { Float.NaN }
            }
        }
        val s = snapshot("form", before = "read ", previous = "read")!!
        assertEquals("from", repair.revise(s, "the", policy(), decoder, neural, false)?.to)
        assertTrue(calls > 0)
    }

    @Test fun namesAndUrlsStayAsTyped() {
        val name = repair.snapshot(
            typed = "Form", taps = taps("form"), decoder = decoder, before = "read ",
            previous = "read", startsSentence = false, after = "", at = 1_000,
            suggestSwearWords = false,
        )!!
        assertNull(repair.revise(name, "the", policy(), decoder, null, false))
        val url = snapshot("form", before = "https://", previous = null)!!
        assertNull(repair.revise(url, "the", policy(), decoder, null, false))
    }
}
