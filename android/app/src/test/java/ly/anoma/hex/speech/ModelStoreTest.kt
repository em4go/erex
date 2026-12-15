package ly.anoma.hex.speech

import java.io.File
import java.io.FileOutputStream
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Delete download while a transfer runs: a download asked for at once starts, and the stopped transfer, still unwinding,
 * never touches the new one's part file or state. No network: the transfers are their start, file access and end. */
class ModelStoreTest {
    private val store = ModelStore.english
    private fun part(dir: File) = File(dir, store.fileName.substringBeforeLast('.') + ".part")

    @Test fun aDownloadAskedForRightAfterADeleteStartsAndTheStoppedOneLeavesItsFileAlone() {
        val dir = createTempDirectory().toFile()
        val part = part(dir)
        val old = store.begin()
        store.owned(old) { part.writeBytes(byteArrayOf(9, 9)) }
        assertTrue(store.downloading)
        store.deleteIn(dir)
        assertFalse("a delete frees the store at once", store.downloading)
        assertFalse(part.exists())
        val new = store.begin()
        store.owned(new) { part.writeBytes(byteArrayOf(1, 2, 3)) }
        // The stopped transfer can't delete, truncate or write the new one's part file.
        assertThrows(ModelStore.Deleted::class.java) { store.owned(old) { part.delete() } }
        assertThrows(ModelStore.Deleted::class.java) { store.owned(old) { FileOutputStream(part, false).close() } }
        assertEquals(3L, part.length())
        // Its end leaves the new download's file and state alone; the new one's own end frees the store.
        assertTrue(store.endedStopped(old, dir))
        assertTrue(part.exists())
        assertTrue(store.downloading)
        assertFalse(store.endedStopped(new, dir))
        assertFalse(store.downloading)
        store.deleteIn(dir)
    }

    @Test fun aStoppedTransferWithNothingAfterItClearsWhatItWroteLast() {
        val dir = createTempDirectory().toFile()
        val part = part(dir)
        val old = store.begin()
        store.deleteIn(dir)
        part.writeBytes(byteArrayOf(1)) // a last write already under way when the delete came
        assertTrue(store.endedStopped(old, dir))
        assertFalse(part.exists())
        assertEquals(ModelStore.State.Available, store.state.value)
        assertFalse(store.downloading)
    }

    @Test fun aVerifiedFileIsRememberedAndATouchedOrChangedOneIsCheckedAgain() {
        val dir = createTempDirectory().toFile()
        val hash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad" // SHA-256("abc").
        val tiny = ModelStore("tiny", 3L, hash, "https://example.test/tiny", "bin")
        val file = File(dir, tiny.fileName)
        val marker = File(dir, "${tiny.fileName}.verified")
        file.writeText("abc")
        val firstModified = file.lastModified()
        assertEquals(file, tiny.verifiedIn(dir))
        assertTrue(marker.isFile)
        assertEquals("3:${firstModified}:$hash", marker.readText())
        // A new process (a new store instance) accepts the marker for the unchanged file.
        val next = ModelStore("tiny", 3L, hash, "https://example.test/tiny", "bin")
        assertEquals(file, next.verifiedIn(dir))
        // A new mtime fails the marker: the file is hashed again and the marker is rewritten for it.
        file.setLastModified(firstModified + 2_000)
        val touched = ModelStore("tiny", 3L, hash, "https://example.test/tiny", "bin")
        assertEquals(file, touched.verifiedIn(dir))
        assertEquals("3:${firstModified + 2_000}:$hash", marker.readText())
        // A different file of the right size with a new mtime fails the marker and is deleted.
        file.writeText("abd")
        file.setLastModified(firstModified + 4_000)
        val afterChange = ModelStore("tiny", 3L, hash, "https://example.test/tiny", "bin")
        assertNull(afterChange.verifiedIn(dir))
        assertFalse(file.exists())
        assertFalse(marker.exists())
        // deleteIn removes a marker left by an earlier verification.
        file.writeText("abc")
        assertEquals(file, afterChange.verifiedIn(dir))
        assertTrue(marker.isFile)
        afterChange.deleteIn(dir)
        assertFalse(marker.exists())
    }
}
