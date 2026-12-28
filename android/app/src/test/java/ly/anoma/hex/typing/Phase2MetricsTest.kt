package ly.anoma.hex.typing

import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 2 measurements: the longitudinal personalization benchmark (one synthetic user writing over
 * 20 sessions, static model vs learned profile) and the unified-words lexicon checks. Written to
 * build/phase2-metrics.json so before/after runs can be compared key by key. */
class Phase2MetricsTest {
    private val dayMs = 86_400_000L
    private val esModel by lazy { TypingModel.file(File("src/main/assets/typing/es.hextm"), "es") }

    private data class Collocation(val before: String, val previous: String, val target: String, val tail: List<String>)
    private val collocations = listOf(
        Collocation("El", "proyecto", "Zorbex", listOf("avanza", "hoy")),
        Collocation("El", "servidor", "Krintel", listOf("funciona", "bien")),
        Collocation("El", "presupuesto", "Vantor", listOf("queda", "listo")),
        Collocation("Mi", "cliente", "Plomex", listOf("llama", "siempre")),
    )
    private val prefixes = mapOf("Zorbex" to "zorb", "Krintel" to "krin", "Vantor" to "vant", "Plomex" to "plom")

    private fun session(model: PersonalLanguageModel) {
        for (c in collocations) {
            val sentence = listOf(c.before, c.previous, c.target) + c.tail
            var prev2: String? = null
            var prev: String? = null
            var start = true
            for (token in sentence) {
                model.record("es", prev, token, beforePrevious = prev2, sentenceStart = start)
                prev2 = prev
                prev = token.lowercase(Locale.ROOT)
                start = false
            }
        }
        // Each session is a new field/day: the persistent counts must stand on their own.
        model.clearSession()
    }

    private fun nextTop1(model: PersonalLanguageModel?): Double {
        var hits = 0
        for (c in collocations) {
            val w = TypingWord(SpatialDecoder(esModel), spatial = true).apply { personalLanguage = model }
            if (w.predictions("${c.before} ${c.previous} ").firstOrNull()?.equals(c.target, ignoreCase = true) == true) hits++
        }
        return hits.toDouble() / collocations.size
    }

    private fun completionTop1(model: PersonalLanguageModel?): Double {
        var hits = 0
        for (c in collocations) {
            val prefix = prefixes.getValue(c.target)
            val w = TypingWord(SpatialDecoder(esModel), spatial = true).apply { personalLanguage = model }
            w.reset("")
            w.explicit(prefix)
            val first = w.strip(autocorrect = false, nearWords = false, useNeural = false).firstOrNull()?.text
            if (first?.equals(c.target, ignoreCase = true) == true) hits++
        }
        return hits.toDouble() / collocations.size
    }

    private fun completionKeystrokesSaved(model: PersonalLanguageModel?): Double {
        var saved = 0
        for (c in collocations) {
            val prefix = prefixes.getValue(c.target)
            val w = TypingWord(SpatialDecoder(esModel), spatial = true).apply { personalLanguage = model }
            w.reset("")
            w.explicit(prefix)
            val first = w.strip(autocorrect = false, nearWords = false, useNeural = false).firstOrNull()?.text
            if (first?.equals(c.target, ignoreCase = true) == true) saved += c.target.length - prefix.length
        }
        return saved.toDouble()
    }

