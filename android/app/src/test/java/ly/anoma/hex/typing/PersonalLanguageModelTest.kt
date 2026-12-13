package ly.anoma.hex.typing

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonalLanguageModelTest {
    private val esModel by lazy { TypingModel.file(File("src/main/assets/typing/es.hextm"), "es") }

    @Test fun trigramBeatsBigramAndBacksOffCleanly() {
        val model = PersonalLanguageModel { 100L * 86_400_000L }
        repeat(5) { model.record("es", "te", "llamo") }
        repeat(2) { model.record("es", "te", "preocupes", beforePrevious = "no") }

        // With 2-word context "no te", trigram "preocupes" beats stronger bigram "llamo"
        assertEquals(listOf("preocupes", "llamo"), model.nextWords("es", "te", limit = 3, beforePrevious = "no"))
        // With 1-word context "te", bigram "llamo" wins
        assertEquals("llamo", model.nextWords("es", "te", limit = 3).first())

        // Integrated in TypingWord.predictions
        val w = TypingWord(SpatialDecoder(esModel), spatial = true).apply { personalLanguage = model }
        assertEquals("preocupes", w.predictions("no te ").first())
        assertEquals("llamo", w.predictions("te ").first())
    }

    @Test fun recencyDecayPrefersRecentPhrases() {
        var day = 100L
        val model = PersonalLanguageModel { day * 86_400_000L }
        // Old phrase used 6 times 60 days ago
        repeat(6) { model.record("es", "por", "favor") }
        // Recent phrase used 3 times today
        day = 160L
        repeat(3) { model.record("es", "por", "cierto") }

        val next = model.nextWords("es", "por", limit = 2)
        assertEquals(listOf("cierto", "favor"), next)
    }

    @Test fun sentenceStartersAndLongPrefixCompletions() {
        val model = PersonalLanguageModel { 200L * 86_400_000L }
        repeat(3) { model.record("es", null, "oye", sentenceStart = true) }
        repeat(2) { model.record("es", "te", "preocupes", beforePrevious = "no") }

        val w = TypingWord(SpatialDecoder(esModel), spatial = true).apply { personalLanguage = model }
        assertEquals("Oye", w.predictions("").first())
        assertEquals(listOf("preocupes"), model.completions("es", "preo", previous = "te", limit = 2, beforePrevious = "no"))
    }

    @Test fun personalBonusGrowsCapsDecaysAndIgnoresUnknown() {
        var day = 100L
        val model = PersonalLanguageModel { day * 86_400_000L }
        assertEquals(0.0, model.personalBonus("es", "está", "ella"), 1e-9)
        repeat(3) { model.record("es", "ella", "está") }
        val small = model.personalBonus("es", "está", "ella")
        assertTrue(small > 0.0)
        // A bigram seen once earns no context bonus: unigram only (0.4 * ln 2).
        val once = PersonalLanguageModel { 100L * 86_400_000L }.apply { record("es", "ella", "está") }
        assertEquals(0.4 * kotlin.math.ln(2.0), once.personalBonus("es", "está", "ella"), 0.01)
        repeat(100) { model.record("es", "ella", "está") }
        assertEquals(PersonalLanguageModel.MAX_BONUS_NATS, model.personalBonus("es", "está", "ella"), 1e-9)
        assertEquals(0.0, model.personalBonus("es", "inexistente", "ella"), 1e-9)
        // The same habit 60 days older (21-day half-life) is worth far less.
        val aged = PersonalLanguageModel { day * 86_400_000L }
        repeat(5) { aged.record("es", "ella", "está") }
        val fresh = aged.personalBonus("es", "está", "ella")
        day += 60
        assertTrue(aged.personalBonus("es", "está", "ella") < fresh)
    }

    @Test fun unrecordTakesBackOneRecordedCommit() {
        val model = PersonalLanguageModel { 100L * 86_400_000L }
        repeat(3) { model.record("es", "todo", "está") }
        val full = model.personalBonus("es", "está", "todo")
        model.unrecord("es", "todo", "está")
        val less = model.personalBonus("es", "está", "todo")
        assertTrue(less < full)
        model.unrecord("es", "todo", "está")
        model.unrecord("es", "todo", "está")
        assertEquals(0.0, model.personalBonus("es", "está", "todo"), 1e-9)
        // Undoing a word never recorded is a no-op, never negative.
        model.unrecord("es", "todo", "está")
        assertEquals(0.0, model.personalBonus("es", "está", "todo"), 1e-9)
    }

    @Test fun frequentWordsAreTheSwipeCandidatesLearned() {
        val model = PersonalLanguageModel { 100L * 86_400_000L }
        repeat(5) { model.record("es", "los", "subagentes") }
        repeat(3) { model.record("es", null, "ayer") }
        model.record("es", null, "oso") // once: below the swipe-candidate bar
        assertEquals(listOf("subagentes", "ayer"), model.frequentWords("es"))
        assertEquals(emptyList<String>(), model.frequentWords("en"))
    }

    @Test fun previousTwoWordsStopsAtPunctuationAndNewlines() {
        assertEquals("qué" to "tal", TypingWord.previousTwoWords("Hola qué tal "))
        assertEquals("a" to "lo", TypingWord.previousTwoWords("a lo "))
        assertEquals(null to "qué", TypingWord.previousTwoWords("Bien. Qué "))
        assertEquals(null to "qué", TypingWord.previousTwoWords("Oye, qué "))
        assertEquals(null to null, TypingWord.previousTwoWords("Hola\n"))
        assertEquals(null to "solo", TypingWord.previousTwoWords("solo "))
    }

    @Test fun deserializesV1AndRoundTripsV2AndForgetsWords() {
        val v1 = "v1\nU\tes\thola\t4\nB\tes\tbuenos\tdías\t3\n"
        val migrated = PersonalLanguageModel.deserialize(v1) { 300L * 86_400_000L }
        assertEquals(listOf("días"), migrated.nextWords("es", "buenos"))

        repeat(2) { migrated.record("es", "lo", "mejor", beforePrevious = "a") }
        repeat(3) { migrated.record("es", null, "buenas", sentenceStart = true) }

        val encoded = migrated.serialize()
        assertTrue(encoded.startsWith("v2\n"))
        val restored = PersonalLanguageModel.deserialize(encoded) { 300L * 86_400_000L }
        assertEquals(listOf("mejor"), restored.nextWords("es", "lo", beforePrevious = "a"))
        assertEquals(listOf("buenas"), restored.sentenceStarters("es"))

        restored.forget("es", "mejor")
        assertFalse("mejor" in restored.nextWords("es", "lo", beforePrevious = "a"))
    }

    @Test fun saveAsyncPersistsOffThreadWhenDirtyAndSkipsWhenClean() {
        val model = PersonalLanguageModel { 100L * 86_400_000L }
        val saves = java.util.concurrent.CopyOnWriteArrayList<String>()
        val latch = java.util.concurrent.CountDownLatch(1)
        model.onSave = { encoded ->
            saves.add(encoded)
            latch.countDown()
        }
        // Clean model skips saveAsync.
        model.saveAsync()
        Thread.sleep(30)
        assertTrue(saves.isEmpty())

        model.record("es", "hola", "mundo")
        model.saveAsync()
        assertTrue(latch.await(2, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals(1, saves.size)
        assertTrue("mundo" in saves.single())

        // Second saveAsync without new edits skips.
        model.saveAsync()
        Thread.sleep(30)
        assertEquals(1, saves.size)
    }
}
