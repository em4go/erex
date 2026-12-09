package ly.anoma.hex.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Labs › Keyboard › Cursor speed: more travel per character is slower, and the three steps keep Normal as the
 * gesture the keyboard always had. */
class CursorSpeedTest {
    @Test fun stopsAreOrderedAndDefaultToNormal() {
        assertEquals(1f, CursorSpeed.Normal.scale)
        assertTrue(CursorSpeed.Slow.scale > CursorSpeed.Normal.scale)
        assertTrue(CursorSpeed.Fast.scale < CursorSpeed.Normal.scale)
        assertEquals(CursorSpeed.Normal, CursorSpeed.of(null))
        assertEquals(CursorSpeed.Slow, CursorSpeed.of("slow"))
        assertEquals(CursorSpeed.Fast, CursorSpeed.of("fast"))
    }

    @Test fun fasterSpeedMovesFurtherForTheSameSlide() {
        val normal = SpaceGesture(start = 45f, step = 33f, stillSlop = 21f)
        val fast = SpaceGesture(start = 45f * CursorSpeed.Fast.scale, step = 33f * CursorSpeed.Fast.scale, stillSlop = 21f)
        normal.down(0f, 0f, 0L)
        fast.down(0f, 0f, 0L)
        // 100 px: Normal's first character at 45 and one more every 33 -> 2; Fast starts at 31.5 and steps 23.1 -> 3.
        assertEquals(CursorMove(2, 0), normal.move2D(100f, 0f, 250L))
        assertEquals(CursorMove(3, 0), fast.move2D(100f, 0f, 250L))
    }
}
