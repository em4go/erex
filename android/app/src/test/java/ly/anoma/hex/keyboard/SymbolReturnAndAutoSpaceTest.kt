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
import org.junit.Assert.assertTrue
import org.junit.Test

class SymbolReturnAndAutoSpaceTest {
    @Test fun symbolReturnPureStateMachine() {
        val sr = SymbolReturn()
        // Space returns after common punctuation/closing marks/currency
        for (mark in listOf("?", "!", ",", ".", ")", "%", "€", "\"")) {
            assertTrue(sr.onModeTap(inSymbols = false, now = 1_000L))
            assertFalse(sr.onTyped(mark))
            assertTrue("space should return after $mark", sr.onSpace())
            sr.reset()
        }

        // Digits and math/code operators keep symbols open after space
        for (keep in listOf("0", "5", "+", "-", "*", "/", "=", "(", "@")) {
            assertTrue(sr.onModeTap(inSymbols = false, now = 1_000L))
            assertFalse(sr.onTyped(keep))
            assertFalse("space should stay on symbols after $keep", sr.onSpace())
            sr.reset()
        }

        // ¿ and ¡ return immediately
        assertTrue(sr.onModeTap(inSymbols = false, now = 1_000L))
        assertTrue(sr.onTyped("¿"))
        sr.reset()
        assertTrue(sr.onModeTap(inSymbols = false, now = 1_000L))
        assertTrue(sr.onTyped("¡"))
        sr.reset()

        // Double-tap within 300ms locks symbols so punctuation+space and ¿ stay on symbols
        assertTrue(sr.onModeTap(inSymbols = false, now = 1_000L))
        assertTrue(sr.onModeTap(inSymbols = true, now = 1_200L))
        assertTrue(sr.locked)
        assertFalse(sr.onTyped("¿"))
        assertFalse(sr.onTyped("?"))
        assertFalse(sr.onSpace())
        assertFalse(sr.onLineBreak())
        assertFalse(sr.onModeTap(inSymbols = true, now = 1_300L))
        assertFalse(sr.locked)

        // Tap outside 300ms, after moreSymbols(), or after typing leaves symbols cleanly
        assertTrue(sr.onModeTap(inSymbols = false, now = 2_000L))
        assertFalse(sr.onModeTap(inSymbols = true, now = 2_400L))
        assertTrue(sr.onModeTap(inSymbols = false, now = 3_000L))
        sr.onMoreSymbols()
        assertFalse(sr.onModeTap(inSymbols = true, now = 3_100L))
        assertTrue(sr.onModeTap(inSymbols = false, now = 4_000L))
        sr.onTyped("1")
        assertFalse(sr.onModeTap(inSymbols = true, now = 4_050L))

        // Delete clears lastTyped; line break returns after punctuation but not digit
        assertTrue(sr.onModeTap(inSymbols = false, now = 5_000L))
        sr.onTyped("?")
        sr.onDelete()
        assertFalse(sr.onSpace())
        sr.onTyped("?")
        assertTrue(sr.onLineBreak())
        sr.onTyped("1")
        assertFalse(sr.onLineBreak())
    }

