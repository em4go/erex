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
}
