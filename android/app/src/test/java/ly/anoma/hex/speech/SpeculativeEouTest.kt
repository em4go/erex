package ly.anoma.hex.speech

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeculativeEouTest {
    private val rate = 16_000
    private val block = rate / 25 // 40 ms

    @Test fun firesStartAfterMinSpeechAndPause() {
        val tracker = SpeculativeEouTracker(rate)
        var pos = 0
        // 800 ms of voiced speech (20 blocks)
        repeat(20) {
            pos += block
            assertEquals(SpeculativeEouAction.None, tracker.block(0, pos, pos, isVoiced = true))
        }
        val speechEnd = pos
        // 360 ms of silence (9 blocks): still under 380 ms threshold
        repeat(9) {
            pos += block
            assertEquals(SpeculativeEouAction.None, tracker.block(0, speechEnd, pos, isVoiced = false))
        }
        // 400 ms of silence (10th block): triggers Start once
        pos += block
        assertEquals(SpeculativeEouAction.Start, tracker.block(0, speechEnd, pos, isVoiced = false))
        // Subsequent silent blocks stay None
        pos += block
        assertEquals(SpeculativeEouAction.None, tracker.block(0, speechEnd, pos, isVoiced = false))
    }

    @Test fun doesNotFireOnShortSpeechOrMidSpeechPause() {
        val tracker = SpeculativeEouTracker(rate)
        var pos = 0
        // Only 600 ms of speech (under 800 ms)
        repeat(15) {
            pos += block
            assertEquals(SpeculativeEouAction.None, tracker.block(0, pos, pos, isVoiced = true))
        }
        val speechEnd = pos
        repeat(20) {
            pos += block
            assertEquals(SpeculativeEouAction.None, tracker.block(0, speechEnd, pos, isVoiced = false))
        }
    }

    @Test fun abortsImmediatelyWhenVoiceResumesAndRearmsOnNextPause() {
        val tracker = SpeculativeEouTracker(rate)
        var pos = 0
        repeat(25) {
            pos += block
            tracker.block(0, pos, pos, isVoiced = true)
        }
        var speechEnd = pos
        var started = false
        repeat(10) {
            pos += block
            if (tracker.block(0, speechEnd, pos, isVoiced = false) == SpeculativeEouAction.Start) started = true
        }
        assertEquals(true, started)

        // User resumes speaking: immediate Abort
        pos += block
        assertEquals(SpeculativeEouAction.Abort, tracker.block(0, pos, pos, isVoiced = true))
        speechEnd = pos

        // Another >=380 ms pause re-arms and fires Start again
        var restarted = false
        repeat(10) {
            pos += block
            if (tracker.block(0, speechEnd, pos, isVoiced = false) == SpeculativeEouAction.Start) restarted = true
        }
        assertEquals(true, restarted)
    }

    @Test fun resetClearsArmedStateCleanly() {
        val tracker = SpeculativeEouTracker(rate)
        var pos = 0
        repeat(25) {
            pos += block
            tracker.block(0, pos, pos, isVoiced = true)
        }
        val speechEnd = pos
        repeat(10) {
            pos += block
            tracker.block(0, speechEnd, pos, isVoiced = false)
        }
        tracker.reset()
        // Voiced block after reset does NOT emit Abort
        assertEquals(SpeculativeEouAction.None, tracker.block(0, block, block, isVoiced = true))
    }

    @Test fun doesNotFirePastMaxSegMs() {
        val tracker = SpeculativeEouTracker(rate, maxSegMs = 2_000)
        val speechEnd = rate // 1.0 s
        val pastMax = rate * 2 + block // 2.04 s
        assertEquals(SpeculativeEouAction.None, tracker.block(0, speechEnd, pastMax, isVoiced = false))
    }
}
