package ly.anoma.hex.typing

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NeuralLanguageModelTest {
    private val esModel by lazy { TypingModel.file(File("src/main/assets/typing/es.hextm"), "es") }

    private class FakeNeuralLm(
        override val language: String = "es",
        private val onPredict: (List<String>, String, Int) -> List<String> = { _, _, _ -> emptyList() },
        private val onScore: (List<String>, List<String>) -> FloatArray = { _, cands -> FloatArray(cands.size) { Float.NaN } },
    ) : NeuralLanguageModel {
        override fun predict(contextWords: List<String>, prefix: String, limit: Int) =
            onPredict(contextWords, prefix, limit)

        override fun scoreWords(contextWords: List<String>, candidates: List<String>) =
            onScore(contextWords, candidates)
    }

    @Test fun extractsBoundedSentenceContext() {
        assertEquals(emptyList<String>(), NeuralContext.words(""))
        assertEquals(listOf("mañana", "por", "la"), NeuralContext.words("Hola. ¿Mañana por la "))
        assertEquals(listOf("cómo", "estás"), NeuralContext.words("Todo bien!\n¿Cómo estás "))
        assertEquals(listOf("oye", "vale"), NeuralContext.words("Oye, vale: "))

        val long = (1..25).joinToString(" ") { "palabra" } + " fin "
        val bounded = NeuralContext.words(long, maxWords = 20)
        assertEquals(20, bounded.size)
        assertEquals("fin", bounded.last())
    }

    @Test fun blendedCostPreservesHextmOnOov() {
        assertEquals(8.5, NeuralContext.blendedCost(8.5, Float.NaN), 1e-6)
        assertEquals(8.5, NeuralContext.blendedCost(8.5, Float.NEGATIVE_INFINITY), 1e-6)
        val blended = NeuralContext.blendedCost(10.0, -2.0f, weight = 0.65)
        // 0.65 * 2.0 + 0.35 * 10.0 = 1.3 + 3.5 = 4.8
        assertEquals(4.8, blended, 1e-6)
    }

    @Test fun typingWordUsesNeuralNextWordsAndCompletionsAndRespectsBlocks() {
        val fake = FakeNeuralLm(
            onPredict = { ctx, prefix, _ ->
                if (prefix.isEmpty() && ctx == listOf("mañana", "por", "la")) {
                    listOf("mañana", "tarde", "noche")
                } else if (prefix == "ma" && ctx == listOf("hasta")) {
                    listOf("mañana", "madrugada")
                } else emptyList()
            },
        )
        val blocked = HashSet<String>()
        val personal = PersonalLanguageModel()
        repeat(2) { personal.record("es", "la", "siesta", beforePrevious = "por") }

        val w = TypingWord(SpatialDecoder(esModel), spatial = true).apply {
            neuralLanguage = fake
            personalLanguage = personal
            userBlocked = { it.lowercase() in blocked }
        }

        // Personal bigram/trigram stays first, then neural predictions, ahead of generic es.hextm ("que", "vida").
        val preds = w.predictions("Mañana por la ")
        assertEquals(listOf("siesta", "mañana", "tarde"), preds)

        // User-blocked words are still filtered out cleanly.
        blocked.add("mañana")
        assertEquals(listOf("siesta", "tarde", "noche"), w.predictions("Mañana por la "))
        blocked.clear()

        // Prefix completion incorporates neural predictions matching the sentence context.
        w.reset("Hasta ")
        w.explicit("ma")
        val chips = w.strip(autocorrect = true, nearWords = true).map { it.text.lowercase() }
        assertTrue("Expected neural completion 'mañana' in $chips", "mañana" in chips)
    }

    @Test fun contextWordsUsesNeuralFullSentenceScoresSafely() {
        // Without neural model on "dime que", es.hextm bigram alone may not overturn "que" -> "qué".
        // With neural scores strongly favoring "qué" after "dime", ContextWords picks "qué".
        val fakeStrongAccent = FakeNeuralLm(
            onScore = { ctx, cands ->
                if (ctx == listOf("dime")) {
                    FloatArray(cands.size) { i ->
                        when (cands[i]) {
                            "qué" -> -1.2f
                            "que" -> -7.5f
                            else -> Float.NaN
                        }
                    }
                } else if (ctx == listOf("mi", "hermano")) {
                    FloatArray(cands.size) { i ->
                        when (cands[i]) {
                            "trabajó" -> -2.0f
                            "trabajo" -> -10.5f
                            else -> Float.NaN
                        }
                    }
                } else {
                    FloatArray(cands.size) { Float.NaN }
                }
            },
        )

        assertEquals(
            "qué",
            ContextWords.choice(esModel, "que", "dime", null, startsSentence = false, neural = fakeStrongAccent, sentenceContext = listOf("dime")),
        )
        assertEquals(
            "trabajó",
            ContextWords.choice(esModel, "trabajo", "hermano", null, startsSentence = false, neural = fakeStrongAccent, sentenceContext = listOf("mi", "hermano")),
        )
        // When both candidates are OOV (NaN), falls back cleanly without breaking ContextWords.
        assertNull(
            ContextWords.choice(esModel, "que", "creo", null, startsSentence = false, neural = fakeStrongAccent, sentenceContext = listOf("creo")),
        )
    }

    @Test fun swipeReaderReranksCandidatesWithNeuralPersonalAndGrammarContext() {
        val fake = FakeNeuralLm(
            onScore = { ctx, cands ->
                if (ctx == listOf("mañana", "por", "la")) {
                    FloatArray(cands.size) { i ->
                        when (cands[i]) {
                            "tarde" -> -1.5f
                            "vida" -> -9.5f
                            else -> Float.NaN // OOV word must remain untouched
                        }
                    }
                } else FloatArray(cands.size) { Float.NaN }
            },
        )
        val personal = PersonalLanguageModel()
        repeat(2) { personal.record("es", "la", "siesta", beforePrevious = "por") }

        val reader = SwipeReader(SpatialDecoder(esModel))
        reader.prepare(swears = false, neuralLm = fake, personalLanguage = personal)

        // Close candidates where "vida" slightly beat "tarde" geometrically, while "siesta" matches personal LM
        // and "oovpalabra" is unknown to NWP.
        val cands = listOf(
            SwipeDecoder.Candidate("vida", 4.0),
            SwipeDecoder.Candidate("tarde", 4.3),
            SwipeDecoder.Candidate("siesta", 4.5),
            SwipeDecoder.Candidate("oovpalabra", 5.5),
        )
        val ranked = reader.ranked(cands, sentenceContext = listOf("mañana", "por", "la"))
        assertTrue("Expected 'tarde' ahead of 'vida' after neural re-rank: $ranked", ranked.indexOf("tarde") < ranked.indexOf("vida"))
        assertTrue("Expected 'siesta' boosted by personal LM: $ranked", ranked.indexOf("siesta") < ranked.indexOf("vida"))
        assertTrue("Expected OOV word preserved in ranked list: $ranked", "oovpalabra" in ranked)

        // Grammar prior check during swipe re-ranking without neural model: "ayer" strongly boosts "pasó" over "paso".
        val grammarReader = SwipeReader(SpatialDecoder(esModel))
        grammarReader.prepare(swears = false)
        val verbRanked = grammarReader.ranked(
            listOf(SwipeDecoder.Candidate("paso", 3.0), SwipeDecoder.Candidate("pasó", 3.4)),
            sentenceContext = listOf("ayer"),
        )
        assertEquals("pasó", verbRanked.first())
    }
}
