package ly.anoma.hex.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditHistoryTest {
    @Test fun recordsPopsUndoAndRedoInOrder() {
        val h = EditHistory(maxEntries = 3)
        assertFalse(h.canUndo)
        assertFalse(h.canRedo)

        h.record("a", "b")
        h.record("b", "c")
        h.record("c", "d")
        h.record("d", "e") // evicts ("a", "b")
        assertTrue(h.canUndo)

        assertEquals(EditHistory.Entry("d", "e"), h.popUndo())
        assertEquals(EditHistory.Entry("c", "d"), h.popUndo())
        assertEquals(EditHistory.Entry("b", "c"), h.popUndo())
        assertNull(h.popUndo())
        assertFalse(h.canUndo)
        assertTrue(h.canRedo)

        assertEquals(EditHistory.Entry("b", "c"), h.popRedo())
        // Recording a new edit clears the redo stack.
        h.record("c", "x")
        assertFalse(h.canRedo)
    }

    @Test fun ignoresNoOpAndClearsAll() {
        val h = EditHistory()
        h.record("same", "same")
        assertFalse(h.canUndo)
        h.record("x", "y")
        h.clear()
        assertFalse(h.canUndo)
        assertFalse(h.canRedo)
    }
}
