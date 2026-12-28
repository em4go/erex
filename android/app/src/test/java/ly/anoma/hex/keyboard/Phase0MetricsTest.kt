package ly.anoma.hex.keyboard

import android.content.SharedPreferences
import android.text.InputType
import android.view.inputmethod.EditorInfo
import java.io.File
import ly.anoma.hex.speech.Spoken
import ly.anoma.hex.typing.KeyGrid
import ly.anoma.hex.typing.KeyPoint
import ly.anoma.hex.typing.KeyRect
import ly.anoma.hex.typing.PersonalLanguageModel
import ly.anoma.hex.typing.PersonalWords
import ly.anoma.hex.typing.SpatialDecoder
import ly.anoma.hex.typing.Suggestion
import ly.anoma.hex.typing.TypingModel
import ly.anoma.hex.typing.TypingPreferences
import ly.anoma.hex.typing.TypingWord
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 0 before/after metrics: deterministic, no device, written to build/phase0-metrics.json.
 * Each metric is a high-level behaviour (1 = present, 0 = absent) or a measured number so the same
 * test can be run before and after the Phase 0 changes and compared. */
class Phase0MetricsTest {
    private val dayMs = 86_400_000L
    private val esModel by lazy { TypingModel.file(File("src/main/assets/typing/es.hextm"), "es") }
    private val grid by lazy { esGrid() }

