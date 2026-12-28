package ly.anoma.hex.speech

import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pause segmentation and adaptive noise floor (ported from desktop `src/transcription/pause_segmenter.rs`). */
class PauseSegmenterTest {
    private val rate = 16_000
    private val block = rate / 25 // 40 ms, as MicCapture reads

    /** Emulates the recorder: segment-local positions, cutting at cutAt and resetting after each seal. */
    private class Rig(val rate: Int, val block: Int) {
        val seg = PauseSegmenter(rate)
        val hard = mutableListOf<Boolean>()
        val cuts = mutableListOf<Int>()
        private var local = 0
        private var total = 0

        fun feed(seconds: Double, voiced: Boolean): List<Int> {
            val seals = mutableListOf<Int>()
            repeat((seconds * rate / block).toInt()) {
                val sealed = seg.block(local, block, voiced)
                val end = local + block
                local = end
                total += block
                if (sealed) {
                    seals += total
                    cuts += seg.cutAt
                    hard += seg.lastWasHard
                    seg.reset()
                    local = 0
                }
            }
            return seals
        }
    }

    private fun tone(samples: Int, dbFs: Double, dc: Double = 0.0, freq: Double = 440.0): ShortArray {
        val amp = 10.0.pow(dbFs / 20.0) * kotlin.math.sqrt(2.0)
        return ShortArray(samples) { i ->
            val v = (dc + amp * sin(2.0 * PI * freq * i / rate)).coerceIn(-1.0, 1.0)
            (v * 32767.0).toInt().toShort()
        }
    }

    @Test fun aRealPauseAfterMinimumSpeechSealsAtItsMidpoint() {
        val rig = Rig(rate, block)
        assertEquals(emptyList<Int>(), rig.feed(5.0, voiced = true))
        val seals = rig.feed(1.0, voiced = false)
        assertEquals(1, seals.size)
        assertEquals(listOf(false), rig.hard)
        // Sealed about 650 ms into the pause (block-aligned: 680 ms), cut halfway through (~340 ms after speech ended).
        val intoPause = seals[0] - 5 * rate
        assertTrue(intoPause in rate * 640 / 1000..rate * 720 / 1000)
        val cutIntoPause = rig.cuts[0] - 5 * rate
        assertTrue(cutIntoPause in rate * 300 / 1000..rate * 380 / 1000)
    }

    @Test fun aBriefPauseDoesNotSeal() {
        val rig = Rig(rate, block)
        rig.feed(5.0, voiced = true)
        assertEquals(emptyList<Int>(), rig.feed(0.4, voiced = false))
        assertEquals(emptyList<Int>(), rig.feed(3.0, voiced = true))
    }

    @Test fun aShortDictationUnderFiveSecondsNeverSeals() {
        val rig = Rig(rate, block)
        rig.feed(3.0, voiced = true)
        assertEquals(emptyList<Int>(), rig.feed(1.5, voiced = false))
    }

    @Test fun afterEighteenSecondsAShorterBreathSealsCleanly() {
        val rig = Rig(rate, block)
        assertEquals(emptyList<Int>(), rig.feed(18.0, voiced = true))
        val seals = rig.feed(0.6, voiced = false)
        assertEquals(1, seals.size)
        assertEquals(listOf(false), rig.hard)
        val intoPause = seals[0] - 18 * rate
        assertTrue(intoPause in rate * 460 / 1000..rate * 540 / 1000)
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
        val rig = Rig(rate, block)
        assertEquals(emptyList<Int>(), rig.feed(56.0, voiced = false))
    }

    @Test fun aSingleClickNeverSeals() {
        val seg = PauseSegmenter(rate)
        // One 40 ms loud click (< 120 ms minimum speech) must never trigger a pause or hard seal.
        assertFalse(seg.block(0, block, isVoiced = true))
        var local = block
        repeat((35.0 * rate / block).toInt()) {
            assertFalse(seg.block(local, block, isVoiced = false))
            local += block
        }
    }

    @Test fun afterASealTheNextSegmentStartsFresh() {
        val rig = Rig(rate, block)
        rig.feed(5.0, voiced = true)
        assertEquals(1, rig.feed(1.0, voiced = false).size)
        assertEquals(emptyList<Int>(), rig.feed(3.0, voiced = true))
        assertEquals(emptyList<Int>(), rig.feed(1.0, voiced = false))
        rig.feed(2.0, voiced = true)
        assertEquals(1, rig.feed(1.0, voiced = false).size)
    }

    @Test fun speechFramesAdaptsToNoisyRoomAndRejectsDcOffset() {
        val frames = SpeechFrames()
        val roomNoise = tone(block, dbFs = -35.0)
        // Initial frame seeds the noise floor at -35 dBFS; steady room noise is NOT speech.
        repeat(50) { assertFalse(frames.classifyBlock(roomNoise, 0, block)) }
        // Speech 18 dB above the -35 dBFS floor IS speech.
        val speech = tone(block, dbFs = -17.0)
        assertTrue(frames.classifyBlock(speech, 0, block))
        // Back to room noise: NOT speech again.
        assertFalse(frames.classifyBlock(roomNoise, 0, block))

        // Large DC offset on quiet silence must be removed and never read as speech.
        val dcFrames = SpeechFrames()
        val dcOnly = tone(block, dbFs = -80.0, dc = 0.25)
        repeat(10) { assertFalse(dcFrames.classifyBlock(dcOnly, 0, block)) }
    }

    @Test fun speechFramesHearsQuietVoiceAboveLowFloor() {
        val frames = SpeechFrames()
        val quietRoom = tone(block, dbFs = -75.0)
        repeat(10) { assertFalse(frames.classifyBlock(quietRoom, 0, block)) }
        // -52 dBFS is above MINIMUM_SPEECH_DB (-55 dBFS) and > 12 dB over the floor.
        val softVoice = tone(block, dbFs = -52.0)
        assertTrue(frames.classifyBlock(softVoice, 0, block))
        // -60 dBFS is below MINIMUM_SPEECH_DB even in a dead-quiet room.
        val subThreshold = tone(block, dbFs = -60.0)
        assertFalse(frames.classifyBlock(subThreshold, 0, block))
    }

    @Test fun leadingDigitalZerosDoNotSinkNoiseFloor() {
        val frames = SpeechFrames()
        val digitalZeros = ShortArray(block)
        repeat(4) { assertFalse(frames.classifyBlock(digitalZeros, 0, block)) }
        // Room noise right after startup zeros seeds the floor and must not look like speech.
        val roomNoise = tone(block, dbFs = -35.0)
        repeat(10) { assertFalse(frames.classifyBlock(roomNoise, 0, block)) }
        assertTrue(frames.classifyBlock(tone(block, dbFs = -17.0), 0, block))
    }
}
