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
