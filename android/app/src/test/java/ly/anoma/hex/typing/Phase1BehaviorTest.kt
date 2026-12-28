package ly.anoma.hex.typing

import android.content.SharedPreferences
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase1BehaviorTest {
    private val day = 86_400_000L
    private val esModel by lazy { TypingModel.file(File("src/main/assets/typing/es.hextm"), "es") }
    private val enModel by lazy { TypingModel.file(File("src/main/assets/typing/en.hextm"), "en") }

    private class MemoryPrefs : SharedPreferences {
        val map = HashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = HashMap(map)
        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (map[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val edits = HashMap<String, Any?>()
            private val removals = HashSet<String>()
            private var clearAll = false
            override fun putString(key: String?, value: String?) = apply { if (key != null) edits[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) edits[key] = values?.toSet() }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) edits[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) edits[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) edits[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) edits[key] = value }
            override fun remove(key: String?) = apply { if (key != null) removals += key }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                if (clearAll) map.clear()
                removals.forEach(map::remove)
                map.putAll(edits)
            }
        }
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    @Test fun weightedEvidenceMakesPicksAndSwipesWeakerThanTypedWords() {
        val picked = PersonalLanguageModel { 100L * day }
        repeat(2) { picked.record("es", null, "casa", weight = OutcomeTracker.PICKED) }
        assertFalse("two picks are still below the learned threshold", picked.isLearned("es", "casa"))
        repeat(2) { picked.record("es", null, "casa", weight = OutcomeTracker.PICKED) }
        assertTrue(picked.isLearned("es", "casa"))
        val typed = PersonalLanguageModel { 100L * day }
        repeat(2) { typed.record("es", null, "casa", weight = OutcomeTracker.TYPED) }
        assertTrue(typed.isLearned("es", "casa"))
        assertTrue(picked.personalBonus("es", "casa", null) > typed.personalBonus("es", "casa", null))
    }

    @Test fun skipBigramsPredictAcrossNewMiddleWordsAndRoundTrip() {
        val model = PersonalLanguageModel { 100L * day }
        repeat(2) {
            model.record("es", "es", "grande", beforePrevious = "casa")
            model.record("es", "muy", "grande", beforePrevious = "casa")
        }
        assertEquals(listOf("grande"), model.nextWords("es", "roja", 3, beforePrevious = "casa"))
        val restored = PersonalLanguageModel.deserialize(model.serialize()) { 100L * day }
        assertEquals(listOf("grande"), restored.nextWords("es", "roja", 3, beforePrevious = "casa"))
        restored.forget("es", "grande")
        assertTrue(restored.nextWords("es", "roja", 3, beforePrevious = "casa").isEmpty())
    }

    @Test fun sessionCacheCompletesImmediatelyAndClearsOnFieldChange() {
        val model = PersonalLanguageModel { 100L * day }
        model.record("es", "uso", "Zorbex", sentenceStart = false)
        val w = TypingWord(SpatialDecoder(esModel), spatial = true).apply { personalLanguage = model }
        w.reset("uso "); w.explicit("zor")
        assertTrue(w.strip(autocorrect = false, nearWords = false, useNeural = false).any { it.text == "Zorbex" })
        model.clearSession()
        val fresh = TypingWord(SpatialDecoder(esModel), spatial = true).apply { personalLanguage = model }
        fresh.reset("uso "); fresh.explicit("zor")
        assertFalse(fresh.strip(autocorrect = false, nearWords = false, useNeural = false).any { it.text == "Zorbex" })
    }

    @Test fun rejectionLedgerPersistsHashedAndDecays() {
        var now = 100L * day
        val prefs = TypingPreferences(MemoryPrefs()) { now }
        val store = MemoryPrefs()
        val typed = TypingPreferences(store) { now }
        assertEquals(0.0, typed.rejectionPenalty("es", "hola", "qeu", "que"), 0.0)
        typed.noteRejection("es", "hola", "qeu", "que")
        val first = typed.rejectionPenalty("es", "hola", "qeu", "que")
        assertTrue(first > 0.0)
        assertTrue("the ledger key is hashed, never plain text", store.map.keys.single().startsWith("rej:"))
        assertFalse("rej:qeu" in store.map.keys)
        // Different context is a different entry.
        assertEquals(0.0, typed.rejectionPenalty("es", "otro", "qeu", "que"), 0.0)
        now += 30L * day
        val aged = typed.rejectionPenalty("es", "hola", "qeu", "que")
        assertTrue(aged < first)
        now += 400L * day
        assertEquals(0.0, typed.rejectionPenalty("es", "hola", "qeu", "que"), 0.0)
        // TypingPreferences's default constructor still works with a single argument.
        assertFalse(prefs.blocked("es", "a", "b"))
    }

    @Test fun predictionRankerCombinesSourcesAsAProbabilityMixture() {
        val mixed = PredictionRanker.mix(listOf(
            PredictionRanker.RankedSource(listOf("a", "b", "c"), 0.40),
            PredictionRanker.RankedSource(listOf("d"), 0.54),
            PredictionRanker.RankedSource(listOf("e"), 0.06),
        ), 3)
        assertEquals(listOf("d", "a", "b"), mixed)
        // Empty sources do not disturb the remaining source's order, and equal candidates merge once.
        assertEquals(listOf("x", "y"), PredictionRanker.mix(listOf(
            PredictionRanker.RankedSource(emptyList(), 0.5),
            PredictionRanker.RankedSource(listOf("x", "y"), 0.3),
            PredictionRanker.RankedSource(listOf("X"), 0.2),
        ), 3))
    }

    @Test fun bilingualCompletionUsesLearnedEnglishWordsOnTheSpanishLayout() {
        val model = PersonalLanguageModel { 100L * day }
        repeat(3) { model.record("en", "the", "Zorbex", sentenceStart = false) }
        val w = TypingWord(SpatialDecoder(esModel), spatial = true).apply {
            secondary = SpatialDecoder(enModel)
            personalLanguage = model
        }
        w.reset("the "); w.explicit("zorb")
        val strip = w.strip(autocorrect = false, nearWords = false, useNeural = false).map { it.text }
        assertTrue("Expected learned English completion in $strip", "Zorbex" in strip)
        // Without the English context, the same learned English bucket does not hijack a Spanish word.
        val spanish = TypingWord(SpatialDecoder(esModel), spatial = true).apply {
            secondary = SpatialDecoder(enModel)
            personalLanguage = model
        }
        spanish.reset("hola "); spanish.explicit("zorb")
        assertFalse(spanish.strip(autocorrect = false, nearWords = false, useNeural = false).any { it.text == "Zorbex" })
    }
}
