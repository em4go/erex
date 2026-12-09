package ly.anoma.hex.keyboard

/** Tracks automatic return from the symbol pages (?123 / =<) back to letters (ABC), plus
 * double-tap locking on ?123. */
internal class SymbolReturn {
    companion object {
        const val DOUBLE_TAP_MS = 300L
        private const val IMMEDIATE_RETURN = "¿¡"
        private const val SPACE_RETURN = ",.!?;:…)]}\"'”’»›%°€\$£¥¢ªº™®©‰§—–"

        fun returnsImmediately(c: Char): Boolean = c in IMMEDIATE_RETURN
        fun returnsOnSpace(c: Char): Boolean = c in SPACE_RETURN
    }

    var locked: Boolean = false
        private set
    private var lastTapDown: Long = -1L
    private var lastTyped: Char? = null

    /** Handles a tap on ?123 / ABC. Returns whether symbols should be active after the tap. */
    fun onModeTap(inSymbols: Boolean, now: Long): Boolean {
        if (!inSymbols) {
            locked = false
            lastTyped = null
            lastTapDown = now
            return true
        }
        if (!locked && lastTyped == null && lastTapDown >= 0 && (now - lastTapDown) in 1L..DOUBLE_TAP_MS) {
            locked = true
            lastTapDown = -1L
            return true
        }
        reset()
        return false
    }

    fun onMoreSymbols() {
        lastTapDown = -1L
    }

    /** Records a character/string typed while in symbols; returns true if the keyboard should
     * return immediately to letters. */
    fun onTyped(text: String, autoSpaced: Boolean = false, wrapped: Boolean = false): Boolean {
        lastTapDown = -1L
        lastTyped = text.lastOrNull()
        return !locked && (wrapped || autoSpaced || (text.length == 1 && returnsImmediately(text[0])))
    }

    fun onSpace(): Boolean {
        lastTapDown = -1L
        val c = lastTyped
        return !locked && c != null && returnsOnSpace(c)
    }

    fun onLineBreak(): Boolean {
        lastTapDown = -1L
        val c = lastTyped
        return !locked && c != null && returnsOnSpace(c)
    }

    fun onDelete() {
        lastTapDown = -1L
        lastTyped = null
    }

    fun reset() {
        locked = false
        lastTapDown = -1L
        lastTyped = null
    }
}
