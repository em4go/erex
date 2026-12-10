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

    @Test fun titleHitsOutrankSummaryHits() {
        val title = row("Keyboard.vibration", Page.Keyboard, "Vibración")
        val summary = row("Keyboard.sound", Page.Keyboard, "Sonido", summary = "Vibración suave")
        val hits = SettingsCatalog.searchRows(listOf(summary, title), "vibracion")
        assertEquals(listOf("Keyboard.vibration", "Keyboard.sound"), hits.map { it.entry.id })
    }

    @Test fun keywordsAndSeveralTokensMatch() {
        val history = row("Labs.clipboard_history", Page.Labs, "Historial del portapapeles",
            keywords = listOf("portapapeles", "copiar"), path = "Labs › Teclado")
        assertEquals(1, SettingsCatalog.searchRows(listOf(history), "portapapeles").size)
        assertEquals(1, SettingsCatalog.searchRows(listOf(history), "labs teclado").size)
        assertTrue(SettingsCatalog.searchRows(listOf(history), "otro").isEmpty())
    }

    @Test fun normalizeFoldsCaseAccentsAndWhitespace() {
        assertEquals("vibracion", SettingsCatalog.normalize("  Vibración  "))
        assertEquals("prediccion neuronal", SettingsCatalog.normalize("Predicción\nNeuronal"))
        assertEquals("el nino", SettingsCatalog.normalize("El Niño"))
    }

    private fun row(id: String, page: Page, title: String, summary: String? = null,
                    keywords: List<String> = emptyList(), path: String = ""): SettingsSearchRow {
        val entry = SettingsEntry(id = id, page = page, title = 1, summary = if (summary != null) 2 else null,
            keywords = keywords)
        return SettingsSearchRow(
            entry = entry, title = title, summary = summary, path = path,
            normalizedTitle = SettingsCatalog.normalize(title),
            normalizedSummary = SettingsCatalog.normalize(summary.orEmpty()),
            normalizedSection = "", normalizedPath = SettingsCatalog.normalize(path),
            normalizedWords = keywords.joinToString(" ") { SettingsCatalog.normalize(it) },
        )
    }
}
