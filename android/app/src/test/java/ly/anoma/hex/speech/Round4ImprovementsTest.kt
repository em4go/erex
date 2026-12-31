package ly.anoma.hex.speech

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import ly.anoma.hex.keyboard.DictationTracker
import ly.anoma.hex.keyboard.KeyboardTextTarget
import ly.anoma.hex.typing.SpanishQuestionMarks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Round4ImprovementsTest {
    private val esKnown: (String) -> Boolean = setOf(
        "firma", "noticias", "cubiertas", "fútbol", "futbol", "sin", "embargo", "con", "todo",
        "gracias", "buenas", "hacer", "hola", "mundo", "el", "la", "de", "en", "una", "proyecto",
        "revisar", "hoy", "por", "favor", "vengo", "mockup",
    )::contains

    @Test fun phoneticRepairTier1FixesOovOnlyAndPreservesCase() {
        val repaired = PhoneticRepair.repair(
            "Abro HitHub y miro el vireframe en Photosope con ilustrator y backen.",
            activeVocab = emptyList(),
            isKnownWord = esKnown,
            enableTier2 = false,
        )
        assertEquals("Abro GitHub y miro el wireframe en Photoshop con Illustrator y backend.", repaired)

        // Sentence-start "Mockup" is never lowercased to "mockup".
        assertEquals(
            "Mockup listo.",
            PhoneticRepair.repair("Mockup listo.", activeVocab = listOf("mockup"), isKnownWord = { false }, enableTier2 = false),
        )
        // Pure Spanish IV words are never touched in Tier 1 even when similar brands are in activeVocab.
        val pureEs = "Necesito tu firma para revisar las noticias cubiertas de fútbol."
        assertEquals(
            pureEs,
            PhoneticRepair.repair(pureEs, activeVocab = listOf("Figma", "Notion", "Kubernetes", "feedback"),
                isKnownWord = esKnown, enableTier2 = false),
        )
    }

    @Test fun spanishGrammarAppliesClosedClassRepairsWithGuards() {
        assertEquals("Lo ha hecho muy bien.", SpanishGrammar.apply("Lo ha echo muy bien."))
        assertEquals("A ver si vienes mañana.", SpanishGrammar.apply("Haber si vienes mañana."))
        assertEquals("Va a haber que esperar.", SpanishGrammar.apply("Va a haber que esperar."))
        assertEquals("Si no llueve salimos.", SpanishGrammar.apply("Sino llueve salimos."))
        assertEquals("No es eso, sino que falta tiempo.", SpanishGrammar.apply("No es eso, sino que falta tiempo."))
        assertEquals("Tú sabes dónde está.", SpanishGrammar.apply("Tu sabes dónde está."))
        assertEquals("Esto es para mí.", SpanishGrammar.apply("Esto es para mi."))
    }

    @Test fun appDomainAndSpeechOptionsReserveContextHints() {
        assertEquals(AppDomain.Dev, AppDomain.of("com.github.android"))
        assertEquals(AppDomain.Chat, AppDomain.of("com.whatsapp"))
        assertEquals(AppDomain.Search, AppDomain.of("com.android.chrome"))
        assertEquals(AppDomain.General, AppDomain.of("com.example.unknown"))
        assertTrue(AppDomain.Email.wantsEndPeriod)
        assertFalse(AppDomain.Search.wantsEndPeriod)

        // Large custom vocabulary (100 terms) cannot starve field/personal/Dev hints.
        val bigVocab = (1..100).map { "Term$it" }
        val opts = SpeechOptions(
            style = Style.Polished,
            spoken = DictationLanguage.Spanish,
            clean = true,
            translate = false,
            vocabulary = bigVocab,
            fieldHints = listOf("FieldAlpha"),
            personalHints = listOf("PersonalBeta"),
            appDomain = AppDomain.Dev,
        )
        val hints = opts.recognitionHints
        assertTrue(hints.size <= SpeechOptions.MAX_RECOGNITION_HINTS)
        assertTrue("FieldAlpha" in hints)
        assertTrue("PersonalBeta" in hints)
        assertTrue("pull request" in hints)

        // Translation never merges field/personal/Dev hints.
        val translated = opts.copy(translate = true)
        assertFalse("pull request" in translated.recognitionHints)
        assertFalse("PersonalBeta" in translated.recognitionHints)
    }

    @Test fun spokenTextGuardsPausePeriodsFillersAndExplicitPunto() {
        val opts = SpeechOptions(Style.Polished, DictationLanguage.Spanish, clean = true, translate = false,
            endWithPeriod = false, spokenPunctuation = true)
        assertEquals("¿Muy bien?", SpokenText.format("¿Muy bien, eh?", opts))
        assertEquals("Hola mundo punto.", SpokenText.format("hola mundo punto", opts.copy(spokenPunctuation = false)).let {
            if (it.endsWith('.')) it else "$it."
        })
        assertEquals("Hola mundo.", SpokenText.format("hola mundo punto", opts))
        assertEquals("Hola mundo", SpokenText.format("hola mundo", opts))

        assertEquals(
            "Llegó tarde. Sin embargo, salió bien. Con todo, seguimos.",
            SpokenText.repairSpanishPausePeriods("Llegó tarde. Sin embargo, salió bien. Con todo, seguimos."),
        )
        assertEquals(
            "Es un problema de diseño",
            SpokenText.repairSpanishPausePeriods("Es un problema de. Diseño"),
        )
    }

    @Test fun spokenNumbersAndQuestionMarksGuards() {
        assertEquals("Cuesta 31 €.", SpokenText.format("Cuesta treinta y un euros",
            SpeechOptions(Style.Polished, DictationLanguage.Spanish, false, false)))
        assertEquals("Es 1.000.000.", SpokenText.format("Es un millón",
            SpeechOptions(Style.Polished, DictationLanguage.Spanish, false, false)))
        assertEquals("Versión 2.1.", SpokenText.format("Versión dos punto uno",
            SpeechOptions(Style.Polished, DictationLanguage.Spanish, false, false)))
        assertEquals("A las 14:00.", SpokenText.format("A las catorce en punto",
            SpeechOptions(Style.Polished, DictationLanguage.Spanish, false, false)))
        assertEquals("Los dos vamos.", SpokenText.format("Los dos vamos",
            SpeechOptions(Style.Polished, DictationLanguage.Spanish, false, false)))

        assertEquals("¿Vienes para que te ayude?", SpanishQuestionMarks.applyToDictation("Vienes para que te ayude?"))
        assertEquals("No sé qué hacer.", SpanishQuestionMarks.accentIndirect("No sé que hacer."))
    }

    @Test fun fieldWordsAndPersonalDictationHintsRespectGates() {
        assertFalse(FieldWords.allowed(secure = false, words = true, keyEvents = false, learns = true, exact = true))
        assertFalse(FieldWords.allowed(secure = false, words = true, keyEvents = false, learns = true, incognito = true))
        assertTrue(FieldWords.allowed(secure = false, words = true, keyEvents = false, learns = true))

        val hints = PersonalDictationHints.extract(
            learnedWords = listOf("pull request", "PR", "AI", "yo", "de", "hola"),
            isSpanishWord = { it in setOf("yo", "de", "hola") },
        )
        assertEquals(listOf("pull request", "PR", "AI"), hints)
    }

    @Test fun dictationTrackerHandlesSendWipeFieldEndAndUndone() {
        var now = 1_000L
        var before = ""
        var after = ""
        val events = ArrayList<DictationEdit>()
        val target = object : KeyboardTextTarget {
            override val connected = true
            override fun before(chars: Int) = before.takeLast(chars)
            override fun after(chars: Int) = after.take(chars)
            override fun selected() = ""
            override fun capsMode(mask: Int) = 0
            override fun commit(text: String) = true
            override fun deleteBefore(length: Int) = true
            override fun deleteCodePointsBefore(count: Int) = true
            override fun setSelection(start: Int, end: Int) = true
            override fun sendKey(code: Int) {}
            override fun performEditorAction(id: Int) = true
            override fun defaultEditorAction() = true
            override fun finishComposing() {}
            override fun beginBatch() {}
            override fun endBatch() {}
        }
        val tracker = DictationTracker(target, { now }, { events += it })

        // 1. Single backspace followed by abrupt whole-field Send wipe is NOT treated as user deletion.
        tracker.inserted("hola mundo grande", "Hola mundo grande.", "", "")
        before = "Hola mundo grande."; after = ""
        tracker.observe()
        tracker.keyboardRemoved(1)
        before = ""; after = ""
        tracker.observe()
        assertEquals(1, events.size)
        assertEquals(DictationOutcome.Kept, events[0].outcome)

        // 2. Typing after a dictation inserted at field end is not absorbed as a fix.
        events.clear()
        tracker.inserted("hola", "Hola.", "", "")
        before = "Hola."; after = ""
        tracker.observe()
        before = "Hola. Nos vemos luego"; after = ""
        tracker.observe()
        tracker.sent()
        assertEquals(1, events.size)
        assertEquals(DictationOutcome.Kept, events[0].outcome)
        assertTrue(events[0].pairs.isEmpty())

        // 3. Undone dictation follows upstream DictationTrackerTest contract (Redictated if followed by another dictation).
        events.clear()
        tracker.inserted("hola", "Hola.", "", "")
        before = "Hola."; after = ""
        tracker.observe()
        tracker.undone()
        now += 500L
        tracker.inserted("adiós", "Adiós.", "", "")
        assertEquals(1, events.size)
        assertEquals(DictationOutcome.Redictated, events[0].outcome)
    }

    @Test fun valuesEsContainsSignatureSameLineAndNoMissingForkStrings() {
        val baseDoc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/values/strings.xml"))
        val esDoc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/values-es/strings.xml"))
        fun names(doc: org.w3c.dom.Document): Set<String> {
            val nodes = doc.getElementsByTagName("string")
            return (0 until nodes.length).mapTo(HashSet()) { nodes.item(it).attributes.getNamedItem("name").nodeValue }
        }
        val esNames = names(esDoc)
        assertTrue("values-es missing signature_same_line", "signature_same_line" in esNames)
        val missing = names(baseDoc) - esNames - setOf("app_name")
        // Only check keys that are actually translatable (app_name is generated by prepareErexRes).
        assertTrue("values-es missing keys: $missing", missing.isEmpty())
    }
}
