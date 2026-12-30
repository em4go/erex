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
    private val esModel by lazy { TypingModel.file(File("src/main/assets/typing/es.hextm"), "es") }
    private val esDecoder by lazy { SpatialDecoder(esModel) }
    private val repair by lazy { RetroactiveRepair() }

    private fun taps(word: String, from: TypingModel = model): List<SpatialDecoder.Tap> = word.map { letter ->
        val costs = DoubleArray(from.alphabet + 1) { Double.POSITIVE_INFINITY }
        val code = from.code(letter)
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

    @Test fun addsAnAccentTheNextWordAsksFor() {
        val s = repair.snapshot(
            typed = "sabia", taps = taps("sabia", esModel), decoder = esDecoder, before = "yo ", previous = "yo",
            startsSentence = false, after = "", at = 1_000, suggestSwearWords = false,
        )!!
        assertTrue(s.candidates.any { it.word == "sabía" && it.kind == RetroactiveRepair.Kind.Accent })
        assertEquals("sabía", repair.revise(s, "que", policy(), esDecoder, null, false)?.to)
    }

    @Test fun addsAnAccentOutsideTheCuratedList() {
        val s = repair.snapshot(
            typed = "cancion", taps = taps("cancion", esModel), decoder = esDecoder, before = "mi ", previous = "mi",
            startsSentence = false, after = "", at = 1_000, suggestSwearWords = false,
        )!!
        assertTrue(s.candidates.any { it.word == "canción" && it.kind == RetroactiveRepair.Kind.Accent })
        assertEquals("canción", repair.revise(s, "que", policy(), esDecoder, null, false)?.to)
    }

    @Test fun theSpanishNeuralModelCanCarryAPairTheModelLacks() {
        // "mi mama cumple" has no pair for either form after "cumple"; the LSTM is what knows
        // "mamá cumple" is the reading. Without it, the pair gate leaves the literal alone.
        val accented = "mama".mapIndexed { i, letter ->
            val costs = DoubleArray(esModel.alphabet + 1) { Double.POSITIVE_INFINITY }
            costs[esModel.code(letter)] = 0.0
            if (i == 3) costs[esModel.code('á')] = 0.5
            SpatialDecoder.Tap(costs, costs.indices.filter { costs[it].isFinite() }.toIntArray(), false, 99.0)
        }
        val s = repair.snapshot(
            typed = "mama", taps = accented, decoder = esDecoder, before = "mi ", previous = "mi",
            startsSentence = false, after = "", at = 1_000, suggestSwearWords = false,
        )!!
        assertTrue(s.candidates.any { it.word == "mamá" })
        assertNull(repair.revise(s, "cumple", policy(), esDecoder, neural = null, suggestSwearWords = false))

        val neural = object : NeuralLanguageModel {
            override val language = "es"
            override fun predict(contextWords: List<String>, prefix: String, limit: Int): List<String> = emptyList()
            override fun scoreWords(contextWords: List<String>, candidates: List<String>): FloatArray = when {
                candidates == listOf("mama", "mamá") -> floatArrayOf(0f, 4f)
                candidates == listOf("cumple") && contextWords.lastOrNull() == "mama" -> floatArrayOf(0f)
                candidates == listOf("cumple") && contextWords.lastOrNull() == "mamá" -> floatArrayOf(4f)
                else -> FloatArray(candidates.size) { Float.NaN }
            }
        }
        assertEquals("mamá", repair.revise(s, "cumple", policy(), esDecoder, neural, false)?.to)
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

    @Test fun aPairTheUserTurnedDownTwiceStaysDown() {
        val s = snapshot("form", before = "read ", previous = "read")!!
        val policy = policy().copy(blocked = { _, _, _ -> true })
        assertNull(repair.revise(s, "the", policy, decoder, null, false))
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

    @Test fun reviseBatchesReplacementScoringInASingleNeuralCall() {
        var batchCalls = 0
        val neural = object : NeuralLanguageModel {
            override val language = "es"
            override fun predict(contextWords: List<String>, prefix: String, limit: Int): List<String> = emptyList()
            override fun scoreWords(contextWords: List<String>, candidates: List<String>): FloatArray =
                FloatArray(candidates.size) { Float.NaN }
            override fun scoreReplacements(contextWords: List<String>, words: List<String>, nextWord: String): FloatArray {
                batchCalls++
                val n = words.size
                return FloatArray(n * 2) { idx ->
                    val i = idx % n
                    val isRight = idx >= n
                    when (words[i]) {
                        "mama" -> if (isRight && nextWord == "cumple") 0f else 0f
                        "mamá" -> if (isRight && nextWord == "cumple") 4f else 4f
                        else -> Float.NaN
                    }
                }
            }
        }
        val accented = "mama".mapIndexed { i, letter ->
            val costs = DoubleArray(esModel.alphabet + 1) { Double.POSITIVE_INFINITY }
            costs[esModel.code(letter)] = 0.0
            if (i == 3) costs[esModel.code('á')] = 0.5
            SpatialDecoder.Tap(costs, costs.indices.filter { costs[it].isFinite() }.toIntArray(), false, 99.0)
        }
        val s = repair.snapshot(
            typed = "mama", taps = accented, decoder = esDecoder, before = "mi ", previous = "mi",
            startsSentence = false, after = "", at = 1_000, suggestSwearWords = false,
        )!!
        assertTrue(s.candidates.size >= 1)
        assertEquals("mamá", repair.revise(s, "cumple", policy(), esDecoder, neural, false)?.to)
        assertEquals(1, batchCalls)
    }

    @Test fun reviseSwipeUsesTheSpanishNeuralModel() {
        val swipe = RetroactiveRepair.SwipeSnapshot(
            word = "mama",
            alternatives = listOf("mamá"),
            before = "mi ",
            previous = "mi",
            after = "",
            at = 1_000,
            field = 0,
            language = "es",
        )
        assertNull(repair.reviseSwipe(swipe, "cumple", policy(), esDecoder, neural = null, suggestSwearWords = false))

        val neural = object : NeuralLanguageModel {
            override val language = "es"
            override fun predict(contextWords: List<String>, prefix: String, limit: Int): List<String> = emptyList()
            override fun scoreWords(contextWords: List<String>, candidates: List<String>): FloatArray = when {
                candidates == listOf("mama", "mamá") -> floatArrayOf(0f, 4f)
                candidates == listOf("cumple") && contextWords.lastOrNull() == "mama" -> floatArrayOf(0f)
                candidates == listOf("cumple") && contextWords.lastOrNull() == "mamá" -> floatArrayOf(4f)
                else -> FloatArray(candidates.size) { Float.NaN }
            }
        }
        assertEquals("mamá", repair.reviseSwipe(swipe, "cumple", policy(), esDecoder, neural, false)?.to)
    }

    @Test fun aSwipeRepairUsesSpanishGrammarBeforeTheNextWord() {
        val se = RetroactiveRepair.SwipeSnapshot(
            word = "se", alternatives = listOf("sé", "de"), before = "no ", previous = "no",
            after = "", at = 1_000, field = 0, language = "es",
        )
        assertEquals("sé", repair.reviseSwipe(se, "qué", policy(), esDecoder, null, false)?.to)
        val start = RetroactiveRepair.SwipeSnapshot(
            word = "que", alternatives = listOf("qué", "de"), before = "", previous = null,
            after = "", at = 1_000, field = 0, language = "es",
        )
        assertEquals("qué", repair.reviseSwipe(start, "hora", policy(), esDecoder, null, false)?.to)
        val el = RetroactiveRepair.SwipeSnapshot(
            word = "el", alternatives = listOf("él", "del"), before = "ayer ", previous = "ayer",
            after = "", at = 1_000, field = 0, language = "es",
        )
        assertEquals("él", repair.reviseSwipe(el, "invitó", policy(), esDecoder, null, false)?.to)
        val aun = RetroactiveRepair.SwipeSnapshot(
            word = "aun", alternatives = listOf("aún", "aun"), before = "y ", previous = "y",
            after = "", at = 1_000, field = 0, language = "es",
        )
        assertNull(repair.reviseSwipe(aun, "así", policy(), esDecoder, null, false))
    }

    @Test fun allCapsAndStaleSwipeSnapshotsAreLeftAlone() {
        val caps = RetroactiveRepair.SwipeSnapshot(
            word = "SE", alternatives = listOf("sé", "de"), before = "no ", previous = "no",
            after = "", at = 1_000, field = 0, language = "es",
        )
        assertNull(repair.reviseSwipe(caps, "que", policy(), esDecoder, null, false))
        val stale = RetroactiveRepair.SwipeSnapshot(
            word = "se", alternatives = listOf("sé", "de"), before = "no ", previous = "no",
            after = "", at = 1_000, field = 0, language = "es",
        )
        assertNull(repair.reviseSwipe(stale, "que", policy(now = 7_000), esDecoder, null, false))
    }

    @Test fun aSwipeIsNotRepairedOnWeakPairEvidenceWithoutTheNeuralModel() {
        val swipe = RetroactiveRepair.SwipeSnapshot(
            word = "rabiosa", alternatives = listOf("esboza", "rabia", "realiza"), before = "está ",
            previous = "está", after = "", at = 1_000, field = 0, language = "es",
        )
        assertNull(repair.reviseSwipe(swipe, "por", policy(), esDecoder, null, false))
    }

}