    @Test fun measurePhase2() {
        val m = LinkedHashMap<String, String>()
        fun num(k: String, v: Number) { m[k] = String.format(Locale.ROOT, "%.6f", v.toDouble()) }
        fun flag(k: String, v: Boolean) { m[k] = if (v) "1" else "0" }
        fun text(k: String, v: String) { m[k] = v }

        // The custom vocabulary is really outside the static model.
        for (c in collocations) {
            assertFalse(c.target + " should be OOV", esModel.known(c.target.lowercase(Locale.ROOT)))
            assertTrue(esModel.index(c.target.lowercase(Locale.ROOT)) < 0)
        }

        // Static model: no profile, the held-out custom continuations cannot be known.
        num("static.nextTop1", nextTop1(null))
        num("static.completionTop1", completionTop1(null))
        num("static.keystrokesSaved", completionKeystrokesSaved(null))

        // One user, one session a day, 20 sessions; evaluate the adaptation curve.
        var day = 100L
        val model = PersonalLanguageModel { day * dayMs }
        val checkpoints = listOf(1, 2, 3, 5, 10, 20)
        val nextCurve = ArrayList<String>()
        val completionCurve = ArrayList<String>()
        val savedCurve = ArrayList<String>()
        var serializedAt20: String? = null
        for (sessionNo in 1..20) {
            day = 100L + sessionNo
            session(model)
            if (sessionNo in checkpoints) {
                val next = nextTop1(model)
                val completion = completionTop1(model)
                val saved = completionKeystrokesSaved(model)
                nextCurve += "$sessionNo:$next"
                completionCurve += "$sessionNo:$completion"
                savedCurve += "$sessionNo:$saved"
                when (sessionNo) {
                    1 -> { num("session1.nextTop1", next); num("session1.completionTop1", completion) }
                    2 -> { num("session2.nextTop1", next); num("session2.completionTop1", completion) }
                    3 -> { num("session3.nextTop1", next); num("session3.completionTop1", completion) }
                    5 -> { num("session5.nextTop1", next); num("session5.completionTop1", completion) }
                    10 -> { num("session10.nextTop1", next); num("session10.completionTop1", completion) }
                    20 -> {
                        num("session20.nextTop1", next); num("session20.completionTop1", completion)
                        num("session20.keystrokesSaved", saved)
                        serializedAt20 = model.serialize()
                    }
                }
            }
        }
        text("curve.nextTop1", nextCurve.joinToString(","))
        text("curve.completionTop1", completionCurve.joinToString(","))
        text("curve.keystrokesSaved", savedCurve.joinToString(","))
        assertEquals(1.0, nextTop1(model), 0.0)
        assertEquals(1.0, completionTop1(model), 0.0)

        // Learned words are enumerable per language (the basis of "Your words").
        flag("learned.customWordsVisible", collocations.all { c -> model.learnedWords("es").any { it.equals(c.target, ignoreCase = true) } })
        flag("learned.otherLanguagesEmpty", model.learnedWords("en").isEmpty())

        // Forgetting one word removes its predictions and keeps the others (the single-word control).
        run {
            val restored = PersonalLanguageModel.deserialize(serializedAt20) { day * dayMs }
            restored.forget("es", "Zorbex")
            val w = TypingWord(SpatialDecoder(esModel), spatial = true).apply { personalLanguage = restored }
            val gone = w.predictions("El proyecto ").none { it.equals("Zorbex", ignoreCase = true) }
            val kept = w.predictions("El servidor ").firstOrNull()?.equals("Krintel", ignoreCase = true) == true
            flag("forget.removedTarget", gone)
            flag("forget.keepsOthers", gone && kept)
        }

        // Decay: two months (180 days) without use, the old habits fall below the visibility floor.
        day += 180
        num("decay.after180dNextTop1", nextTop1(model))
        num("decay.after180dCompletionTop1", completionTop1(model))

        // Unified lexicon core: source model, filtering, dictionary input validation, imported removal.
        run {
            val learned = listOf(LexiconWord("Zorbex", WordSource.Learned, "es"))
            val dictionary = listOf(LexiconWord("Marbella", WordSource.Dictionary, "es", shortcut = "marb"))
            val imported = listOf(LexiconWord("Krintel", WordSource.Imported))
            val blocked = listOf(LexiconWord("tonto", WordSource.Blocked, "es"))
            val groups = PersonalLexicon.groups(learned, dictionary, imported, blocked)
            m["words.sources"] = groups.count { it.entries.isNotEmpty() }.toString()
            flag("words.allSourcesKept", groups.map { it.source } == WordSource.entries.toList())
            flag("words.filterAccentInsensitive", PersonalLexicon.filter(listOf(LexiconWord("mañana", WordSource.Learned, "es")), "manana").isNotEmpty())
            flag("words.filterMatchesShortcut", PersonalLexicon.filter(dictionary, "marb").isNotEmpty())
            flag("words.hidesDictionaryWords", !PersonalLexicon.isNewWord("hola") { esModel.known(it) || esModel.index(it) >= 0 } ||
                !PersonalLexicon.isNewWord("que") { esModel.known(it) || esModel.index(it) >= 0 })
            flag("words.keepsNewWords", PersonalLexicon.isNewWord("zorbex") { esModel.known(it) || esModel.index(it) >= 0 })
            flag("words.validWord", PersonalLexicon.dictionaryProblem("Zorbex", "") == null)
            flag("words.validShortcut", PersonalLexicon.dictionaryProblem("porque", "xq") == null)
            flag("words.rejectsEmpty", PersonalLexicon.dictionaryProblem("  ", "") != null)
            flag("words.rejectsBadWord", PersonalLexicon.dictionaryProblem("z0rbex!", "") != null)
            flag("words.rejectsBadShortcut", PersonalLexicon.dictionaryProblem("porque", "x q") != null)
            flag("words.importedRemoveOne", ImportedWords.without(listOf("Zorbex", "Krintel", "Vantor"), "Krintel") == listOf("Zorbex", "Vantor"))
            val catalog = ly.anoma.hex.SettingsCatalog.entries
            flag("words.myWordsInSearch", catalog.any { it.id == "MyWords.my_words" })
            flag("words.personalDictionaryInSearch", catalog.any { it.id == "MyWords.personal_dictionary" })
        }

        File("build").mkdirs()
        File("build/phase2-metrics.json").writeText(
            "{\n" + m.entries.joinToString(",\n") { (k, v) ->
                val numeric = v.toDoubleOrNull() != null && !v.contains(':') && !v.contains(',')
                val value = if (numeric) v else "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
                "  \"$k\": $value"
            } + "\n}\n"
        )
        for ((k, v) in m) println("PHASE2_METRIC $k=$v")
    }
}
