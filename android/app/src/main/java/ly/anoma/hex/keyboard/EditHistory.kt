package ly.anoma.hex.keyboard

/**
 * Bounded multi-step edit history for general Undo / Redo in the keyboard strip.
 * Cleared whenever focus moves to another field, and disabled in password or TYPE_NULL fields.
 *
 * Every entry remembers the caret it left, so an undo or redo only applies where the edit
 * happened. Typing runs coalesce: one undo removes the word just typed (with its space or
 * closing mark), and consecutive backspaces undo together as one deletion.
 */
internal class EditHistory(private val maxEntries: Int = 30) {
    data class Entry(
        val before: String,
        val after: String,
        val cursorBefore: Int = -1,
        val cursorAfter: Int = -1,
        val typing: Boolean = false,
    )

    private val undoStack = ArrayDeque<Entry>()
    private val redoStack = ArrayDeque<Entry>()

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    fun record(before: String, after: String) = record(before, after, cursorBefore = -1, cursorAfter = -1)

    fun record(before: String, after: String, cursorBefore: Int, cursorAfter: Int) {
        if (before == after) return
        push(Entry(before, after, cursorBefore, cursorAfter))
    }

    /** A character, space or mark typed at the caret. [newGroup] starts a new undo step (the first
     * character of a word); otherwise the run continues and one undo removes it whole. */
    fun recordInsertion(text: String, newGroup: Boolean, cursorBefore: Int, cursorAfter: Int) {
        if (text.isEmpty() || cursorBefore < 0 || cursorAfter < 0) return
        val top = undoStack.lastOrNull()
        if (!newGroup && top != null && top.typing && top.before.isEmpty() && top.after.isNotEmpty() &&
            top.cursorAfter == cursorBefore) {
            undoStack.removeLast()
            undoStack.addLast(top.copy(after = top.after + text, cursorAfter = cursorAfter))
            redoStack.clear()
        } else {
            push(Entry("", text, cursorBefore, cursorAfter, typing = true))
        }
    }

    /** Text deleted before the caret. Consecutive backspaces coalesce into one deletion, so one
     * undo restores the run. */
    fun recordDeletion(text: String, cursorBefore: Int, cursorAfter: Int) {
        if (text.isEmpty() || cursorBefore < 0 || cursorAfter < 0) return
        val top = undoStack.lastOrNull()
        if (top != null && top.typing && top.after.isEmpty() && top.before.isNotEmpty() && top.cursorAfter == cursorBefore) {
            undoStack.removeLast()
            undoStack.addLast(top.copy(before = text + top.before, cursorAfter = cursorAfter))
            redoStack.clear()
            return
        }
        push(Entry(text, "", cursorBefore, cursorAfter, typing = true))
    }

    fun peekUndo(): Entry? = undoStack.lastOrNull()

    fun peekRedo(): Entry? = redoStack.lastOrNull()

    fun popUndo(): Entry? = undoStack.removeLastOrNull()?.also { redoStack.addLast(it) }

    fun popRedo(): Entry? = redoStack.removeLastOrNull()?.also { undoStack.addLast(it) }

    fun dropTopUndo() {
        undoStack.removeLastOrNull()
    }

    fun dropTopRedo() {
        redoStack.removeLastOrNull()
    }

    fun clear() {
        undoStack.clear()
        redoStack.clear()
    }

    private fun push(entry: Entry) {
        if (undoStack.size >= maxEntries) undoStack.removeFirst()
        undoStack.addLast(entry)
        redoStack.clear()
    }
}