    @Test fun spaceRulesShouldAutoSpaceProtectsNumbersUrlsEmailsAndAbbreviations() {
        for (mark in listOf(',', '.', '?', '!', ';', ':')) {
            assertTrue("after hola + $mark", SpaceRules.shouldAutoSpaceAfter(mark, "hola", ""))
        }

        // Decimals & times protected for , . : while ? ! ; still auto-space
        assertFalse(SpaceRules.shouldAutoSpaceAfter(',', "3", ""))
        assertFalse(SpaceRules.shouldAutoSpaceAfter('.', "10", ""))
        assertFalse(SpaceRules.shouldAutoSpaceAfter('.', "1.000", ""))
        assertFalse(SpaceRules.shouldAutoSpaceAfter(':', "14", ""))
        assertTrue(SpaceRules.shouldAutoSpaceAfter('?', "5", ""))
        assertTrue(SpaceRules.shouldAutoSpaceAfter('!', "5", ""))
        assertTrue(SpaceRules.shouldAutoSpaceAfter(';', "5", ""))

        // URLs & emails protected
        assertFalse(SpaceRules.shouldAutoSpaceAfter(':', "http", ""))
        assertFalse(SpaceRules.shouldAutoSpaceAfter(':', "https", ""))
        assertFalse(SpaceRules.shouldAutoSpaceAfter('.', "www", ""))
        assertFalse(SpaceRules.shouldAutoSpaceAfter('.', "anoma.ly", ""))
        assertFalse(SpaceRules.shouldAutoSpaceAfter('.', "a@b", ""))
        assertFalse(SpaceRules.shouldAutoSpaceAfter('?', "https://x.com/a", ""))

        // Initialisms/abbreviations protected, normal words auto-space
        assertFalse(SpaceRules.shouldAutoSpaceAfter('.', "e", ""))
        assertFalse(SpaceRules.shouldAutoSpaceAfter('.', "e.g", ""))
        assertFalse(SpaceRules.shouldAutoSpaceAfter('.', "a.m", ""))
        assertTrue(SpaceRules.shouldAutoSpaceAfter('.', "Sr", ""))
        assertTrue(SpaceRules.shouldAutoSpaceAfter('.', "etc", ""))

        // Context after cursor & before cursor guards
        assertFalse(SpaceRules.shouldAutoSpaceAfter(',', "hola", " "))
        assertFalse(SpaceRules.shouldAutoSpaceAfter(',', "hola", "\n"))
        assertFalse(SpaceRules.shouldAutoSpaceAfter(',', "hola", ")"))
        assertTrue(SpaceRules.shouldAutoSpaceAfter(',', "hola", "mundo"))
        assertFalse(SpaceRules.shouldAutoSpaceAfter('.', "hola.", ""))
        assertFalse(SpaceRules.shouldAutoSpaceAfter('!', "que?", ""))
        assertFalse(SpaceRules.shouldAutoSpaceAfter('!', "hola!", ""))
        assertFalse(SpaceRules.shouldAutoSpaceAfter(',', "hola ", ""))
        assertFalse(SpaceRules.shouldAutoSpaceAfter(',', "", ""))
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

    private class FakeEditor(initial: String = "", var cursorStart: Int = initial.length, var cursorEnd: Int = initial.length) : KeyboardTextTarget {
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
        override fun defaultEditorAction() = false
        override fun sendKey(code: Int) {}
    }

    private class EngineHarness(
        initial: String = "",
        lang: Spoken = Spoken.Spanish,
        marksKeepSpace: Boolean = false,
        spanishOpeningMarks: Boolean = false,
        autocorrect: Boolean = false,
        selStart: Int = initial.length,
        selEnd: Int = initial.length,
        inputType: Int = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE,
    ) {
        val editor = FakeEditor(initial, selStart, selEnd)
        val pages = ArrayList<KeyboardPage>()
        var now = 1_000L
        val grid: KeyGrid
        val engine: KeyboardEngine
        val en by lazy { TypingModel.file(File("src/main/assets/typing/en.hextm"), "en") }
        val es by lazy { TypingModel.file(File("src/main/assets/typing/es.hextm"), "es") }

        init {
            val rows = KeyboardLetters.rows(lang.layoutCode)
            val columns = rows.maxOf { it.length }
            grid = KeyGrid(buildMap {
                for ((row, letters) in rows.withIndex()) for ((i, c) in letters.withIndex())
                    if (c.isLetter()) put(c, KeyPoint(((columns - letters.length) / 2.0 + i + 0.5) * 40.0, (row + 0.5) * 56.0))
            }, 40.0, 56.0, KeyRect(64.76, 212.0, 303.1, 257.0))
            val prefs = TypingPreferences(MemoryPrefs()).apply {
                this.marksKeepSpace = marksKeepSpace
                this.spanishOpeningMarks = spanishOpeningMarks
                this.autocorrect = autocorrect
                this.spatial = true
                this.retroactiveRepair = false
            }
            engine = KeyboardEngine(
                target = editor,
                feedback = prefs,
                layoutLanguage = { lang },
                typingLanguage = { lang.layoutCode },
                loadDecoder = { code -> SpatialDecoder(if (code == "en") en else es) },
                clock = { now },
                main = null,
            ).also {
                it.surface = object : KeyboardSurface {
                    override fun showPage(page: KeyboardPage) { pages += page }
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
        }

        fun tapLetters(word: String) {
            for (c in word) {
                val p = grid.centres[c.lowercaseChar()] ?: KeyPoint(0.0, 0.0)
                engine.letter(c.toString(), p.x, p.y, grid)
            }
        }

        val lastPage get() = pages.last()
    }

    @Test fun engineAutoSpaceAfterPunctuationAndRetraction() {
        // Basic auto-space and swallowing habitual space
        val h = EngineHarness("", marksKeepSpace = true)
        h.tapLetters("hola")
        h.engine.type(",")
        assertEquals("hola, ", h.editor.text.toString())
        h.engine.space()
        assertEquals("hola, ", h.editor.text.toString())
        h.tapLetters("que")
        assertEquals("hola, que", h.editor.text.toString())

        // Ellipsis retracts auto-space cleanly
        val ell = EngineHarness("hola", marksKeepSpace = true)
        ell.engine.type(".")
        assertEquals("hola. ", ell.editor.text.toString())
        ell.engine.type(".")
        assertEquals("hola..", ell.editor.text.toString())
        ell.engine.type(".")
        assertEquals("hola...", ell.editor.text.toString())

        // Combined marks ?! and closing quote retractions
        val qm = EngineHarness("que", marksKeepSpace = true)
        qm.engine.type("?")
        assertEquals("que? ", qm.editor.text.toString())
        qm.engine.type("!")
        assertEquals("que?!", qm.editor.text.toString())

        val qt = EngineHarness("hola", marksKeepSpace = true)
        qt.engine.type(".")
        assertEquals("hola. ", qt.editor.text.toString())
        qt.engine.quote('"')
        assertEquals("hola.\"", qt.editor.text.toString())

        // Enter strips trailing auto-space before newline
        val ent = EngineHarness("hola", marksKeepSpace = true)
        ent.engine.type(",")
        assertEquals("hola, ", ent.editor.text.toString())
        ent.engine.enter()
        assertEquals("hola,\n", ent.editor.text.toString())

        // Default off leaves "hola," untouched
        val off = EngineHarness("hola", marksKeepSpace = false)
        off.engine.type(",")
        assertEquals("hola,", off.editor.text.toString())
    }

    @Test fun engineAutoSpaceWithSpanishOpeningMarksAndAutocorrect() {
        val h = EngineHarness("que hora ", lang = Spoken.Spanish, marksKeepSpace = true, spanishOpeningMarks = true)
        h.tapLetters("es")
        h.engine.type("?")
        assertEquals("¿qué hora es? ", h.editor.text.toString())
        h.engine.delete()
        assertEquals("que hora es?", h.editor.text.toString())

        val ac = EngineHarness("", lang = Spoken.English, marksKeepSpace = true, autocorrect = true)
        ac.tapLetters("teh")
        ac.engine.type(".")
        assertEquals("the. ", ac.editor.text.toString())
        ac.engine.delete()
        assertEquals("teh", ac.editor.text.toString())
    }

    @Test fun engineSpanishOpeningMarksLongSentenceAndUndo() {
        val text = "esto es una frase muy larga para probar si la apertura se coloca bien cuando hay mas de noventa y seis caracteres en total y quiero terminar pronto"
        val h = EngineHarness(text, lang = Spoken.Spanish, marksKeepSpace = true, spanishOpeningMarks = true)
        h.engine.type("?")
        assertEquals("¿$text? ", h.editor.text.toString())
        h.engine.delete()
        assertEquals("$text?", h.editor.text.toString())
    }

    @Test fun engineSpanishOpeningMarksAfterPickedSuggestion() {
        val h = EngineHarness("", lang = Spoken.Spanish, marksKeepSpace = true, spanishOpeningMarks = true)
        h.tapLetters("que")
        h.engine.pickSuggestion("Que")
        assertEquals("Que ", h.editor.text.toString())
        h.engine.type("?")
        assertEquals("¿Qué? ", h.editor.text.toString())

        val noSpace = EngineHarness("", lang = Spoken.Spanish, marksKeepSpace = false, spanishOpeningMarks = true)
        noSpace.tapLetters("que")
        noSpace.engine.pickSuggestion("Que")
        noSpace.engine.type("?")
        assertEquals("¿Qué?", noSpace.editor.text.toString())
    }

    @Test fun engineSpanishOpeningMarksInSearchField() {
        val h = EngineHarness("", lang = Spoken.Spanish, marksKeepSpace = true, spanishOpeningMarks = true,
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        h.tapLetters("que")
        h.engine.space()
        h.tapLetters("hora")
        h.engine.space()
        h.tapLetters("es")
        h.engine.type("?")
        assertEquals("¿qué hora es? ", h.editor.text.toString())
    }

    @Test fun engineSymbolAutoReturnAndDoubleTapLock() {
        // ? + space returns to ABC
        val h = EngineHarness("hola")
        h.engine.mode()
        assertTrue(h.lastPage.symbols)
        h.engine.type("?")
        assertTrue(h.lastPage.symbols)
        h.engine.space()
        assertFalse(h.lastPage.symbols)
        assertEquals("hola? ", h.editor.text.toString())

        // Digits keep symbols open on space
        h.now = 2_000L
        h.engine.mode()
        h.engine.type("1")
        h.engine.type("2")
        h.engine.space()
        assertTrue(h.lastPage.symbols)

        // Tap ABC returns; double-tap within 300ms locks (?123 + space stays open)
        h.now = 2_500L
        h.engine.mode() // returns to ABC
        assertFalse(h.lastPage.symbols)
        h.now = 3_000L
        h.engine.mode() // enters symbols
        h.now = 3_150L
        h.engine.mode() // locks symbols
        assertTrue(h.lastPage.symbols)
        assertTrue(h.lastPage.symbolsLocked)
        h.engine.type("?")
        h.engine.space()
        assertTrue(h.lastPage.symbols)
        assertTrue(h.lastPage.symbolsLocked)
        h.now = 3_500L
        h.engine.mode() // exits back to ABC
        assertFalse(h.lastPage.symbols)
        assertFalse(h.lastPage.symbolsLocked)

        // Immediate return on ¿ and on SelectionWrap with ?
        h.now = 4_000L
        h.engine.mode()
        h.engine.type("¿")
        assertFalse(h.lastPage.symbols)

        val wrap = EngineHarness("vienes", lang = Spoken.Spanish, selStart = 0, selEnd = 6)
        wrap.now = 5_000L
        wrap.engine.mode()
        assertTrue(wrap.lastPage.symbols)
        wrap.engine.type("?")
        assertEquals("¿vienes?", wrap.editor.text.toString())
        assertFalse(wrap.lastPage.symbols)

        // Immediate return on ? when marksKeepSpace = true
        val auto = EngineHarness("hola", marksKeepSpace = true)
        auto.now = 6_000L
        auto.engine.mode()
        assertTrue(auto.lastPage.symbols)
        auto.engine.type("?")
        assertEquals("hola? ", auto.editor.text.toString())
        assertFalse(auto.lastPage.symbols)
    }

    @Test fun pickedSuggestionSpaceRetractsAcrossSymbolsPageForClosingMarksNotOpeningOrEmoji() {
        // Picking a suggestion then switching to ?123 must preserve pickedAnchor so closing marks attach.
        for (mark in listOf("?", "!", ",", ".", ";", ":", ")", "]", "}", "»", "…")) {
            val h = EngineHarness("", lang = Spoken.Spanish)
            h.tapLetters("hol")
            h.engine.pickSuggestion("hola")
            assertEquals("hola ", h.editor.text.toString())
            h.engine.mode()
            assertTrue(h.lastPage.symbols)
            h.engine.type(mark)
            assertEquals("mark $mark after pick + ?123", "hola$mark", h.editor.text.toString())
        }

        // Opening punctuation and emojis keep the space after a picked suggestion.
        for (keep in listOf("¿", "¡", "(", "[", "{", "«", "😊")) {
            val h = EngineHarness("", lang = Spoken.Spanish)
            h.tapLetters("hol")
            h.engine.pickSuggestion("hola")
            h.engine.mode()
            h.engine.type(keep)
            assertEquals("keep space before $keep", "hola $keep", h.editor.text.toString())
        }

        // With marksKeepSpace on, the space moves after the mark and ?123 returns to letters.
        val moved = EngineHarness("", lang = Spoken.Spanish, marksKeepSpace = true)
        moved.tapLetters("hol")
        moved.engine.pickSuggestion("hola")
        moved.engine.mode()
        moved.engine.type("?")
        assertEquals("hola? ", moved.editor.text.toString())
        assertFalse(moved.lastPage.symbols)

        // General auto-space is also retracted across ?123 ("hola? " -> ?123 -> "!" => "hola?!").
        val retract = EngineHarness("hola", lang = Spoken.Spanish, marksKeepSpace = true)
        retract.engine.mode()
        retract.engine.type("?")
        assertEquals("hola? ", retract.editor.text.toString())
        retract.engine.mode()
        retract.engine.type("!")
        assertEquals("hola?!", retract.editor.text.toString())

        // With marksTakeFixSpace on, an autocorrect's trailing space also retracts across ?123.
        val fix = EngineHarness("", lang = Spoken.English, autocorrect = true)
        val fixPrefs = TypingPreferences(MemoryPrefs()).apply {
            autocorrect = true
            marksTakeFixSpace = true
            spatial = true
            retroactiveRepair = false
        }
        val fixEditor = FakeEditor("")
        val fixEngine = KeyboardEngine(
            target = fixEditor,
            feedback = fixPrefs,
            layoutLanguage = { Spoken.English },
            typingLanguage = { "en" },
            loadDecoder = { SpatialDecoder(fix.en) },
            clock = { 1_000L },
            main = null,
        ).also {
            it.surface = object : KeyboardSurface {
                override fun showPage(page: KeyboardPage) {}
                override fun shown(slots: List<Suggestion?>) {}
                override fun undoDictation(shown: Boolean) {}
            }
            it.startInput(EditorInfo().apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                initialSelStart = 0
                initialSelEnd = 0
            })
            it.configureTyping()
        }
        for (c in "teh") {
            val p = fix.grid.centres[c] ?: KeyPoint(0.0, 0.0)
            fixEngine.letter(c.toString(), p.x, p.y, fix.grid)
        }
        fixEngine.space()
        assertEquals("the ", fixEditor.text.toString())
        fixEngine.mode()
        fixEngine.type("?")
        assertEquals("the?", fixEditor.text.toString())
    }
}
