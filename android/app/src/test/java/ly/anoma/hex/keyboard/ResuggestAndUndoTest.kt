package ly.anoma.hex.keyboard

import android.content.SharedPreferences
import android.text.InputType
import android.view.inputmethod.EditorInfo
import java.io.File
import ly.anoma.hex.speech.Spoken
import ly.anoma.hex.typing.KeyGrid
import ly.anoma.hex.typing.KeyPoint
import ly.anoma.hex.typing.KeyRect
import ly.anoma.hex.typing.SpatialDecoder
import ly.anoma.hex.typing.Suggestion
import ly.anoma.hex.typing.TypingModel
import ly.anoma.hex.typing.TypingPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResuggestAndUndoTest {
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

    private class FakeEditor(initial: String = "") : KeyboardTextTarget {
        val text = StringBuilder(initial)
        var cursorStart = initial.length
        var cursorEnd = initial.length
        override val connected = true

        override fun before(length: Int): String = text.substring(0, cursorStart).takeLast(length)
        override fun after(length: Int): String = text.substring(cursorEnd, minOf(text.length, cursorEnd + length))
        override fun selected(): String =
            if (cursorStart == cursorEnd) "" else text.substring(minOf(cursorStart, cursorEnd), maxOf(cursorStart, cursorEnd))
        override fun capsMode(mask: Int): Int = 0
        override fun commit(text: String): Boolean {
            val lo = minOf(cursorStart, cursorEnd)
            val hi = maxOf(cursorStart, cursorEnd)
            this.text.replace(lo, hi, text)
            cursorStart = lo + text.length
            cursorEnd = cursorStart
            return true
        }
        override fun deleteBefore(length: Int): Boolean = deleteSurrounding(length, 0)
        override fun deleteSurrounding(before: Int, after: Int): Boolean {
            val lo = (cursorStart - before).coerceAtLeast(0)
            val hi = (cursorEnd + after).coerceAtMost(text.length)
            text.delete(lo, hi)
            cursorStart = lo
            cursorEnd = lo
            return true
        }
        override fun deleteCodePointsBefore(count: Int): Boolean = deleteBefore(count)
        override fun beginBatch() {}
        override fun endBatch() {}
        override fun setSelection(start: Int, end: Int): Boolean {
            cursorStart = start.coerceIn(0, text.length)
            cursorEnd = end.coerceIn(0, text.length)
            return true
        }
        override fun performEditorAction(id: Int): Boolean = true
        override fun defaultEditorAction(): Boolean = true
        override fun sendKey(code: Int) {}
    }

    private val esModel by lazy { TypingModel.file(File("src/main/assets/typing/es.hextm"), "es") }

    private fun esGrid(): KeyGrid {
        val rows = KeyboardLetters.rows("es")
        val columns = rows.maxOf { it.length }
        return KeyGrid(buildMap {
            for ((row, letters) in rows.withIndex()) for ((i, c) in letters.withIndex())
                if (c.isLetter()) put(c, KeyPoint(((columns - letters.length) / 2.0 + i + 0.5) * 40.0, (row + 0.5) * 56.0))
        }, 40.0, 56.0, KeyRect(64.76, 212.0, 303.1, 257.0))
    }

    private fun setupEngine(initial: String): Triple<FakeEditor, KeyboardEngine, MutableList<String?>> {
        val editor = FakeEditor(initial)
        val prefs = TypingPreferences(MemoryPrefs()).apply {
            keyboardTools = true
            autocorrect = true
            spatial = true
        }
        val shownSlots = ArrayList<String?>()
        var deletedOffer: String? = null
        var now = 1_000L
        val engine = KeyboardEngine(
            target = editor,
            feedback = prefs,
            layoutLanguage = { Spoken.Spanish },
            typingLanguage = { "es" },
            loadDecoder = { SpatialDecoder(esModel) },
            clock = { now += 2_000L; now },
            main = null,
        )
        engine.surface = object : KeyboardSurface {
            override fun showPage(page: KeyboardPage) {}
            override fun shown(slots: List<Suggestion?>) {
                shownSlots.clear()
                shownSlots.addAll(slots.map { it?.text })
            }
            override fun undoDictation(shown: Boolean) {}
            override fun undoDelete(deleted: String?) { deletedOffer = deleted }
        }
        engine.startInput(EditorInfo().apply {
            inputType = InputType.TYPE_CLASS_TEXT
            initialSelStart = initial.length
            initialSelEnd = initial.length
        })
        engine.configureTyping()
        // Attach helper reference on surface via tags? Return slots; undoDelete tested separately below.
        return Triple(editor, engine, shownSlots)
    }

    @Test fun tapOnWrittenWordOffersAlternativesAndReplacesInPlace() {
        val (editor, engine, slots) = setupEngine("Hola esta bien")
        // User taps inside "esta" (index 7, between 's' and 't').
        val oldEnd = editor.cursorStart
        editor.setSelection(7, 7)
        engine.updateSelection(oldEnd, oldEnd, 7, 7)

        assertTrue("Expected 'está' in $slots", slots.contains("está"))
        engine.pickSuggestion("está")
        assertEquals("Hola está bien", editor.text.toString())
        assertTrue(engine.canUndo)
        engine.undoLastEdit()
        assertEquals("Hola esta bien", editor.text.toString())
        assertTrue(engine.canRedo)
        engine.redoLastEdit()
        assertEquals("Hola está bien", editor.text.toString())
    }

    @Test fun deleteSlideOffersUndoChipAndMultiStepUndoRedo() {
        val editor = FakeEditor("hola mundo bonito")
        val prefs = TypingPreferences(MemoryPrefs()).apply { keyboardTools = true }
        var offeredDelete: String? = null
        var now = 1_000L
        val engine = KeyboardEngine(
            target = editor,
            feedback = prefs,
            layoutLanguage = { Spoken.Spanish },
            typingLanguage = { "es" },
            loadDecoder = { SpatialDecoder(esModel) },
            clock = { now += 2_000L; now },
            main = null,
        )
        engine.surface = object : KeyboardSurface {
            override fun showPage(page: KeyboardPage) {}
            override fun shown(slots: List<Suggestion?>) {}
            override fun undoDictation(shown: Boolean) {}
            override fun undoDelete(deleted: String?) { offeredDelete = deleted }
        }
        engine.startInput(EditorInfo().apply {
            inputType = InputType.TYPE_CLASS_TEXT
            initialSelStart = editor.text.length
            initialSelEnd = editor.text.length
        })
        engine.configureTyping()

        val slide = engine.deleteSlide()!!
        assertTrue(slide.select(2)) // "mundo bonito"
        assertEquals("mundo bonito", slide.selectedText)
        engine.deleteSelection(slide.selectedText)

        assertEquals("hola ", editor.text.toString())
        assertEquals("mundo bonito", offeredDelete)

        engine.undoDelete()
        assertEquals("hola mundo bonito", editor.text.toString())
        assertNull(offeredDelete)

        // Multi-step Undo / Redo on editHistory
        assertTrue(engine.canUndo)
        engine.undoLastEdit()
        assertEquals("hola ", editor.text.toString())
        assertTrue(engine.canRedo)
        engine.redoLastEdit()
        assertEquals("hola mundo bonito", editor.text.toString())
    }

    private fun type(editor: FakeEditor, engine: KeyboardEngine, grid: KeyGrid, text: String) {
        for (c in text) {
            if (c == ' ') engine.space() else {
                val p = grid.centres[c]!!
                engine.letter(c.toString(), p.x, p.y, grid)
            }
        }
    }

    @Test fun undoTypedWordAndRedoIt() {
        val (editor, engine, _) = setupEngine("")
        val grid = esGrid()
        type(editor, engine, grid, "hola")
        assertTrue(engine.canUndo)
        engine.undoLastEdit()
        assertEquals("", editor.text.toString())
        assertTrue(engine.canRedo)
        engine.redoLastEdit()
        assertEquals("hola", editor.text.toString())
    }

    @Test fun undoCurrentWordAfterACommittedWord() {
        val (editor, engine, _) = setupEngine("")
        val grid = esGrid()
        type(editor, engine, grid, "hola ")
        type(editor, engine, grid, "mu")
        engine.undoLastEdit()
        assertEquals("hola ", editor.text.toString())
        assertTrue(engine.canUndo)
        engine.undoLastEdit()
        assertEquals("", editor.text.toString())
        assertTrue(engine.canRedo)
        engine.redoLastEdit()
        assertEquals("hola ", editor.text.toString())
        engine.redoLastEdit()
        assertEquals("hola mu", editor.text.toString())
    }

    @Test fun typingAfterUndoClearsRedoAndDoesNotInsertStaleText() {
        val (editor, engine, _) = setupEngine("")
        val grid = esGrid()
        type(editor, engine, grid, "hola ")
        engine.undoLastEdit()
        assertEquals("", editor.text.toString())
        type(editor, engine, grid, "mu")
        assertEquals("mu", editor.text.toString())
        assertFalse(engine.canRedo)
        engine.redoLastEdit()
        assertEquals("mu", editor.text.toString())
    }

    @Test fun undoAndRedoAnAutocorrection() {
        val (editor, engine, _) = setupEngine("")
        val grid = esGrid()
        type(editor, engine, grid, "tambien")
        engine.space()
        assertEquals("también ", editor.text.toString())
        engine.undoLastEdit()
        assertEquals("tambien", editor.text.toString())
        assertTrue(engine.canRedo)
        engine.redoLastEdit()
        assertEquals("también ", editor.text.toString())
    }

    @Test fun undoOnlyAppliesWhereItsCaretIs() {
        val (editor, engine, _) = setupEngine("")
        val grid = esGrid()
        type(editor, engine, grid, "hola")
        assertTrue(engine.canUndo)
        editor.setSelection(0, 0)
        engine.updateSelection(4, 4, 0, 0)
        assertFalse(engine.canUndo)
        editor.setSelection(4, 4)
        engine.updateSelection(0, 0, 4, 4)
        assertTrue(engine.canUndo)
        engine.undoLastEdit()
        assertEquals("", editor.text.toString())
    }

    @Test fun undoBackspaceRestoresTheDeletedLetter() {
        val (editor, engine, _) = setupEngine("")
        val grid = esGrid()
        type(editor, engine, grid, "hola")
        engine.delete()
        assertEquals("hol", editor.text.toString())
        engine.undoLastEdit()
        assertEquals("hola", editor.text.toString())
        assertTrue(engine.canRedo)
        engine.redoLastEdit()
        assertEquals("hol", editor.text.toString())
    }

    @Test fun multiStepUndoWorksAcrossCommittedWordsAndAutocorrections() {
        val (editor, engine, _) = setupEngine("")
        val grid = esGrid()
        for (c in "tambien") {
            val p = grid.centres[c]!!
            engine.letter(c.toString(), p.x, p.y, grid)
        }
        engine.space()
        assertEquals("también ", editor.text.toString())
        for (c in "hola") {
            val p = grid.centres[c]!!
            engine.letter(c.toString(), p.x, p.y, grid)
        }
        engine.space()
        assertEquals("también hola ", editor.text.toString())

        engine.undoLastEdit()
        assertEquals("también ", editor.text.toString())
        assertTrue(engine.canUndo)
        engine.undoLastEdit()
        assertEquals("tambien", editor.text.toString())
        assertTrue(engine.canRedo)
        engine.redoLastEdit()
        assertEquals("también ", editor.text.toString())
    }
}
