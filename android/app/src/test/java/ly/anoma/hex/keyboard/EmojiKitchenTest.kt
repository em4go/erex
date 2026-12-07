package ly.anoma.hex.keyboard

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EmojiKitchenTest {
    private fun loadRealIndex(): EmojiKitchenIndex {
        val file = listOf(
            File("src/main/res/raw/emoji_kitchen.bin"),
            File("app/src/main/res/raw/emoji_kitchen.bin"),
        ).first { it.isFile }
        return file.inputStream().use { EmojiKitchenIndex.parse(it) }
    }

    @Test fun parsesRealEmojiKitchenBinaryIndex() {
        val index = loadRealIndex()
        assertTrue(index.emojiCount >= 600)
        assertTrue(index.pairCount >= 140_000)

        val ab = index.combine("😂", "🔥")
        val ba = index.combine("🔥", "😂")
        assertNotNull(ab)
        assertEquals(ab, ba)
        assertTrue(ab!!.url.startsWith("https://www.gstatic.com/android/keyboard/emojikitchen/"))
        assertTrue(ab.url.endsWith(".png"))
    }

    @Test fun handlesVariationSelectorVariants() {
        val index = loadRealIndex()
        val withFe0f = index.combine("🥺", "❤️")
        val withoutFe0f = index.combine("🥺", "❤")
        assertNotNull(withFe0f)
        assertEquals(withFe0f, withoutFe0f)
    }

    @Test fun suggestionsPutExactPairFirstWithoutDuplicates() {
        val index = loadRealIndex()
        val exact = index.combine("😂", "🔥")!!
        val list = index.suggestions("😂", "🔥", limit = 16)
        assertEquals(16, list.size)
        assertEquals(exact, list.first())
        assertEquals(16, list.map { it.id }.toSet().size)

        val popular = index.popular(12)
        assertEquals(12, popular.size)
    }

    @Test fun stickerFormatPrioritizesWhatsAppThenWebpThenPng() {
        assertEquals(
            StickerFormat.WHATSAPP_STICKER,
            EmojiKitchen.chooseStickerFormat(arrayOf("image/png", "image/webp", "image/webp.wasticker")),
        )
        assertEquals(
            StickerFormat.WEBP,
            EmojiKitchen.chooseStickerFormat(arrayOf("image/png", "image/webp", "image/gif")),
        )
        assertEquals(
            StickerFormat.PNG,
            EmojiKitchen.chooseStickerFormat(arrayOf("image/png")),
        )
        assertEquals(
            StickerFormat.WEBP,
            EmojiKitchen.chooseStickerFormat(arrayOf("image/*")),
        )
        assertNull(EmojiKitchen.chooseStickerFormat(arrayOf("text/plain")))
        assertNull(EmojiKitchen.chooseStickerFormat(emptyArray()))
        assertNull(EmojiKitchen.chooseStickerFormat(null))
    }

    @Test fun recentsEncodeDecodePrependAndDefaultFeed() {
        val c1 = KitchenCombo("1f602", "1f525", "20230301")
        val c2 = KitchenCombo("1f60d", "1f47b", "20230401")
        val c3 = KitchenCombo("1f97a", "2764-fe0f", "20230501")

        // Encode -> decode round-trip
        val encoded = EmojiKitchenRecents.encode(listOf(c1, c2, c3))
        assertEquals(listOf(c1, c2, c3), EmojiKitchenRecents.decode(encoded))

        // Ignores malformed or blank entries and deduplicates by combo id
        val dirty = "\u001Fbad|entry\u001F${c2.date}|${c2.leftCp}|${c2.rightCp}\u001F20230101||1f525\u001F${c2.date}|${c2.leftCp}|${c2.rightCp}\u001F${c1.date}|${c1.leftCp}|${c1.rightCp}"
        assertEquals(listOf(c2, c1), EmojiKitchenRecents.decode(dirty))
        assertTrue(EmojiKitchenRecents.decode(null).isEmpty())

        // Prepend promotes existing combo to front without duplicating and caps at MAX_RECENT (12)
        var list = emptyList<KitchenCombo>()
        for (i in 1..15) {
            list = EmojiKitchenRecents.prepend(list, KitchenCombo("1f60$i", "1f525", "20230101"))
        }
        assertEquals(EmojiKitchenRecents.MAX_RECENT, list.size)
        assertEquals("1f6015", list.first().leftCp)

        val promoted = EmojiKitchenRecents.prepend(listOf(c1, c2, c3), c2)
        assertEquals(listOf(c2, c1, c3), promoted)

        // Default feed filters recents out of the featured/popular section
        val (recentsSection, popularSection) = EmojiKitchenRecents.defaultFeed(
            recents = listOf(c2, c1),
            popular = listOf(c1, c2, c3),
        )
        assertEquals(listOf(c2, c1), recentsSection)
        assertEquals(listOf(c3), popularSection)

        val (emptyRecents, allPopular) = EmojiKitchenRecents.defaultFeed(emptyList(), listOf(c1, c2, c3))
        assertTrue(emptyRecents.isEmpty())
        assertEquals(listOf(c1, c2, c3), allPopular)
    }
}
