package ly.anoma.hex.typing

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Spanish lexicon: names, everyday verb forms, enclitics and brand spellings. B1 puts the
 * names and forms in es.hextm; the sidecars still supply spellings and the retired accents. */
class SpanishLexiconTest {
    private val model by lazy { TypingModel.file(File("src/main/assets/typing/es.hextm"), "es") }

    @Test fun namesAreKnownAndCapitalised() {
        for (name in listOf("madrid", "barcelona", "españa", "méxico", "colombia", "venezuela",
                            "bolivia", "uruguay", "sevilla", "bilbao", "zaragoza", "tomás",
                            "pablo", "alberto", "mario", "emilio", "abel", "elvira",
                            "álvarez", "óscar", "ábalos", "álex", "álvaro", "ángela", "ávila",
                            "íñigo", "illa", "nara", "vladímir", "aarón")) {
            assertTrue("$name is not in the model", model.index(name) >= 0)
            assertTrue("$name has no capital", (model.capitals?.percent(name) ?: -1) >= 95)
        }
        // Country/common readings are listed but deliberately not auto-capitalised.
        for (name in listOf("irán", "ángel", "ángeles")) {
            assertTrue("$name is not in the model", model.index(name) >= 0)
            assertEquals("$name should be held at 94", 94, model.capitals?.percent(name))
        }
        for (name in listOf("alajuelense", "bombonera")) {
            assertTrue("$name is not a listed word", model.validLiteral(name))
            assertEquals("$name should be held at 94", 94, model.capitals?.percent(name))
        }
        assertEquals(200_000, model.size)
    }

    @Test fun retiredAccentsLeaveTheModelAndStayListed() {
        for (word in listOf("sólo", "éste", "ésta", "ésto", "éstos", "éstas",
                            "aquél", "aquélla", "aquéllo", "aquéllos", "aquéllas", "vé", "ó")) {
            assertTrue("$word is still a model word", model.index(word) < 0)
            assertTrue("$word is not a listed word", model.validLiteral(word))
        }
    }

    @Test fun plainNamesDoNotShadowAccentedModelWords() {
        for (name in listOf("darias", "conte", "mori", "rei", "dean", "dragon", "guardian", "mali",
                            "falcon", "inter", "alex", "vladimir", "aaron", "jose", "lopez",
                            "america", "ortíz", "ruíz", "várela")) {
            assertTrue("$name should not be a capitals name", (model.capitals?.percent(name) ?: -1) < 0)
        }
        assertTrue("the accented name is in the model", model.index("álex") >= 0)
        assertTrue("the accented name is in the model", model.index("vladímir") >= 0)
        assertTrue("the accented name is in the model", model.index("aarón") >= 0)
        assertTrue("asad must stay below auto-capitalisation", (model.capitals?.percent("asad") ?: 0) < 95)
    }

    @Test fun everydayFormsAndEncliticsAreValid() {
        for (word in listOf("vámonos", "mándaselo", "devuélvemelo", "llévatelo", "tráemelo",
                            "sírvetelo", "apúntalo", "recuérdamelo", "sentaos", "callaos",
                            "soluciono", "solucionas", "actualizo", "actualizas", "actualicé",
                            "ratoncito", "gatito", "cafecito", "finde", "teletrabajar",
                            "aparcando", "pienso", "empiezo", "siento", "envío", "estos")) {
            assertTrue("$word is not a listed word", model.index(word) >= 0 || model.validLiteral(word))
        }
        // The archaic accents never became validity words, and the old model's false friends stay out.
        for (word in listOf("fué", "vió", "dió")) assertFalse(word, model.validLiteral(word))
    }

    @Test fun englishFunctionWordsAreNotListed() {
        for (word in listOf("the", "and", "of", "for", "with", "not", "but", "from", "that", "this",
                            "friday", "monday", "january", "christmas", "about", "after", "before",
                            "into", "over", "will", "had", "is", "are", "be", "can", "more", "too")) {
            assertFalse(word, model.validLiteral(word))
        }
        // The mixed-language held-out has "at"; it is the documented exception.
        assertTrue(model.validLiteral("at"))
    }

    @Test fun brandsCarryTheirSpelling() {
        assertEquals("WhatsApp", model.spellings?.of("whatsapp"))
        assertEquals("ChatGPT", model.spellings?.of("chatgpt"))
        assertEquals("MercadoLibre", model.spellings?.of("mercadolibre"))
        assertEquals("YouTube", model.spellings?.of("youtube"))
        assertEquals("NVIDIA", model.spellings?.of("nvidia"))
        assertEquals("Renfe", model.spellings?.of("renfe"))
        assertEquals("DNI", model.spellings?.of("dni"))
        // Every spelling line points at a word the keyboard can type.
        for (line in File("src/main/assets/typing/es.spellings").readLines()) {
            if (line.isEmpty() || line.startsWith("#")) continue
            val word = line.substringBefore('\t')
            assertTrue("$word is not known", model.index(word) >= 0 || model.known(word))
        }
    }
}
