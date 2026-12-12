package ly.anoma.hex.speech

import org.junit.Assert.assertEquals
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

    @Test fun spanishCountsStayWordsInSpanish() {
        // SpokenCleanup.counts is English-only by design (InsertionTest pins the Spanish passthrough):
        // recorded here so a future Spanish numbers module flips this test deliberately, not by accident.
        assertEquals("Prueba uno, dos, tres", format("Prueba uno, dos, tres", Style.Verbatim, clean = true))
    }
}
