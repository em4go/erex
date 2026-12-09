package ly.anoma.hex.keyboard

/** Shift as a small state machine, after iPhone Hex's ShiftStateMachine. Shift acts on touch-down, so
 * a held shift and a letter (a chord) type a capital and shift goes off when it lifts; two taps
 * within [DOUBLE_TAP_MS] lock it (Gboard on a Pixel 8 emulator: 0.22 s locked, 0.37 s didn't); a tap
 * while locked unlocks. A long press is one shift, as on Gboard. */
internal class ShiftState {
    enum class Mode { Off, On, Locked }
    companion object {
        const val DOUBLE_TAP_MS = 300L

        /** Cycles case of selected [text]: lowercase -> Title Case -> UPPERCASE -> lowercase.
         * Returns null when [text] contains no letters. */
        fun cycleCase(text: String, locale: java.util.Locale = java.util.Locale.ROOT): String? {
            if (text.none { it.isLetter() }) return null
            val lower = text.lowercase(locale)
            val upper = text.uppercase(locale)
            val titled = buildString(lower.length) {
                var capNext = true
                for (c in lower) {
                    if (c.isLetter()) {
                        append(if (capNext) c.titlecase(locale) else c.toString())
                        capNext = false
                    } else {
                        append(c)
                        capNext = true
                    }
                }
            }
            return when (text) {
                lower -> if (titled != text) titled else upper
                upper -> lower
                titled -> upper
                else -> titled
            }
        }
    }
    var mode = Mode.Off
        private set
    var held = false
        private set
    var manual = false
        private set
    private var typedWhileHeld = false
    private var lastTapDown = -1L

    val uppercase get() = mode != Mode.Off || held
    val locked get() = mode == Mode.Locked
    /** Whether sliding on the space bar should extend selection: either Shift is held (chord) or
     * was tapped manually (not auto-capitalisation or caps lock). */
    val selectsOnCursorSlide get() = held || (mode == Mode.On && manual)

    fun down(now: Long) {
        held = true; typedWhileHeld = false
        when {
            mode == Mode.Locked -> { mode = Mode.Off; manual = false; lastTapDown = -1 }
            lastTapDown >= 0 && now - lastTapDown < DOUBLE_TAP_MS -> { mode = Mode.Locked; manual = false; lastTapDown = -1 }
            else -> {
                val nextOn = mode == Mode.Off
                mode = if (nextOn) Mode.On else Mode.Off
                manual = nextOn
                lastTapDown = now
            }
        }
    }

    /** A chord (a letter typed while held) neither stays on nor counts towards a double tap. */
    fun up() {
        held = false
        if (typedWhileHeld) { typedWhileHeld = false; lastTapDown = -1; if (mode != Mode.Locked) { mode = Mode.Off; manual = false } }
    }

    /** A character went in. */
    fun typed() {
        if (held) typedWhileHeld = true else if (mode == Mode.On) mode = Mode.Off
        manual = false
        lastTapDown = -1
    }

    /** Auto-capitalisation after an edit or a field change; leaves caps lock and a held shift alone. */
    fun auto(capitalize: Boolean) { if (mode != Mode.Locked && !held) { mode = if (capitalize) Mode.On else Mode.Off; manual = false } }

    fun reset() { mode = Mode.Off; held = false; manual = false; typedWhileHeld = false; lastTapDown = -1 }
    fun forgetTap() { lastTapDown = -1 }
}
