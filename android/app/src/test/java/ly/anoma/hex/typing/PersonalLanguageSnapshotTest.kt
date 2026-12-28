package ly.anoma.hex.typing

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonalLanguageSnapshotTest {
    private val day = 86_400_000L

    @Test fun packsUnpacksAndCompressesTheModel() {
        val model = PersonalLanguageModel { 100L * day }
        val words = listOf("hola", "mundo", "casa", "cosa", "tiempo", "gente", "noche", "agua")
        repeat(50) { i ->
            model.record("es", words[i % words.size], words[(i * 3 + 1) % words.size],
                beforePrevious = words[(i * 5 + 2) % words.size], sentenceStart = i % 9 == 0)
        }
        val text = model.serialize()
        val packed = PersonalLanguageSnapshot.pack(text)
        assertTrue("binary snapshot should be smaller than its text", packed.size < text.toByteArray().size)
        assertEquals(text, PersonalLanguageSnapshot.unpack(packed))
    }

    @Test fun corruptOrTruncatedBytesAreRejectedByChecksum() {
        val text = "v3\nU\tes\thola\t2.0\t1000\t2\n"
        val packed = PersonalLanguageSnapshot.pack(text)
        val flipped = packed.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        assertNull(PersonalLanguageSnapshot.unpack(flipped))
        assertNull(PersonalLanguageSnapshot.unpack(packed.copyOf(packed.size - 3)))
        assertNull(PersonalLanguageSnapshot.unpack(ByteArray(0)))
        assertNull(PersonalLanguageSnapshot.unpack("garbage".toByteArray()))
    }

    @Test fun atomicWriteKeepsPreviousGenerationAndFallsBackWhenCurrentIsCorrupt() {
        val dir = File(System.getProperty("java.io.tmpdir"), "hex-snapshot-test-${System.nanoTime()}")
        try {
            assertTrue(dir.mkdirs())
            val target = File(dir, "personal-language.bin")
            val one = PersonalLanguageSnapshot.pack("v3\nU\tes\thola\t1.0\t1\t1\n")
            val two = PersonalLanguageSnapshot.pack("v3\nU\tes\tadios\t1.0\t2\t1\n")
            assertTrue(PersonalLanguageSnapshot.writeAtomic(target, one))
            assertTrue(PersonalLanguageSnapshot.writeAtomic(target, two))
            val prev = File(dir, "personal-language.bin.prev")
            assertTrue(prev.isFile)
            assertEquals("v3\nU\tes\tadios\t1.0\t2\t1\n", PersonalLanguageSnapshot.unpack(target.readBytes()))
            assertEquals("v3\nU\tes\thola\t1.0\t1\t1\n", PersonalLanguageSnapshot.unpack(prev.readBytes()))

            // Corrupt the current file: readObject falls back to the previous good generation.
            target.writeBytes(byteArrayOf(1, 2, 3, 4))
            val recovered = PersonalLanguageSnapshot.readObject(target) { PersonalLanguageSnapshot.unpack(it) != null }
            assertNotNull(recovered)
            assertEquals("v3\nU\tes\thola\t1.0\t1\t1\n", PersonalLanguageSnapshot.unpack(recovered!!))

            // Both corrupt: returns null instead of guessing.
            prev.writeBytes(byteArrayOf(9, 9))
            assertNull(PersonalLanguageSnapshot.readObject(target) { PersonalLanguageSnapshot.unpack(it) != null })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun snapshotRoundTripKeepsSkipSurfacesAndLearnedWords() {
        var dayNow = 100L
        val model = PersonalLanguageModel { dayNow * day }
        repeat(3) {
            model.record("es", "la", "Zorbex", sentenceStart = false)
        }
        repeat(2) {
            model.record("es", "es", "grande", beforePrevious = "casa")
            model.record("es", "muy", "grande", beforePrevious = "casa")
        }
        val text = model.serialize()
        val restored = PersonalLanguageModel.deserialize(PersonalLanguageSnapshot.unpack(PersonalLanguageSnapshot.pack(text))) { dayNow * day }
        assertTrue(restored.isLearned("es", "zorbex"))
        assertTrue("Zorbex" in restored.learnedWords("es"))
        assertEquals(listOf("grande"), restored.nextWords("es", "roja", 3, beforePrevious = "casa"))
        dayNow = 300
        assertFalse(restored.isLearned("es", "zorbex"))
    }
}
