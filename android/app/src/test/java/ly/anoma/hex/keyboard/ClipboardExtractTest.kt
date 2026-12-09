package ly.anoma.hex.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ClipboardExtractTest {
    @Test fun extractsOtpFromSpanishAndEnglishMessages() {
        assertEquals(
            ExtractedEntity(EntityKind.Otp, "482910"),
            ClipboardExtract.extract("Tu código de verificación es 482910. Válido 5 min."),
        )
        assertEquals(
            ExtractedEntity(EntityKind.Otp, "123456"),
            ClipboardExtract.extract("Your Google login code is G-123456."),
        )
        assertEquals(
            ExtractedEntity(EntityKind.Otp, "482910"),
            ClipboardExtract.extract("Clave de seguridad: 482-910"),
        )
        assertEquals(
            ExtractedEntity(EntityKind.Otp, "482910"),
            ClipboardExtract.extract("482 910"),
        )
        assertEquals(
            ExtractedEntity(EntityKind.Otp, "2026"),
            ClipboardExtract.extract("Tu PIN: 2026"),
        )

        // Already clean digits need no extraction chip
        assertNull(ClipboardExtract.extract("482910"))
    }

    @Test fun rejectsFalsePositivesForOtp() {
        assertNull(ClipboardExtract.extract("Pagaste 1500€ por tu compra el 08/12/2026 a las 14:30"))
        assertNull(ClipboardExtract.extract("En 2026 nos vemos con tu código pronto"))
        assertNull(ClipboardExtract.extract("Tu código caduca en 5 minutos"))
    }

    @Test fun extractsEmailUrlAndPhoneWhenWrappedInProse() {
        assertEquals(
            ExtractedEntity(EntityKind.Email, "maria.lopez@empresa.es"),
            ClipboardExtract.extract("Escríbeme a maria.lopez@empresa.es por favor."),
        )
        assertNull(ClipboardExtract.extract("maria.lopez@empresa.es"))

        assertEquals(
            ExtractedEntity(EntityKind.Url, "https://es.wikipedia.org/wiki/Java_(lenguaje)"),
            ClipboardExtract.extract("Mira esto: https://es.wikipedia.org/wiki/Java_(lenguaje)."),
        )
        assertEquals(
            ExtractedEntity(EntityKind.Url, "www.anoma.ly/hex"),
            ClipboardExtract.extract("Visita www.anoma.ly/hex!"),
        )
        assertNull(ClipboardExtract.extract("https://anoma.ly/hex"))

        assertEquals(
            ExtractedEntity(EntityKind.Phone, "+34 612 345 678"),
            ClipboardExtract.extract("Llámame al +34 612 345 678 hoy"),
        )
        assertEquals(
            ExtractedEntity(EntityKind.Phone, "612 345 678"),
            ClipboardExtract.extract("Tel: 612 345 678."),
        )
        assertNull(ClipboardExtract.extract("+34 612 345 678"))
        assertNull(ClipboardExtract.extract("Fecha 08/12/2026 confirmada"))
    }

    @Test fun respectsPriorityOtpOverUrlAndPreparesOffer() {
        val msg = "Código 839201 para acceder a https://login.ejemplo.es en 2 min"
        val offer = JustCopied.prepare(msg)
        assertNotNull(offer.extracted)
        assertEquals(EntityKind.Otp, offer.extracted?.kind)
        assertEquals("839201", offer.paste)
        assertEquals("839201", offer.label)
        assertEquals(msg, offer.fullText)

        assertEquals(listOf(EntityKind.Otp, EntityKind.Url), offer.entities.map { it.kind })

        val plainOffer = JustCopied.prepare("Texto normal copiado")
        assertNull(plainOffer.extracted)
        assertEquals("Texto normal copiado", plainOffer.paste)
    }

    @Test fun extractsContiguousSpanishPhoneFromProse() {
        assertEquals(
            ExtractedEntity(EntityKind.Phone, "693775781"),
            ClipboardExtract.extract("El número de telefono es 693775781"),
        )
        assertEquals(
            ExtractedEntity(EntityKind.Phone, "612345678"),
            ClipboardExtract.extract("Este es el número de teléfono: 612345678. Llámame."),
        )
        assertEquals(
            ExtractedEntity(EntityKind.Phone, "91 234 56 78"),
            ClipboardExtract.extract("Teléfono: 91 234 56 78."),
        )
        assertEquals(
            ExtractedEntity(EntityKind.Phone, "0034 612 345 678"),
            ClipboardExtract.extract("Teléfono: 0034 612 345 678."),
        )
    }

    @Test fun doesNotTreatOrderNumbersAsPhones() {
        assertNull(ClipboardExtract.extract("Pedido 123 456 789 confirmado."))
        assertNull(ClipboardExtract.extract("Pedido 987654321 confirmado."))
        assertNull(ClipboardExtract.extract("Quedamos el 08/12/2026 a las 14:30 en 123 456 789."))
    }

    @Test fun rejectsPostalAndDiscountCodesButKeepsThePhone() {
        assertEquals(
            ExtractedEntity(EntityKind.Phone, "612 345 678"),
            ClipboardExtract.extract("El código postal es 28001, teléfono 612 345 678."),
        )
        assertEquals(
            ExtractedEntity(EntityKind.Phone, "612 345 678"),
            ClipboardExtract.extract("Tu código de descuento es 123456 y el teléfono es 612 345 678."),
        )
    }

    @Test fun offersEveryEntityInTheOrderItAppears() {
        val msg = "Teléfono: 693775781. Email: maria@empresa.es. Web: https://anoma.ly"
        val offer = JustCopied.prepare(msg)
        assertEquals(listOf(EntityKind.Phone, EntityKind.Email, EntityKind.Url), offer.entities.map { it.kind })
        assertEquals(listOf("693775781", "maria@empresa.es", "https://anoma.ly"), offer.entities.map { it.value })
        assertEquals("693775781", offer.paste)
        assertEquals(msg, offer.fullText)
    }

    @Test fun extractsEmailBeforeSentencePunctuation() {
        assertEquals(
            ExtractedEntity(EntityKind.Email, "maria.lopez@empresa.es"),
            ClipboardExtract.extract("Escribe a maria.lopez@empresa.es. Gracias."),
        )
    }

    @Test fun extractsMultiplePhonesInOneMessage() {
        assertEquals(
            listOf("915 234 567", "612 345 678"),
            ClipboardExtract.extractAll("Teléfono: 915 234 567 y el móvil 612 345 678.").map { it.value },
        )
    }
}
