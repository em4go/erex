package ly.anoma.hex.typing

import android.content.SharedPreferences
import java.io.File
import ly.anoma.hex.keyboard.KeyboardLetters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Verifies exact behavioral parity across Wave 3 fast paths and caches. */
class Wave3PerformanceParityTest {
    private val esModel by lazy { TypingModel.file(File("src/main/assets/typing/es.hextm"), "es") }
    private val enModel by lazy { TypingModel.file(File("src/main/assets/typing/en.hextm"), "en") }

    private fun swipeGrid(language: String): KeyGrid {
        val rows = KeyboardLetters.rows(language)
        val columns = rows.maxOf { it.length }
        return KeyGrid(buildMap {
            for ((r, row) in rows.withIndex()) for ((i, c) in row.withIndex()) {
                if (c.isLetter()) put(c, KeyPoint(((columns - row.length) / 2.0 + i + 0.5) * 40.0, (r + 0.5) * 56.0))
            }
        }, 40.0, 56.0, KeyRect(64.76, 212.0, 303.1, 257.0))
    }

    private fun swipePoints(word: String, grid: KeyGrid): Triple<DoubleArray, DoubleArray, DoubleArray> {
        val pts = word.lowercase().mapNotNull { grid.centres[it] }
        val xs = DoubleArray(pts.size * 3 - 2)
        val ys = DoubleArray(xs.size)
        val ts = DoubleArray(xs.size)
        var n = 0
        for (i in pts.indices) {
            if (i == 0) {
                xs[n] = pts[i].x; ys[n] = pts[i].y; ts[n] = 0.0; n++
            } else {
                val a = pts[i - 1]; val b = pts[i]
                for (step in 1..3) {
                    xs[n] = a.x + (b.x - a.x) * step / 3.0
                    ys[n] = a.y + (b.y - a.y) * step / 3.0
                    ts[n] = ts[n - 1] + 0.03
                    n++
                }
            }
        }
        return Triple(xs, ys, ts)
    }

