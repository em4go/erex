package ly.anoma.hex.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardImagesAndKaomojiTest {
    @Test fun extendedClipboardKeeps100ItemsWithoutExpiry() {
        var items = emptyList<CopiedText>()
        for (i in 1..105) {
            items = ClipboardRules.add(items, "item-$i", i.toLong(), limit = ClipboardRules.EXTENDED_RECENT)
        }
        assertEquals(100, items.size)
        assertEquals("item-105", items.first().text)
        assertEquals("item-6", items.last().text)

        val thirtyDaysLater = 30L * 24 * ClipboardRules.LIFETIME_MS
        val kept = ClipboardRules.current(items, thirtyDaysLater, limit = ClipboardRules.EXTENDED_RECENT, expire = false)
        assertEquals(100, kept.size)
        assertNull(ClipboardRules.nextExpiry(items, thirtyDaysLater, limit = ClipboardRules.EXTENDED_RECENT, expire = false))
    }

    @Test fun imageItemsDedupPinAndSkipJustCopiedTextChip() {
        val t1 = ClipboardRules.addImage(emptyList(), "image:abc", "img-abc.png", "image/png", 1_000L)
        assertEquals(1, t1.size)
        assertTrue(t1.first().isImage)
        assertEquals("img-abc.png", t1.first().imageFile)
        assertEquals("image/png", t1.first().mimeType)

        val pinned = ClipboardRules.pin(t1, "image:abc", true, limit = ClipboardRules.EXTENDED_RECENT)
        val readded = ClipboardRules.addImage(pinned, "image:abc", "img-abc.png", "image/png", 2_000L)
        assertEquals(1, readded.size)
        assertTrue(readded.first().pinned)

        // JustCopied must ignore image items so the strip never pastes "image:abc" as text.
        val withText = ClipboardRules.add(readded, "hola", 1_500L, limit = ClipboardRules.EXTENDED_RECENT)
        assertEquals("hola", JustCopied.fresh(withText, now = 2_500L, offered = 0L)?.text)
        assertNull(JustCopied.fresh(readded, now = 2_500L, offered = 0L))
    }

    @Test fun imageMimeMatchingAndExtensions() {
        assertTrue(ClipboardImages.accepts(arrayOf("image/png"), "image/png"))
        assertTrue(ClipboardImages.accepts(arrayOf("image/*"), "image/webp"))
        assertTrue(ClipboardImages.accepts(arrayOf("*/*"), "image/jpeg"))
        assertFalse(ClipboardImages.accepts(arrayOf("text/plain"), "image/png"))
        assertFalse(ClipboardImages.accepts(emptyArray(), "image/png"))
        assertFalse(ClipboardImages.accepts(null, "image/png"))

        assertEquals("png", ClipboardImages.extension("image/png"))
        assertEquals("jpg", ClipboardImages.extension("image/jpeg"))
        assertEquals("webp", ClipboardImages.extension("image/webp"))
        assertEquals("gif", ClipboardImages.extension("image/gif"))
    }

    @Test fun kaomojiCatalogIsPopulated() {
        assertTrue(KaomojiCatalog.categories.size >= 6)
        for (cat in KaomojiCatalog.categories) {
            assertTrue(cat.items.isNotEmpty())
            assertTrue(cat.items.all { it.isNotBlank() })
        }
    }
}
