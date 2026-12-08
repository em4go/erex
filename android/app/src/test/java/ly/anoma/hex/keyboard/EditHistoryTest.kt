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

    @Test fun coalescesATypingRunButStartsANewWord() {
        val h = EditHistory()
        h.recordInsertion("h", newGroup = true, cursorBefore = 0, cursorAfter = 1)
        h.recordInsertion("o", newGroup = false, cursorBefore = 1, cursorAfter = 2)
        h.recordInsertion(" ", newGroup = false, cursorBefore = 2, cursorAfter = 3)
        h.recordInsertion("m", newGroup = true, cursorBefore = 3, cursorAfter = 4)

        assertEquals(EditHistory.Entry("", "m", 3, 4, typing = true), h.popUndo())
        assertEquals(EditHistory.Entry("", "ho ", 0, 3, typing = true), h.popUndo())
    }

    @Test fun coalescesConsecutiveBackspacesAsOneDeletion() {
        val h = EditHistory()
        h.recordDeletion("o", cursorBefore = 2, cursorAfter = 1)
        h.recordDeletion("h", cursorBefore = 1, cursorAfter = 0)

        assertEquals(EditHistory.Entry("ho", "", 2, 0, typing = true), h.popUndo())
    }

    @Test fun recordingAfterUndoClearsRedo() {
        val h = EditHistory()
        h.recordInsertion("a", newGroup = true, cursorBefore = 0, cursorAfter = 1)
        h.popUndo()
        assertTrue(h.canRedo)
        h.recordInsertion("b", newGroup = true, cursorBefore = 0, cursorAfter = 1)
        assertFalse(h.canRedo)
    }
}
