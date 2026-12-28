package ly.anoma.hex.speech

/** One decoded segment with its PCM, so a questionable seam can be decoded again as one clip. */
internal class SegmentPiece(val heard: Heard, val pcm: ShortArray?)

/** Pure window planning for seam re-decoding, ported from desktop Hex's `pause_seams.rs`.
 * A chunk ending in `?` or an ellipsis (`...`/`…`) before another chunk is decoded again together with
 * the next chunk (growing while the result still asks/trails), and a failed/empty chunk is decoded again
 * with its neighbours. */
internal object SegmentSeams {
    data class Window(val start: Int, val end: Int) // end is exclusive

    fun asksAtSeam(text: String) = SegmentJoiner.asksAtSeam(text)

    fun needsJointRedecode(text: String) = SegmentJoiner.needsJointRedecode(text)

    fun seamWindows(texts: List<String>): List<Window> {
        val pieces = texts.size
        val needs = { i: Int -> i + 1 < pieces && needsJointRedecode(texts[i]) }
        val windows = mutableListOf<Window>()
        var index = 0
        while (index < pieces) {
            if (!needs(index)) { index++; continue }
            var last = index + 1
            while (needs(last)) last++
            windows += Window(index, minOf(last + 1, pieces))
            index = last + 1
        }
        return windows
    }

    fun gapWindows(pieces: Int, gaps: List<Int>): List<Window> = gaps.map { gap ->
        Window(maxOf(0, gap - 1), minOf(pieces, gap + 2))
    }

    /** Both kinds of seam, in order and merged when they touch or overlap. */
    fun windows(texts: List<String>, gaps: List<Int>): List<Window> {
        val all = (seamWindows(texts) + gapWindows(texts.size, gaps)).sortedBy { it.start }
        val merged = mutableListOf<Window>()
        for (window in all) {
            val last = merged.lastOrNull()
            if (last != null && window.start < last.end)
                merged[merged.lastIndex] = Window(last.start, maxOf(last.end, window.end))
            else merged += window
        }
        return merged
    }

    /** Grow [window] by the next piece, absorbing the next queued window when they now touch. */
    fun grow(window: Window, queued: ArrayDeque<Window>): Window {
        var end = window.end + 1
        val next = queued.firstOrNull()
        if (next != null && next.start < end) {
            end = maxOf(end, next.end)
            queued.removeFirst()
        }
        return Window(window.start, end)
    }

    /** Concatenated PCM of the pieces in [window], or null when any piece's audio wasn't kept. */
    fun audio(pieces: List<SegmentPiece>, window: Window): ShortArray? {
        if (window.start >= window.end || window.end > pieces.size) return null
        var total = 0
        for (i in window.start until window.end) {
            val pcm = pieces[i].pcm ?: return null
            total += pcm.size
        }
        val out = ShortArray(total)
        var at = 0
        for (i in window.start until window.end) {
            val pcm = pieces[i].pcm ?: return null
            pcm.copyInto(out, at)
            at += pcm.size
        }
        return out
    }

    /** All kept audio concatenated, for the rare last-resort re-decode of the whole dictation. */
    fun allAudio(pieces: List<SegmentPiece>): ShortArray? {
        if (pieces.isEmpty()) return null
        var total = 0
        for (piece in pieces) {
            val pcm = piece.pcm ?: continue
            total += pcm.size
        }
        if (total == 0) return null
        val out = ShortArray(total)
        var at = 0
        for (piece in pieces) {
            val pcm = piece.pcm ?: continue
            pcm.copyInto(out, at)
            at += pcm.size
        }
        return out
    }

}
