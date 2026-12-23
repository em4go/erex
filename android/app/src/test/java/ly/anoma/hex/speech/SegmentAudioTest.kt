package ly.anoma.hex.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SegmentAudioTest {
    private val rate = 16_000

    @Test fun quietestCutFindsAQuietWindowBeforeTheHardBound() {
        val pcm = ShortArray(rate * 31) { 1_000 }
        val quiet = rate * 28
        pcm.fill(0, quiet, quiet + rate * 100 / 1000)
        val cut = quietestCut(pcm, rate * 30, rate, minStart = rate * 20)
        assertTrue(cut in quiet..quiet + rate / 25)
    }

    @Test fun quietestCutLeavesTheSegmentAloneWhenThereIsNoRoom() {
        val pcm = ShortArray(rate * 10) { 1_000 }
        assertEquals(rate * 10, quietestCut(pcm, rate * 10, rate, minStart = rate * 10))
        assertEquals(0, quietestCut(pcm, 0, rate))
    }
}
