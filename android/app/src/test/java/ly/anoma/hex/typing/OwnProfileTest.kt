package ly.anoma.hex.typing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OwnProfileTest {
    @Test fun aProfileNameIsOfferedWhole() {
        assertEquals("Ernesto Martínez Gómez", OwnProfile.cleanName("  Ernesto   Martínez\nGómez "))
        assertNull(OwnProfile.cleanName(null))
        assertNull(OwnProfile.cleanName("   "))
        assertNull(OwnProfile.cleanName("12345"))
        // An email standing in for a name is not a name.
        assertNull(OwnProfile.cleanName("ernesto@gmail.com"))
        assertNull(OwnProfile.cleanName("a".repeat(81)))
    }

    @Test fun partsComeFromTheStructuredNameOrTheWholeNameSplit() {
        assertEquals(
            listOf("Ernesto", "Martínez", "Gómez"),
            OwnProfile.partsOf("Ernesto", null, "Martínez Gómez", "Ernesto Martínez Gómez"),
        )
        assertEquals(
            listOf("Ernesto", "De", "La", "Fuente", "Martínez"),
            OwnProfile.partsOf("Ernesto", "De La", "Fuente Martínez", null),
        )
        assertEquals(
            listOf("Ernesto", "Martínez", "Gómez"),
            OwnProfile.partsOf(null, null, null, "Ernesto Martínez Gómez"),
        )
        assertEquals(emptyList<String>(), OwnProfile.partsOf(null, null, null, "ernesto@gmail.com"))
        assertEquals(emptyList<String>(), OwnProfile.partsOf(null, null, null, null))
    }

    @Test fun theNextPartFollowsThePartsAlreadyTyped() {
        val parts = listOf("Ernesto", "Martínez", "Gómez")
        assertEquals("Ernesto", OwnProfile.nextPart(parts, ""))
        assertEquals("Ernesto", OwnProfile.nextPart(parts, "   "))
        assertEquals("Martínez", OwnProfile.nextPart(parts, "Ernesto "))
        assertEquals("Gómez", OwnProfile.nextPart(parts, "Ernesto Martínez "))
        // Accents and case typed differently still count as the part typed.
        assertEquals("Gómez", OwnProfile.nextPart(parts, "ernesto martinez "))
        // Someone else's name, a half-typed part, and a finished name offer nothing.
        assertEquals(null, OwnProfile.nextPart(parts, "Alguien "))
        assertEquals(null, OwnProfile.nextPart(parts, "Ernesto Mar"))
        assertEquals(null, OwnProfile.nextPart(parts, "Ernesto Martínez Gómez "))
        assertEquals(null, OwnProfile.nextPart(emptyList(), ""))
    }

    @Test fun onlyWholeProfileAddressesAreOfferedOnce() {
        assertEquals(
            listOf("ernesto@gmail.com", "trabajo@empresa.es"),
            OwnProfile.cleanEmails(
                sequenceOf("ernesto@gmail.com", " ERNESTO@gmail.com ", null, "no-es-correo", "trabajo@empresa.es")
            ),
        )
        assertEquals(emptyList<String>(), OwnProfile.cleanEmails(emptySequence()))
    }
}
