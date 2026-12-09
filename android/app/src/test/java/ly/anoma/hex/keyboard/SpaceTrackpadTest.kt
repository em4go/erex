package ly.anoma.hex.keyboard

import android.content.SharedPreferences
import android.text.InputType
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import java.io.File
import ly.anoma.hex.speech.Spoken
import ly.anoma.hex.typing.SpatialDecoder
import ly.anoma.hex.typing.Suggestion
import ly.anoma.hex.typing.TypingModel
import ly.anoma.hex.typing.TypingPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpaceTrackpadTest {
    @Test fun spaceGesture2DHandlesQuickTapWobbleVerticalAndHold() {
        val g = SpaceGesture(start = 45f, step = 33f, stillSlop = 21f, verticalStart = 90f, verticalStep = 73f)

        // Quick tap with vertical drift stays null and types space
        g.down(500f, 100f, 0L)
        assertNull(g.move2D(510f, 200f, 150L))
        assertTrue(g.up())

        // Horizontal slide with small vertical wobble keeps vertical == 0
        g.down(500f, 100f, 0L)
        assertEquals(CursorMove(-1, 0), g.move2D(455f, 140f, 250L))
        assertEquals(CursorMove(-2, 0), g.move2D(422f, 189f, 280L))
        assertFalse(g.up())

        // Deliberate vertical drag activates sliding and steps up/down
        g.down(500f, 200f, 0L)
        assertEquals(CursorMove(0, -1), g.move2D(505f, 110f, 250L))
        assertEquals(CursorMove(0, -2), g.move2D(505f, 37f, 280L))
        assertEquals(CursorMove(0, 1), g.move2D(505f, 290f, 320L))
        assertFalse(g.up())

        // Held trackpad anchors both originX and originY
        g.down(500f, 200f, 0L)
        g.move2D(505f, 210f, 200L)
        g.hold()
        assertTrue(g.held)
        assertEquals(CursorMove(1, -1), g.move2D(538f, 137f, 600L))
        assertEquals(CursorMove(-1, 1), g.move2D(472f, 283f, 650L))
        assertFalse(g.up())
    }

    private class RecordingTarget(
        initial: String,
        var start: Int,
        var end: Int,
        var capMode: Int = 0,
        var onSelectionChanged: ((Int, Int, Int, Int) -> Unit)? = null,
    ) : KeyboardTextTarget {
        val text = StringBuilder(initial)
        val keys = ArrayList<Pair<Int, Boolean>>()
        val selections = ArrayList<Pair<Int, Int>>()

        override val connected = true
        override fun before(length: Int) = text.substring(0, start).takeLast(length)
        override fun after(length: Int) = text.substring(end, minOf(text.length, end + length))
        override fun selected() = if (start == end) "" else text.substring(minOf(start, end), maxOf(start, end))
        override fun capsMode(mask: Int) = capMode
        override fun commit(text: String): Boolean {
            val lo = minOf(start, end)
            val hi = maxOf(start, end)
            this.text.replace(lo, hi, text)
            start = lo + text.length
            end = start
            return true
        }
        override fun deleteBefore(length: Int) = true
        override fun deleteCodePointsBefore(count: Int) = true
        override fun beginBatch() {}
        override fun endBatch() {}
        override fun setSelection(start: Int, end: Int): Boolean {
            val prevStart = this.start
            val prevEnd = this.end
            this.start = start.coerceIn(0, text.length)
            this.end = end.coerceIn(0, text.length)
            selections += this.start to this.end
            onSelectionChanged?.invoke(prevStart, prevEnd, this.start, this.end)
            return true
        }
        override fun performEditorAction(id: Int) = true
        override fun defaultEditorAction() = true
        override fun sendKey(code: Int) { keys += code to false }
        override fun sendKey(code: Int, shifted: Boolean) { keys += code to shifted }
    }

    @Test fun cursorSlideVerticalArrowsAndNoSpuriousClampedHorizontalArrows() {
        val target = RecordingTarget("abc", start = 2, end = 2)
        val slide = CursorSlide(target, 2, 2, readable = true, selecting = false)
        // Clamped past text end (3), finger moved 5 steps right, then moves up 1 line:
        assertTrue(slide.moveTo(5, 0))
        assertEquals(listOf(3 to 3), target.selections) // clamped cleanly at end
        target.keys.clear()
        assertTrue(slide.moveTo(5, -1))
        // Should only fire DPAD_UP, NOT 5 extra DPAD_RIGHTs
        assertEquals(listOf(KeyEvent.KEYCODE_DPAD_UP to false), target.keys)

        // Subsequent horizontal moves after vertical transition must use DPAD_LEFT/RIGHT, never setSelection
        val beforeSelCount = target.selections.size
        target.keys.clear()
        assertTrue(slide.moveTo(4, -1))
        assertTrue(slide.moveTo(4, 0))
        assertEquals(beforeSelCount, target.selections.size)
        assertEquals(
            listOf(KeyEvent.KEYCODE_DPAD_LEFT to false, KeyEvent.KEYCODE_DPAD_DOWN to false),
            target.keys,
        )
    }

    @Test fun cursorSlideSelectingModeWithEmojiClustersAndVerticalShiftArrows() {
        val text = "hola 👍🏽 mundo"
        // Caret right after emoji cluster (index 9: "hola " = 5, "👍🏽" = 4 UTF-16 code units -> 9)
        val target = RecordingTarget(text, start = 9, end = 9)
        val slide = CursorSlide(target, 9, 9, readable = true, selecting = true)

        assertTrue(slide.moveTo(-1, 0)) // select emoji backward: (9, 5)
        assertEquals(9 to 5, target.selections.last())
        assertTrue(slide.moveTo(-2, 0)) // extend across space: (9, 4)
        assertEquals(9 to 4, target.selections.last())
        // Cross back over origin to select right
        assertTrue(slide.moveTo(2, 0))
        assertEquals(9 to 11, target.selections.last())
        // Return to 0 collapses selection
        assertTrue(slide.moveTo(0, 0))
        assertEquals(9 to 9, target.selections.last())

        // Vertical with selecting=true emits Shift+DPAD_UP / Shift+DPAD_RIGHT
        assertTrue(slide.moveTo(0, -1))
        assertTrue(slide.moveTo(1, -1))
        assertEquals(
            listOf(KeyEvent.KEYCODE_DPAD_UP to true, KeyEvent.KEYCODE_DPAD_RIGHT to true),
            target.keys,
        )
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

    @Test fun engineShiftPlusSpacebarSelectsAndSynergizesWithWrap() {
        val esModel = TypingModel.file(File("src/main/assets/typing/es.hextm"), "es")
        var now = 1_000L
        val target = RecordingTarget("vienes hoy", start = 10, end = 10, capMode = 0)
        val engine = KeyboardEngine(
            target = target,
            feedback = TypingPreferences(MemoryPrefs()),
            layoutLanguage = { Spoken.Spanish },
            typingLanguage = { "es" },
            loadDecoder = { SpatialDecoder(esModel) },
            clock = { now },
            main = null,
        ).also {
            it.surface = object : KeyboardSurface {
                override fun showPage(page: KeyboardPage) {}
                override fun shown(slots: List<Suggestion?>) {}
                override fun undoDictation(shown: Boolean) {}
            }
            it.startInput(EditorInfo().apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                initialSelStart = 10
                initialSelEnd = 10
            })
            it.configureTyping()
            target.onSelectionChanged = { os, oe, ns, ne -> it.updateSelection(os, oe, ns, ne) }
        }

        // Held Shift + slide Space selects, then releasing Shift ends Shift cleanly
        engine.shiftDown()
        val heldSlide = engine.cursorSlide()
        assertTrue(heldSlide.selecting)
        assertTrue(heldSlide.moveTo(-10, 0))
        engine.shiftUp()
        assertFalse(engine.uppercase)
        assertEquals("vienes hoy", target.selected())

        // Wrapping the selection immediately in Spanish gives "¿vienes hoy?"
        engine.type("?")
        assertEquals("¿vienes hoy?", target.text.toString())

        // Sync selection back to engine after programmatic change & test manual one-shot Shift tap
        engine.updateSelection(0, 12, 12, 12)
        now = 2_000L
        engine.shiftDown()
        engine.shiftUp()
        assertTrue(engine.uppercase)
        val tapSlide = engine.cursorSlide()
        assertTrue(tapSlide.selecting)
        assertFalse(engine.uppercase)

        // Caps Lock + spacebar slide moves cursor normally (selecting = false)
        now = 3_000L
        engine.shiftDown(); engine.shiftUp()
        now = 3_100L
        engine.shiftDown(); engine.shiftUp()
        assertTrue(engine.uppercase)
        assertFalse(engine.cursorSlide().selecting)

        // Auto-capitalization at sentence start moves cursor normally (selecting = false)
        val autoTarget = RecordingTarget("hola", start = 0, end = 0, capMode = InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        val autoEngine = KeyboardEngine(
            target = autoTarget,
            feedback = TypingPreferences(MemoryPrefs()),
            layoutLanguage = { Spoken.Spanish },
            typingLanguage = { "es" },
            loadDecoder = { SpatialDecoder(esModel) },
            clock = { 5_000L },
            main = null,
        ).also {
            it.surface = object : KeyboardSurface {
                override fun showPage(page: KeyboardPage) {}
                override fun shown(slots: List<Suggestion?>) {}
                override fun undoDictation(shown: Boolean) {}
            }
            it.startInput(EditorInfo().apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                initialSelStart = 0
                initialSelEnd = 0
            })
            it.configureTyping()
        }
        assertTrue(autoEngine.uppercase)
        assertFalse(autoEngine.cursorSlide().selecting)
    }
}