    private class MemoryPrefs : SharedPreferences {
        val map = HashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = HashMap(map)
        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val edits = HashMap<String, Any?>()
            override fun putString(key: String?, value: String?) = apply { if (key != null) edits[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) edits[key] = values }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) edits[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) edits[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) edits[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) edits[key] = value }
            override fun remove(key: String?) = apply { if (key != null) edits[key] = null }
            override fun clear() = apply { map.clear() }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                for ((k, v) in edits) if (v == null) map.remove(k) else map[k] = v
            }
        }
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    @Test fun typingModelCodeLookupAndRangeCompletionParity() {
        val deModel = TypingModel.file(File("src/main/assets/typing/de.hextm"), "de")
        val nbModel = TypingModel.file(File("src/main/assets/typing/nb.hextm"), "nb")
        for (c in 'a'..'z') {
            assertTrue("es code $c", esModel.code(c) > 0)
            assertTrue("en code $c", enModel.code(c) > 0)
        }
        for (c in "áéíóúñü") assertTrue("es accented $c", esModel.code(c) > 0)
        for (c in "äöß") assertTrue("de char $c", deModel.code(c) > 0)
        for (c in "æøå") assertTrue("nb char $c", nbModel.code(c) > 0)
        assertEquals(enModel.code('\''), enModel.apostrophe)
        assertEquals(0, esModel.code('0'))
        assertEquals(0, esModel.code('\u2603'))

        assertTrue(esModel.index("informacion") < 0)
        assertTrue(esModel.index("información") >= 0)
        assertTrue(esModel.index("de") >= 0)
        val comps = esModel.completions("inf", swears = false, previous = -1).map(esModel::text)
        assertEquals(3, comps.size)
        val after = esModel.completionsAfter("inf", esModel.index("de"), swears = false).map(esModel::text)
        assertTrue(after.isNotEmpty())
    }

    @Test fun frequentWordsWithBonusMatchesPersonalBonus() {
        var now = 100L * 86_400_000L
        val lm = PersonalLanguageModel { now }
        repeat(4) { lm.record("es", "los", "subagentes") }
        now += 7L * 86_400_000L
        repeat(6) { lm.record("es", "muy", "hiperrápido") }
        repeat(20) { lm.record("es", null, "siempre") }
        repeat(2) { lm.record("es", null, "pocos") }

        val words = lm.frequentWords("es")
        val withBonus = lm.frequentWordsWithBonus("es")
        assertEquals(words, withBonus.map { it.first })
        for ((word, bonus) in withBonus) {
            assertEquals("bonus mismatch for $word", lm.personalBonus("es", word, null), bonus, 1e-12)
        }
        assertFalse("pocos" in words)
    }

    @Test fun swipeDecoderCancellationAndCachedGridParity() {
        val grid = swipeGrid("es")
        val reader = SpatialDecoder(esModel).swipe.apply { prepare(false, SpatialDecoder(enModel)) }
        val (xs, ys, ts) = swipePoints("casa", grid)

        val cancelled = reader.decode(xs, ys, ts, xs.size, grid, "la", 8) { true }
        assertTrue(cancelled.candidates.isEmpty())
        assertEquals(0, cancelled.scored)

        val first = reader.decode(xs, ys, ts, xs.size, grid, "la", 8)
        val second = reader.decode(xs, ys, ts, xs.size, grid, "la", 8)
        assertEquals(first.scored, second.scored)
        assertEquals(first.candidates, second.candidates)
        assertTrue(first.candidates.any { it.text == "casa" })

        assertEquals(
            SpanishAgreement.costDelta("la", "casa", esModel),
            SpanishAgreement.costDelta("la", SpanishAgreement.determinerFeatures("la")!!, "casa", esModel),
            1e-12,
        )
    }

    @Test fun typingWordSecondaryCacheAndInvalidation() {
        val grid = swipeGrid("es")
        val enDecoder = SpatialDecoder(enModel)
        val w = TypingWord(SpatialDecoder(esModel), spatial = true).apply {
            secondary = enDecoder
            reset("")
        }
        for (c in "meet") {
            val p = grid.centres.getValue(c)
            w.letter(c.toString(), p.x, p.y, grid)
        }
        val strip1 = w.strip().map { it.text }
        val strip2 = w.strip().map { it.text }
        assertEquals(strip1, strip2)
        assertTrue("expected English completion in bilingual mode: $strip1", strip1.any { it.startsWith("meet") })

        // Turning off secondary must invalidate cached secondary decision immediately.
        w.secondary = null
        val monoStrip = w.strip().map { it.text }
        assertFalse("expected Spanish-only strip after clearing secondary: $monoStrip", "meeting" in monoStrip)

        // Restoring secondary and typing + deleting + apostrophe + explicit + reset stay consistent.
        w.secondary = enDecoder
        assertTrue(w.strip().map { it.text }.any { it.startsWith("meet") })
        w.pop()
        assertEquals("mee", w.token)
        val meeStrip = w.strip().map { it.text }
        assertTrue(meeStrip.isNotEmpty())
        w.suggestSwearWords = !w.suggestSwearWords
        w.apostrophe("'")
        assertEquals("mee'", w.token)
        w.explicit("x")
        w.reset("hola ")
        assertEquals("", w.token)
    }

    @Test fun grammarEncliticsContextEmojiAndBlockedFastPaths() {
        assertNull(SpanishGrammar.fixCurrent("hola", "yo digo ", ' ', esModel))
        assertEquals("sé", SpanishGrammar.fixCurrent("se", "yo ", ' ', esModel))
        assertEquals("mí", SpanishGrammar.fixCurrent("mi", "es para ", '.', esModel))
        assertEquals("estás", SpanishGrammar.fixCurrent("estas", "como ", '?', esModel))
        assertEquals("qué", SpanishGrammar.fixCurrent("que", "no se ", '.', esModel))
        assertEquals("té", SpanishGrammar.fixCurrent("te", "café o ", ' ', esModel))
        assertEquals("él", SpanishGrammar.revisePrevious("el", "dice", null, "llegó", startsSentence = false, esModel))
        assertEquals("e", SpanishGrammar.revisePrevious("y", "ciencia", null, "historia", startsSentence = false, esModel))
        assertEquals("está", SpanishGrammar.revisePrevious("esta", "hoy", null, "hablando", startsSentence = false, esModel))

        assertEquals("dándoselo", SpanishEnclitics.fix("dandoselo", esModel))
        assertEquals("decírmelo", SpanishEnclitics.fix("decirmelo", esModel))

        assertFalse(ContextWords.keepsTypedAccent("es", "casa"))
        assertTrue(ContextWords.keepsTypedAccent("es", "café"))
        assertFalse(ContextWords.keepsTypedAccent("fr", "café"))
        assertEquals(setOf("término", "terminó"), ContextWords.siblings("es", "termino").toSet())

        val kw = EmojiKeywords.parseMulti(
            mapOf("es" to sequenceOf("corazón\t❤️", "risa\t😂", "Hola\t👋")),
        )
        assertEquals("❤️", kw.match("corazón", "es"))
        assertEquals("❤️", kw.match("Corazon", "es"))
        assertEquals("😂", kw.match("RISA", "es"))
        assertEquals("👋", kw.match("hola", "es"))
        assertNull(kw.match("unknown", "es"))

        val blocked = BlockedWordSet()
        assertFalse(blocked.isBlocked("es", "prueba"))
        assertTrue(blocked.block("es", "  No’s  "))
        assertTrue(blocked.isBlocked("es", "no's"))
        assertFalse(blocked.isBlocked("en", "no's"))

        val prefs = MemoryPrefs()
        val tp = TypingPreferences(prefs)
        assertFalse(tp.blocked("en", "teh", "the"))
        tp.undo("en", "well", "we'll")
        assertFalse(tp.blocked("en", "well", "we'll"))
        tp.undo("en", "well", "we’ll")
        assertTrue(tp.blocked("en", "well", "we'll"))
        // Fresh instance must load persisted blocked keys lazily on first lookup.
        assertTrue(TypingPreferences(prefs).blocked("en", "well", "we'll"))
    }
}
