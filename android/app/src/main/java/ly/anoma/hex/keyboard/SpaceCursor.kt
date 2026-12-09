package ly.anoma.hex.keyboard

import android.view.KeyEvent
import java.text.BreakIterator
import kotlin.math.abs
import kotlin.math.sign

/** The space bar's touch, as Gboard's (black box, Pixel 8 emulator, API 36): a slide moves the cursor
 * along the line at once, one character after [start] of travel and one more each [step]; a press
 * that lifts within [QUICK_MS] types a space however far it drifted (Gboard: 150 ms always, 200 ms
 * for short drifts), and so does any press that never
 * moved the cursor. Only Hex's long press differs: held still, it opens the dictation-language menu, or with
 * Labs › Keyboard › Hold space to move the cursor it becomes a trackpad ([hold]), as iPhone Hex's space bar. */
internal data class CursorMove(val horizontal: Int, val vertical: Int)

internal class SpaceGesture(
    private val start: Float,
    private val step: Float,
    private val stillSlop: Float,
    private val verticalStart: Float = start * 2f,
    private val verticalStep: Float = step * 2.2f,
) {
    companion object { const val QUICK_MS = 180L }
    var sliding = false
        private set
    /** Held still past the hold delay with Labs › Keyboard › Hold space to move the cursor on ([hold]). */
    var held = false
        private set
    private var originX = 0f
    private var lastX = 0f
    private var originY = 0f
    private var lastY = 0f
    private var downAt = 0L
    private var moved = 0f

    fun down(x: Float, y: Float, time: Long) {
        sliding = false; held = false; originX = x; lastX = x; originY = y; lastY = y; downAt = time; moved = 0f
    }

    /** The finger moved: 2D cursor deltas (horizontal characters, vertical lines), or null until sliding starts. */
    fun move2D(x: Float, y: Float, time: Long): CursorMove? {
        val dx = x - originX
        val dy = y - originY
        lastX = x
        lastY = y
        if (held) {
            return CursorMove(
                dx.sign.toInt() * (abs(dx) / step).toInt(),
                dy.sign.toInt() * (abs(dy) / verticalStep).toInt(),
            )
        }
        moved = maxOf(moved, abs(dx), abs(dy))
        if (!sliding && time - downAt >= QUICK_MS && (abs(dx) >= start || abs(dy) >= verticalStart)) sliding = true
        if (!sliding) return null
        return CursorMove(dx.sign.toInt() * characters(abs(dx)), dy.sign.toInt() * lines(abs(dy)))
    }

    /** The finger moved: how many characters the cursor should be from where it was, or null until it slides. */
    fun move(x: Float, y: Float, time: Long): Int? = move2D(x, y, time)?.horizontal

    fun characters(distance: Float) = if (distance < start) 0 else ((distance - start) / step).toInt() + 1

    fun lines(distance: Float) = if (distance < verticalStart) 0 else ((distance - verticalStart) / verticalStep).toInt() + 1

    /** The press was held still past the hold delay: the bar is a trackpad from where the finger is now, as iPhone
     * Hex's (one character each [step], no [start] to travel first), and lifting types nothing, moved or not. */
    fun hold() { held = true; sliding = true; originX = lastX; originY = lastY }

    /** Still enough for a long press to mean the menu. */
    val still get() = moved < stillSlop

    /** The finger lifted: true when the press types its space. */
    fun up() = !sliding
}

/** Moves the cursor (or extends selection when [selecting]) whole characters (grapheme clusters) and lines from
 * where a slide began. Vertical steps and unreadable/password/key-event editors use arrow keys (with Shift meta
 * when [selecting]). */
internal class CursorSlide(
    private val target: KeyboardTextTarget,
    start: Int,
    end: Int,
    readable: Boolean,
    val selecting: Boolean = false,
) {
    private val window = 2000
    private val left: IntArray
    private val right: IntArray
    private var useArrows = !readable || start < 0 || end < 0
    private val originStart: Int
    private val originEnd: Int
    private val anchor: Int
    private var atX = 0
    private var atY = 0

    init {
        val beforeText = if (useArrows) "" else target.before(window).orEmpty()
        val afterText = if (useArrows) "" else target.after(window).orEmpty()
        val low = minOf(start, end)
        val high = maxOf(start, end)
        originStart = if (useArrows) 0 else maxOf(low, beforeText.length)
        originEnd = if (useArrows) 0 else maxOf(high, originStart)
        anchor = if (start > end) originEnd else originStart
        left = if (useArrows) IntArray(0) else boundaries(beforeText, backwards = true)
        right = if (useArrows) IntArray(0) else boundaries(afterText, backwards = false)
    }

    /** Moves horizontally [characters] from the origin; true when the cursor/selection changed. */
    fun moveTo(characters: Int): Boolean = moveTo(characters, 0)

    /** Moves [characters] horizontally and [lines] vertically; true when the cursor/selection changed. */
    fun moveTo(characters: Int, lines: Int): Boolean {
        var moved = false
        if (lines != atY) {
            if (!useArrows) {
                useArrows = true
                atX = characters
            }
            while (atY > lines) { target.sendKey(KeyEvent.KEYCODE_DPAD_UP, shifted = selecting); atY-- }
            while (atY < lines) { target.sendKey(KeyEvent.KEYCODE_DPAD_DOWN, shifted = selecting); atY++ }
            moved = true
        }
        if (useArrows) {
            if (characters != atX) {
                while (atX > characters) { target.sendKey(KeyEvent.KEYCODE_DPAD_LEFT, shifted = selecting); atX-- }
                while (atX < characters) { target.sendKey(KeyEvent.KEYCODE_DPAD_RIGHT, shifted = selecting); atX++ }
                moved = true
            }
            return moved
        }
        val next = characters.coerceIn(-left.size, right.size)
        if (next != atX) {
            atX = next
            if (selecting) {
                when {
                    next < 0 -> target.setSelection(anchor, (originStart - left[-next - 1]).coerceIn(0, originStart))
                    next > 0 -> target.setSelection(anchor, originEnd + right[next - 1])
                    else -> target.setSelection(originStart, originEnd)
                }
            } else {
                when {
                    next < 0 -> {
                        val pos = (originStart - left[-next - 1]).coerceIn(0, originStart)
                        target.setSelection(pos, pos)
                    }
                    next > 0 -> {
                        val pos = originEnd + right[next - 1]
                        target.setSelection(pos, pos)
                    }
                    else -> target.setSelection(originStart, originEnd)
                }
            }
            moved = true
        }
        return moved
    }

    private companion object {
        /** UTF-16 distances from the cursor to each character boundary, nearest first. */
        fun boundaries(text: String, backwards: Boolean): IntArray {
            if (text.isEmpty()) return IntArray(0)
            val it = BreakIterator.getCharacterInstance().apply { setText(text) }
            val out = ArrayList<Int>()
            if (backwards) {
                var p = it.last()
                while (true) { p = it.previous(); if (p == BreakIterator.DONE) break; out.add(text.length - p) }
            } else {
                var p = it.first()
                while (true) { p = it.next(); if (p == BreakIterator.DONE) break; out.add(p) }
            }
            return out.toIntArray()
        }
    }
}
