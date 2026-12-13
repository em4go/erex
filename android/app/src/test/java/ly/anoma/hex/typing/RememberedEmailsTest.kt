package ly.anoma.hex.typing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RememberedEmailsTest {
    private val stored = listOf("ana@gmail.com", "ana.trabajo@empresa.es", "yo@proton.me")

    @Test fun onlyWholeAddressesAreRemembered() {
        assertTrue(RememberedEmails.isAddress("ana@gmail.com"))
        assertTrue(RememberedEmails.isAddress("a.b+tag@sub.dominio.es"))
        assertFalse(RememberedEmails.isAddress("ana@gmail.c"))
        assertFalse(RememberedEmails.isAddress("ana@gmail"))
        assertFalse(RememberedEmails.isAddress("ana@@gmail.com"))
        assertFalse(RememberedEmails.isAddress(".ana@gmail.com"))
        assertFalse(RememberedEmails.isAddress("ana.@gmail.com"))
        assertFalse(RememberedEmails.isAddress("ana@gmail..com"))
        assertFalse(RememberedEmails.isAddress("ana@.gmail.com"))
        assertFalse(RememberedEmails.isAddress("ana garcia@gmail.com"))
    }

    @Test fun extractionFindsCompletedAddressesInText() {
        assertEquals(
            listOf("ana@gmail.com", "yo@proton.me"),
            RememberedEmails.extract("escríbeme a ana@gmail.com o a yo@proton.me, gracias"),
        )
        assertEquals(emptyList<String>(), RememberedEmails.extract("sin correos aquí"))
    }

    @Test fun theTokenBeforeTheCursorStopsAtSpacesAndMarks() {
        assertEquals("ana@gm", RememberedEmails.tokenBefore("escribo a ana@gm"))
        assertEquals("ana@gmail.com", RememberedEmails.tokenBefore("ana@gmail.com."))
        assertEquals("", RememberedEmails.tokenBefore("hola "))
        assertEquals("", RememberedEmails.tokenBefore(""))
    }

    @Test fun aCompletedAddressAtTheEndIsWhatGetsLearned() {
        assertEquals("ana@gmail.com", RememberedEmails.completeAtEnd("para ana@gmail.com"))
        assertEquals("ana@gmail.com", RememberedEmails.completeAtEnd("para ana@gmail.com "))
        assertEquals("ana@gmail.com", RememberedEmails.completeAtEnd("para ana@gmail.com,"))
        assertEquals("ana@gmail.com", RememberedEmails.completeAtEnd("para ana@gmail.com."))
        assertEquals("ana@gmail.com", RememberedEmails.completeAtEnd("escribo a ana@gmail.com, "))
        assertEquals("ana@gmail.com", RememberedEmails.completeAtEnd("(ana@gmail.com)"))
        assertNull(RememberedEmails.completeAtEnd("para ana@gm"))
        assertNull(RememberedEmails.completeAtEnd("hola"))
        assertNull(RememberedEmails.completeAtEnd("sin arroba y con espacio "))
    }

    @Test fun rememberingMovesTheAddressToTheFrontOnce() {
        assertEquals(
            listOf("yo@proton.me", "ana@gmail.com", "ana.trabajo@empresa.es"),
            RememberedEmails.remembered(stored, "yo@proton.me"),
        )
        assertEquals(listOf("nuevo@correo.es") + stored, RememberedEmails.remembered(stored, "nuevo@correo.es"))
        assertEquals(stored, RememberedEmails.remembered(stored, "no-es-un-correo"))
        val many = (1..25).map { "user$it@correo.es" }
        assertEquals(20, RememberedEmails.remembered(many, "nuevo@correo.es").size)
    }

    @Test fun anEmptyFieldOffersTheNewestAddresses() {
        assertEquals(stored, RememberedEmails.completions("", stored))
        assertEquals(emptyList<String>(), RememberedEmails.completions("", emptyList()))
    }

    @Test fun beforeTheAtSignThePrefixCompletesWholeAddresses() {
        assertEquals(
            listOf("ana@gmail.com", "ana.trabajo@empresa.es"),
            RememberedEmails.completions("ana", stored),
        )
        assertEquals(listOf("ana@gmail.com"), RememberedEmails.completions("ANA@G", stored))
        assertEquals(emptyList<String>(), RememberedEmails.completions("nadie", stored))
    }

    @Test fun afterTheAtSignTheDomainCompletesTheSameLocalPart() {
        assertEquals(
            listOf("ana@gmail.com", "ana@empresa.es", "ana@proton.me"),
            RememberedEmails.completions("ana@", stored),
        )
        assertEquals(listOf("yo@gmail.com"), RememberedEmails.completions("yo@gm", stored))
        assertEquals(listOf("nuevo@gmail.com"), RememberedEmails.completions("nuevo@g", stored))
        // The address already typed whole is not offered back.
        assertEquals(emptyList<String>(), RememberedEmails.completions("yo@proton.me", stored))
        assertEquals(emptyList<String>(), RememberedEmails.completions("@gmail.com", stored))
    }
}
