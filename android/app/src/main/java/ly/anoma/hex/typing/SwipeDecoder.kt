package ly.anoma.hex.typing

import java.text.Normalizer
import java.util.BitSet
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Reads a finger's path across the letter keys as a word (Keyboard › Swipe typing). A port of iPhone
 * Hex's `SwipeDecoder`, a shape-matching decoder after SHARK2 (Kristensson and Zhai, 2004), with the same
 * parameters, so the two platforms read a path alike:
 * 1. The path is resampled to evenly spaced points in key pitches (the grid's [KeyGrid.pitchX] across and
 *    [KeyGrid.pitchY] down), so a slip of half a key counts the same either way.
 * 2. Words come from the typing model's sorted word list: the words starting on a key near where the finger
 *    went down are one range of it per letter, read in place from the mapped file. Of those, only words
 *    ending on a key near where it lifted, with every key near the path and an ideal path (the polyline
 *    through their keys' centres) about as long, are scored.
 * 3. Each is scored on where its ideal path runs against the gesture (a quick point-by-point pass, then
 *    dynamic time warping for the best 80), on its shape alone, and on how near the finger went down and
 *    lifted to its first and last keys;
 * 4. the best 80 also on how their keys account for where the finger turned and slowed (from the touches'
 *    times): a straight stroke runs over the letters between its ends, so the path alone can't tell "tired"
 *    from "tied"; a pause on r can;
 * 5. and weighed with the model's frequency of the word after the word before.
 * A letter without a key reads through the keys a person swipes for it: ß through s, French œ and æ
 * through o and e, a and e (iPhone drops those words). Nothing is built ahead or kept between swipes, and a
 * read touches only the mapped model and its own arrays, so it may run off the main thread. */
internal class SwipeDecoder(val model: TypingModel, @Volatile var parameters: Parameters = Parameters()) {
    /** iPhone's, tuned on synthetic swipes of the autocorrect benchmark's held-out dev sentences (English
     * and Spanish; experiment 2026-11-20-hex-swipe-typing), never its test sentences. */
    data class Parameters(
        /** Points the gesture and each word's ideal path are resampled to. */
        val samples: Int = 32,
        /** Keys this many pitches from where the finger went down (lifted) may start (end) the word. */
        val startRadius: Double = 1.6,
        val endRadius: Double = 2.1,
        val maxStartKeys: Int = 4,
        val maxEndKeys: Int = 8,
        /** Every key of a word passes at most this far from the path (pitches). */
        val nearRadius: Double = 1.5,
        /** How much shorter or longer than the gesture a word's ideal path may be. */
        val minLengthRatio: Double = 0.4,
        val maxLengthRatio: Double = 1.8,
        /** How far from its first and last keys a finger goes down and lifts: most within the first
         * spread, the rest ([stray]) within the wider second. */
        val startSigma: Double = 0.3,
        val endSigma: Double = 0.3,
        val startStraySigma: Double = 0.8,
        val endStraySigma: Double = 0.9,
        val stray: Double = 0.25,
        /** Nats per mean squared pitch between the paths, and between their shapes (each in a unit box). */
        val locationWeight: Double = 30.0,
        val shapeWeight: Double = 60.0,
        /** Nats per squared log of the ideal path's length ratio, in the rough prefilter. */
        val lengthRatioWeight: Double = 1.0,
        /** Weight of the word model's cost, -ln P(word | word before). */
        val lmWeight: Double = 1.0,
        /** Words of the quick pass the aligned pass scores again. */
        val shortlist: Int = 160,
        /** Past this many words, only the likeliest by how near their keys lie to the path get the quick pass. */
        val prefilter: Int = 1500,
        /** How far (a share of the samples) the aligned pass may run ahead or behind. */
        val band: Double = 0.1,
        /** The shortest path read as a swipe (pitches). */
        val minimumLength: Double = 0.6,
        /** A contraction whose first word never follows the word before in the model's pairs costs this much more. */
        val contractionMissingPair: Double = 3.0,
        /** Turns and pauses: the path is read every [evidenceStep] pitches. */
        val evidenceStep: Double = 0.1,
        val turnWindow: Double = 0.2,
        val turnFrom: Double = 35.0,
        val turnFull: Double = 120.0,
        val dwellWindow: Double = 0.1,
        val dwellFrom: Double = 1.3,
        val dwellFull: Double = 4.0,
        val evidenceFloor: Double = 0.1,
        val evidenceSpacing: Double = 0.8,
        val evidenceGuard: Double = 0.7,
        val evidenceSigma: Double = 0.35,
        val evidenceReach: Double = 1.4,
        /** Nats for a full turn or pause no key of the word accounts for, a key the word goes straight
         * through without a pause (only with times), and a key it turns at without a turn or pause. */
        val unexplainedCost: Double = 6.0,
        val straightKeyCost: Double = 2.5,
        val cornerKeyCost: Double = 2.0,
        val straightAngle: Double = 20.0,
    ) {
        /** -ln of a point landing [squared] pitches² from a key's centre under a tight and a stray spread; 0 at the centre. */
        fun cost(squared: Double, sigma: Double, straying: Double): Double {
            val near = (1 - stray) / (sigma * sigma)
            val far = stray / (straying * straying)
            val density = near * exp(-squared / (2 * sigma * sigma)) + far * exp(-squared / (2 * straying * straying))
            return ln((near + far) / max(density, java.lang.Double.MIN_NORMAL))
        }
        companion object {
            /** Labs › Keyboard › Tolerant swipes: fast or imprecise traces read with less weight on the exact shape,
             * a stronger word model and a longer, finer search. On the benchmark's sloppy Spanish paths the first
             * word rises about two points, and the typical paths read about 0.4 points lower. */
            val Lenient = Parameters(
                locationWeight = 18.0,
                shapeWeight = 36.0,
                lmWeight = 1.3,
                shortlist = 160,
                samples = 48,
                band = 0.15,
            )
        }
    }

    /** A reading: the word as the model spells it (lowercase, with its accents), or an extra word as given. */
    data class Candidate(val text: String, val cost: Double)
    data class Reading(val candidates: List<Candidate>, val scored: Int)

    /** Words read beside the model's, each with its own cost (-ln P): English contractions, which Google
     * Books barely counts ("do n't"), and your own words. */
    class ExtraWords(model: TypingModel, entries: List<Word>) {
        /** A word as you'd see it ("I'm"), its cost, and whether it is a contraction its first word's pairs weigh. */
        data class Word(val text: String, val cost: Double, val contraction: Boolean = false)
        val codes: List<IntArray>
        val texts: List<String>
        val costs: DoubleArray
        /** The model's index of the same word, for its pairs; -1 when it lacks it. */
        val modelIndex: IntArray
        /** A contraction's first word in the model ("i" for "I'm"), whose pairs weigh it after the word before; -1 otherwise. */
        val heads: IntArray
        init {
            val seen = HashSet<String>()
            val c = ArrayList<IntArray>(); val t = ArrayList<String>(); val k = ArrayList<Double>()
            val m = ArrayList<Int>(); val h = ArrayList<Int>()
            for ((word, cost, contraction) in entries) {
                val lower = word.lowercase()
                if (lower.length < 2 || !seen.add(lower)) continue
                val encoded = IntArray(lower.length) { model.code(lower[it]) }
                if (encoded.any { it == 0 }) continue
                c.add(encoded); t.add(word); k.add(cost); m.add(model.index(lower))
                h.add(if (contraction) head(lower)?.let(model::index) ?: -1 else -1)
            }
            codes = c; texts = t; costs = k.toDoubleArray(); modelIndex = m.toIntArray(); heads = h.toIntArray()
        }
        val size get() = texts.size
        companion object {
            /** A contraction's first word: "do" for "don't", "will" for "won't", "i" for "i'm". */
            fun head(contraction: String): String? = when (val lower = contraction.lowercase(java.util.Locale.ROOT).replace('\u2019', '\'')) {
                "won't" -> "will"
                "can't" -> "can"
                "shan't" -> "shall"
                "y'all" -> "you"
                "ain't", "o'clock", "ma'am", "c'mon" -> null
                else -> {
                    if (lower.endsWith("n't")) lower.dropLast(3).takeIf { it.isNotEmpty() }
                    else lower.indexOf('\'').let { if (it > 0) lower.substring(0, it) else null }
                }
            }
        }
    }

    /** Swear words may be read (Keyboard › Suggest swear words); slurs never are. */
    @Volatile var swears = false
    @Volatile var extra: ExtraWords? = null
        set(value) {
            field = value
            extraIndices = value?.modelIndex?.let { indices ->
                BitSet().apply { for (idx in indices) if (idx >= 0) set(idx) }.takeIf { !it.isEmpty }
            }
        }
    /** The model's words that [extra] also has, read only as extra words. */
    @Volatile private var extraIndices: BitSet? = null
    @Volatile private var cachedKeys: Pair<KeyGrid, Keys>? = null

    private fun keysFor(grid: KeyGrid): Keys {
        val cached = cachedKeys
        if (cached != null && cached.first === grid) return cached.second
        return Keys(grid).also { cachedKeys = grid to it }
    }

    /** The likeliest words for a swipe along the points ([xs], [ys], the first [count], in [grid]'s
     * coordinates), best first; empty when it can't be read as one. [times] (seconds, each point's) show
     * where the finger paused; without them only its turns count. [previous] is the word before, lowercase. */
    @JvmOverloads
    fun read(xs: DoubleArray, ys: DoubleArray, times: DoubleArray?, count: Int, grid: KeyGrid, previous: String?,
             limit: Int = 4, cancelled: (() -> Boolean)? = null): Reading {
        val p = parameters
        val none = Reading(emptyList(), 0)
        if (grid.pitchX <= 0 || grid.pitchY <= 0 || count < 2 || limit <= 0 || p.samples < 4) return none
        val keys = keysFor(grid)
        if (keys.size < 2 || keys.size > 64) return none
        val gesture = Gesture.of(xs, ys, times, count, grid.pitchX, grid.pitchY, p) ?: return none
        if (gesture.length < p.minimumLength || cancelled?.invoke() == true) return none
        val startX = gesture.rawX[0]; val startY = gesture.rawY[0]
        val endX = gesture.rawX[gesture.rawCount - 1]; val endY = gesture.rawY[gesture.rawCount - 1]

        // 1. The keys the word may start and end on, and how near the path passes each key.
        val keyCount = keys.size
        val nearRadius = p.nearRadius
        val near = DoubleArray(keyCount) { distanceToPolyline(keys.x[it], keys.y[it], gesture.rawX, gesture.rawY, gesture.rawCount) }
        val nearSq = DoubleArray(keyCount) { near[it] * near[it] }
        val startCost = DoubleArray(keyCount) { Double.POSITIVE_INFINITY }
        val endCost = DoubleArray(keyCount) { Double.POSITIVE_INFINITY }
        val starts = nearest(keys, startX, startY, p.startRadius, p.maxStartKeys)
        for (si in 0 until starts.size) startCost[starts.keys[si]] = p.cost(starts.dists[si], p.startSigma, p.startStraySigma)
        val ends = nearest(keys, endX, endY, p.endRadius, p.maxEndKeys)
        var endMask = 0L
        for (ei in 0 until ends.size) {
            val k = ends.keys[ei]
            endCost[k] = p.cost(ends.dists[ei], p.endSigma, p.endStraySigma)
            if (near[k] <= nearRadius) endMask = endMask or (1L shl k)
        }
        if (starts.size == 0 || endMask == 0L) return none

        // 2. Words that start on a start key, end on an end key, keep near the path and are about as long:
        // their keys (repeats run together, apostrophes left out). An id is a model word's index, or
        // -1 - n for extra word n.
        val words = IntList(); val offsets = IntList().also { it.add(0) }; val sequence = IntList()
        val lengths = DoubleList(); val nearness = DoubleList()
        val scratch = IntArray(64)
        val gestureLength = gesture.length
        fun considerModel(from: Int, size: Int, id: Int) {
            var n = 0; var last = -1; var length = 0.0; var squares = 0.0
            for (idx in 0 until size) {
                val code = model.blobByte(from + idx)
                if (keys.skips(code)) continue
                val first = keys.first(code)
                if (first < 0) return
                for (pass in 0..1) {
                    val k = if (pass == 0) first else keys.second(code)
                    if (k < 0 || k == last) continue
                    if (n >= scratch.size || near[k] > nearRadius) return
                    if (last >= 0) length += keys.distance(last, k)
                    squares += nearSq[k]
                    scratch[n++] = k; last = k
                }
            }
            if (n < 2 || !startCost[scratch[0]].isFinite()) return
            val ratio = length / gestureLength
            if (ratio < p.minLengthRatio || ratio > p.maxLengthRatio) return
            for (i in 0 until n) sequence.add(scratch[i])
            words.add(id); lengths.add(length); offsets.add(sequence.size); nearness.add(squares / n)
        }
        fun consider(word: IntArray, size: Int, id: Int) {
            // The last key first: most words end elsewhere.
            var j = size - 1
            while (j > 0 && keys.skips(word[j])) j--
            if (j <= 0) return
            val endKey = keys.last(word[j])
            if (endKey < 0 || endMask and (1L shl endKey) == 0L) return
            var n = 0; var last = -1; var length = 0.0; var squares = 0.0
            for (i in 0 until size) {
                val code = word[i]
                if (keys.skips(code)) continue
                val first = keys.first(code)
                if (first < 0) return
                for (pass in 0..1) {
                    val k = if (pass == 0) first else keys.second(code)
                    if (k < 0 || k == last) continue
                    if (n >= scratch.size || near[k] > nearRadius) return
                    if (last >= 0) length += keys.distance(last, k)
                    squares += nearSq[k]
                    scratch[n++] = k; last = k
                }
            }
            if (n < 2 || !startCost[scratch[0]].isFinite()) return
            val ratio = length / gestureLength
            if (ratio < p.minLengthRatio || ratio > p.maxLengthRatio) return
            for (i in 0 until n) sequence.add(scratch[i])
            words.add(id); lengths.add(length); offsets.add(sequence.size); nearness.add(squares / n)
        }
        val swears = swears
        val extras = extra
        val skipped = extraIndices
        for (si in 0 until starts.size) {
            val s = starts.keys[si]
            if (near[s] > nearRadius) continue
            for (code in keys.codesOfKey[s]) {
                val packed = model.child(0, model.words, 0, code)
                if (packed == 0L) continue
                val lo = (packed ushr 32).toInt()
                val hi = packed.toInt()
                var wordEnd = model.wordStart(lo)
                for (i in lo until hi) {
                    val from = wordEnd
                    wordEnd = model.wordStart(i + 1)
                    val size = min(wordEnd - from, 64)
                    var j = from + size - 1
                    while (j > from && keys.skips(model.blobByte(j))) j--
                    if (j <= from) continue
                    val endKey = keys.last(model.blobByte(j))
                    if (endKey < 0 || (endMask and (1L shl endKey)) == 0L) continue
                    if (model.neverSuggest.blocks(i, swears)) continue
                    if (skipped != null && skipped.get(i)) continue
                    considerModel(from, size, i)
                }
            }
        }
        if (extras != null) for (n in 0 until extras.size) { val c = extras.codes[n]; if (c.size <= 64) consider(c, c.size, -1 - n) }
        if (words.size == 0 || cancelled?.invoke() == true) return none

        // 3. A quick point-by-point pass over them all, then the aligned pass for the best.
        val samples = p.samples
        val templateX = DoubleArray(samples); val templateY = DoubleArray(samples)
        val vx = DoubleArray(64); val vy = DoubleArray(64)
        val rowA = DoubleArray(samples); val rowB = DoubleArray(samples)
        val evidenceA = DoubleArray(gesture.evidenceCount + 1); val evidenceB = DoubleArray(gesture.evidenceCount + 1)
        val band = max(1, (p.band * samples).toInt())
        fun spatial(c: Int, aligned: Boolean): Double {
            val from = offsets[c]; val to = offsets[c + 1]; val m = to - from
            for (v in from until to) { val k = sequence[v]; vx[v - from] = keys.x[k]; vy[v - from] = keys.y[k] }
            resample(vx, vy, m, lengths[c], templateX, templateY)
            val location = if (aligned) warpedDistance(gesture.pointsX, gesture.pointsY, templateX, templateY, band, rowA, rowB)
                else meanSquaredDistance(gesture.pointsX, gesture.pointsY, templateX, templateY)
            val shape = shapeDistance(gesture.shapeX, gesture.shapeY, templateX, templateY)
            val evidence = if (aligned) evidenceCost(vx, vy, m, gesture, p, evidenceA, evidenceB) else 0.0
            return startCost[sequence[from]] + endCost[sequence[to - 1]] + p.locationWeight * location + p.shapeWeight * shape + evidence
        }
        val previousWord = previous?.let { model.index(it.lowercase()) } ?: -1
        val pool: IntArray = if (words.size > p.prefilter) {
            val rough = DoubleArray(words.size) { c ->
                startCost[sequence[offsets[c]]] + endCost[sequence[offsets[c + 1] - 1]] + p.locationWeight * nearness[c] +
                    p.locationWeight * p.lengthRatioWeight * abs(ln(lengths[c] / gestureLength)) +
                    p.lmWeight * lmCost(words[c], -1, extras)
            }
            topKIndices(rough, p.prefilter)
        } else {
            IntArray(words.size) { it }
        }
        if (cancelled?.invoke() == true) return none
        val quick = DoubleArray(pool.size) { spatial(pool[it], aligned = false) +
            p.lmWeight * lmCost(words[pool[it]], previousWord, extras) }
        if (cancelled?.invoke() == true) return none
        val order = topKIndices(quick, max(limit, p.shortlist))

        val prevAgreementLower = if (model.language == "es") previous?.lowercase(Locale.ROOT) else null
        val prevDet = prevAgreementLower?.let(SpanishAgreement::determinerFeatures)
        val scoredIds = IntArray(order.size)
        val scoredCosts = DoubleArray(order.size)
        var scoredCount = 0
        for (q in order) {
            val c = pool[q]
            val word = words[c]
            if (word >= 0 && model.neverSuggest.blocksFollowing(word, swears, previousWord)) continue
            val agreement = if (prevDet != null) {
                val wordText = if (word >= 0) model.text(word) else extras!!.texts[-1 - word]
                SpanishAgreement.costDelta(prevAgreementLower!!, prevDet, wordText, model)
            } else 0.0
            scoredIds[scoredCount] = word
            scoredCosts[scoredCount] = spatial(c, aligned = true) + p.lmWeight * (lmCost(word, previousWord, extras) + agreement)
            scoredCount++
        }
        val winners = topKIndices(scoredCosts, limit, scoredCount)
        val candidates = List(winners.size) { idx ->
            val pos = winners[idx]
            val word = scoredIds[pos]
            Candidate(if (word >= 0) model.text(word) else extras!!.texts[-1 - word], scoredCosts[pos])
        }
        return Reading(candidates, words.size)
    }

    /** -ln P(word | previous) with the unigram backoff, as the tap decoder's; an extra word's own cost when lower. */
    private fun lmCost(id: Int, previous: Int, extras: ExtraWords?): Double {
        if (id >= 0) return model.languageCost(previous, id)
        val n = -1 - id
        var own = 0.92 + extras!!.costs[n]
        // A contraction is as much likelier after the word before as its first word is.
        val head = extras.heads[n]
        if (head >= 0 && previous >= 0) {
            val alone = 0.92 + model.unigramCost(head)
            val pair = model.pairCost(previous, head)
            own += (if (pair >= 0) pair else alone + parameters.contractionMissingPair) - alone
        }
        val index = extras.modelIndex[n]
        return if (index >= 0) min(own, model.languageCost(previous, index)) else own
    }

    /** The grid's letter keys in pitches, and which keys each of the model's letters types through: its own,
     * else its unaccented letter's (é on e), else the keys a person swipes for it (ß on s, œ on o and e); the
     * apostrophe has none and is skipped. */
    private inner class Keys(grid: KeyGrid) {
        val x: DoubleArray; val y: DoubleArray
        private val firstKey = IntArray(model.alphabet + 1) { MISSING }
        private val secondKey = IntArray(model.alphabet + 1) { -1 }
        private val distances: DoubleArray
        val codesOfKey: Array<IntArray>
        init {
            val letters = grid.centres.keys.filter { it != '\'' }.sorted()
            val n = letters.size
            x = DoubleArray(n) { grid.centres.getValue(letters[it]).x / grid.pitchX }
            y = DoubleArray(n) { grid.centres.getValue(letters[it]).y / grid.pitchY }
            distances = DoubleArray(n * n)
            for (a in 0 until n) for (b in 0 until n) {
                if (a != b) distances[a * n + b] = hypot(x[a] - x[b], y[a] - y[b])
            }
            val index = HashMap<Char, Int>().apply { letters.forEachIndexed { i, c -> put(c, i) } }
            val byKey = Array(n) { ArrayList<Int>() }
            for (code in 1..model.alphabet) {
                if (code == model.apostrophe) { firstKey[code] = SKIP; continue }
                val c = model.character(code)
                val own = index[c] ?: index[model.character(model.bases[code])]
                val keysOf = if (own != null) listOf(own) else spelled(c).map { index[it] ?: -1 }
                if (keysOf.isEmpty() || keysOf.any { it < 0 }) continue
                firstKey[code] = keysOf[0]
                if (keysOf.size > 1) secondKey[code] = keysOf[1]
                byKey[keysOf[0]].add(code)
            }
            codesOfKey = Array(n) { byKey[it].toIntArray() }
        }
        val size get() = x.size
        fun distance(a: Int, b: Int) = distances[a * x.size + b]
        fun skips(code: Int) = firstKey[code] == SKIP
        fun first(code: Int) = firstKey[code]
        fun second(code: Int) = secondKey[code]
        fun last(code: Int) = if (secondKey[code] >= 0) secondKey[code] else firstKey[code]
    }

    /** The finger's path in pitches without repeated points, resampled, its shape, and where it turned or paused. */
    private class Gesture(val rawX: DoubleArray, val rawY: DoubleArray, val rawCount: Int, val length: Double,
                          val pointsX: DoubleArray, val pointsY: DoubleArray, val shapeX: DoubleArray, val shapeY: DoubleArray,
                          val evidenceX: DoubleArray, val evidenceY: DoubleArray, val strength: DoubleArray, val timed: Boolean) {
        val evidenceCount get() = strength.size
        companion object {
            fun of(xs: DoubleArray, ys: DoubleArray, times: DoubleArray?, count: Int, pitchX: Double, pitchY: Double, p: Parameters): Gesture? {
                val t = times?.takeIf { it.size >= count }
                val rawX = DoubleArray(count); val rawY = DoubleArray(count); val stamps = DoubleArray(count)
                var n = 0; var length = 0.0
                for (i in 0 until count) {
                    val vx = xs[i] / pitchX; val vy = ys[i] / pitchY
                    if (n > 0) {
                        val step = hypot(vx - rawX[n - 1], vy - rawY[n - 1])
                        if (step <= 1e-4) continue
                        length += step
                    }
                    rawX[n] = vx; rawY[n] = vy
                    // A still finger sends no points: the time it stayed goes to the next one's step.
                    if (t != null) stamps[n] = if (n == 0) t[i] else max(t[i], stamps[n - 1])
                    n++
                }
                if (n < 2 || length <= 0) return null
                val px = DoubleArray(p.samples); val py = DoubleArray(p.samples)
                resample(rawX, rawY, n, length, px, py)
                val (sx, sy) = normalized(px, py)
                val timed = t != null && stamps[n - 1] - stamps[0] > 0.02
                val evidence = evidence(rawX, rawY, n, if (timed) stamps else null, length, p)
                return Gesture(rawX, rawY, n, length, px, py, sx, sy, evidence[0], evidence[1], evidence[2], timed)
            }
        }
    }

    companion object {
        /** A common English contraction's cost (-ln P), about a word ranked 1,500th: Google Books splits them. */
        const val CONTRACTION_COST = 7.5
        /** One of your own words, as the tap decoder scores it. */
        const val OWN_WORD_COST = 11.0
        private val commonestContractions = setOf("i'm", "don't", "it's", "i'll", "can't", "that's", "didn't", "you're", "i've", "doesn't")
        private val commonContractions = setOf("isn't", "there's", "let's", "won't", "what's", "he's", "she's", "wasn't", "i'd", "we're",
            "they're", "haven't", "couldn't", "wouldn't", "aren't", "you'll", "we'll", "shouldn't", "you've")
        /** An English contraction's cost by how often a chat uses it: the commonest like a word ranked about 300th,
         * common ones at [CONTRACTION_COST], the rest ("he'll", "ma'am") about 10,000th. */
        fun costOfContraction(word: String): Double = when (word.lowercase()) {
            in commonestContractions -> CONTRACTION_COST - 1.5
            in commonContractions -> CONTRACTION_COST
            else -> CONTRACTION_COST + 2
        }

        private const val SKIP = -1
        private const val MISSING = -2

        /** The letters a person swipes through for one without a key (iPhone has none for them). */
        private fun spelled(c: Char): List<Char> = when (c) {
            'ß' -> listOf('s')
            'œ' -> listOf('o', 'e')
            'æ' -> listOf('a', 'e')
            else -> Normalizer.normalize(c.toString(), Normalizer.Form.NFD).firstOrNull()?.takeIf { it != c }?.let(::listOf) ?: emptyList()
        }

        private fun hypot(dx: Double, dy: Double) = sqrt(dx * dx + dy * dy)

        private class NearestKeys(val keys: IntArray, val dists: DoubleArray, val size: Int)

        private fun compareIndex(a: Int, b: Int, scores: DoubleArray): Int {
            val cmp = java.lang.Double.compare(scores[a], scores[b])
            return if (cmp != 0) cmp else a.compareTo(b)
        }

        private fun siftDownMax(heap: IntArray, size: Int, start: Int, scores: DoubleArray) {
            var i = start
            while (true) {
                val left = (i shl 1) + 1
                if (left >= size) break
                val right = left + 1
                val largest = if (right < size && compareIndex(heap[right], heap[left], scores) > 0) right else left
                if (compareIndex(heap[largest], heap[i], scores) <= 0) break
                val tmp = heap[i]; heap[i] = heap[largest]; heap[largest] = tmp
                i = largest
            }
        }

        /** Indices of the smallest [k] entries of [scores] (up to [size]), sorted ascending with stable index tie-breaks. */
        private fun topKIndices(scores: DoubleArray, k: Int, size: Int = scores.size): IntArray {
            if (size <= 0 || k <= 0) return IntArray(0)
            val outSize = min(k, size)
            val heap = IntArray(outSize) { it }
            for (i in (outSize ushr 1) - 1 downTo 0) siftDownMax(heap, outSize, i, scores)
            for (i in outSize until size) {
                if (compareIndex(i, heap[0], scores) < 0) {
                    heap[0] = i
                    siftDownMax(heap, outSize, 0, scores)
                }
            }
            for (end in outSize - 1 downTo 1) {
                val tmp = heap[0]; heap[0] = heap[end]; heap[end] = tmp
                siftDownMax(heap, end, 0, scores)
            }
            return heap
        }

        /** The keys within [radius] of the point, nearest first, at most [limit], with their squared
         * distances; the nearest two however far. */
        private fun nearest(keys: Keys, px: Double, py: Double, radius: Double, limit: Int): NearestKeys {
            val maxLimit = min(limit, keys.size)
            val bestKey = IntArray(maxLimit)
            val bestDist = DoubleArray(maxLimit) { Double.POSITIVE_INFINITY }
            var count = 0
            for (k in 0 until keys.size) {
                val dx = keys.x[k] - px
                val dy = keys.y[k] - py
                val d2 = dx * dx + dy * dy
                if (count < maxLimit || d2 < bestDist[count - 1]) {
                    var pos = if (count < maxLimit) count++ else maxLimit - 1
                    while (pos > 0 && d2 < bestDist[pos - 1]) {
                        bestKey[pos] = bestKey[pos - 1]
                        bestDist[pos] = bestDist[pos - 1]
                        pos--
                    }
                    bestKey[pos] = k
                    bestDist[pos] = d2
                }
            }
            val radiusSq = radius * radius
            var within = 0
            while (within < count && bestDist[within] <= radiusSq) within++
            val outCount = if (within < 2) min(min(2, maxLimit), count) else within
            return NearestKeys(bestKey, bestDist, outCount)
        }

        fun distanceToPolyline(px: Double, py: Double, lx: DoubleArray, ly: DoubleArray, count: Int): Double {
            var best = Double.POSITIVE_INFINITY
            for (i in 1 until count) {
                val ax = lx[i - 1]; val ay = ly[i - 1]
                val dx = lx[i] - ax; val dy = ly[i] - ay
                val span = dx * dx + dy * dy
                var t = if (span > 0) ((px - ax) * dx + (py - ay) * dy) / span else 0.0
                t = t.coerceIn(0.0, 1.0)
                val ex = px - (ax + t * dx); val ey = py - (ay + t * dy)
                best = min(best, ex * ex + ey * ey)
            }
            return sqrt(best)
        }

        /** The first [count] points of a line [length] long, evenly spaced along it into the outputs, first and last included. */
        fun resample(lx: DoubleArray, ly: DoubleArray, count: Int, length: Double, outX: DoubleArray, outY: DoubleArray) {
            val samples = outX.size
            outX[0] = lx[0]; outY[0] = ly[0]
            outX[samples - 1] = lx[count - 1]; outY[samples - 1] = ly[count - 1]
            if (samples <= 2) return
            val step = length / (samples - 1)
            var segment = 0
            var walked = 0.0
            var span = hypot(lx[min(1, count - 1)] - lx[0], ly[min(1, count - 1)] - ly[0])
            for (i in 1 until samples - 1) {
                val target = step * i
                while (walked + span < target && segment < count - 2) {
                    walked += span
                    segment++
                    span = hypot(lx[segment + 1] - lx[segment], ly[segment + 1] - ly[segment])
                }
                val b = min(segment + 1, count - 1)
                val t = if (span > 0) ((target - walked) / span).coerceIn(0.0, 1.0) else 0.0
                outX[i] = lx[segment] + t * (lx[b] - lx[segment]); outY[i] = ly[segment] + t * (ly[b] - ly[segment])
            }
        }

        /** Centroid, and the scale that makes the bounding box's longer side 1. */
        private fun frame(xs: DoubleArray, ys: DoubleArray): DoubleArray {
            var sx = 0.0; var sy = 0.0
            var minX = Double.POSITIVE_INFINITY; var maxX = Double.NEGATIVE_INFINITY
            var minY = Double.POSITIVE_INFINITY; var maxY = Double.NEGATIVE_INFINITY
            for (i in xs.indices) {
                sx += xs[i]; sy += ys[i]
                minX = min(minX, xs[i]); maxX = max(maxX, xs[i]); minY = min(minY, ys[i]); maxY = max(maxY, ys[i])
            }
            val side = max(maxX - minX, maxY - minY)
            return doubleArrayOf(sx / xs.size, sy / xs.size, if (side > 1e-6) 1 / side else 1.0)
        }

        private fun normalized(xs: DoubleArray, ys: DoubleArray): Pair<DoubleArray, DoubleArray> {
            val (cx, cy, scale) = frame(xs, ys).let { Triple(it[0], it[1], it[2]) }
            return DoubleArray(xs.size) { (xs[it] - cx) * scale } to DoubleArray(ys.size) { (ys[it] - cy) * scale }
        }

        /** Mean squared distance between the gesture's normalized shape and the template's. */
        private fun shapeDistance(sx: DoubleArray, sy: DoubleArray, tx: DoubleArray, ty: DoubleArray): Double {
            val n = tx.size
            var sumX = 0.0; var sumY = 0.0
            var minX = Double.POSITIVE_INFINITY; var maxX = Double.NEGATIVE_INFINITY
            var minY = Double.POSITIVE_INFINITY; var maxY = Double.NEGATIVE_INFINITY
            for (i in 0 until n) {
                val x = tx[i]; val y = ty[i]
                sumX += x; sumY += y
                minX = min(minX, x); maxX = max(maxX, x)
                minY = min(minY, y); maxY = max(maxY, y)
            }
            val side = max(maxX - minX, maxY - minY)
            val cx = sumX / n
            val cy = sumY / n
            val scale = if (side > 1e-6) 1 / side else 1.0
            var total = 0.0
            for (i in sx.indices) {
                val dx = sx[i] - (tx[i] - cx) * scale; val dy = sy[i] - (ty[i] - cy) * scale
                total += dx * dx + dy * dy
            }
            return total / sx.size
        }

        private fun meanSquaredDistance(ax: DoubleArray, ay: DoubleArray, bx: DoubleArray, by: DoubleArray): Double {
            var total = 0.0
            for (i in ax.indices) { val dx = ax[i] - bx[i]; val dy = ay[i] - by[i]; total += dx * dx + dy * dy }
            return total / ax.size
        }

        /** Dynamic time warping of two equally long point lists within a band, symmetric steps (a diagonal step
         * counts twice), as a mean squared distance. */
        private fun warpedDistance(ax: DoubleArray, ay: DoubleArray, bx: DoubleArray, by: DoubleArray, band: Int,
                                   rowA: DoubleArray, rowB: DoubleArray): Double {
            val n = ax.size
            var prev = rowA; var cur = rowB
            prev.fill(Double.POSITIVE_INFINITY)
            for (i in 0 until n) {
                cur.fill(Double.POSITIVE_INFINITY)
                val lo = max(0, i - band); val hi = min(n - 1, i + band)
                for (j in lo..hi) {
                    val dx = ax[i] - bx[j]; val dy = ay[i] - by[j]
                    val c = dx * dx + dy * dy
                    var best = if (i == 0 && j == 0) 2 * c else Double.POSITIVE_INFINITY
                    if (i > 0 && j > 0) best = min(best, prev[j - 1] + 2 * c)
                    if (i > 0) best = min(best, prev[j] + c)
                    if (j > 0) best = min(best, cur[j - 1] + c)
                    cur[j] = best
                }
                val swap = prev; prev = cur; cur = swap
            }
            return prev[n - 1] / (2 * n)
        }

        /** The path's turns and pauses in order along it, as [x, y, strength] arrays: the path is read every
         * [Parameters.evidenceStep] pitches; a point scores by how sharply the path turns there and how long the
         * finger took over it against the rest of the swipe; the strongest at least [Parameters.evidenceSpacing]
         * apart, away from the ends, count. */
        private fun evidence(rawX: DoubleArray, rawY: DoubleArray, rawCount: Int, times: DoubleArray?, length: Double, p: Parameters): Array<DoubleArray> {
            val none = arrayOf(DoubleArray(0), DoubleArray(0), DoubleArray(0))
            val count = (length / p.evidenceStep).toInt() + 1
            if (count < 5) return none
            val px = DoubleArray(count); val py = DoubleArray(count)
            resample(rawX, rawY, rawCount, length, px, py)
            val step = length / (count - 1)
            val score = DoubleArray(count)
            val k = max(1, (p.turnWindow / step).roundToInt())
            if (count > 2 * k) for (i in k until count - k) {
                val ax = px[i] - px[i - k]; val ay = py[i] - py[i - k]
                val bx = px[i + k] - px[i]; val by = py[i + k] - py[i]
                val angle = atan2(abs(ax * by - ay * bx), ax * bx + ay * by) * 180 / Math.PI
                score[i] = ((angle - p.turnFrom) / (p.turnFull - p.turnFrom)).coerceIn(0.0, 1.0)
            }
            val guard = ceil(p.evidenceGuard / step).toInt()
            if (count <= 2 * guard + 1) return none
            if (times != null) {
                // The time at each point read, from the raw points' times along the path.
                val at = DoubleArray(count)
                var segment = 0
                var walked = 0.0
                var span = hypot(rawX[1] - rawX[0], rawY[1] - rawY[0])
                for (i in 0 until count) {
                    val target = step * i
                    while (walked + span < target && segment < rawCount - 2) {
                        walked += span
                        segment++
                        span = hypot(rawX[segment + 1] - rawX[segment], rawY[segment + 1] - rawY[segment])
                    }
                    val t = if (span > 0) ((target - walked) / span).coerceIn(0.0, 1.0) else 0.0
                    at[i] = times[segment] + t * (times[min(segment + 1, rawCount - 1)] - times[segment])
                }
                val w = max(1, (p.dwellWindow / step).roundToInt())
                val perPitch = DoubleArray(count) {
                    val lo = max(0, it - w); val hi = min(count - 1, it + w)
                    (at[hi] - at[lo]) / (step * (hi - lo))
                }
                val middle = perPitch.copyOfRange(guard, count - guard).also { it.sort() }
                val median = middle[middle.size / 2]
                if (median > 0) {
                    val from = ln(p.dwellFrom); val full = ln(p.dwellFull)
                    for (i in guard until count - guard) if (perPitch[i] > 0) {
                        val dwell = ((ln(perPitch[i] / median) - from) / (full - from)).coerceIn(0.0, 1.0)
                        score[i] = max(score[i], dwell)
                    }
                }
            }
            // The strongest first, each keeping its neighbours within the spacing out.
            val spacing = max(1, (p.evidenceSpacing / step).roundToInt())
            val order = (guard until count - guard).filter { score[it] >= p.evidenceFloor }
                .sortedWith(compareByDescending<Int> { score[it] }.thenBy { it })
            val taken = ArrayList<Int>()
            for (i in order) if (taken.all { abs(it - i) >= spacing }) taken.add(i)
            taken.sort()
            return arrayOf(DoubleArray(taken.size) { px[taken[it]] }, DoubleArray(taken.size) { py[taken[it]] },
                DoubleArray(taken.size) { score[taken[it]] })
        }

        /** Nats for how well a word's keys (the first [m] of [kx], [ky], in pitches) account for the path's
         * turns and pauses, in order: an edit distance where a key accounts for the ones near it, a turn or
         * pause no key accounts for costs by its strength, and a key with none costs [Parameters.cornerKeyCost]
         * where the word turns, [Parameters.straightKeyCost] where it goes straight on (when the path has
         * times). The first and last keys cost nothing without one. */
        private fun evidenceCost(kx: DoubleArray, ky: DoubleArray, m: Int, g: Gesture, p: Parameters,
                                 rowA: DoubleArray, rowB: DoubleArray): Double {
            val n = g.evidenceCount
            if (m < 2) return 0.0
            val reach = p.evidenceReach * p.evidenceReach
            val spread = 2 * p.evidenceSigma * p.evidenceSigma
            val straight = cos(p.straightAngle * Math.PI / 180)
            fun missing(i: Int): Double {
                if (i <= 0 || i >= m - 1) return 0.0
                val ax = kx[i] - kx[i - 1]; val ay = ky[i] - ky[i - 1]
                val bx = kx[i + 1] - kx[i]; val by = ky[i + 1] - ky[i]
                val la = hypot(ax, ay); val lb = hypot(bx, by)
                if (la <= 1e-6 || lb <= 1e-6) return 0.0
                val goesStraight = (ax * bx + ay * by) / (la * lb) >= straight
                return if (goesStraight) (if (g.timed) p.straightKeyCost else 0.0) else p.cornerKeyCost
            }
            fun accounts(i: Int, j: Int): Double {
                val dx = kx[i] - g.evidenceX[j]; val dy = ky[i] - g.evidenceY[j]
                val d = dx * dx + dy * dy
                return if (d <= reach) d / spread else Double.POSITIVE_INFINITY
            }
            fun unexplained(j: Int) = p.unexplainedCost * g.strength[j]
            // Row i: keys 0..i placed; column j: the first j turns and pauses read.
            var prev = rowA; var cur = rowB
            prev[0] = 0.0
            for (j in 0 until n) prev[j + 1] = prev[j] + min(unexplained(j), accounts(0, j))
            for (i in 1 until m) {
                val skip = missing(i)
                cur[0] = prev[0] + skip
                for (j in 0 until n) {
                    val near = accounts(i, j)
                    var best = prev[j + 1] + skip
                    best = min(best, prev[j] + near)
                    best = min(best, cur[j] + min(unexplained(j), near))
                    cur[j + 1] = best
                }
                val swap = prev; prev = cur; cur = swap
            }
            return prev[n]
        }
    }

    private class IntList {
        private var data = IntArray(256)
        var size = 0; private set
        fun add(v: Int) { if (size == data.size) data = data.copyOf(size * 2); data[size++] = v }
        operator fun get(i: Int) = data[i]
    }
    private class DoubleList {
        private var data = DoubleArray(256)
        var size = 0; private set
        fun add(v: Double) { if (size == data.size) data = data.copyOf(size * 2); data[size++] = v }
        operator fun get(i: Int) = data[i]
    }
}

/** What a swipe reads as for one language, as the keyboard offers it: [SwipeDecoder]'s readings of the
 * model, English's contractions and your own words, ranked with a rare name costing more. [prepare] on the
 * main thread before a swipe; [decode] and [ranked] may then run on any thread. */
internal class SwipeReader(private val spatial: SpatialDecoder) {
    val model get() = spatial.model
    private val decoder = SwipeDecoder(spatial.model)
    /** The decoder's parameters; Labs › Keyboard › Tolerant swipes swaps in [SwipeDecoder.Parameters.Lenient]. */
    var parameters: SwipeDecoder.Parameters
        get() = decoder.parameters
        set(value) { decoder.parameters = value }
    @Volatile private var secondary: SwipeReader? = null
    /** The confidence penalties snapshotted for this swipe (preview and final decode must agree). */
    @Volatile private var bilingualPenalties: BilingualPenalties? = null
    @Volatile private var neural: NeuralLanguageModel? = null
    @Volatile private var personalLm: PersonalLanguageModel? = null
    @Volatile private var blockedWord: ((String) -> Boolean)? = null
    private var builtFrom: PersonalWords? = null
    private var builtFromVersion = Int.MIN_VALUE
    /** The learned words (with habit prices quantized to 0.25 nats) the built extras carry: committing
     * another word bumps the personal model's version without changing this list in most swipes, and
     * re-encoding every extra (contractions, your words, spellings) for that is wasted main-thread work. */
    private var builtLearnedKey: List<Pair<String, Int>> = emptyList()
    private var built = false

    private val spelledExtras: List<SwipeDecoder.ExtraWords.Word> by lazy {
        // Words with a spelling of their own ("github" -> "GitHub") that the main list lacks, as the tap
        // suggestions show them. Without this, a brand like GitHub can be typed but not swiped.
        model.spellings?.entries.orEmpty()
            .filter { (lower, _) -> model.index(lower) < 0 }
            .map { (lower, spelling) ->
                SwipeDecoder.ExtraWords.Word(spelling, model.validCost(lower) ?: SwipeDecoder.OWN_WORD_COST)
            }
    }

    /** Swear words as Suggest swear words says, and the extra words again when your own words changed. */
    @JvmOverloads
    fun prepare(
        swears: Boolean,
        secondaryDecoder: SpatialDecoder? = null,
        neuralLm: NeuralLanguageModel? = null,
        personalLanguage: PersonalLanguageModel? = null,
        lenient: Boolean = false,
        bilingualPenalties: BilingualPenalties? = null,
        blocked: ((String) -> Boolean)? = null,
    ) {
        this.bilingualPenalties = bilingualPenalties
        decoder.swears = swears
        decoder.parameters = if (lenient) SwipeDecoder.Parameters.Lenient else SwipeDecoder.Parameters()
        blockedWord = blocked
        secondary = secondaryDecoder?.takeIf { it.model.language != model.language }?.swipe?.also {
            it.prepare(swears, lenient = lenient, neuralLm = neuralLm, personalLanguage = personalLanguage, blocked = blocked)
        }
        neural = neuralLm?.takeIf { it.language == model.language }
        personalLm = personalLanguage
        val personal = spatial.personal
        val learnedVersion = personalLanguage?.version ?: -1
        if (built && personal === builtFrom && learnedVersion == builtFromVersion) return
        // Words you keep committing (Labs › Learn your phrases) read beside the model's too, priced by
        // habit: without this a word learned by tapping ("subagentes") completes in the strip but has
        // no swipe candidate at all, however often you wrote it.
        val learned = personalLanguage?.frequentWordsWithBonus(model.language).orEmpty()
            .map { (word, bonus) -> SwipeDecoder.ExtraWords.Word(word, SwipeDecoder.OWN_WORD_COST - bonus) }
        val learnedKey = learned.map { it.text to (it.cost * 4).toInt() }
        if (built && personal === builtFrom && learnedKey == builtLearnedKey) {
            // Habit moved the prices by less than the quantization: the built extras already say this.
            builtFromVersion = learnedVersion
            return
        }
        built = true; builtFrom = personal; builtFromVersion = learnedVersion; builtLearnedKey = learnedKey
        val words = (if (model.language == "en") contractions.map { SwipeDecoder.ExtraWords.Word(it, SwipeDecoder.costOfContraction(it), true) }
            else emptyList()) + personal?.words.orEmpty().map { SwipeDecoder.ExtraWords.Word(it, SwipeDecoder.OWN_WORD_COST) } + learned + spelledExtras
        decoder.extra = if (words.isEmpty()) null else SwipeDecoder.ExtraWords(model, words)
    }

    @JvmOverloads
    fun decode(xs: DoubleArray, ys: DoubleArray, times: DoubleArray?, count: Int, grid: KeyGrid, previous: String?,
               limit: Int, cancelled: (() -> Boolean)? = null): SwipeDecoder.Reading {
        // Each decoder shortlists a few beyond the asked limit, so a candidate ranked just below the cut in
        // its own language still reaches the merge instead of being truncated away before it.
        val primary = decoder.read(xs, ys, times, count, grid, previous, limit + 4, cancelled)
        if (cancelled?.invoke() == true) return SwipeDecoder.Reading(emptyList(), 0)
        val sec = secondary ?: return SwipeDecoder.Reading(primary.candidates.take(limit), primary.scored)
        val extra = sec.decode(xs, ys, times, count, grid, previous, limit + 4, cancelled)
        if (cancelled?.invoke() == true) return SwipeDecoder.Reading(emptyList(), 0)
        if (extra.candidates.isEmpty())
            return SwipeDecoder.Reading(primary.candidates.take(limit), primary.scored + extra.scored)
        // Slight bias toward the primary layout so ambiguous short words stay Spanish; lowered when the previous
        // word is already exclusively in the secondary language (multi-word English phrases).
        val prev = previous?.lowercase()
        val prevInSecondaryOnly = prev != null &&
            (sec.model.index(prev) >= 0 || sec.model.known(prev)) &&
            model.index(prev) < 0 && !model.known(prev) && (spatial.personal?.index(prev) ?: -1) < 0
        val snap = bilingualPenalties
        val (primPenalty, penalty) = if (snap != null) snap.primary to snap.secondary
            else 0.0 to if (prevInSecondaryOnly) BILINGUAL_CONTINUATION_PENALTY else BILINGUAL_PENALTY
        val best = LinkedHashMap<String, SwipeDecoder.Candidate>(primary.candidates.size + extra.candidates.size)
        for (c in primary.candidates) best[c.text.lowercase()] = SwipeDecoder.Candidate(c.text, c.cost + primPenalty)
        for (c in extra.candidates) {
            val penalized = SwipeDecoder.Candidate(c.text, c.cost + penalty)
            val key = c.text.lowercase()
            val cur = best[key]
            if (cur == null || penalized.cost < cur.cost) best[key] = penalized
        }
        val merged = best.values.sortedBy { it.cost }.take(limit)
        return SwipeDecoder.Reading(merged, primary.scored + extra.scored)
    }

    /** The readings best first once a rare name or abbreviation costs [NAME_COST] more (iPhone's `SwipeTyping.ranked`):
     * the model's lowercase list holds names ("kent", "ut") a loose swipe of a common word could read as, and they
     * would go in capitalised mid-sentence. Common ones ("john", "york") and your own words cost nothing more, and nor
     * does any in English, whose model holds SCOWL's names at their own counts (benchmark/typing/README.md › Swipe typing). */
    @JvmOverloads
    fun ranked(candidates: List<SwipeDecoder.Candidate>, sentenceContext: List<String> = emptyList()): List<String> {
        val sec = secondary
        fun rareName(text: String): Boolean {
            // German's capitals list marks its nouns, not names, and English's names are words at their own counts.
            if (model.language == "de" || model.language == "en") return false
            // A sentence's first word is often a name ("Mary", "Tomás"); don't penalize names there.
            if (model.language == "es" && sentenceContext.isEmpty()) return false
            if (text != text.lowercase() || text.length < 2 || (model.capitals?.percent(text) ?: -1) < 95) return false
            if (spatial.personal?.owns(text) == true) return false
            val i = model.index(text)
            if (i < 0 && sec != null && (sec.model.index(text) >= 0 || sec.model.known(text))) return false
            return i < 0 || model.unigramCost(i) > COMMON_NAME_COST
        }
        val activeNeural = neural
        val activePersonal = personalLm
        val prev1 = sentenceContext.lastOrNull()
        val prev2 = if (sentenceContext.size >= 2) sentenceContext[sentenceContext.size - 2] else null
        // The neural model reads a sentence's first word too: with no word before it, the model's
        // unigram cost is the n-gram side of the blend (a sentence often starts with "Él", "Qué" or
        // "Cómo", which the unigram alone ranks below the unaccented article or conjunction).
        val reRank = candidates.size >= 2 &&
            (activeNeural != null || activePersonal != null || (model.language == "es" && prev1 != null))
        val neuralScores = if (reRank && activeNeural != null) {
            activeNeural.scoreWords(sentenceContext, candidates.map { it.text.lowercase() })
        } else null
        val personalScores = if (reRank && activePersonal != null && prev1 != null) {
            activePersonal.nextScores(model.language, prev1, 6, prev2)
                .associate { it.first.lowercase(Locale.ROOT) to it.second }
        } else emptyMap()
        // In an English context the primary neural model and Spanish prior have nothing to say: applying
        // their deltas to English candidates (or Spanish ones boosted by an English sentence) is noise.
        val prev1Lower = prev1?.lowercase()
        val englishContext = sec != null && prev1Lower != null &&
            (sec.model.index(prev1Lower) >= 0 || sec.model.known(prev1Lower)) &&
            model.index(prev1Lower) < 0 && !model.known(prev1Lower)
        fun contextDelta(idx: Int, text: String): Double {
            if (!reRank) return 0.0
            val lower = text.lowercase()
            var delta = 0.0
            if (neuralScores != null && !englishContext) {
                val lp = neuralScores[idx]
                if (lp.isFinite()) {
                    val hextmLm = model.cost(lower, prev1)
                    if (hextmLm != null) {
                        // The neural model reads the whole sentence where the pair model sees one word;
                        // an eight-nat cap keeps one confident but odd reading from taking the word.
                        delta += ((-lp.toDouble()) - hextmLm).coerceIn(-8.0, 8.0)
                    }
                }
            }
            if (model.language == "es" && prev1 != null && !englishContext) {
                delta += (0.5 * ContextWords.spanishPrior(lower, prev1)).coerceIn(-2.0, 2.0)
            }
            personalScores[lower]?.let { s -> delta -= (0.55 * ln(1.0 + s)).coerceAtMost(2.5) }
            return delta
        }
        // Each candidate's rare-name and context adjustments are computed once, not per comparison.
        val scored = candidates.withIndex()
            .filter { blockedWord?.invoke(it.value.text.lowercase()) != true }
            .map {
                (it.value.cost + (if (rareName(it.value.text)) NAME_COST else 0.0) +
                    contextDelta(it.index, it.value.text)) to it
            }
        return scored.sortedWith(compareBy<Pair<Double, IndexedValue<SwipeDecoder.Candidate>>> { it.first }
            .thenBy { it.second.index }).map { it.second.value.text }
    }

    companion object {
        const val NAME_COST = 4.0
        /** About the model's 2,500th word. */
        const val COMMON_NAME_COST = 10.0
        /** Cost bias (nats) in favour of the active layout when Labs › Bilingual English is on. */
        const val BILINGUAL_PENALTY = 1.8
        /** Lower bias when the previous word is already exclusively in the secondary language. */
        const val BILINGUAL_CONTINUATION_PENALTY = 0.4
        /** English contractions the tap decoder fixes or offers (iPhone's `AutocorrectEngine.englishContractions`). */
        val contractions: List<String> = (englishFixes.values.filter { '\'' in it } + TypingWord.suggestOnly.values).distinct().sorted()
    }
}
