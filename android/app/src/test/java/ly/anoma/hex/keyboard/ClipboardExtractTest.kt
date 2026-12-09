package ly.anoma.hex.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardExtractTest {
    private fun ofKind(text: String, kind: EntityKind) =
        ClipboardExtract.extractAll(text).firstOrNull { it.kind == kind }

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
        assertNull(ofKind("Pagaste 1500€ por tu compra el 08/12/2026 a las 14:30", EntityKind.Otp))
        assertNull(ofKind("En 2026 nos vemos con tu código pronto", EntityKind.Otp))
        assertNull(ofKind("Tu código caduca en 5 minutos", EntityKind.Otp))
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
        assertEquals(
            ExtractedEntity(EntityKind.Date, "08/12/2026"),
            ofKind("Fecha 08/12/2026 confirmada", EntityKind.Date),
        )
        assertNull(ofKind("Fecha 08/12/2026 confirmada", EntityKind.Phone))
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
        assertNull(ofKind("Pedido 123 456 789 confirmado.", EntityKind.Phone))
        assertNull(ofKind("Pedido 987654321 confirmado.", EntityKind.Phone))
        assertNull(ofKind("Quedamos el 08/12/2026 a las 14:30 en 123 456 789.", EntityKind.Phone))
        assertEquals(
            ExtractedEntity(EntityKind.Number, "123 456 789"),
            ofKind("Pedido 123 456 789 confirmado.", EntityKind.Number),
        )
    }

    @Test fun rejectsPostalAndDiscountCodesButKeepsThePhone() {
        assertEquals(
            ExtractedEntity(EntityKind.Phone, "612 345 678"),
            ofKind("El código postal es 28001, teléfono 612 345 678.", EntityKind.Phone),
        )
        assertEquals(
            ExtractedEntity(EntityKind.Phone, "612 345 678"),
            ofKind("Tu código de descuento es 123456 y el teléfono es 612 345 678.", EntityKind.Phone),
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

    @Test fun extractsNumericDatesAndTimes() {
        assertEquals(
            ExtractedEntity(EntityKind.Date, "8/12/2026"),
            ofKind("Quedamos el 8/12/2026 a las 14:30.", EntityKind.Date),
        )
        assertEquals(
            ExtractedEntity(EntityKind.Time, "14:30"),
            ofKind("Quedamos el 8/12/2026 a las 14:30.", EntityKind.Time),
        )
        assertEquals(
            ExtractedEntity(EntityKind.Date, "31-01-2027"),
            ofKind("El plazo acaba el 31-01-2027.", EntityKind.Date),
        )
        assertEquals(
            ExtractedEntity(EntityKind.Date, "2026-12-08"),
            ofKind("Entrega: 2026-12-08T14:30", EntityKind.Date),
        )
        assertEquals(
            ExtractedEntity(EntityKind.Time, "14:30"),
            ofKind("Entrega: 2026-12-08T14:30", EntityKind.Time),
        )
        assertEquals(
            ExtractedEntity(EntityKind.Date, "2026/12/08"),
            ofKind("Entrega: 2026/12/08", EntityKind.Date),
        )
        assertEquals(
            ExtractedEntity(EntityKind.Date, "08/12/26"),
            ofKind("Fecha: 08/12/26.", EntityKind.Date),
        )
        assertEquals(
            ExtractedEntity(EntityKind.Time, "9:05"),
            ofKind("A las 9:05 h", EntityKind.Time),
        )
        assertEquals(
            ExtractedEntity(EntityKind.Time, "3:30 pm"),
            ofKind("My meeting is at 3:30 pm", EntityKind.Time),
        )
        assertEquals(
            ExtractedEntity(EntityKind.Time, "14.30"),
            ofKind("A las 14.30 h", EntityKind.Time),
        )
        assertNull(ofKind("31/02/2026", EntityKind.Date))
        assertNull(ofKind("Reunión a las 25:00", EntityKind.Time))
    }

    @Test fun extractsCommonSpanishAddresses() {
        assertEquals(
            ExtractedEntity(EntityKind.Address, "Av. de la Constitución 5"),
            ofKind("Vivo en Av. de la Constitución 5.", EntityKind.Address),
        )
        assertEquals(
            ExtractedEntity(EntityKind.Address, "C/ Alcalá 45, 28014 Madrid"),
            ofKind("Mi oficina está en C/ Alcalá 45, 28014 Madrid.", EntityKind.Address),
        )
        assertEquals(
            ExtractedEntity(EntityKind.Address, "Plaza del Pilar 3"),
            ofKind("Quedamos en Plaza del Pilar 3.", EntityKind.Address),
        )
        assertEquals(
            ExtractedEntity(EntityKind.Address, "Calle Mayor 12, 3ºB"),
            ofKind("Vivo en Calle Mayor 12, 3ºB.", EntityKind.Address),
        )
        assertEquals(
            ExtractedEntity(EntityKind.Address, "Calle Mayor 12, 28014 Madrid"),
            ofKind("Vivo en Calle Mayor 12, 28014 Madrid.", EntityKind.Address),
        )
        assertEquals(
            ExtractedEntity(EntityKind.Address, "Calle 8 de Marzo 12"),
            ofKind("Vivo en Calle 8 de Marzo 12.", EntityKind.Address),
        )
        assertEquals(
            ExtractedEntity(EntityKind.Address, "Calle Mayor 12 bis"),
            ofKind("Vivo en Calle Mayor 12 bis.", EntityKind.Address),
        )
        assertEquals(
            ExtractedEntity(EntityKind.Address, "Calle Mayor, 12"),
            ofKind("Vivo en Calle Mayor, 12.", EntityKind.Address),
        )
        assertEquals(
            ExtractedEntity(EntityKind.Address, "Calle Mayor 12, 3.ºB"),
            ofKind("Vivo en Calle Mayor 12, 3.ºB.", EntityKind.Address),
        )
        assertEquals(
            ExtractedEntity(EntityKind.Address, "Calle Mayor 12. 28014 Madrid"),
            ofKind("Vivo en Calle Mayor 12. 28014 Madrid.", EntityKind.Address),
        )
        assertEquals(
            ExtractedEntity(EntityKind.Address, "Calle Mayor s/n"),
            ofKind("Vivo en Calle Mayor s/n.", EntityKind.Address),
        )
        assertEquals(
            ExtractedEntity(EntityKind.Address, "Carrer de Mallorca 123"),
            ofKind("Vivo en Carrer de Mallorca 123.", EntityKind.Address),
        )
    }

    @Test fun doesNotTreatProseAsAddress() {
        assertNull(ofKind("El plazo acaba el 31-01-2027.", EntityKind.Address))
        assertNull(ofKind("El parque tiene 12 árboles.", EntityKind.Address))
        assertNull(ofKind("El parque municipal 12.", EntityKind.Address))
        assertNull(ofKind("La calle tiene 12 metros.", EntityKind.Address))
        assertNull(ofKind("La calle Mayor de 12 metros está cortada.", EntityKind.Address))
        assertNull(ofKind("Cuesta poco 12.", EntityKind.Address))
        assertNull(ofKind("La vía tiene 12 carriles.", EntityKind.Address))
    }

    @Test fun extractsNumbersAndAvoidsStructuredParts() {
        assertEquals(
            listOf("1.234,56", "4,95"),
            ClipboardExtract.extractAll("Cuesta 1.234,56 € y el envío 4,95 €.")
                .filter { it.kind == EntityKind.Number }.map { it.value },
        )
        assertEquals(
            listOf("123 456 789"),
            ClipboardExtract.extractAll("Pedido 123 456 789 confirmado.")
                .filter { it.kind == EntityKind.Number }.map { it.value },
        )
        assertEquals(
            ExtractedEntity(EntityKind.Number, "693775781"),
            ofKind("Mi número de pedido es 693775781", EntityKind.Number),
        )
        assertEquals(
            ExtractedEntity(EntityKind.Number, "1,234.56"),
            ofKind("El total es 1,234.56.", EntityKind.Number),
        )
        assertEquals(
            ExtractedEntity(EntityKind.Number, "8"),
            ofKind("Quedamos a las 8", EntityKind.Number),
        )
        assertNull(ofKind("Tu código caduca en 5 minutos", EntityKind.Number))
        assertNull(ofKind("Mi número de pedido es 693775781", EntityKind.Phone))
        assertTrue(ClipboardExtract.extractAll("192.168.1.1").isEmpty())
        assertTrue(ClipboardExtract.extractAll("v1.2.34").isEmpty())
        assertTrue(ClipboardExtract.extractAll("12/2026").isEmpty())
        assertTrue(ClipboardExtract.extractAll("1.2.3.2026").isEmpty())
        assertTrue(ClipboardExtract.extractAll("1/08/12/2026").isEmpty())
        assertTrue(ClipboardExtract.extractAll("1.234").isEmpty())
        assertTrue(ClipboardExtract.extractAll("3.14").isEmpty())
    }

    @Test fun offersDateTimeAddressAndLinkInOrder() {
        val msg = "El evento es el 8/12/2026 a las 14:30 en Calle Mayor 12, 28014 Madrid. Más info: https://anoma.ly"
        val offer = JustCopied.prepare(msg)
        assertEquals(
            listOf(EntityKind.Date, EntityKind.Time, EntityKind.Address, EntityKind.Url),
            offer.entities.map { it.kind },
        )
        assertEquals("8/12/2026", offer.entities[0].value)
        assertEquals("14:30", offer.entities[1].value)
        assertEquals("Calle Mayor 12, 28014 Madrid", offer.entities[2].value)
        assertEquals("https://anoma.ly", offer.entities[3].value)
    }
}
