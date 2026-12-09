package ly.anoma.hex.typing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpanishQuestionMarksTest {
    private fun apply(before: String, mark: Char): String? {
        val rw = SpanishQuestionMarks.rewrite(before, mark) ?: return null
        return before.dropLast(rw.original.length) + rw.replacement
    }

    @Test fun addsOpeningMarksAndRetroactiveInterrogativeAccents() {
        assertEquals("¿Qué hora es?", apply("Que hora es", '?'))
        assertEquals("¿Cómo estás?", apply("Como estás", '?'))
        assertEquals("¿Dónde quedamos?", apply("Donde quedamos", '?'))
        assertEquals("¿Cuándo llegas?", apply("Cuando llegas", '?'))
        assertEquals("¿Quién viene?", apply("Quien viene", '?'))
        assertEquals("¿Cuál prefieres?", apply("Cual prefieres", '?'))
        assertEquals("¿Cuánto cuesta?", apply("Cuanto cuesta", '?'))
        assertEquals("¿QUÉ PASA?", apply("QUE PASA", '?'))
        assertEquals("¡Genial!", apply("Genial", '!'))
        assertEquals("¡Qué bien!", apply("Que bien", '!'))
    }

    @Test fun handlesPrepositionPlusInterrogativeAndPorque() {
        assertEquals("¿De dónde eres?", apply("De donde eres", '?'))
        assertEquals("¿A qué hora quedamos?", apply("A que hora quedamos", '?'))
        assertEquals("¿Por qué no vienes?", apply("Por que no vienes", '?'))
        assertEquals("¿Por qué no vienes?", apply("Porque no vienes", '?'))
        assertEquals("¿Con quién vas?", apply("Con quien vas", '?'))
        assertEquals("¿Hasta cuándo te quedas?", apply("Hasta cuando te quedas", '?'))
    }

    @Test fun placesMarkAfterVocativeCommaAndRespectsSentenceStart() {
        assertEquals("Oye, ¿cómo estás?", apply("Oye, como estás", '?'))
        assertEquals("Oye, ¿por qué no vienes?", apply("Oye, por que no vienes", '?'))
        assertEquals("Oye, ¿por qué no vienes?", apply("Oye, porque no vienes", '?'))
        assertEquals("Hola, ¿vienes mañana?", apply("Hola, vienes mañana", '?'))
        assertEquals("Por cierto, ¿dónde quedamos?", apply("Por cierto, donde quedamos", '?'))
        assertEquals("Todo bien. ¿Y tú?", apply("Todo bien. Y tú", '?'))
        assertEquals("¡Sí, claro!", apply("Sí, claro", '!'))
        assertEquals("Dijo \"¿qué pasa?", apply("Dijo \"que pasa", '?'))
    }

    @Test fun preservesConjunctionQueAndComoInExclamations() {
        assertEquals("¡Que tengas buen día!", apply("Que tengas buen día", '!'))
        assertEquals("¡Que viva!", apply("Que viva", '!'))
        assertEquals("¡Que te vaya bien!", apply("Que te vaya bien", '!'))
        assertEquals("¡Como quieras!", apply("Como quieras", '!'))
    }

    @Test fun keepsCuandoAsConjunctionAndAccentsTheNominalizedQuestionWord() {
        assertEquals("¿Cuando tenga el qué?", apply("Cuando tenga el qué", '?'))
        assertEquals("¿Cuando tenga el cómo?", apply("Cuando tenga el cómo", '?'))
        assertEquals("¿Cuando llegue el momento?", apply("Cuando llegue el momento", '?'))
        assertEquals("¿Cuando pueda?", apply("Cuando pueda", '?'))
        assertEquals("¿Cuando sea mayor?", apply("Cuando sea mayor", '?'))
        assertEquals("¿Cuando haya terminado?", apply("Cuando haya terminado", '?'))
        assertEquals("¡Cuando tenga el qué!", apply("Cuando tenga el qué", '!'))
        // A direct question still accents "cuándo", and another question word can follow.
        assertEquals("¿Cuándo llega?", apply("Cuando llega", '?'))
        assertEquals("¿Cuándo es el qué?", apply("Cuando es el que", '?'))
        // The article + que is only nominalized at the end of the clause.
        assertEquals("¿El que vino?", apply("El que vino", '?'))
        assertEquals("¿El que?", apply("El que", '?'))
        // A discourse marker with its comma already typed moves the question after it.
        assertEquals("O sea, ¿de qué forma me va a ayudar?", apply("O sea, de que forma me va a ayudar", '?'))
    }

    @Test fun skipsAlreadyOpenedRepeatedMarksAndUrls() {
        assertNull(apply("¿Qué tal", '?'))
        assertNull(apply("¡Genial", '!'))
        assertNull(apply("Qué tal?", '?'))
        assertNull(apply("Genial!", '!'))
        assertNull(apply("https://example.com/search", '?'))
        assertNull(apply("user@example.com", '?'))
        assertNull(apply("12345", '?'))
        assertNull(apply("", '?'))
    }
}
