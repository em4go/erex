package ly.anoma.hex.keyboard

import android.content.SharedPreferences
import android.text.InputType
import android.view.inputmethod.EditorInfo
import java.io.File
import ly.anoma.hex.speech.Spoken
import ly.anoma.hex.speech.SpokenText
import ly.anoma.hex.typing.SpatialDecoder
import ly.anoma.hex.typing.Suggestion
import ly.anoma.hex.typing.TypingModel
import ly.anoma.hex.typing.TypingPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fase 2 step 3: segments decoded so far preview as composing text in the field, replaced whole by the
 * final insertion; cancelling takes the preview back out, a finished preview is never dictated twice,
 * and a secure field never previews. */
class DictationPreviewTest {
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

    /** An editor with a real composing region, as Android's InputConnection keeps one (HardwareTypingTest's). */
    private class ComposingEditor(initial: String = "", cursor: Int = initial.length) : KeyboardTextTarget {
        val text = StringBuilder(initial)
        var cursorStart = cursor
        var cursorEnd = cursor
        var composingStart = -1
        var composingEnd = -1
        val composed = ArrayList<String>()
        var rejectCommits = false
        override val connected = true

        override fun before(length: Int) = text.substring(0, cursorStart).takeLast(length)
        override fun after(length: Int) = text.substring(cursorEnd, minOf(text.length, cursorEnd + length))
        override fun selected() = if (cursorStart == cursorEnd) ""
            else text.substring(minOf(cursorStart, cursorEnd), maxOf(cursorStart, cursorEnd))
        override fun capsMode(mask: Int) = mask

        override fun commit(value: String): Boolean {
            if (rejectCommits) return false
            val lo = if (composingStart >= 0) composingStart else minOf(cursorStart, cursorEnd)
            val hi = if (composingStart >= 0) composingEnd else maxOf(cursorStart, cursorEnd)
            text.replace(lo, hi, value)
            cursorStart = lo + value.length; cursorEnd = cursorStart
            clear()
            return true
        }

        override fun compose(value: String): Boolean {
            val lo = if (composingStart >= 0) composingStart else minOf(cursorStart, cursorEnd)
            val hi = if (composingStart >= 0) composingEnd else maxOf(cursorStart, cursorEnd)
            text.replace(lo, hi, value)
            composingStart = lo; composingEnd = lo + value.length
            cursorStart = composingEnd; cursorEnd = composingEnd
            composed.add(value)
            return true
        }

        override fun finishComposing() { clear() }

        override fun deleteBefore(length: Int): Boolean {
            val lo = (cursorStart - length).coerceAtLeast(0)
            text.delete(lo, cursorStart)
            cursorStart = lo; cursorEnd = lo
            if (composingStart >= 0) if (composingStart >= lo) clear() else composingEnd = minOf(composingEnd, lo)
            return true
        }

        override fun deleteCodePointsBefore(count: Int): Boolean = deleteBefore(count)
        override fun beginBatch() {}
        override fun endBatch() {}
        override fun setSelection(start: Int, end: Int): Boolean {
            cursorStart = start.coerceIn(0, text.length); cursorEnd = end.coerceIn(0, text.length)
            return true
        }
        override fun performEditorAction(id: Int) = true
        override fun defaultEditorAction() = true
        override fun sendKey(code: Int) {}

        private fun clear() { composingStart = -1; composingEnd = -1 }
    }

    private class RecordingSurface : KeyboardSurface {
        override fun showPage(page: KeyboardPage) {}
        override fun shown(slots: List<Suggestion?>) {}
        override fun undoDictation(shown: Boolean) {}
    }

    private companion object {
        val model: TypingModel by lazy { TypingModel.file(File("src/main/assets/typing/en.hextm"), "en") }
    }

    private class Harness(inputType: Int = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,
                          initial: String = "", cursor: Int = initial.length, selEnd: Int = cursor) {
        val editor = ComposingEditor(initial, cursor)
        val engine = KeyboardEngine(
            target = editor,
            feedback = TypingPreferences(MemoryPrefs()),
            layoutLanguage = { Spoken.English },
            typingLanguage = { "en" },
            loadDecoder = { SpatialDecoder(model) },
            clock = { 1_000L },
            main = null,
        ).also {
            it.surface = RecordingSurface()
            val info = EditorInfo().apply {
                this.inputType = inputType
                initialSelStart = cursor
                initialSelEnd = selEnd
            }
            it.startInput(info)
            it.configureTyping()
        }
    }

    @Test fun previewsShowInTheFieldAndTheFinalTextReplacesThemWhole() {
        val h = Harness()
        h.engine.dictationPreview("Hello world.", "en")
        // No provisional full stop in the field: the final commit puts the real punctuation back.
        assertEquals("Hello world", h.editor.text.toString())
        assertEquals(0, h.editor.composingStart)
        h.engine.dictationPreview("Hello world again.", "en")
        assertEquals("Hello world again", h.editor.text.toString())
        assertEquals(listOf("Hello world", "Hello world again"), h.editor.composed)
        h.engine.insertDictation("Hello world again today.", "en")
        assertEquals("Hello world again today.", h.editor.text.toString())
        assertEquals(-1, h.editor.composingStart)
    }

    @Test fun aPreviewAfterExistingTextShapesLikeTheInsertion() {
        val h = Harness(initial = "Hi ")
        h.engine.dictationPreview("there.", "en")
        assertEquals("Hi there", h.editor.text.toString())
        h.engine.insertDictation("there friend.", "en")
        assertEquals("Hi there friend.", h.editor.text.toString())
    }

