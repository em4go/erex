package ly.anoma.hex.speech

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ported seam-window planning from desktop Hex's pause_seams.rs. */
class SegmentSeamsTest {
    @Test fun onlyTheSeamAfterAQuestionMarkIsDecodedAgain() {
        val asked = listOf("Can you check whether the backup finished?")
        // With no following piece the last piece may end in a real question: no seam.
        assertTrue(SegmentSeams.windows(asked, emptyList()).isEmpty())
        assertEquals(listOf(SegmentSeams.Window(0, 2)),
            SegmentSeams.windows(asked + "Then send the log.", emptyList()))
        val early = listOf("Did it work?", "Then send the log.", "And close it.")
        assertEquals(listOf(SegmentSeams.Window(0, 2)), SegmentSeams.windows(early, emptyList()))
        val chained = listOf("One?", "Two?", "three.", "Four.", "Five？", "six.")
        assertEquals(listOf(SegmentSeams.Window(0, 3), SegmentSeams.Window(4, 6)),
            SegmentSeams.windows(chained, emptyList()))
        val toTail = listOf("One.", "Two?", "Three?")
        assertEquals(listOf(SegmentSeams.Window(1, 3)), SegmentSeams.windows(toTail, emptyList()))
        assertTrue(SegmentSeams.windows(listOf("we should probably do", "onboarding audits."), emptyList()).isEmpty())
    }

    @Test fun nonFinalEllipsesProduceSeamWindowsAndFinalEllipsesDoNot() {
        assertTrue(SegmentSeams.windows(listOf("Wait..."), emptyList()).isEmpty())
        assertTrue(SegmentSeams.windows(listOf("Espera…"), emptyList()).isEmpty())
        assertEquals(listOf(SegmentSeams.Window(0, 2)),
            SegmentSeams.windows(listOf("Mientras yo hablo...", "y sigue la frase."), emptyList()))
        assertEquals(listOf(SegmentSeams.Window(0, 2)),
            SegmentSeams.windows(listOf("me está clavando…", "y no tiene sentido."), emptyList()))
        assertEquals(listOf(SegmentSeams.Window(0, 3)),
            SegmentSeams.windows(listOf("uno...", "dos…", "tres."), emptyList()))
    }

    @Test fun aGapDecodesAgainWithOnlyItsNeighbours() {
        val words = listOf("One.", "Two.", "", "Four.", "Five.", "Six.")
        assertEquals(listOf(SegmentSeams.Window(1, 4)), SegmentSeams.windows(words, listOf(2)))
        assertEquals(listOf(SegmentSeams.Window(0, 2)), SegmentSeams.windows(listOf("", "Two."), listOf(0)))
        assertEquals(listOf(SegmentSeams.Window(0, 2)), SegmentSeams.windows(listOf("One.", ""), listOf(1)))
        val both = listOf("One.", "", "", "Four.", "Five?", "Six.", "", "Eight.")
        assertEquals(listOf(SegmentSeams.Window(0, 4), SegmentSeams.Window(4, 8)),
            SegmentSeams.windows(both, listOf(1, 2, 6)))
        val asks = listOf("One?", "", "Three.", "Four.", "Five.")
        assertEquals(listOf(SegmentSeams.Window(0, 3)), SegmentSeams.windows(asks, listOf(1)))
    }

    @Test fun aWindowStillAskingGrowsIntoTheNextPieceAndMergesQueuedWindows() {
        val queued = ArrayDeque(listOf(SegmentSeams.Window(2, 4), SegmentSeams.Window(6, 8)))
        assertEquals(SegmentSeams.Window(0, 4), SegmentSeams.grow(SegmentSeams.Window(0, 2), queued))
        assertEquals(listOf(SegmentSeams.Window(6, 8)), queued.toList())
        val alone = ArrayDeque(listOf(SegmentSeams.Window(4, 6)))
        assertEquals(SegmentSeams.Window(0, 3), SegmentSeams.grow(SegmentSeams.Window(0, 2), alone))
        assertEquals(listOf(SegmentSeams.Window(4, 6)), alone.toList())
    }

    @Test fun audioConcatenatesKeptPiecesAndRefusesMissingAudio() {
        val a = shortArrayOf(1, 2)
        val b = shortArrayOf(3)
        val pieces = listOf(SegmentPiece(Heard("a"), a), SegmentPiece(Heard("b"), b), SegmentPiece(Heard("c"), null))
        assertArrayEquals(shortArrayOf(1, 2, 3), SegmentSeams.audio(pieces, SegmentSeams.Window(0, 2)))
        assertNull(SegmentSeams.audio(pieces, SegmentSeams.Window(1, 3)))
        assertArrayEquals(shortArrayOf(1, 2, 3), SegmentSeams.allAudio(pieces))
    }

    @Test fun canMergeSeamRespectsPunctuationGapsAndMaxDuration() {
        val rate = 16_000
        assertTrue(canMergeSeam("¿Y el de Whisper?", rate * 8, rate * 8, rate))
        assertTrue(canMergeSeam("mientras hablo...", rate * 10, rate * 10, rate))
        assertTrue(canMergeSeam("espera…", rate * 10, rate * 14, rate))
        assertTrue(canMergeSeam("", rate * 6, rate * 6, rate))
        assertFalse(canMergeSeam("Todo bien.", rate * 6, rate * 6, rate))
        assertFalse(canMergeSeam("¿Y ahora?", rate * 15, rate * 10, rate))
        assertFalse(canMergeSeam("¿Y ahora?", 0, rate * 5, rate))
        assertFalse(canMergeSeam("¿Y ahora?", rate * 5, 0, rate))
    }
}
