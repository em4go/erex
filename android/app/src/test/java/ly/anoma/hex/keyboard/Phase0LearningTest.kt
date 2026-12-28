package ly.anoma.hex.keyboard

import android.content.SharedPreferences
import android.text.InputType
import android.view.inputmethod.EditorInfo
import java.io.File
import ly.anoma.hex.speech.Spoken
import ly.anoma.hex.typing.BlockedWordSet
import ly.anoma.hex.typing.KeyGrid
import ly.anoma.hex.typing.KeyPoint
import ly.anoma.hex.typing.PersonalLanguageModel
import ly.anoma.hex.typing.PersonalWords
import ly.anoma.hex.typing.SpatialDecoder
import ly.anoma.hex.typing.Suggestion
import ly.anoma.hex.typing.TypingModel
import ly.anoma.hex.typing.TypingPreferences
import ly.anoma.hex.typing.TypingWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 0: every way a word ends teaches the personal model once, swipe undo corrects its counts,
 * corrections are not frequency evidence, learned OOV words are protected, and blocking respects
 * Incognito / language buckets / learned words. */
class Phase0LearningTest {
    private val dayMs = 86_400_000L
    private val esModel by lazy { TypingModel.file(File("src/main/assets/typing/es.hextm"), "es") }
    private val grid by lazy { esGrid() }

    private fun esGrid(): KeyGrid {
        val rows = listOf("qwertyuiop", "asdfghjklñ", "zxcvbnm")
        val pitch = 39.5
        val capWidth = pitch - 6
        val capHeight = 45.0
        val centres = LinkedHashMap<Char, KeyPoint>()
        val caps = ArrayList<ly.anoma.hex.typing.KeyRect>(); val cells = ArrayList<ly.anoma.hex.typing.KeyRect>()
        val row = ArrayList<Int>()
        for ((r, letters) in rows.withIndex()) for ((i, c) in letters.withIndex()) {
            val x = 201 + (i - (letters.length - 1) / 2.0) * pitch
            val y = 66.5 + 56 * r
            centres[c] = KeyPoint(x, y)
            caps.add(ly.anoma.hex.typing.KeyRect(x - capWidth / 2, y - capHeight / 2, x + capWidth / 2, y + capHeight / 2))
            cells.add(ly.anoma.hex.typing.KeyRect(x - pitch / 2, y - 28, x + pitch / 2, y + 28))
            row.add(r)
        }
        val plane = ly.anoma.hex.typing.TouchPlane("phase0", centres.keys.toCharArray(), caps.toTypedArray(),
            cells.toTypedArray(), row.toIntArray(), pitch, 56.0)
        return KeyGrid(centres, pitch, 56.0, ly.anoma.hex.typing.KeyRect(64.76, 212.0, 303.1, 257.0), plane)
    }

    private class MemoryPrefs : SharedPreferences {
        private val map = HashMap<String, Any?>()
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

    private class Editor(initial: String = "") : KeyboardTextTarget {
        val text = StringBuilder(initial)
        var cursorStart = initial.length
        var cursorEnd = initial.length
        var composingStart = -1
        var composingEnd = -1
        override val connected = true
        override fun before(length: Int) = text.substring(0, cursorStart).takeLast(length)
        override fun after(length: Int) = text.substring(cursorEnd, minOf(text.length, cursorEnd + length))
        override fun selected() = if (cursorStart == cursorEnd) ""
            else text.substring(minOf(cursorStart, cursorEnd), maxOf(cursorStart, cursorEnd))
        override fun capsMode(mask: Int) = 0
        override fun commit(text: String): Boolean {
            val lo = if (composingStart >= 0) composingStart else minOf(cursorStart, cursorEnd)
            val hi = if (composingStart >= 0) composingEnd else maxOf(cursorStart, cursorEnd)
            this.text.replace(lo, hi, text)
            cursorStart = lo + text.length; cursorEnd = cursorStart
            composingStart = -1; composingEnd = -1
            return true
        }
        override fun compose(text: String): Boolean {
            val lo = if (composingStart >= 0) composingStart else minOf(cursorStart, cursorEnd)
            val hi = if (composingStart >= 0) composingEnd else maxOf(cursorStart, cursorEnd)
            this.text.replace(lo, hi, text)
            composingStart = lo; composingEnd = lo + text.length
            cursorStart = composingEnd; cursorEnd = composingEnd
            return true
        }
        override fun finishComposing() { composingStart = -1; composingEnd = -1 }
        override fun deleteBefore(length: Int): Boolean {
            val lo = (cursorStart - length).coerceAtLeast(0)
            text.delete(lo, cursorStart); cursorStart = lo; cursorEnd = lo
            if (composingStart >= 0) { composingStart = -1; composingEnd = -1 }
            return true
        }
        override fun deleteCodePointsBefore(count: Int) = deleteBefore(count)
        override fun beginBatch() {}
        override fun endBatch() {}
        override fun setSelection(start: Int, end: Int): Boolean {
            cursorStart = start.coerceIn(0, text.length); cursorEnd = end.coerceIn(0, text.length); return true
        }
        override fun performEditorAction(id: Int) = true
        override fun defaultEditorAction() = true
        override fun sendKey(code: Int) {}
    }

