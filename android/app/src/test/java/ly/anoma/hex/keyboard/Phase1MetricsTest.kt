package ly.anoma.hex.keyboard

import android.content.SharedPreferences
import android.text.InputType
import android.view.inputmethod.EditorInfo
import java.io.File
import ly.anoma.hex.speech.Spoken
import ly.anoma.hex.typing.KeyGrid
import ly.anoma.hex.typing.KeyPoint
import ly.anoma.hex.typing.NeuralLanguageModel
import ly.anoma.hex.typing.PersonalLanguageModel
import ly.anoma.hex.typing.PersonalLanguageSnapshot
import ly.anoma.hex.typing.SpatialDecoder
import ly.anoma.hex.typing.Suggestion
import ly.anoma.hex.typing.TypingModel
import ly.anoma.hex.typing.TypingPreferences
import ly.anoma.hex.typing.TypingWord
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 1 before/after metrics, using only APIs that exist both before and after Phase 1. */
class Phase1MetricsTest {
    private val dayMs = 86_400_000L
    private val esModel by lazy { TypingModel.file(File("src/main/assets/typing/es.hextm"), "es") }
    private val enModel by lazy { TypingModel.file(File("src/main/assets/typing/en.hextm"), "en") }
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
        val plane = ly.anoma.hex.typing.TouchPlane("phase1", centres.keys.toCharArray(), caps.toTypedArray(),
            cells.toTypedArray(), row.toIntArray(), pitch, 56.0)
        return KeyGrid(centres, pitch, 56.0, ly.anoma.hex.typing.KeyRect(64.76, 212.0, 303.1, 257.0), plane)
    }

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

    private class Editor : KeyboardTextTarget {
        val text = StringBuilder()
        var cursor = 0
        override val connected = true
        override fun before(length: Int) = text.substring(0, cursor).takeLast(length)
        override fun after(length: Int) = text.substring(cursor, minOf(text.length, cursor + length))
        override fun selected() = ""
        override fun capsMode(mask: Int) = 0
        override fun commit(text: String): Boolean {
            this.text.replace(cursor, cursor, text); cursor += text.length; return true
        }
        override fun deleteBefore(length: Int): Boolean {
            val lo = (cursor - length).coerceAtLeast(0); text.delete(lo, cursor); cursor = lo; return true
        }
        override fun deleteCodePointsBefore(count: Int) = deleteBefore(count)
        override fun beginBatch() {}
        override fun endBatch() {}
        override fun setSelection(start: Int, end: Int): Boolean { cursor = start; return true }
        override fun performEditorAction(id: Int) = true
        override fun defaultEditorAction() = true
        override fun sendKey(code: Int) {}
    }

    private class Harness(val editor: Editor, val engine: KeyboardEngine) {
        fun type(word: String, grid: KeyGrid) {
            for (c in word) {
                val p = grid.centres.getValue(c)
                engine.letter(c.toString(), p.x, p.y, grid)
            }
        }
    }

    private fun harness(phrases: PersonalLanguageModel, prefs: TypingPreferences? = null): Harness {
        val editor = Editor()
        val engine = KeyboardEngine(
            target = editor,
            feedback = prefs ?: TypingPreferences(MemoryPrefs()),
            layoutLanguage = { Spoken.Spanish },
            typingLanguage = { "es" },
            loadDecoder = { SpatialDecoder(esModel) },
            clock = { 1_000L },
            main = null,
            personalLanguage = { phrases },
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

    private fun typeInto(w: TypingWord, token: String, grid: KeyGrid) {
        for (c in token) {
            val p = grid.centres.getValue(c)
            w.letter(c.toString(), p.x, p.y, grid)
        }
    }

    private fun stripTexts(w: TypingWord): List<String> =
        w.strip(autocorrect = false, nearWords = false, useNeural = false).map { it.text }

    @Test fun measurePhase1() {
        val m = LinkedHashMap<String, String>()
        fun num(k: String, v: Number) { m[k] = String.format(java.util.Locale.ROOT, "%.6f", v.toDouble()) }
        fun flag(k: String, v: Boolean) { m[k] = if (v) "1" else "0" }

        // 1. Ranking: three weak personal candidates vs one neural candidate; and static parity with no profile.
        run {
            val personal = PersonalLanguageModel { 100L * dayMs }
            repeat(2) {
                personal.record("es", "la", "casa", beforePrevious = "por")
                personal.record("es", "la", "cosa", beforePrevious = "por")
                personal.record("es", "la", "vida", beforePrevious = "por")
            }
            val neural = object : NeuralLanguageModel {
                override val language = "es"
                override fun predict(contextWords: List<String>, prefix: String, limit: Int) =
                    if (prefix.isEmpty()) listOf("siesta") else emptyList()
                override fun scoreWords(contextWords: List<String>, candidates: List<String>) =
                    FloatArray(candidates.size) { Float.NaN }
            }
            val w = TypingWord(SpatialDecoder(esModel), spatial = true).apply {
                personalLanguage = personal
                neuralLanguage = neural
            }
            m["ranker.mixtureTop"] = w.predictions("Mañana por la ").joinToString(",")
            flag("ranker.neuralSurvivesWeakPersonal", "siesta" in w.predictions("Mañana por la ").take(3))
            val plain = TypingWord(SpatialDecoder(esModel), spatial = true)
            m["ranker.noProfileTop"] = plain.predictions("Mañana por la ").joinToString(",")
        }

        // 2. Skip-bigram: seen after different middle words, then a new middle word.
        run {
            val personal = PersonalLanguageModel { 100L * dayMs }
            repeat(2) {
                personal.record("es", "es", "grande", beforePrevious = "casa")
                personal.record("es", "muy", "grande", beforePrevious = "casa")
            }
            val next = personal.nextWords("es", "roja", 3, beforePrevious = "casa")
            m["skip.top"] = next.joinToString(",")
            flag("skip.predicts", "grande" in next)
        }

        // 3. Session cache: one commit is immediately usable in the same field.
        run {
            val personal = PersonalLanguageModel { 100L * dayMs }
            personal.record("es", "uso", "Zorbex", sentenceStart = false)
            val w = TypingWord(SpatialDecoder(esModel), spatial = true).apply { personalLanguage = personal }
            w.reset("uso ")
            typeInto(w, "zor", grid)
            val strip = stripTexts(w)
            flag("session.oneCommitCompletes", strip.any { it.equals("Zorbex", ignoreCase = true) })
        }

        // 4. Weighted evidence: picked suggestion and swipe weigh less than typed text.
        run {
            val picked = PersonalLanguageModel { 100L * dayMs }
            val hp = harness(picked)
            hp.type("cas", grid)
            hp.engine.pickSuggestion("casa")
            num("evidence.pickedBonus", picked.personalBonus("es", "casa", null))
            val swiped = PersonalLanguageModel { 100L * dayMs }
            val hs = harness(swiped)
            hs.engine.beginSwipe()
            hs.engine.endSwipe(listOf("casa", "cosa"))
            num("evidence.swipeBonus", swiped.personalBonus("es", "casa", null))
            val typed = PersonalLanguageModel { 100L * dayMs }
            val ht = harness(typed)
            ht.type("casa", grid)
            ht.engine.space()
            num("evidence.typedBonus", typed.personalBonus("es", "casa", null))
        }

        // 5. Rejection ledger: a first autocorrect undo leaves a soft rejection entry (hashed, no text).
        run {
            val prefsMap = MemoryPrefs()
            val prefs = TypingPreferences(prefsMap)
            val phrases = PersonalLanguageModel { 100L * dayMs }
            val h = harness(phrases, prefs)
            h.type("qeu", grid)
            h.engine.space()
            h.engine.delete()
            val ledgerKeys = prefsMap.map.keys.count { it.startsWith("rej:") }
            m["rejection.ledgerEntries"] = ledgerKeys.toString()
        }

        // 6. Bilingual completion: an English learned OOV completes on a Spanish layout in English context.
        run {
            val personal = PersonalLanguageModel { 100L * dayMs }
            repeat(3) { personal.record("en", "the", "Zorbex", sentenceStart = false) }
            val w = TypingWord(SpatialDecoder(esModel), spatial = true).apply {
                secondary = SpatialDecoder(enModel)
                personalLanguage = personal
            }
            w.reset("the ")
            typeInto(w, "zorb", grid)
            val strip = stripTexts(w)
            flag("bilingual.learnedCompletion", strip.any { it.equals("Zorbex", ignoreCase = true) })
            m["bilingual.strip"] = strip.joinToString(",")
        }

        // 7. Store fixture size (current v3 text).
        run {
            val model = PersonalLanguageModel { 100L * dayMs }
            val words = listOf("hola", "mundo", "casa", "cosa", "tiempo", "gente", "noche", "agua")
            repeat(50) { i ->
                model.record("es", words[i % words.size], words[(i * 3 + 1) % words.size],
                    beforePrevious = words[(i * 5 + 2) % words.size], sentenceStart = i % 9 == 0)
            }
            val text = model.serialize()
            m["store.textBytes"] = text.toByteArray().size.toString()
            m["store.binaryBytes"] = PersonalLanguageSnapshot.pack(text).size.toString()
            assertTrue(model.version > 0)
        }

        File("build").mkdirs()
        File("build/phase1-metrics.json").writeText(
            "{\n" + m.entries.joinToString(",\n") { (k, v) ->
                val value = if (v.toDoubleOrNull() != null) v else "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
                "  \"$k\": $value"
            } + "\n}\n"
        )
        for ((k, v) in m) println("PHASE1_METRIC $k=$v")
    }
}
