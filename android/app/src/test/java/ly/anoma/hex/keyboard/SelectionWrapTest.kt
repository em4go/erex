package ly.anoma.hex.keyboard

import android.content.SharedPreferences
import android.text.InputType
import android.view.inputmethod.EditorInfo
import java.io.File
import ly.anoma.hex.speech.Spoken
import ly.anoma.hex.typing.SelectionWrap
import ly.anoma.hex.typing.SpatialDecoder
import ly.anoma.hex.typing.Suggestion
import ly.anoma.hex.typing.TypingModel
import ly.anoma.hex.typing.TypingPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectionWrapTest {
    @Test fun pureWrapSupportsOpeningAndClosingTriggers() {
        // Spanish question & exclamation pairs with both opening and closing triggers
        assertEquals("¿vienes hoy?", SelectionWrap.wrap("vienes hoy", '?', "es"))
        assertEquals("¿vienes hoy?", SelectionWrap.wrap("vienes hoy", '¿', "es"))
        assertEquals("¿qué hora es?", SelectionWrap.wrap("que hora es", '?', "es"))
        assertEquals("¿por qué no vienes?", SelectionWrap.wrap("porque no vienes", '¿', "es"))
        assertEquals("¡qué bien!", SelectionWrap.wrap("que bien", '!', "es"))
        assertEquals("¡qué bien!", SelectionWrap.wrap("que bien", '¡', "es"))
        assertEquals("¡Que tengas buen día!", SelectionWrap.wrap("Que tengas buen día", '!', "es"))

        // Non-Spanish: '?' and '!' fall back to normal replacement, while explicit '¿' and '¡' still wrap
        assertNull(SelectionWrap.wrap("hello", '?', "en"))
        assertNull(SelectionWrap.wrap("hello", '!', "en"))
        assertEquals("¿hello?", SelectionWrap.wrap("hello", '¿', "en"))
        assertEquals("¡hello!", SelectionWrap.wrap("hello", '¡', "en"))

        // Quotes, guillemets, parentheses with both opening and closing triggers
        assertEquals("\"hola\"", SelectionWrap.wrap("hola", '"', "es", smartQuotes = false))
        assertEquals("“hola”", SelectionWrap.wrap("hola", '"', "es", smartQuotes = true))
        assertEquals("“hola”", SelectionWrap.wrap("hola", '“', "es"))
        assertEquals("“hola”", SelectionWrap.wrap("hola", '”', "es"))
        assertEquals("«hola»", SelectionWrap.wrap("hola", '«', "es"))
        assertEquals("«hola»", SelectionWrap.wrap("hola", '»', "es"))
        assertEquals("(hola)", SelectionWrap.wrap("hola", '(', "es"))
        assertEquals("(hola)", SelectionWrap.wrap("hola", ')', "es"))
    }

    @Test fun pureWrapPreservesWhitespaceHandlesHalfWrappedAndToggles() {
        // Leading/trailing whitespace remains outside
        assertEquals(" ¿vienes hoy? ", SelectionWrap.wrap(" vienes hoy ", '?', "es"))
        assertEquals(" (hola)\n", SelectionWrap.wrap(" hola\n", ')', "es"))

        // Half-wrapped Spanish
        assertEquals("¿vienes hoy?", SelectionWrap.wrap("vienes hoy?", '¿', "es"))
        assertEquals("¿vienes hoy?", SelectionWrap.wrap("vienes hoy?", '?', "es"))
        assertEquals("¿vienes hoy?", SelectionWrap.wrap("¿vienes hoy", '?', "es"))
        assertEquals("¿vienes hoy?", SelectionWrap.wrap("¿vienes hoy", '¿', "es"))

        // Toggle unwrap on single balanced span
        assertEquals("hola", SelectionWrap.wrap("¿hola?", '?', "es"))
        assertEquals("hola", SelectionWrap.wrap("¿hola?", '¿', "es"))
        assertEquals("hola", SelectionWrap.wrap("(hola)", '(', "es"))
        assertEquals("hola", SelectionWrap.wrap("(hola)", ')', "es"))
        assertEquals("hola", SelectionWrap.wrap("\"hola\"", '"', "es", smartQuotes = false))
        assertEquals("hola", SelectionWrap.wrap("“hola”", '"', "es", smartQuotes = true))
        assertEquals("hola", SelectionWrap.wrap("«hola»", '»', "es"))

        // Multiple inner groups must wrap rather than unwrap
        assertEquals("((a) + (b))", SelectionWrap.wrap("(a) + (b)", '(', "es"))
        assertEquals("\"(a) \"b\"\"", SelectionWrap.wrap("(a) \"b\"", '"', "es", smartQuotes = false))

        // Invalid inputs return null
        assertNull(SelectionWrap.wrap("   ", '(', "es"))
        assertNull(SelectionWrap.wrap("hola\nmundo", '?', "es"))
        assertNull(SelectionWrap.wrap("123", '?', "es"))
        assertNull(SelectionWrap.wrap("a".repeat(SelectionWrap.MAX_LENGTH + 1), '(', "es"))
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

    private class FakeEditor(initial: String, var cursorStart: Int, var cursorEnd: Int) : KeyboardTextTarget {
        val text = StringBuilder(initial)
        override val connected = true
        override fun before(length: Int) = text.substring(0, cursorStart).takeLast(length)
        override fun after(length: Int) = text.substring(cursorEnd, minOf(text.length, cursorEnd + length))
        override fun selected() =
            if (cursorStart == cursorEnd) "" else text.substring(minOf(cursorStart, cursorEnd), maxOf(cursorStart, cursorEnd))
        override fun capsMode(mask: Int) = 0
        override fun commit(text: String): Boolean {
            val lo = minOf(cursorStart, cursorEnd)
            val hi = maxOf(cursorStart, cursorEnd)
            this.text.replace(lo, hi, text)
            cursorStart = lo + text.length
            cursorEnd = cursorStart
            return true
        }
        override fun deleteBefore(length: Int): Boolean {
            val lo = (cursorStart - length).coerceAtLeast(0)
            text.delete(lo, cursorStart)
            cursorStart = lo
            cursorEnd = lo
            return true
        }
        override fun deleteCodePointsBefore(count: Int) = deleteBefore(count)
        override fun beginBatch() {}
        override fun endBatch() {}
        override fun setSelection(start: Int, end: Int): Boolean {
            cursorStart = start.coerceIn(0, text.length)
            cursorEnd = end.coerceIn(0, text.length)
            return true
        }
        override fun performEditorAction(id: Int) = true
        override fun defaultEditorAction() = true
        override fun sendKey(code: Int) {}
    }

    private fun setupEngine(
        initial: String,
        selStart: Int,
        selEnd: Int,
        inputType: Int = InputType.TYPE_CLASS_TEXT,
        smartQuotes: Boolean = false,
    ): Pair<FakeEditor, KeyboardEngine> {
        val esModel = TypingModel.file(File("src/main/assets/typing/es.hextm"), "es")
        val prefs = TypingPreferences(MemoryPrefs()).apply {
            this.smartQuotes = smartQuotes
            keyboardTools = true
        }
        val editor = FakeEditor(initial, selStart, selEnd)
        val engine = KeyboardEngine(
            target = editor,
            feedback = prefs,
            layoutLanguage = { Spoken.Spanish },
            typingLanguage = { "es" },
            loadDecoder = { SpatialDecoder(esModel) },
            clock = { 1_000L },
            main = null,
        ).also {
            it.surface = object : KeyboardSurface {
                override fun showPage(page: KeyboardPage) {}
                override fun shown(slots: List<Suggestion?>) {}
                override fun undoDictation(shown: Boolean) {}
            }
            it.startInput(EditorInfo().apply {
                this.inputType = inputType
                initialSelStart = selStart
                initialSelEnd = selEnd
            })
            it.configureTyping()
        }
        return editor to engine
    }

    @Test fun engineWrapsAndUndoRestoresSelection() {
        val (editor, engine) = setupEngine("di que tal hoy", selStart = 3, selEnd = 10) // "que tal"
        engine.type("?")
        assertEquals("di ¿qué tal? hoy", editor.text.toString())
        assertEquals(12, editor.cursorStart)
        assertEquals(12, editor.cursorEnd)
        assertTrue(engine.canUndo)

        // Immediate Backspace restores original text and selection, letting user pick '!' next
        engine.delete()
        assertEquals("di que tal hoy", editor.text.toString())
        assertEquals("que tal", editor.selected())
        assertEquals(3, editor.cursorStart)
        assertEquals(10, editor.cursorEnd)

        engine.type("!")
        assertEquals("di ¡qué tal! hoy", editor.text.toString())

        // Strip Undo reverts via editHistory
        engine.undoLastEdit()
        assertEquals("di que tal hoy", editor.text.toString())
    }

    @Test fun engineWrapsQuotesGuillemetsAndParens() {
        val (e1, eng1) = setupEngine("hola mundo", 0, 4, smartQuotes = false)
        eng1.quote('"')
        assertEquals("\"hola\" mundo", e1.text.toString())

        val (e2, eng2) = setupEngine("hola mundo", 0, 4, smartQuotes = true)
        eng2.quote('"')
        assertEquals("“hola” mundo", e2.text.toString())

        val (e3, eng3) = setupEngine("hola mundo", 0, 4)
        eng3.type(")")
        assertEquals("(hola) mundo", e3.text.toString())

        val (e4, eng4) = setupEngine("hola mundo", 0, 4)
        eng4.type("»")
        assertEquals("«hola» mundo", e4.text.toString())
    }

    @Test fun engineNeverWrapsInPasswordOrUrlFields() {
        val (pwEditor, pwEngine) = setupEngine(
            "secret",
            0,
            6,
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
        )
        pwEngine.type("(")
        assertEquals("(", pwEditor.text.toString())
        assertFalse(pwEngine.canUndo)

        val (urlEditor, urlEngine) = setupEngine(
            "example",
            0,
            7,
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
        )
        urlEngine.type("(")
        assertEquals("(", urlEditor.text.toString())
    }
}
