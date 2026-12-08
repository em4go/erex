package ly.anoma.hex.typing

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpanishAgreementTest {
    private val esModel by lazy { TypingModel.file(File("src/main/assets/typing/es.hextm"), "es") }

    @Test fun determinersRewardMatchingGenderAndNumber() {
        assertTrue(SpanishAgreement.costDelta("una", "nueva", esModel) < 0.0)
        assertTrue(SpanishAgreement.costDelta("una", "nuevo", esModel) > 0.0)
        assertTrue(SpanishAgreement.costDelta("los", "buenos", esModel) < 0.0)
        assertTrue(SpanishAgreement.costDelta("los", "buenas", esModel) > 0.0)
        assertTrue(SpanishAgreement.costDelta("las", "blancas", esModel) < 0.0)
        assertTrue(SpanishAgreement.costDelta("las", "blanco", esModel) > 0.0)
    }

    @Test fun leavesExceptionsAndAmbiguousEstaAlone() {
        assertEquals(0.0, SpanishAgreement.costDelta("el", "agua", esModel), 0.0)
        assertEquals(0.0, SpanishAgreement.costDelta("el", "problema", esModel), 0.0)
        assertEquals(0.0, SpanishAgreement.costDelta("la", "mano", esModel), 0.0)
        // "esta" can mean "está", so "esta bueno" must not be penalized.
        assertEquals(0.0, SpanishAgreement.costDelta("esta", "bueno", esModel), 0.0)
        // "el" can be unaccented "él" before a 3rd-person -ar verb.
        assertEquals(0.0, SpanishAgreement.costDelta("el", "habla", esModel), 0.0)
    }
}
