package ly.anoma.hex.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fase 2 step 1: segments seal at real pauses while recording continues, so long dictations decode
 * overlapped with speech and the old 60 s cap is gone. Short dictations never seal (old path). */
class PauseSegmenterTest {
    private val rate = 16_000
    private val block = rate / 25 // 40 ms, as MicCapture reads

    /** Emulates the recorder: segment-local positions, buffer+segmenter reset after each seal. */
    private class Rig(val rate: Int, val block: Int) {
        val seg = PauseSegmenter(rate)
        val hard = mutableListOf<Boolean>()
        private var local = 0
        private var total = 0

        fun feed(seconds: Double, voiced: Boolean): List<Int> {
            val seals = mutableListOf<Int>()
            repeat((seconds * rate / block).toInt()) {
                val sealed = seg.block(local, block, voiced)
                local += block
                total += block
                if (sealed) {
                    seals += total
                    hard += seg.lastWasHard
                    seg.reset()
                    local = 0
                }
            }
            return seals
        }
    }

    @Test fun aRealPauseAfterEnoughSpeechSealsOnce() {
        val rig = Rig(rate, block)
        assertEquals(emptyList<Int>(), rig.feed(10.0, voiced = true))
        val seals = rig.feed(1.0, voiced = false)
        assertEquals(1, seals.size)
        // Sealed about 700 ms into the pause, not at its start.
        val intoPause = seals[0] - 10 * rate
        assertTrue(intoPause in rate * 600 / 1000..rate * 800 / 1000)
    }

    @Test fun aBriefPauseDoesNotSeal() {
        val rig = Rig(rate, block)
        rig.feed(10.0, voiced = true)
        assertEquals(emptyList<Int>(), rig.feed(0.3, voiced = false))
        // Speech resumes: still one segment.
        assertEquals(emptyList<Int>(), rig.feed(3.0, voiced = true))
    }

    @Test fun aPauseTooEarlyDoesNotSeal() {
        // The first segment can seal from 3 s total after a real pause, not before.
        val rig = Rig(rate, block)
        rig.feed(1.0, voiced = true)
        assertEquals(emptyList<Int>(), rig.feed(1.5, voiced = false))
        assertTrue(rig.feed(0.4, voiced = false).isEmpty())
    }

    @Test fun theFirstPauseAfterThreeSecondsSealsTheFirstSegment() {
        val rig = Rig(rate, block)
        rig.feed(4.0, voiced = true)
        val seals = rig.feed(1.0, voiced = false)
        assertEquals(1, seals.size)
        assertTrue(seals[0] in rate * 4600 / 1000..rate * 4800 / 1000)
        assertEquals(listOf(false), rig.hard)
    }

    @Test fun continuousSpeechSealsAtTheHardBound() {
        val rig = Rig(rate, block)
        val seals = rig.feed(31.0, voiced = true)
        assertEquals(1, seals.size)
        assertTrue(seals[0] >= rate * SEGMENT_HARD_MS / 1000)
        assertTrue(seals[0] < rate * (SEGMENT_HARD_MS + 100) / 1000)
        assertEquals(listOf(true), rig.hard)
    }

    @Test fun continuousSilenceNeverSeals() {
        // The hard bound must not queue decodes of pure silence: with no voiced block ever, nothing seals
        // (the recorder discards the filled buffer and keeps listening instead).
        val rig = Rig(rate, block)
        assertEquals(emptyList<Int>(), rig.feed(56.0, voiced = false))
    }

    @Test fun aShortDictationNeverSeals() {
        // A dictation shorter than the first minimum (3 s) stays on the single final decode path.
        val rig = Rig(rate, block)
        assertEquals(emptyList<Int>(), rig.feed(2.0, voiced = true))
        assertEquals(emptyList<Int>(), rig.feed(0.9, voiced = false))
    }

    @Test fun afterASealTheNextSegmentStartsFresh() {
        val rig = Rig(rate, block)
        rig.feed(10.0, voiced = true)
        assertEquals(1, rig.feed(1.0, voiced = false).size)
        // New segment: early speech + a pause cannot re-seal below the minimum again.
        assertEquals(emptyList<Int>(), rig.feed(3.0, voiced = true))
        assertEquals(emptyList<Int>(), rig.feed(1.0, voiced = false))
        // But another real pause after enough new speech seals again.
        rig.feed(5.0, voiced = true)
        assertEquals(1, rig.feed(1.0, voiced = false).size)
    }
}
