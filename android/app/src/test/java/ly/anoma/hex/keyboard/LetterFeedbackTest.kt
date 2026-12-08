package ly.anoma.hex.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LetterFeedbackTest {
    @Test fun spanishPeriodHoldsOfferInvertedPunctuationAndEllipsis() {
        val esPrimary = LetterFeedback.periodHolds("es").first()
        assertTrue("¿" in esPrimary)
        assertTrue("¡" in esPrimary)
        assertTrue("…" in esPrimary)
        assertEquals(",", esPrimary[LetterFeedback.PERIOD_DEFAULT])

        val enPrimary = LetterFeedback.periodHolds("en").first()
        assertFalse("¿" in enPrimary)

        val esSwiftKey = LetterFeedback.swiftKeyPeriodHolds("es").first()
        assertTrue("¿" in esSwiftKey)
        assertTrue("¡" in esSwiftKey)
        assertEquals(".", esSwiftKey[LetterFeedback.swiftKeyPeriodDefault("es")])
    }

    @Test fun domainHoldsTailorTopLevelDomainsByLanguage() {
        val esDomains = LetterFeedback.domainHolds("es").first()
        assertEquals(".es", esDomains[LetterFeedback.DOMAIN_DEFAULT])
        assertTrue(".com" in esDomains)

        val enDomains = LetterFeedback.domainHolds("en").first()
        assertEquals(".com", enDomains[LetterFeedback.DOMAIN_DEFAULT])
        assertTrue(".org" in enDomains)
    }
}
