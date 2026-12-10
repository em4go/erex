package ly.anoma.hex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The search registry stays a registry: unique ids, real titles, a Labs group, and parents that exist. */
class SettingsCatalogTest {
    private val entries = SettingsCatalog.entries

    @Test fun idsAreUnique() {
        assertEquals(entries.size, entries.map { it.id }.distinct().size)
    }

    @Test fun everyEntryHasATitle() {
        assertTrue(entries.all { it.title != 0 })
    }

    @Test fun everyIdNamesItsPage() {
        for (entry in entries) assertTrue(entry.id, entry.id.startsWith(entry.page.name + "."))
    }

    @Test fun labsEntriesHaveAGroupAndTheRestDoNot() {
        for (entry in entries) {
            if (entry.page == Page.Labs) assertNotNull(entry.id, entry.section)
            else assertNull(entry.id, entry.section)
        }
    }

    @Test fun everyRequiredSettingExists() {
        for (entry in entries) {
            val required = entry.requires ?: continue
            assertTrue(entry.id + " requires " + required, entries.any { it.title == required })
        }
    }

    @Test fun aRequiredSettingFindsItsVisibleParent() {
        val child = entries.first { it.id == "Labs.bilingual_swipe" }
        assertEquals("Labs.bilingual_english", SettingsCatalog.parentOf(child)?.id)
    }

    @Test fun normalizeFoldsCaseAccentsAndWhitespace() {
        assertEquals("vibracion", SettingsCatalog.normalize("  Vibración  "))
        assertEquals("prediccion neuronal", SettingsCatalog.normalize("Predicción\nNeuronal"))
        assertEquals("el nino", SettingsCatalog.normalize("El Niño"))
    }
}
