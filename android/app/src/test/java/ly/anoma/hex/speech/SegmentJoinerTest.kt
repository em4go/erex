package ly.anoma.hex.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Desktop Hex's pause-seam casing repair (pause_casing.rs), plus the Spanish seams that matter for Erex. */
class SegmentJoinerTest {
    private fun join(previous: String, next: String, language: String = "en", terms: List<String> = emptyList()) =
        SegmentJoiner.joinAll(listOf(previous, next), terms, language)

    @Test fun anOrdinaryWordStartingMidSentenceLosesItsCapital() {
        for ((previous, next, joined) in listOf(
            Triple("along the lines that they", "No longer allow it.", "along the lines that they no longer allow it."),
            Triple("let someone know", "In the right place.", "let someone know in the right place."),
            Triple("maybe store", "These best practices.", "maybe store these best practices."),
            Triple("comparing to the phone", "Various other things.", "comparing to the phone various other things."),
            Triple("the big plan for", "Maybe you should.", "the big plan for maybe you should."),
            Triple("and then he said", "How will that work?", "and then he said how will that work?"),
            Triple("he told me", "It's fine.", "he told me it's fine."),
        )) assertEquals(joined, join(previous, next))
    }

    @Test fun aCapitalAfterARealSentenceEndIsKept() {
        for ((previous, next, joined) in listOf(
            Triple("finish the work.", "No longer needed.", "finish the work. No longer needed."),
            Triple("Is it done?", "No.", "Is it done? No."),
            Triple("we are done!", "Then we ship.", "we are done! Then we ship."),
            Triple("he said \"stop.\"", "Then left.", "he said \"stop.\" Then left."),
        )) assertEquals(joined, join(previous, next))
    }

    @Test fun aBogusPeriodAfterADanglingWordIsDropped() {
        for ((previous, next, joined) in listOf(
            Triple("we should probably do.", "Onboarding audits every so often.", "we should probably do onboarding audits every so often."),
            Triple("so it can easily.", "Audit that once in a while.", "so it can easily audit that once in a while."),
            Triple("that I think the old library got.", "named like this.", "that I think the old library got named like this."),
            Triple("send it to.", "the team first.", "send it to the team first."),
            Triple("ask about.", "my plan.", "ask about my plan."),
        )) assertEquals(joined, join(previous, next))
    }

    @Test fun aRealPeriodAfterADanglingWordIsKept() {
        for ((previous, next, joined) in listOf(
            Triple("I think we should.", "So let's start tomorrow.", "I think we should. So let's start tomorrow."),
            Triple("there are many opinions on this.", "So it would be good.", "there are many opinions on this. So it would be good."),
            Triple("I know he did.", "Wait for it.", "I know he did. Wait for it."),
            Triple("that is what it is.", "I agree.", "that is what it is. I agree."),
            Triple("we ship on Monday.", "Onboarding starts after.", "we ship on Monday. Onboarding starts after."),
        )) assertEquals(joined, join(previous, next))
    }

    @Test fun periodsAfterAbbreviationsEllipsesAndQuotesAreNeverTouched() {
        for ((previous, next) in listOf(
            "we use etc." to "and more.",
            "as in e.g." to "this one.",
            "ask Mr." to "Smith about it.",
            "and then." to "And then again.",
            "he said \"do.\"" to "Next.",
            "we need 3." to "More items.",
        )) assertTrue(join(previous, next), join(previous, next).startsWith(previous))
    }

    @Test fun questionsAndEllipsesAtASeamAreFlaggedForJointDecode() {
        for (piece in listOf(
            "Can you check whether the backup finished?",
            "make exports faster?",
            "he asked \"why?\"",
            "好嗎？",
            "is it done? ",
            "¿Qué tal?",
        )) {
            assertTrue(piece, SegmentJoiner.asksAtSeam(piece))
            assertTrue(piece, SegmentJoiner.needsJointRedecode(piece))
        }
        for (piece in listOf(
            "mientras yo hablo...",
            "que me está clavando…",
            "he said \"wait...\"",
            "wait… ",
        )) {
            assertFalse(piece, SegmentJoiner.asksAtSeam(piece))
            assertTrue(piece, SegmentJoiner.trailsAtSeam(piece))
            assertTrue(piece, SegmentJoiner.needsJointRedecode(piece))
        }
        for (piece in listOf("I tried it last night.", "what? no", "send it to", "wow!")) {
            assertFalse(piece, SegmentJoiner.needsJointRedecode(piece))
        }
    }

    @Test fun namesAcronymsCamelCaseIAndTermsKeepTheirCapital() {
        for (next in listOf("I agree.", "I'm here.", "API is ready.", "OpenCode works.", "GitHub is down.", "iOS ships.")) {
            assertEquals("we need $next", join("we need", next))
        }
        assertEquals("we called Madrid", join("we called", "Madrid", "es"))
        assertEquals("the plan for Alice", join("the plan for", "Alice", "en", listOf("Alice")))
        assertEquals("the plan for alice", join("the plan for", "Alice"))
    }

    @Test fun spanishSeamsRepairBogusPeriodsAndCapitals() {
        assertEquals("quiero que sepas que todavía te quiero.",
            join("quiero que sepas.", "que todavía te quiero.", "es"))
        assertEquals("esto es para ti que lo sepas.",
            join("esto es para ti.", "Que lo sepas.", "es"))
        assertEquals("vamos a la casa de mi madre.",
            join("vamos a la", "Casa de mi madre.", "es"))
        assertEquals("vamos a el parque",
            join("vamos a", "El parque", "es"))
        assertEquals("voy a el parque.",
            join("voy a.", "El parque.", "es"))
        assertEquals("es de tu hermano.",
            join("es de.", "Tu hermano.", "es"))
        assertEquals("sino que se está haciendo porque el modelo.",
            join("sino que se está haciendo.", "Porque el modelo.", "es"))
        assertEquals("quiero saber cuando llegas.",
            join("quiero saber.", "Cuando llegas.", "es"))
        assertEquals("estoy muy cansado. Pero mañana seguimos.",
            join("estoy muy cansado.", "Pero mañana seguimos.", "es"))
        assertEquals("hablé con México y España.",
            join("hablé con", "México y España.", "es"))
        assertEquals("escribe a Juan", join("escribe a", "Juan", "es"))
    }

    @Test fun joinedSegmentsFormatConsistently() {
        val options = SpeechOptions(Style.Polished, DictationLanguage.Spanish, clean = false, translate = false)
        val pieces = listOf(Heard("quiero que sepas."), Heard("que todavía te quiero."))
        val joined = joinedSegments(pieces, options)
        assertEquals("quiero que sepas que todavía te quiero.", joined)
        assertEquals("Quiero que sepas que todavía te quiero.", SpokenText.format(joined, options))
    }
}
