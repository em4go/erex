package ly.anoma.hex.keyboard

/**
 * Bounded multi-step edit history for general Undo / Redo in the keyboard strip.
 * Cleared whenever focus moves to another field, and disabled in password or TYPE_NULL fields.
 */
internal class EditHistory(private val maxEntries: Int = 30) {
    data class Entry(val before: String, val after: String)

    private val undoStack = ArrayDeque<Entry>()
    private val redoStack = ArrayDeque<Entry>()

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    fun record(before: String, after: String) {
        if (before == after) return
        if (undoStack.size >= maxEntries) undoStack.removeFirst()
        undoStack.addLast(Entry(before, after))
        redoStack.clear()
    }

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
}
