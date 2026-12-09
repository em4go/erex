package ly.anoma.hex.typing

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactNamesTest {
    private val esModel by lazy { TypingModel.file(File("src/main/assets/typing/es.hextm"), "es") }

    @Test fun extractWordsSplitsNormalizesAndFiltersNoise() {
        val extracted = ContactNames.extractWords(
            sequenceOf(
                "Álvaro González",
                "María-José Etxebarria",
                "LUCÍA MARTÍNEZ",
                "Juan fontanero",
                "Dr. Carlos 2",
                "ICE",
                "ana@test.com",
                "Liam O'Connor",
                "álvaro", // all lowercase skipped
                "Álvaro duplicate",
            ),
        )
        assertEquals(
            listOf("Álvaro", "González", "María", "José", "Etxebarria", "Lucía", "Martínez", "Juan", "Carlos", "Liam", "O'Connor"),
            extracted,
        )

        val limited = ContactNames.extractWords(sequenceOf("Uno Dos Tres Cuatro"), limit = 2)
        assertEquals(listOf("Uno", "Dos"), limited)
    }

    @Test fun filterForModelKeepsNamesAndSurnamesWhileSkippingCommonNouns() {
        val filtered = ContactNames.filterForModel(
            esModel,
            listOf("Álvaro", "Etxebarria", "Ainhoa", "González", "Casa", "Trabajo"),
        )
        assertTrue("Álvaro" in filtered)
        assertTrue("Etxebarria" in filtered)
        assertTrue("Ainhoa" in filtered)
        assertTrue("González" in filtered)
        assertFalse("Casa" in filtered)
        assertFalse("Trabajo" in filtered)

        val personal = PersonalWords(esModel, filtered, emptyMap())
        assertTrue("Álvaro" in personal.completions("alvar"))
        assertTrue("Etxebarria" in personal.completions("etxeb"))
        assertEquals(-1, personal.index("casa"))
    }
}
