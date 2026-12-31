package ly.anoma.hex.speech

import kotlin.math.log10

/** 20 ms frame at 16 kHz; matches desktop `src/transcription/pause_segmenter.rs`. */
internal const val SPEECH_FRAME_SAMPLES = 320
internal const val SPEECH_MARGIN_DB = 12.0
internal const val QUIET_MARGIN_DB = 4.0
internal const val MINIMUM_SPEECH_DB = -55.0
internal const val QUIET_MINIMUM_DB = -70.0
internal const val LOWEST_FLOOR_DB = -90.0
/** Pure digital-zero warmup frames emitted by some Android AudioRecord HALs; ignored so they never
 * pull the adaptive noise floor down to [LOWEST_FLOOR_DB]. */
internal const val DIGITAL_SILENCE_DB = -120.0
/** About +3 dB/s at 50 frames per second (20 ms per frame). */
internal const val FLOOR_RISE_DB_PER_FRAME = 0.06

/** How a 20 ms frame sits against the adaptive noise floor. */
internal data class FrameLevel(val quiet: Boolean, val speech: Boolean)

/** Classifies consecutive 20 ms frames of 16 kHz mono 16-bit PCM against an adaptive DC-removed noise floor,
 * ported from desktop Hex's `src/transcription/pause_segmenter.rs`. The floor starts at the first frame, drops
 * immediately, and rises slowly (+3 dB/s), so steady room noise never keeps pauses open and quiet microphones
 * don't lose soft words. Do not feed artificially zeroed mute samples into [classify] / [classifyBlock]:
 * digital zeros pull the floor down to [LOWEST_FLOOR_DB] and make room noise look like speech for ~15 s. */
internal class SpeechFrames {
    private var floorDb: Double? = null
    private var warmupFrames = 0

    fun classify(pcm: ShortArray, offset: Int, count: Int): FrameLevel {
        val level = levelDb(pcm, offset, count)
        if (level <= DIGITAL_SILENCE_DB) return FrameLevel(quiet = true, speech = false)
        val prev = floorDb
        val floor = when {
            prev == null -> maxOf(level, LOWEST_FLOOR_DB)
            warmupFrames < 4 && level < prev -> maxOf(level, LOWEST_FLOOR_DB)
            level >= prev -> prev + FLOOR_RISE_DB_PER_FRAME
            else -> maxOf(level, LOWEST_FLOOR_DB)
        }
        floorDb = floor
        if (warmupFrames < 4) warmupFrames++
        return FrameLevel(
            quiet = quietAt(level, floor),
            speech = level > maxOf(floor + SPEECH_MARGIN_DB, MINIMUM_SPEECH_DB),
        )
    }

    fun isSpeech(pcm: ShortArray, offset: Int, count: Int): Boolean = classify(pcm, offset, count).speech

    /** Steps through [count] samples starting at [offset] in [frameSamples] (20 ms) frames so a 40 ms
     * AudioRecord read updates the adaptive floor twice, keeping the +3 dB/s rise rate identical to desktop.
     * Returns true if any sub-frame was classified as speech. */
    fun classifyBlock(pcm: ShortArray, offset: Int, count: Int, frameSamples: Int = SPEECH_FRAME_SAMPLES): Boolean {
        if (count <= 0) return false
        var pos = offset
        val end = offset + count
        var speech = false
        while (pos < end) {
            val n = minOf(frameSamples, end - pos)
            if (isSpeech(pcm, pos, n)) speech = true
            pos += n
        }
        return speech
    }

    companion object {
        /** DC-removed frame energy in dBFS over normalized [-1, 1] samples. */
        fun levelDb(pcm: ShortArray, offset: Int, count: Int): Double {
            if (count <= 0) return LOWEST_FLOOR_DB
            var sum = 0.0
            val end = offset + count
            for (i in offset until end) sum += pcm[i] / 32768.0
            val mean = sum / count
            var energy = 0.0
            for (i in offset until end) {
                val centered = pcm[i] / 32768.0 - mean
                energy += centered * centered
            }
            val variance = energy / count
            return if (variance.isFinite()) 10.0 * log10(maxOf(variance, 1e-18)) else LOWEST_FLOOR_DB
        }

        fun quietAt(level: Double, floor: Double): Boolean =
            level <= maxOf(maxOf(floor, LOWEST_FLOOR_DB) + QUIET_MARGIN_DB, QUIET_MINIMUM_DB)
    }
}
