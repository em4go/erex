package ly.anoma.hex.speech

import org.junit.Assert.assertEquals
import org.junit.Test

class VocabularySpellingTest {
    @Test fun accentedTermsMatchWhenTheModelDropsTheAccent() {
        assertEquals("Vivo en México.", VocabularySpelling.apply(listOf("México"), "Vivo en Mexico."))
        assertEquals("Tomo café.", VocabularySpelling.apply(listOf("café"), "Tomo cafe."))
        assertEquals("Escribo a José.", VocabularySpelling.apply(listOf("José"), "Escribo a Jose."))
    }

    @Test fun shortHomographsAndEverydayWordsAreNotRewrittenByAccentFallback() {
        assertEquals("El coche.", VocabularySpelling.apply(listOf("él"), "El coche."))
        assertEquals("Esta casa.", VocabularySpelling.apply(listOf("está"), "Esta casa."))
        assertEquals("Sí, claro.", VocabularySpelling.apply(listOf("si"), "Sí, claro."))
    }
}
