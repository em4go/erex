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
        assertNull(apply("example.com", '?'))
        assertNull(apply("Mira example.com", '?'))
        assertNull(apply("user@example.com", '?'))
        assertNull(apply("12345", '?'))
        assertNull(apply("", '?'))
    }

    @Test fun keepsLongSentencesOpeningAtTheStart() {
        val long = "esto es una frase muy larga para probar si la apertura se coloca bien cuando hay mas de noventa y seis caracteres en total y quiero terminar pronto"
        assertEquals("¿$long?", apply(long, '?'))
        val tooLong = "a".repeat(SpanishQuestionMarks.MAX_CLAUSE + 1)
        assertNull(apply(tooLong, '?'))
    }

    @Test fun placesMarkAfterMultipleVocativesAndDiscoursePrefixes() {
        assertEquals("Oye, Juan, ¿vienes?", apply("Oye, Juan, vienes", '?'))
        assertEquals("Hola, mi querido amigo, ¿cómo estás?", apply("Hola, mi querido amigo, como estás", '?'))
        assertEquals("O sea, ¿de qué forma me va a ayudar?", apply("O sea, de que forma me va a ayudar", '?'))
        assertEquals("Si llueve, ¿qué haces?", apply("Si llueve, que haces", '?'))
        assertEquals("¿Me dijo que, cuando llegara, qué haría?", apply("Me dijo que, cuando llegara, que haría", '?'))
    }

    @Test fun doesNotSplitAfterCommonAbbreviationsOrInitials() {
        assertEquals("¿El Sr. Garcia viene?", apply("El Sr. Garcia viene", '?'))
        assertEquals("La Sra. Lopez, ¿cómo esta?", apply("La Sra. Lopez, como esta", '?'))
        assertEquals("¿J. Perez viene?", apply("J. Perez viene", '?'))
    }

    @Test fun accentsInterrogativesAndExclamativesWithinTheClause() {
        assertEquals("¿Dime qué quieres?", apply("Dime que quieres", '?'))
        assertEquals("¿Y tu qué tal?", apply("Y tu que tal", '?'))
        assertEquals("¿Sabes dónde esta?", apply("Sabes donde esta", '?'))
        assertEquals("¿De dónde eres y qué haces?", apply("De donde eres y que haces", '?'))
        assertEquals("¿No se qué hacer?", apply("No se que hacer", '?'))
        assertEquals("¿El hombre que vino?", apply("El hombre que vino", '?'))
        assertEquals("¿La casa donde vivo?", apply("La casa donde vivo", '?'))
        assertEquals("¡Mira qué bien!", apply("Mira que bien", '!'))
        assertEquals("¡Que no se te olvide!", apply("Que no se te olvide", '!'))
        assertEquals("¡Como siempre!", apply("Como siempre", '!'))
        assertEquals("¡Como te decia!", apply("Como te decia", '!'))
    }

    @Test fun dictationUsesTheSameLongContextAndMidClauseAccents() {
        val long = "esto es una frase muy larga para probar si la apertura se coloca bien cuando hay mas de noventa y seis caracteres en total y quiero terminar pronto?"
        assertEquals("¿$long", SpanishQuestionMarks.applyToDictation(long))
        assertEquals("¿Dime qué quieres?", SpanishQuestionMarks.applyToDictation("Dime que quieres?"))
        assertEquals("¿Qué tal? ¡Muy bien!", SpanishQuestionMarks.applyToDictation("Qué tal? Muy bien!"))
    }
}
