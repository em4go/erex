package ly.anoma.hex.keyboard

import android.content.SharedPreferences
import android.text.InputType
import android.view.inputmethod.EditorInfo
import java.io.File
import ly.anoma.hex.speech.Spoken
import ly.anoma.hex.typing.AdaptiveTouch
import ly.anoma.hex.typing.KeyGrid
import ly.anoma.hex.typing.KeyPoint
import ly.anoma.hex.typing.KeyRect
import ly.anoma.hex.typing.TouchPlane
import ly.anoma.hex.typing.PersonalLanguageModel
import ly.anoma.hex.typing.SpatialDecoder
import ly.anoma.hex.typing.Suggestion
import ly.anoma.hex.typing.TypingModel
import ly.anoma.hex.typing.TypingPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Labs › Keyboard › Incognito: while it is on, typing teaches nothing (the personal phrase model, Adaptive touch
 * and the rest of the learning paths share [KeyboardEngine.learnsTyping]), and turning it off resumes without
 * forgetting what was learned before. */
class IncognitoTest {
    private val esModel by lazy { TypingModel.file(File("src/main/assets/typing/es.hextm"), "es") }
    private val grid by lazy {
        val rows = listOf("qwertyuiop", "asdfghjklñ", "zxcvbnm")
        val pitch = 39.5
        val capWidth = pitch - 6
        val capHeight = 45.0
        val centres = LinkedHashMap<Char, KeyPoint>()
        val caps = ArrayList<KeyRect>(); val cells = ArrayList<KeyRect>(); val row = ArrayList<Int>()
        for ((r, letters) in rows.withIndex()) for ((i, c) in letters.withIndex()) {
            val x = 201 + (i - (letters.length - 1) / 2.0) * pitch; val y = 66.5 + 56 * r
            centres[c] = KeyPoint(x, y)
            caps.add(KeyRect(x - capWidth / 2, y - capHeight / 2, x + capWidth / 2, y + capHeight / 2))
            cells.add(KeyRect(x - pitch / 2, y - 28, x + pitch / 2, y + 28))
            row.add(r)
        }
        val plane = TouchPlane("incognito", centres.keys.toCharArray(), caps.toTypedArray(), cells.toTypedArray(),
            row.toIntArray(), pitch, 56.0)
        KeyGrid(centres, pitch, 56.0, KeyRect(64.76, 212.0, 303.1, 257.0), plane)
    }

    private class MemoryPrefs : SharedPreferences {
        private val map = HashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = map
        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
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

    private class Target : KeyboardTextTarget {
        val text = StringBuilder()
        var start = 0
        val end get() = start
        override val connected = true
        override fun before(length: Int) = text.substring(0, start).takeLast(length)
        override fun after(length: Int) = text.substring(start, minOf(text.length, start + length))
        override fun selected() = ""
        override fun capsMode(mask: Int) = 0
        override fun commit(text: String): Boolean {
            this.text.replace(start, start, text); start += text.length; return true
        }
        override fun deleteBefore(length: Int): Boolean {
            val lo = (start - length).coerceAtLeast(0); text.delete(lo, start); start = lo; return true
        }
        override fun deleteCodePointsBefore(count: Int) = deleteBefore(count)
        override fun beginBatch() {}
        override fun endBatch() {}
        override fun setSelection(start: Int, end: Int): Boolean { this.start = start.coerceIn(0, text.length); return true }
        override fun performEditorAction(id: Int) = true
        override fun defaultEditorAction() = true
        override fun sendKey(code: Int) {}
    }

    private fun engine(
        prefs: TypingPreferences,
        phrases: PersonalLanguageModel? = null,
        adaptive: AdaptiveTouch? = null,
    ): Pair<Target, KeyboardEngine> {
        val target = Target()
        val engine = KeyboardEngine(
            target = target,
            feedback = prefs,
            layoutLanguage = { Spoken.Spanish },
            typingLanguage = { "es" },
            loadDecoder = { SpatialDecoder(esModel) },
            clock = { 1_000L },
            main = null,
            adaptiveTouch = { adaptive },
            personalLanguage = { phrases },
        ).also {
            it.surface = object : KeyboardSurface {
                override fun showPage(page: KeyboardPage) {}
                override fun shown(slots: List<Suggestion?>) {}
                override fun undoDictation(shown: Boolean) {}
            }
            it.startInput(EditorInfo().apply {
                inputType = InputType.TYPE_CLASS_TEXT
                initialSelStart = 0
                initialSelEnd = 0
            })
            it.configureTyping()
        }
        return target to engine
    }

    private fun KeyboardEngine.typeWord(word: String) {
        for (c in word) {
            val p = grid.centres.getValue(c)
            letter(c.toString(), p.x, p.y, grid)
        }
        space()
    }

    @Test fun incognitoStopsPhraseLearningAndResumesWhenOff() {
        val prefs = TypingPreferences(MemoryPrefs()).apply { incognito = true; learnPhrases = true }
        val phrases = PersonalLanguageModel { 100L * 86_400_000L }
        val (_, engine) = engine(prefs, phrases)

        assertFalse(engine.learnsTyping)
        repeat(2) {
            engine.typeWord("hola")
            engine.typeWord("mundo")
        }
        assertTrue("incognito learns no phrases", phrases.nextWords("es", "hola", 3).isEmpty())

        prefs.incognito = false
        engine.incognitoChanged()
        assertTrue(engine.learnsTyping)
        repeat(2) {
            engine.typeWord("hola")
            engine.typeWord("mundo")
        }
        assertTrue("turning incognito off resumes learning", phrases.nextWords("es", "hola", 3).contains("mundo"))
    }

    @Test fun incognitoStopsAdaptiveTouch() {
        val prefs = TypingPreferences(MemoryPrefs()).apply { incognito = true; adaptiveTouch = true }
        val adaptive = AdaptiveTouch()
        val (_, engine) = engine(prefs, adaptive = adaptive)

        repeat(3) {
            engine.typeWord("hola")
            engine.typeWord("mundo")
        }
        assertEquals("no tap reaches Adaptive touch while incognito is on", 0, adaptive.taps)
    }
}
