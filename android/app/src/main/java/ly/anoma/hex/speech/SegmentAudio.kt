package ly.anoma.hex.speech

/** Finds the quietest short window to cut a continuously spoken, hard-bounded segment, so the
 * segmenter doesn't split in the loud middle of a word. Returns [end] when no earlier window is better
 * or there is no room before [minStart]. */
internal fun quietestCut(pcm: ShortArray, end: Int, rate: Int = 16_000, searchMs: Int = 2_000,
                         windowMs: Int = 100, minStart: Int = 0): Int {
    if (end <= 0) return 0
    val window = (rate * windowMs / 1000).coerceAtLeast(1)
    val from = maxOf(0, minStart, end - rate * searchMs / 1000)
    val lastStart = end - window
    if (lastStart < from) return end
    val step = (rate / 25).coerceAtLeast(1)
    var bestStart = end
    var bestEnergy = Long.MAX_VALUE
    var start = from
    while (start <= lastStart) {
        var energy = 0L
        for (i in start until start + window) {
            val sample = pcm[i].toLong()
            energy += sample * sample
        }
        if (energy < bestEnergy) {
            bestEnergy = energy
            bestStart = start
            if (energy == 0L) break
        }
        start += step
    }
    return if (bestStart < end) bestStart else end
}
