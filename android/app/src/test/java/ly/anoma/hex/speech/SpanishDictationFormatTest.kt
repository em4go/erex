package ly.anoma.hex.speech

import ly.anoma.hex.keyboard.insertion
import ly.anoma.hex.speech.SpokenCleanup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fase 0 (2026-12 swarm, agent 10, B5): the Spanish examples that used to live only in the keyboard smoke
 * checks and direct SpokenCleanup asserts, now run end-to-end through [SpokenText.format] — the text the
 * person actually receives, after cleanup, style and punctuation. Expectations are the ones already
 * verified in InsertionTest / SpokenCleanup's Spanish cases. */
class SpanishDictationFormatTest {
    private fun format(text: String, style: Style = Style.Polished, clean: Boolean = false) =
        SpokenText.format(text, SpeechOptions(style, DictationLanguage.Spanish, clean, false,
            formatLists = true, spokenPunctuation = true))

    @Test fun spanishListsAndSpokenPunctuation() {
        assertEquals("Mi lista de compras.\n1. Huevos.\n2. Leche.\n3. Pan.",
            format("Mi lista de compras. Primero, huevos, segundo, leche, tercero, pan."))
        assertEquals("Llego mañana. Nos vemos.", format("Llego mañana, punto nos vemos"))
    }

    @Test fun spanishHesitationsComeOut() {
        assertEquals("Creo que sí, pero no estoy seguro.",
            format("Mmm, creo que sí, eh, pero no estoy seguro."))
        assertEquals("¿Qué tal? Padre e hijo.", format("Eh, ¿qué tal? Padre e hijo."))
    }

    @Test fun spanishCleanUpRepairsItself() {
        assertEquals("¿El miércoles?", format("¿El martes, perdón, el miércoles?", clean = true))
        assertEquals("Te digo que no puedo ir.", format("Te digo que no puedo ir.", clean = true))
    }

    @Test fun cleanupKeepsLineBreaksAndEmailsAcceptPlusTags() {
        assertEquals("Uno\ndos", SpokenCleanup.clean("Uno\ndos, mmm", "es"))
        assertEquals("Escribe a juan+tag@gmail.com.", format("Escribe a juan+tag arroba gmail punto com"))
        assertTrue("\n" in format("Hola\n. mundo"))
        assertEquals("Qué hora es?", insertion("Qué hora es?", '¿', null))
        assertEquals("hola", insertion("hola", null, '…'))
    }

    @Test fun spokenPunctuationCommandsAndQuestionMarksSurvive() {
        assertEquals("Escribí hola: mundo.", format("Escribí hola dos puntos mundo"))
        assertEquals("¿Qué tal?, luego.", format("¿Qué tal? coma luego"))
        assertEquals("Quedamos a las 3:15.", format("Quedamos a las tres y cuarto"))
        assertEquals("Oye, ¿dónde vas?", format("Oye, dónde vas?"))
    }

    @Test fun spanishNumbersBecomeDigits() {
        assertEquals("Tengo 25 años.", format("Tengo veinticinco años"))
        assertEquals("El resultado es 3,5.", format("El resultado es tres coma cinco"))
        assertEquals("Cuesta 15,40 €.", format("Cuesta quince euros con cuarenta"))
        assertEquals("Solo el 20% vino.", format("Solo el veinte por ciento vino"))
        assertEquals("Hay 3 perros.", format("Hay tres perros"))
        assertEquals("Fue en 2026.", format("Fue en dos mil veintiséis"))
        assertEquals("El tren cuesta 15.000 €.", format("El tren cuesta quince mil euros"))
    }

    @Test fun spanishTimesAndDatesBecomeDigits() {
        assertEquals("Quedamos a las 3:30.", format("Quedamos a las tres y media"))
        assertEquals("Quedamos a las 2:45.", format("Quedamos a las tres menos cuarto"))
        assertEquals("Quedamos a las 3:30.", format("Quedamos a las tres dos puntos treinta"))
        assertEquals("Es el 1 de mayo.", format("Es el primero de mayo"))
    }

    @Test fun smallSpanishNumbersStayWordsWhenSingular() {
        assertEquals("Tengo uno nuevo.", format("Tengo uno nuevo"))
        assertEquals("Es una casa.", format("Es una casa"))
        assertEquals("Marca el 555.", format("Marca el cinco cinco cinco"))
    }

    @Test fun unopenedSpanishQuestionsGetTheirMarksBack() {
        assertEquals("¿Qué hora es?", format("Que hora es?", Style.Polished))
        assertEquals("¿Dónde vives?", format("Donde vives?", Style.Polished))
        assertEquals("¡Que tengas buen día!", format("Que tengas buen día!", Style.Polished))
        assertEquals("¿Qué tal?", format("¿Qué tal?", Style.Polished))
    }

    @Test fun newSpanishSpokenPunctuation() {
        assertEquals("[nota importante]", format("Abre corchetes nota importante cierra corchetes"))
        assertEquals("Ejemplo/ruta.", format("Ejemplo barra ruta"))
        assertEquals("Te escribo mañana. Pasado mañana quedamos.",
            format("Te escribo mañana punto pasado mañana quedamos"))
    }

    @Test fun spanishEmailsSpokenInWordsJoinUp() {
        assertEquals("Escribe a juan@gmail.com.", format("Escribe a juan arroba gmail punto com"))
        assertEquals("El correo es juan.garcia@gmail.com.",
            format("El correo es juan punto garcia arroba gmail punto com"))
        // An address the model already wrote joined stays exactly as it is.
        assertEquals("Mi correo es juan@gmail.com.", format("Mi correo es juan@gmail.com"))
        // A lone "arroba" without a domain is not an address: symbols leaves it alone.
        assertEquals("la arroba del teclado", SpokenCleanup.symbols("la arroba del teclado", "es"))
    }

    @Test fun spanishCountsStayWordsInSpanish() {
        // SpokenCleanup.counts is English-only by design (InsertionTest pins the Spanish passthrough):
        // recorded here so a future Spanish numbers module flips this test deliberately, not by accident.
        assertEquals("Prueba uno, dos, tres", format("Prueba uno, dos, tres", Style.Verbatim, clean = true))
    }
}