    private class Harness(val editor: Editor, val engine: KeyboardEngine) {
        fun type(word: String) {
            for (c in word) {
                val p = grid.centres.getValue(c)
                engine.letter(c.toString(), p.x, p.y, grid)
            }
        }
        companion object {
            lateinit var grid: KeyGrid
        }
    }

    private fun harness(
        phrases: PersonalLanguageModel? = null,
        prefs: TypingPreferences = TypingPreferences(MemoryPrefs()),
        readPersonal: ((TypingModel) -> PersonalWords)? = null,
        userBlocked: (String, String) -> Boolean = { _, _ -> false },
        onBlock: (String, String) -> Unit = { _, _ -> },
        learnWord: ((String, String) -> Unit)? = null,
    ): Harness {
        val editor = Editor()
        val engine = KeyboardEngine(
            target = editor,
            feedback = prefs,
            layoutLanguage = { Spoken.Spanish },
            typingLanguage = { "es" },
            loadDecoder = { SpatialDecoder(esModel) },
            readPersonal = readPersonal,
            clock = { 1_000L },
            main = null,
            learnWord = learnWord,
            personalLanguage = { phrases },
            userBlocked = userBlocked,
            onBlockWord = onBlock,
        )
        engine.surface = object : KeyboardSurface {
            override fun showPage(page: KeyboardPage) {}
            override fun shown(slots: List<Suggestion?>) {}
            override fun undoDictation(shown: Boolean) {}
        }
        engine.startInput(EditorInfo().apply {
            inputType = InputType.TYPE_CLASS_TEXT
            initialSelStart = 0
            initialSelEnd = 0
        })
        engine.configureTyping()
        Harness.Companion.grid = grid
        return Harness(editor, engine)
    }

    private fun Harness.typeWord(word: String) { type(word); engine.space() }

    @Test fun punctuationEndsTheWordAndRecordsItOnce() {
        val phrases = PersonalLanguageModel { 100L * dayMs }
        val h = harness(phrases)
        h.type("hola")
        h.engine.type(",")
        assertEquals("hola,", h.editor.text.toString())
        assertEquals(0.4 * kotlin.math.ln(2.0), phrases.personalBonus("es", "hola", null), 1e-9)
    }

    @Test fun enterHardwareAndTextReplacementEndWordsIntoTheModel() {
        run {
            val phrases = PersonalLanguageModel { 100L * dayMs }
            val h = harness(phrases)
            h.type("mundo")
            h.engine.enter()
            assertTrue(phrases.personalBonus("es", "mundo", null) > 0.0)
        }
        run {
            val phrases = PersonalLanguageModel { 100L * dayMs }
            val h = harness(phrases)
            for (c in "casa") assertTrue(h.engine.hardwareLetter(c.toString()))
            h.engine.hardwareFinish()
            assertTrue(phrases.personalBonus("es", "casa", null) > 0.0)
        }
        run {
            val phrases = PersonalLanguageModel { 100L * dayMs }
            val h = harness(phrases, readPersonal = { PersonalWords(esModel, emptyList(), mapOf("xq" to "porque")) })
            h.type("xq"); h.engine.space()
            assertTrue(phrases.personalBonus("es", "porque", null) > 0.0)
        }
    }

    @Test fun autocorrectOutputIsNotFrequencyEvidenceEvenAfterUndo() {
        val phrases = PersonalLanguageModel { 100L * dayMs }
        // A pre-existing count must not be decremented when a correction is undone either.
        phrases.record("es", null, "que")
        val before = phrases.personalBonus("es", "que", null)
        val h = harness(phrases)
        h.type("qeu")
        h.engine.type(",")
        assertEquals("que,", h.editor.text.toString())
        assertEquals(before, phrases.personalBonus("es", "que", null), 1e-9)
        h.engine.delete()
        assertTrue(h.editor.text.toString().startsWith("qeu"))
        assertEquals(before, phrases.personalBonus("es", "que", null), 1e-9)
    }