    @Test fun cancellingTakesThePreviewBackOut() {
        val h = Harness(initial = "Hi ")
        h.engine.dictationPreview("there friend.", "en")
        assertEquals("Hi there friend", h.editor.text.toString())
        h.engine.cancelDictationPreview()
        assertEquals("Hi ", h.editor.text.toString())
        assertEquals(-1, h.editor.composingStart)
    }

    @Test fun aFinishedPreviewIsNotDictatedTwice() {
        val h = Harness()
        h.engine.dictationPreview("Hello world.", "en")
        // Something finishes our composing region as real text (a key, the field, the app).
        h.engine.hardwareFinish()
        assertEquals("Hello world", h.editor.text.toString())
        assertEquals(-1, h.editor.composingStart)
        h.engine.insertDictation("Hello world again.", "en")
        assertEquals("Hello world again.", h.editor.text.toString())
    }

    @Test fun aSecureFieldNeverPreviews() {
        val h = Harness(
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            initial = "secret")
        h.engine.dictationPreview("Hello world.", "en")
        assertEquals("secret", h.editor.text.toString())
        assertEquals(emptyList<String>(), h.editor.composed)
    }

    @Test fun cancellingAFinishedPreviewTakesItBackOutOfTheField() {
        val h = Harness()
        h.engine.dictationPreview("Hello world.", "en", owner = 7L)
        h.engine.hardwareFinish() // preview is finished as real text (lost)
        assertEquals("Hello world", h.editor.text.toString())
        h.engine.cancelDictationPreview(owner = 7L)
        assertEquals("", h.editor.text.toString())
    }

    @Test fun cancellingAnotherDictationPreservesThePendingLostPreview() {
        val h = Harness()
        h.engine.dictationPreview("Hello world.", "en", owner = 7L)
        h.engine.hardwareFinish() // T1's preview is lost text awaiting T1's insertion
        h.engine.cancelDictationPreview(owner = 99L) // T2 discarded: T1's lost state must survive
        assertEquals("Hello world", h.editor.text.toString())
        h.engine.insertDictation("Hello world again.", "en")
        assertEquals("Hello world again.", h.editor.text.toString())
    }

    @Test fun aSelectionIsNeverLandedOn() {
        val h = Harness(initial = "Hello world", cursor = 11, selEnd = 5)
        h.engine.dictationPreview("again.", "en", owner = 7L)
        assertEquals("Hello world", h.editor.text.toString())
        assertEquals(emptyList<String>(), h.editor.composed)
    }

    @Test fun arefusedCommitReportsFalseAndTakesThePreviewOut() {
        val h = Harness(initial = "Hi ")
        h.engine.dictationPreview("there friend.", "en", owner = 7L)
        assertEquals("Hi there friend", h.editor.text.toString())
        h.editor.rejectCommits = true
        // The caller (HexKeyboard) keeps the dictation instead of losing it silently.
        assertFalse(h.engine.insertDictation("there friend today.", "en"))
        // The verified-refusal path deletes the preview rather than stranding it composing.
        assertEquals("Hi ", h.editor.text.toString())
    }

    @Test fun withoutAPreviewInsertionIsUnchanged() {
        val h = Harness(initial = "Hi ")
        h.engine.insertDictation("there friend.", "en")
        assertEquals("Hi there friend.", h.editor.text.toString())
    }

    @Test fun aLostPreviewWhosePrefixChangedIsReplacedNotConcatenated() {
        val h = Harness()
        h.engine.dictationPreview("que hora es", "es", owner = 7L)
        h.engine.hardwareFinish() // preview is lost as real text
        assertEquals("que hora es", h.editor.text.toString())
        h.engine.insertDictation("¿Qué hora es?", "es", owner = 7L)
        assertEquals("¿Qué hora es?", h.editor.text.toString())
    }

    @Test fun aLostPreviewTurnedIntoNotesBulletsIsReplacedWhole() {
        val h = Harness()
        h.engine.dictationPreview("I like apples", "en", owner = 7L)
        h.engine.hardwareFinish()
        assertEquals("I like apples", h.editor.text.toString())
        h.engine.insertDictation("- I like apples\n- Bananas", "en", owner = 7L)
        assertEquals("- I like apples\n- Bananas", h.editor.text.toString())
    }

    @Test fun provisionalPreviewKeepsAbbreviationsEllipsesAndQuestions() {
        assertEquals("We use etc.", SpokenText.provisionalPreview("We use etc."))
        assertEquals("Wait...", SpokenText.provisionalPreview("Wait..."))
        assertEquals("Really?", SpokenText.provisionalPreview("Really?"))
        assertEquals("Hello world", SpokenText.provisionalPreview("Hello world."))
        val h = Harness()
        h.engine.dictationPreview("We use etc.", "en")
        assertEquals("We use etc.", h.editor.text.toString())
        h.engine.dictationPreview("Wait...", "en")
        assertEquals("Wait...", h.editor.text.toString())
        h.engine.dictationPreview("Hello world.", "en")
        assertEquals("Hello world", h.editor.text.toString())
    }

    @Test fun anotherDictationsPreviewIsNotConsumedByThisInsertion() {
        val h = Harness()
        h.engine.dictationPreview("Hello world.", "en", owner = 7L)
        h.engine.insertDictation("Other thing.", "en", owner = 9L)
        assertEquals("Other thing.", h.editor.text.toString())
        // The later dictation's preview was only taken back so its final text can follow this one.
        h.engine.insertDictation("Hello world.", "en", owner = 7L)
        assertEquals("Other thing. Hello world.", h.editor.text.toString())
    }
}
