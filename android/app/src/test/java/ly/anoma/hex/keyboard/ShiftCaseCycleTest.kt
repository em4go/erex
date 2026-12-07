package ly.anoma.hex.keyboard

import android.content.SharedPreferences
import android.text.InputType
import android.view.inputmethod.EditorInfo
import java.io.File
import java.util.Locale
import ly.anoma.hex.speech.Spoken
import ly.anoma.hex.typing.SpatialDecoder
import ly.anoma.hex.typing.Suggestion
import ly.anoma.hex.typing.TypingModel
import ly.anoma.hex.typing.TypingPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class ShiftCaseCycleTest {
    @Test fun cycleCaseRotatesLowerTitleUpperLower() {
        val es = Locale.forLanguageTag("es")
        assertEquals("Hola", ShiftState.cycleCase("hola", es))
        assertEquals("HOLA", ShiftState.cycleCase("Hola", es))
        assertEquals("hola", ShiftState.cycleCase("HOLA", es))

        assertEquals("¿Cómo Estás?", ShiftState.cycleCase("¿cómo estás?", es))
        assertEquals("¿CÓMO ESTÁS?", ShiftState.cycleCase("¿Cómo Estás?", es))
        assertEquals("¿cómo estás?", ShiftState.cycleCase("¿CÓMO ESTÁS?", es))

        assertEquals("Árbol", ShiftState.cycleCase("árbol", es))
        assertEquals("ÁRBOL", ShiftState.cycleCase("Árbol", es))
        assertEquals("árbol", ShiftState.cycleCase("ÁRBOL", es))

        assertEquals("A", ShiftState.cycleCase("a", es))
        assertEquals("a", ShiftState.cycleCase("A", es))

        assertEquals("Hola", ShiftState.cycleCase("hOLa", es))
        assertEquals("Hola Mundo", ShiftState.cycleCase("hola Mundo", es))

        assertNull(ShiftState.cycleCase("", es))
        assertNull(ShiftState.cycleCase("12345", es))
        assertNull(ShiftState.cycleCase("...?!", es))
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
        override fun deleteBefore(length: Int) = false
        override fun deleteCodePointsBefore(count: Int) = false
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

    @Test fun engineShiftDownCyclesSelectedTextInPlaceAndKeepsSelection() {
        val esModel = TypingModel.file(File("src/main/assets/typing/es.hextm"), "es")
        val prefs = TypingPreferences(MemoryPrefs())
        val editor = FakeEditor("di hola mundo", cursorStart = 3, cursorEnd = 7) // "hola"
        val surface = object : KeyboardSurface {
            override fun showPage(page: KeyboardPage) {}
            override fun shown(slots: List<Suggestion?>) {}
            override fun undoDictation(shown: Boolean) {}
        }
        var now = 1_000L
        val engine = KeyboardEngine(
            target = editor,
            feedback = prefs,
            layoutLanguage = { Spoken.Spanish },
            typingLanguage = { "es" },
            loadDecoder = { SpatialDecoder(esModel) },
            clock = { now },
            main = null,
        ).also {
            it.surface = surface
            val info = EditorInfo().apply {
                inputType = InputType.TYPE_CLASS_TEXT
                initialSelStart = 3
                initialSelEnd = 7
            }
            it.startInput(info)
            it.configureTyping()
        }

        engine.shiftDown(); engine.shiftUp()
        assertEquals("di Hola mundo", editor.text.toString())
        assertEquals("Hola", editor.selected())
        assertFalse(engine.uppercase)

        now += 100L
        engine.shiftDown(); engine.shiftUp()
        assertEquals("di HOLA mundo", editor.text.toString())
        assertEquals("HOLA", editor.selected())
        assertFalse(engine.uppercase)

        now += 100L
        engine.shiftDown(); engine.shiftUp()
        assertEquals("di hola mundo", editor.text.toString())
        assertEquals("hola", editor.selected())
        assertFalse(engine.uppercase)
    }
}