    @Test fun swipeAlternativesAndDeleteKeepPhraseCountsConsistent() {
        val phrases = PersonalLanguageModel { 100L * dayMs }
        val h = harness(phrases)
        h.engine.beginSwipe()
        h.engine.endSwipe(listOf("casa", "cosa"))
        assertTrue(phrases.personalBonus("es", "casa", null) > 0.0)
        h.engine.pickSuggestion("cosa")
        assertEquals(0.0, phrases.personalBonus("es", "casa", null), 0.0)
        assertTrue(phrases.personalBonus("es", "cosa", null) > 0.0)
        // Delete takes the whole swiped word back and unrecords it; picking it again records it again.
        h.engine.delete()
        assertEquals(0.0, phrases.personalBonus("es", "cosa", null), 0.0)
        h.engine.pickSuggestion("cosa")
        assertTrue(phrases.personalBonus("es", "cosa", null) > 0.0)
    }

    @Test fun blockingIsInertInIncognitoAndForgetsAllLanguagesOtherwise() {
        val prefs = TypingPreferences(MemoryPrefs()).apply { incognito = true; learnPhrases = true }
        val phrases = PersonalLanguageModel { 100L * dayMs }
        repeat(2) {
            phrases.record("es", "hola", "mundo")
            phrases.record("en", "hello", "mundo")
        }
        val beforeEs = phrases.personalBonus("es", "mundo", "hola")
        val beforeEn = phrases.personalBonus("en", "mundo", "hello")
        var writes = 0
        val h = harness(phrases, prefs, onBlock = { _, _ -> writes++ })
        h.engine.blockSuggestion("mundo")
        assertEquals(0, writes)
        assertEquals(beforeEs, phrases.personalBonus("es", "mundo", "hola"), 1e-9)
        assertEquals(beforeEn, phrases.personalBonus("en", "mundo", "hello"), 1e-9)

        prefs.incognito = false
        h.engine.incognitoChanged()
        h.engine.blockSuggestion("mundo")
        assertEquals(1, writes)
        assertEquals(0.0, phrases.personalBonus("es", "mundo", "hola"), 0.0)
        assertEquals(0.0, phrases.personalBonus("en", "mundo", "hello"), 0.0)
    }

    @Test fun blockedSuggestionsCannotBeAddedToTheDictionaryAndCanBeUnblocked() {
        val prefs = TypingPreferences(MemoryPrefs()).apply { learnWords = true; learnPhrases = true }
        val phrases = PersonalLanguageModel { 100L * dayMs }
        val blocked = mutableSetOf("zorbex")
        val added = ArrayList<String>()
        val h = harness(phrases, prefs,
            userBlocked = { _, word -> word.lowercase() in blocked },
            learnWord = { word, _ -> added += word },
        )
        h.type("zorbex")
        h.engine.pickSuggestion("zorbex")
        assertTrue("blocked word must not be learned", added.isEmpty())

        blocked.clear()
        h.type("zorbex")
        h.engine.pickSuggestion("zorbex")
        assertEquals(listOf("zorbex"), added)

        val set = BlockedWordSet()
        assertTrue(set.block("es", "Casa"))
        assertTrue(set.isBlocked("es", "casa"))
        assertTrue(set.unblock("es", "CASA"))
        assertFalse(set.isBlocked("es", "casa"))
    }

    @Test fun learnedWordsAreProtectedFromFixAndCompleteWithCasing() {
        val model = PersonalLanguageModel { 100L * dayMs }
        repeat(3) { model.record("es", "uso", "tambien", sentenceStart = false) }
        val decoder = SpatialDecoder(esModel)
        val plain = TypingWord(decoder, spatial = true)
        for (c in "tambien") { val p = grid.centres.getValue(c); plain.letter(c.toString(), p.x, p.y, grid) }
        assertEquals("también", plain.replacement(' '))

        val learned = TypingWord(SpatialDecoder(esModel), spatial = true).apply { personalLanguage = model }
        for (c in "tambien") { val p = grid.centres.getValue(c); learned.letter(c.toString(), p.x, p.y, grid) }
        assertNull("a repeatedly kept spelling is protected", learned.replacement(' '))

        val oov = PersonalLanguageModel { 100L * dayMs }
        repeat(3) { oov.record("es", "uso", "Zorbex", sentenceStart = false) }
        val w = TypingWord(SpatialDecoder(esModel), spatial = true).apply { personalLanguage = oov }
        assertTrue(w.knows("Zorbex"))
        for (c in "zorb") { val p = grid.centres.getValue(c); w.letter(c.toString(), p.x, p.y, grid) }
        val first = w.strip(autocorrect = false, nearWords = false, useNeural = false)
            .firstOrNull { it.kind == Suggestion.Kind.Word }?.text
        assertEquals("Zorbex", first)
    }
}