    private fun esGrid(): KeyGrid {
        val rows = listOf("qwertyuiop", "asdfghjklñ", "zxcvbnm")
        val pitch = 39.5
        val capWidth = pitch - 6
        val capHeight = 45.0
        val centres = LinkedHashMap<Char, KeyPoint>()
        val caps = ArrayList<KeyRect>(); val cells = ArrayList<KeyRect>(); val row = ArrayList<Int>()
        for ((r, letters) in rows.withIndex()) for ((i, c) in letters.withIndex()) {
            val x = 201 + (i - (letters.length - 1) / 2.0) * pitch
            val y = 66.5 + 56 * r
            centres[c] = KeyPoint(x, y)
            caps.add(KeyRect(x - capWidth / 2, y - capHeight / 2, x + capWidth / 2, y + capHeight / 2))
            cells.add(KeyRect(x - pitch / 2, y - 28, x + pitch / 2, y + 28))
            row.add(r)
        }
        val plane = ly.anoma.hex.typing.TouchPlane("metrics", centres.keys.toCharArray(), caps.toTypedArray(),
            cells.toTypedArray(), row.toIntArray(), pitch, 56.0)
        return KeyGrid(centres, pitch, 56.0, KeyRect(64.76, 212.0, 303.1, 257.0), plane)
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
        override fun commit(value: String): Boolean {
            val lo = if (composingStart >= 0) composingStart else minOf(cursorStart, cursorEnd)
            val hi = if (composingStart >= 0) composingEnd else maxOf(cursorStart, cursorEnd)
            text.replace(lo, hi, value)
            cursorStart = lo + value.length; cursorEnd = cursorStart
            composingStart = -1; composingEnd = -1
            return true
        }
        override fun compose(value: String): Boolean {
            val lo = if (composingStart >= 0) composingStart else minOf(cursorStart, cursorEnd)
            val hi = if (composingStart >= 0) composingEnd else maxOf(cursorStart, cursorEnd)
            text.replace(lo, hi, value)
            composingStart = lo; composingEnd = lo + value.length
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

    private class Harness(
        val editor: Editor,
        val engine: KeyboardEngine,
    ) {
        fun tapWord(word: String, grid: KeyGrid) {
            for (c in word) {
                val p = grid.centres.getValue(c)
                engine.letter(c.toString(), p.x, p.y, grid)
            }
        }
        fun tapSpace() = engine.space()
    }

    private fun harness(
        phrases: PersonalLanguageModel? = null,
        prefs: TypingPreferences = TypingPreferences(MemoryPrefs()),
        onBlock: (String, String) -> Unit = { _, _ -> },
        readPersonal: ((TypingModel) -> PersonalWords)? = null,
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
            personalLanguage = { phrases },
            userBlocked = { _, _ -> false },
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
        return Harness(editor, engine)
    }

    private fun completionFor(model: PersonalLanguageModel, token: String): String? {
        val w = TypingWord(SpatialDecoder(esModel), spatial = true).apply { personalLanguage = model }
        for (c in token) {
            val p = grid.centres.getValue(c)
            w.letter(c.toString(), p.x, p.y, grid)
        }
        return w.strip(autocorrect = false, nearWords = false, useNeural = false)
            .firstOrNull { it.kind == Suggestion.Kind.Word }?.text
    }

    @Test fun measurePhase0() {
        val m = LinkedHashMap<String, String>()
        fun num(k: String, v: Number) { m[k] = String.format(java.util.Locale.ROOT, "%.6f", v.toDouble()) }
        fun flag(k: String, v: Boolean) { m[k] = if (v) "1" else "0" }

        // Sanity: the chosen OOV word is really absent from the static model.
        assertTrue(!esModel.known("zorbex") && esModel.index("zorbex") < 0)

        // 1. Commit coverage.
        run {
            val phrases = PersonalLanguageModel { 100L * dayMs }
            val h = harness(phrases)
            h.tapWord("hola", grid); h.engine.type(",")
            flag("commit.markRecorded", phrases.personalBonus("es", "hola", null) > 0.0)
        }
        run {
            val phrases = PersonalLanguageModel { 100L * dayMs }
            val h = harness(phrases)
            h.tapWord("mundo", grid); h.engine.enter()
            flag("commit.enterRecorded", phrases.personalBonus("es", "mundo", null) > 0.0)
        }
        run {
            val phrases = PersonalLanguageModel { 100L * dayMs }
            val h = harness(phrases)
            for (c in "casa") assertTrue(h.engine.hardwareLetter(c.toString()))
            h.engine.hardwareFinish()
            flag("commit.hardwareRecorded", phrases.personalBonus("es", "casa", null) > 0.0)
        }
        run {
            val phrases = PersonalLanguageModel { 100L * dayMs }
            val h = harness(phrases, readPersonal = { PersonalWords(esModel, emptyList(), mapOf("xq" to "porque")) })
            // Let the background personal read finish (inline executor by default in the engine).
            h.tapWord("xq", grid); h.tapSpace()
            flag("commit.shortcutRecorded", phrases.personalBonus("es", "porque", null) > 0.0)
        }

        // 2. Autocorrect output is not evidence; correction still happened.
        run {
            val phrases = PersonalLanguageModel { 100L * dayMs }
            val h = harness(phrases)
            h.tapWord("qeu", grid); h.tapSpace()
            val corrected = h.editor.text.toString().trim() == "que"
            flag("autocorrect.didCorrect", corrected)
            flag("autocorrect.outputRecorded", phrases.personalBonus("es", "que", null) > 0.0)
        }

        // 3. Swipe bookkeeping.
        run {
            val phrases = PersonalLanguageModel { 100L * dayMs }
            val h = harness(phrases)
            h.engine.beginSwipe()
            h.engine.endSwipe(listOf("casa", "cosa"))
            h.engine.pickSuggestion("cosa")
            flag("swipe.altOldCleared", phrases.personalBonus("es", "casa", null) == 0.0)
            flag("swipe.altNewRecorded", phrases.personalBonus("es", "cosa", null) > 0.0)
        }
        run {
            val phrases = PersonalLanguageModel { 100L * dayMs }
            val h = harness(phrases)
            h.engine.beginSwipe()
            h.engine.endSwipe(listOf("casa", "cosa"))
            h.engine.delete()
            flag("swipe.deleteUnrecorded", phrases.personalBonus("es", "casa", null) == 0.0)
        }

        // 4. Decay.
        run {
            var day = 100L
            val model = PersonalLanguageModel { day * dayMs }
            repeat(6) { model.record("es", "hola", "mundo") }
            day = 160
            model.record("es", "hola", "mundo")
            num("decay.revivedBonus", model.personalBonus("es", "mundo", "hola"))
        }
        run {
            var day = 100L
            val model = PersonalLanguageModel { day * dayMs }
            repeat(2) { model.record("es", "te", "preocupes", beforePrevious = "no") }
            day = 250
            repeat(5) { model.record("es", "te", "llamo") }
            val top = model.nextWords("es", "te", 3, beforePrevious = "no").firstOrNull().orEmpty()
            m["decay.staleTrigramTop"] = top
            flag("decay.staleTrigramWins", top == "preocupes")
        }

        // 5. Learned lexicon: after three mid-sentence commits of an OOV word.
        run {
            val model = PersonalLanguageModel { 100L * dayMs }
            repeat(3) { model.record("es", "uso", "Zorbex", sentenceStart = false) }
            val w = TypingWord(SpatialDecoder(esModel), spatial = true).apply { personalLanguage = model }
            flag("learned.oovKnownAfter3", w.knows("Zorbex"))
            m["learned.oovCompletion"] = completionFor(model, "zorb").orEmpty()
            flag("learned.oovCasingPreserved", completionFor(model, "zorb") == "Zorbex")
            // Only one commit is not enough evidence.
            val once = PersonalLanguageModel { 100L * dayMs }.apply { record("es", "uso", "Zorbex", sentenceStart = false) }
            val w1 = TypingWord(SpatialDecoder(esModel), spatial = true).apply { personalLanguage = once }
            flag("learned.oneCommitNotKnown", !w1.knows("Zorbex"))
        }

        // 6. Privacy/blocking.
        run {
            val prefs = TypingPreferences(MemoryPrefs()).apply { incognito = true; learnPhrases = true }
            val phrases = PersonalLanguageModel { 100L * dayMs }.apply { repeat(2) { record("es", "hola", "mundo") } }
            var writes = 0
            val h = harness(phrases, prefs, onBlock = { _, _ -> writes++ })
            h.engine.blockSuggestion("mundo")
            flag("block.incognitoWrote", writes > 0)
            flag("block.incognitoErasedPhrase", phrases.personalBonus("es", "mundo", "hola") == 0.0)
        }

        // 7. Serialized size at a fixed small history.
        run {
            val model = PersonalLanguageModel { 100L * dayMs }
            val words = listOf("hola", "mundo", "casa", "cosa", "tiempo", "gente", "noche", "agua")
            repeat(50) { i ->
                model.record("es", words[i % words.size], words[(i * 3 + 1) % words.size], beforePrevious = words[(i * 5 + 2) % words.size], sentenceStart = i % 9 == 0)
            }
            m["store.serializedBytes"] = model.serialize().toByteArray().size.toString()
        }

        // 8. Latency microbenchmark (warm JIT, median-ish over fixed loops).
        run {
            val model = PersonalLanguageModel { 100L * dayMs }
            val words = listOf("hola", "mundo", "casa", "cosa", "tiempo", "gente", "noche", "agua", "trabajo", "vida")
            for (i in 0 until 400) {
                model.record("es", words[i % words.size], words[(i * 3 + 1) % words.size], beforePrevious = words[(i * 5 + 2) % words.size], sentenceStart = i % 11 == 0)
            }
            fun timeUs(reps: Int, block: () -> Unit): Double {
                repeat(200) { block() }
                val t0 = System.nanoTime()
                repeat(reps) { block() }
                return (System.nanoTime() - t0) / 1000.0 / reps
            }
            num("lat.recordUs", timeUs(2000) { model.record("es", "hola", "mundo", beforePrevious = "casa") })
            num("lat.nextWordsUs", timeUs(2000) { model.nextWords("es", "hola", 3, "casa") })
            num("lat.personalBonusUs", timeUs(10000) { model.personalBonus("es", "mundo", "hola", "casa") })
            num("lat.completionsUs", timeUs(1000) { model.completions("es", "mun", "hola", 2, "casa") })
            num("lat.serializeMs", timeUs(10) { model.serialize() } / 1000.0)
        }

        // Write the report.
        val dir = File("build").apply { mkdirs() }
        File(dir, "phase0-metrics.json").writeText(
            "{\n" + m.entries.joinToString(",\n") { (k, v) ->
                val value = if (v.toDoubleOrNull() != null) v else "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
                "  \"$k\": $value"
            } + "\n}\n"
        )
        for ((k, v) in m) println("PHASE0_METRIC $k=$v")
    }
}
