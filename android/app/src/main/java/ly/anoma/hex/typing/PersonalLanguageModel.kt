package ly.anoma.hex.typing

import java.util.concurrent.Executors
import kotlin.math.ln
import kotlin.math.pow

/** Labs › Keyboard › Learn your phrases: on-device per-language unigram, bigram, trigram, and sentence-starter
 * model with continuous recency decay, learned from words you actually commit. Stays strictly local,
 * bounded in size, and never records passwords, URLs, terminals or incognito fields. */
internal class PersonalLanguageModel(private val clockMs: () -> Long = System::currentTimeMillis) {
    private data class Entry(var weight: Double, var lastMs: Long, var hits: Int = 1, var surface: String? = null)

    private class Bucket {
        val unigrams = HashMap<String, Entry>()
        val starters = HashMap<String, Entry>()
        val bigrams = HashMap<String, HashMap<String, Entry>>()
        val trigrams = HashMap<String, HashMap<String, Entry>>()
        /** Word two positions before -> the word that followed (skip-bigram). */
        val skips = HashMap<String, HashMap<String, Entry>>()
        var totalBigrams = 0
        var totalTrigrams = 0
        var totalSkips = 0
    }

    private data class SessionWord(val language: String, val key: String)

    private val buckets = HashMap<String, Bucket>()
    /** Last words committed in this field, newest last; never serialized and cleared on field change. */
    private val session = ArrayDeque<SessionWord>()
    /** Bumped on every mutation, so swipe candidate lists can tell cheaply that the learned words changed. */
    @Volatile var version: Int = 0
        private set
    @Volatile private var dirty = false
    @Volatile var onSave: ((String) -> Unit)? = null
    private var unsavedUpdates = 0
    /** A background save is queued: periodic saves serialize the whole model (~6,200 entries at the caps),
     * which used to stall the keyboard's main thread every [SAVE_EVERY] committed words. */
    private var savePending = false
    private val writeLock = Any()

    private fun nowMs(): Long = clockMs().coerceAtLeast(0L)

    /** One entry's current exponentially decayed weight at [now], with a 21-day half-life. */
    private fun score(entry: Entry, now: Long): Double {
        if (entry.weight <= 0.0) return 0.0
        val age = (now - entry.lastMs).coerceAtLeast(0L)
        if (age == 0L) return entry.weight
        return entry.weight * 0.5.pow(age.toDouble() / HALF_LIFE_MS)
    }

    /** Records a committed [word] in [language], with up to two preceding words ([beforePrevious], [previous])
     * and whether [word] started a sentence ([sentenceStart]). */
    @Synchronized fun record(
        language: String,
        previous: String?,
        word: String,
        beforePrevious: String? = null,
        sentenceStart: Boolean = false,
        weight: Double = 1.0,
    ) {
        if (weight <= 0.0) return
        val amount = weight.coerceAtMost(2.0)
        val now = nowMs()
        val clean = word.trim().replace('\u2019', '\'')
        val w = normalize(clean) ?: return
        val autoStart = sentenceStart && clean.firstOrNull()?.isUpperCase() == true &&
            clean.drop(1).none { it.isUpperCase() }
        val surface = if (autoStart) null else clean.takeIf { it != w }
        val bucket = buckets.getOrPut(language) { Bucket() }

        val (uni, _) = bump(bucket.unigrams, w, now, amount)
        if (!autoStart) uni.surface = surface
        if (bucket.unigrams.size > MAX_UNIGRAMS) pruneMap(bucket.unigrams, MAX_UNIGRAMS, now)
        rememberSession(language, w)

        if (sentenceStart) {
            bump(bucket.starters, w, now, amount)
            if (bucket.starters.size > MAX_STARTERS) pruneMap(bucket.starters, MAX_STARTERS, now)
        }

        val prev = previous?.let(::normalize)
        val prev2 = beforePrevious?.let(::normalize)
        if (prev != null && prev != w) {
            val row = bucket.bigrams.getOrPut(prev) { HashMap() }
            if (bump(row, w, now, amount).second) bucket.totalBigrams++
            if (row.size > MAX_FOLLOWERS_PER_WORD) bucket.totalBigrams -= pruneRow(row, MAX_FOLLOWERS_PER_WORD, now)
            if (bucket.totalBigrams > MAX_BIGRAMS) bucket.totalBigrams = pruneTable(bucket.bigrams, MAX_BIGRAMS, now)

            if (prev2 != null && prev2 != prev) {
                val key = "$prev2 $prev"
                val triRow = bucket.trigrams.getOrPut(key) { HashMap() }
                if (bump(triRow, w, now, amount).second) bucket.totalTrigrams++
                if (triRow.size > MAX_FOLLOWERS_PER_PAIR) bucket.totalTrigrams -= pruneRow(triRow, MAX_FOLLOWERS_PER_PAIR, now)
                if (bucket.totalTrigrams > MAX_TRIGRAMS) bucket.totalTrigrams = pruneTable(bucket.trigrams, MAX_TRIGRAMS, now)
            }
        }
        if (prev2 != null && prev2 != w) {
            val row = bucket.skips.getOrPut(prev2) { HashMap() }
            if (bump(row, w, now, amount).second) bucket.totalSkips++
            if (row.size > MAX_SKIP_FOLLOWERS) bucket.totalSkips -= pruneRow(row, MAX_SKIP_FOLLOWERS, now)
            if (bucket.totalSkips > MAX_SKIPS) bucket.totalSkips = pruneTable(bucket.skips, MAX_SKIPS, now)
        }
        dirty = true
        version++
        unsavedUpdates++
        if (unsavedUpdates >= SAVE_EVERY) scheduleSave()
    }

    private fun rememberSession(language: String, key: String) {
        session.removeAll { it.language == language && it.key == key }
        session.addLast(SessionWord(language, key))
        while (session.size > SESSION_MAX) session.removeFirst()
    }

    /** Forgets the ephemeral recent-word cache (a new field, leaving the keyboard or Incognito). */
    @Synchronized fun clearSession() {
        session.clear()
    }

    private fun sessionScore(language: String, key: String): Double {
        if (session.isEmpty()) return 0.0
        var best = 0.0
        var age = 0
        for (i in session.indices.reversed()) {
            val item = session[i]
            if (item.language == language) {
                if (item.key == key) best = maxOf(best, Math.pow(SESSION_DECAY, age.toDouble()))
                age++
            }
        }
        return best
    }

    /** Your most-used words in [language] (at least [MIN_UNIGRAM_HITS] commits, not decayed away),
     * most used first: the words swipe typing may read beside the model's, so a word you keep typing
     * with the keys can also be swiped. */
    @Synchronized fun frequentWords(language: String, limit: Int = 300): List<String> {
        val bucket = buckets[language] ?: return emptyList()
        val now = nowMs()
        // Decorate-sort-undecorate: score() (a pow) once per entry, not once per comparison.
        return bucket.unigrams.entries.asSequence()
            .filter { it.value.hits >= MIN_UNIGRAM_HITS && score(it.value, now) >= MIN_VISIBLE_SCORE }
            .map { (it.value.surface ?: it.key) to score(it.value, now) }
            .sortedWith(compareByDescending<Pair<String, Double>> { it.second }.thenBy { it.first })
            .take(limit)
            .map { it.first }
            .toList()
    }

    /** Same as [frequentWords], paired with each word's standalone unigram bonus ([personalBonus] with no
     * previous word), computed under one lock acquisition so swipe preparation does not re-lock per word. */
    @Synchronized fun frequentWordsWithBonus(language: String, limit: Int = 300): List<Pair<String, Double>> {
        val bucket = buckets[language] ?: return emptyList()
        val now = nowMs()
        return bucket.unigrams.entries.asSequence()
            .filter { it.value.hits >= MIN_UNIGRAM_HITS && score(it.value, now) >= MIN_VISIBLE_SCORE }
            .map { (key, entry) -> (entry.surface ?: key) to score(entry, now) }
            .sortedWith(compareByDescending<Pair<String, Double>> { it.second }.thenBy { it.first })
            .take(limit)
            .map { (word, s) -> word to (UNIGRAM_BONUS_WEIGHT * ln(1.0 + s)).coerceIn(0.0, MAX_BONUS_NATS) }
            .toList()
    }

    /** Likeliest next words you have used after ([beforePrevious], [previous]) in [language],
     * combining trigram matches (highest priority), bigram matches, skip-bigrams and the current
     * field's session cache, all weighted by recency. */
    @Synchronized fun nextScores(
        language: String,
        previous: String?,
        limit: Int = 3,
        beforePrevious: String? = null,
    ): List<Pair<String, Double>> {
        val prev = previous?.let(::normalize) ?: return emptyList()
        val bucket = buckets[language] ?: return emptyList()
        val now = nowMs()
        val scored = HashMap<String, Double>()

        val prev2 = beforePrevious?.let(::normalize)
        if (prev2 != null && prev2 != prev) {
            bucket.trigrams["$prev2 $prev"]?.forEach { (w, e) ->
                val s = score(e, now)
                if (w != prev && e.hits >= MIN_TRIGRAM_HITS && s >= MIN_VISIBLE_SCORE) {
                    val ratio = (s / MIN_TRIGRAM_HITS).coerceAtMost(1.0)
                    scored[w] = TRIGRAM_BONUS * ratio + s * TRIGRAM_WEIGHT
                }
            }
        }
        bucket.bigrams[prev]?.forEach { (w, e) ->
            val s = score(e, now)
            if (w != prev && e.hits >= MIN_BIGRAM_HITS && s >= MIN_VISIBLE_SCORE) {
                scored[w] = (scored[w] ?: 0.0) + s * BIGRAM_WEIGHT
            }
        }
        if (prev2 != null) {
            bucket.skips[prev2]?.forEach { (w, e) ->
                val s = score(e, now)
                if (w != prev && w != prev2 && e.hits >= MIN_SKIP_HITS && s >= MIN_VISIBLE_SCORE) {
                    scored[w] = (scored[w] ?: 0.0) + s * SKIP_WEIGHT
                }
            }
        }
        if (scored.isNotEmpty()) {
            val keys = scored.keys.toList()
            for (w in keys) {
                val boost = sessionScore(language, w)
                if (boost > 0.0) scored[w] = (scored[w] ?: 0.0) + boost * SESSION_NEXT_WEIGHT
            }
        }
        return scored.entries.asSequence()
            .sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key })
            .take(limit)
            .map { display(bucket, it.key) to it.value }
            .toList()
    }

    fun nextWords(
        language: String,
        previous: String?,
        limit: Int = 3,
        beforePrevious: String? = null,
    ): List<String> = nextScores(language, previous, limit, beforePrevious).map { it.first }

    /** Your most frequent sentence/message starters in [language], weighted by recency. */
    @Synchronized fun sentenceStarters(language: String, limit: Int = 3): List<String> {
        val bucket = buckets[language] ?: return emptyList()
        val now = nowMs()
        return bucket.starters.entries.asSequence()
            .filter { it.value.hits >= MIN_STARTER_HITS && score(it.value, now) >= MIN_VISIBLE_SCORE }
            .map { (key, entry) -> (entry.surface ?: key) to score(entry, now) }
            .sortedWith(compareByDescending<Pair<String, Double>> { it.second }.thenBy { it.first })
            .take(limit)
            .map { it.first }
            .toList()
    }

    /** Personal completions for a [prefix] in [language], preferring trigram then bigram then unigram matches.
     * Unaccented base letters in [prefix] match accented/ñ words; explicit accents stay strict. */
    @Synchronized fun completions(
        language: String,
        prefix: String,
        previous: String?,
        limit: Int = 2,
        beforePrevious: String? = null,
    ): List<String> {
        val p = normalize(prefix) ?: return emptyList()
        val bucket = buckets[language] ?: return emptyList()
        val now = nowMs()
        val scored = HashMap<String, Double>()
        val prev = previous?.let(::normalize)
        val prev2 = beforePrevious?.let(::normalize)
        fun exactBonus(w: String): Double = if (w.startsWith(p)) 0.01 else 0.0
        if (prev2 != null && prev != null && prev2 != prev) {
            bucket.trigrams["$prev2 $prev"]?.forEach { (w, e) ->
                val s = score(e, now)
                if (matchesPrefix(w, p) && e.hits >= MIN_TRIGRAM_HITS && s >= MIN_VISIBLE_SCORE) {
                    val ratio = (s / MIN_BIGRAM_HITS).coerceAtMost(1.0)
                    scored[w] = 30.0 * ratio + s * TRIGRAM_WEIGHT + exactBonus(w)
                }
            }
        }
        if (prev != null) {
            bucket.bigrams[prev]?.forEach { (w, e) ->
                val s = score(e, now)
                if (matchesPrefix(w, p) && e.hits >= MIN_BIGRAM_HITS && s >= MIN_VISIBLE_SCORE) {
                    val ratio = (s / MIN_BIGRAM_HITS).coerceAtMost(1.0)
                    val bi = 10.0 * ratio + s * BIGRAM_WEIGHT + exactBonus(w)
                    scored[w] = maxOf(scored[w] ?: 0.0, bi)
                }
            }
        }
        for ((w, e) in bucket.unigrams) {
            val s = score(e, now)
            if (w.length > p.length && e.hits >= MIN_UNIGRAM_HITS && s >= MIN_VISIBLE_SCORE && matchesPrefix(w, p)) {
                scored[w] = maxOf(scored[w] ?: 0.0, s + exactBonus(w))
            }
        }
        for (i in session.indices.reversed()) {
            val item = session[i]
            if (item.language != language || item.key.length <= p.length || !matchesPrefix(item.key, p)) continue
            val s = SESSION_COMPLETION_BASE + exactBonus(item.key)
            scored[item.key] = maxOf(scored[item.key] ?: 0.0, s)
        }
        return scored.entries.asSequence()
            .sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key })
            .take(limit)
            .map { display(bucket, it.key) }
            .toList()
    }

    /** Recent words committed in the current field session (most recent first); never persisted,
     * cleared on field change, leave, or incognito. */
    @Synchronized fun sessionWords(language: String, limit: Int = 12): List<String> {
        if (limit <= 0) return emptyList()
        val bucket = buckets[language] ?: return emptyList()
        val out = ArrayList<String>(limit)
        val seen = HashSet<String>(limit)
        for (i in session.indices.reversed()) {
            val s = session[i]
            if (s.language == language && seen.add(s.key)) {
                out += display(bucket, s.key)
                if (out.size >= limit) break
            }
        }
        return out
    }

    /** Languages with stored words, sorted, so Settings › Your words can list every bucket. */
    @Synchronized fun languages(): List<String> = buckets.keys.sorted()

    /** Words with enough decayed evidence to count as part of your own vocabulary (at least two clean
     * commits, still above [LEARNED_MIN_SCORE] after decay), most used first, in your spelling. */
    @Synchronized fun learnedWords(language: String, minScore: Double = LEARNED_MIN_SCORE, limit: Int = 500): List<String> {
        val bucket = buckets[language] ?: return emptyList()
        val now = nowMs()
        return bucket.unigrams.entries.asSequence()
            .map { (key, entry) -> (entry.surface ?: key) to score(entry, now) }
            .filter { it.second >= minScore && it.first.length >= 2 }
            .sortedWith(compareByDescending<Pair<String, Double>> { it.second }.thenBy { it.first })
            .take(limit)
            .map { it.first }
            .toList()
    }

    /** Whether [word] is one of your learned words in [language] (at least two commits, not decayed away). */
    @Synchronized fun isLearned(language: String, word: String): Boolean {
        val w = normalize(word) ?: return false
        if (w.length < 2) return false
        val entry = buckets[language]?.unigrams?.get(w) ?: return false
        return score(entry, nowMs()) >= LEARNED_MIN_SCORE
    }

    /** The wording to show for [key] in [bucket]: your last intentional spelling, else lowercase. */
    private fun display(bucket: Bucket, key: String): String = bucket.unigrams[key]?.surface ?: key

    /**
     * How much cheaper [word] should score after [previous]/[beforePrevious] because you have committed
     * it there before, in nats (0 or more, capped at [MAX_BONUS_NATS]): the decayed unigram count plus
     * the bigram count (and trigram, when both previous words are known), each log-scaled so the first
     * uses move the needle a little and repetition saturates. Subtraction from a candidate's cost must
     * never beat a clear static margin: with the cap below the correction margins (3.0/1.5 nats in
     * `ContextWords`), learned evidence only wins close calls. Unknown words and counts of one (bigram /
     * trigram) earn nothing. */
    @Synchronized fun personalBonus(language: String, word: String, previous: String?, beforePrevious: String? = null): Double {
        val w = normalize(word) ?: return 0.0
        val bucket = buckets[language] ?: return 0.0
        val now = nowMs()
        var bonus = 0.0
        bucket.unigrams[w]?.let { bonus += UNIGRAM_BONUS_WEIGHT * ln(1.0 + score(it, now)) }
        val prev = previous?.let(::normalize)
        if (prev != null && prev != w) {
            bucket.bigrams[prev]?.get(w)?.takeIf { it.hits >= MIN_BIGRAM_HITS && score(it, now) >= MIN_VISIBLE_SCORE }
                ?.let { bonus += CONTEXT_BONUS_WEIGHT * ln(1.0 + score(it, now)) }
            val prev2 = beforePrevious?.let(::normalize)
            if (prev2 != null && prev2 != prev) {
                bucket.trigrams["$prev2 $prev"]?.get(w)?.takeIf { it.hits >= MIN_TRIGRAM_HITS && score(it, now) >= MIN_VISIBLE_SCORE }
                    ?.let { bonus += CONTEXT_BONUS_WEIGHT * ln(1.0 + score(it, now)) }
            }
        }
        return bonus.coerceIn(0.0, MAX_BONUS_NATS)
    }

    /** Takes back one [record] of [word] after [previous] (an autocorrection the user undid): decrements
     * the same counts [record] bumped, dropping entries that reach zero. Floors at removal, never negative. */
    @Synchronized fun unrecord(language: String, previous: String?, word: String, beforePrevious: String? = null,
                               sentenceStart: Boolean = false, weight: Double = 1.0) {
        if (weight <= 0.0) return
        val amount = weight.coerceAtMost(2.0)
        val w = normalize(word) ?: return
        val bucket = buckets[language] ?: return
        val now = nowMs()
        fun decrement(map: MutableMap<String, Entry>, key: String): Boolean {
            val e = map[key] ?: return false
            val left = score(e, now) - amount
            if (left <= 0.01 || e.hits <= 1) map.remove(key)
            else { e.weight = left; e.lastMs = now; e.hits-- }
            return true
        }
        var changed = decrement(bucket.unigrams, w)
        if (sentenceStart) changed = decrement(bucket.starters, w) || changed
        val prev = previous?.let(::normalize)
        val prev2 = beforePrevious?.let(::normalize)
        if (prev != null && prev != w) {
            val row = bucket.bigrams[prev]
            if (row != null && decrement(row, w)) {
                changed = true
                if (w !in row) {
                    bucket.totalBigrams--
                    if (row.isEmpty()) bucket.bigrams.remove(prev)
                }
            }
            if (prev2 != null && prev2 != prev) {
                val key = "$prev2 $prev"
                val triRow = bucket.trigrams[key]
                if (triRow != null && decrement(triRow, w)) {
                    changed = true
                    if (w !in triRow) {
                        bucket.totalTrigrams--
                        if (triRow.isEmpty()) bucket.trigrams.remove(key)
                    }
                }
            }
        }
        if (prev2 != null && prev2 != w) {
            val row = bucket.skips[prev2]
            if (row != null && decrement(row, w)) {
                changed = true
                if (w !in row) {
                    bucket.totalSkips--
                    if (row.isEmpty()) bucket.skips.remove(prev2)
                }
            }
        }
        if (changed) {
            session.removeAll { it.language == language && it.key == w }
            dirty = true
            version++
            scheduleSave()
        }
    }

    /** Removes [word] from every table in [language] (e.g. if the user explicitly forgets a word). */
    @Synchronized fun forget(language: String, word: String) {
        val w = normalize(word) ?: return
        val bucket = buckets[language] ?: return
        if (forgetIn(bucket, w)) {
            dirty = true
            version++
            scheduleSave()
        }
    }

    /** Removes [word] from every language bucket (blocking a suggestion is language-wide). */
    @Synchronized fun forgetEverywhere(word: String) {
        val w = normalize(word) ?: return
        var changed = false
        for (bucket in buckets.values) if (forgetIn(bucket, w)) changed = true
        if (changed) {
            dirty = true
            version++
            scheduleSave()
        }
    }

    private fun forgetIn(bucket: Bucket, w: String): Boolean {
        var removed = bucket.unigrams.remove(w) != null
        if (bucket.starters.remove(w) != null) removed = true
        val biRow = bucket.bigrams.remove(w)
        if (biRow != null) removed = true
        val biIter = bucket.bigrams.entries.iterator()
        while (biIter.hasNext()) {
            val row = biIter.next().value
            if (row.remove(w) != null) {
                removed = true
                if (row.isEmpty()) biIter.remove()
            }
        }
        val triIter = bucket.trigrams.entries.iterator()
        while (triIter.hasNext()) {
            val entry = triIter.next()
            val parts = entry.key.split(' ')
            if (parts.any { it == w }) {
                triIter.remove()
                removed = true
            } else if (entry.value.remove(w) != null) {
                removed = true
                if (entry.value.isEmpty()) triIter.remove()
            }
        }
        val skipRow = bucket.skips.remove(w)
        if (skipRow != null) removed = true
        val skipIter = bucket.skips.entries.iterator()
        while (skipIter.hasNext()) {
            val row = skipIter.next().value
            if (row.remove(w) != null) {
                removed = true
                if (row.isEmpty()) skipIter.remove()
            }
        }
        if (removed) {
            bucket.totalBigrams = bucket.bigrams.values.sumOf { it.size }
            bucket.totalTrigrams = bucket.trigrams.values.sumOf { it.size }
            bucket.totalSkips = bucket.skips.values.sumOf { it.size }
            session.removeAll { it.key == w }
        }
        return removed
    }

    /** Queues a coalesced background save (one at a time) and releases the model lock before writing
     * so background persistence never stalls keystroke reads. */
    private fun scheduleSave() {
        if (onSave == null || savePending) return
        savePending = true
        saveExecutor.execute {
            synchronized(writeLock) {
                val saver = onSave
                val encoded = synchronized(this) {
                    savePending = false
                    if (!dirty || saver == null) null
                    else {
                        dirty = false
                        unsavedUpdates = 0
                        serialize()
                    }
                }
                if (encoded != null) saver?.invoke(encoded)
            }
        }
    }

    /** Queues a background save if there are unsaved mutations, returning immediately without I/O. */
    fun saveAsync() {
        if (!dirty || onSave == null) return
        synchronized(this) {
            if (dirty) scheduleSave()
        }
    }

    fun save() {
        synchronized(writeLock) {
            val saver = onSave ?: return
            val encoded = synchronized(this) {
                if (!dirty) return
                dirty = false
                unsavedUpdates = 0
                serialize()
            }
            saver(encoded)
        }
    }

    @Synchronized fun reset() {
        buckets.clear()
        session.clear()
        dirty = false
        unsavedUpdates = 0
        version++
    }

    @Synchronized fun serialize(): String = buildString {
        append("v3\n")
        for ((lang, bucket) in buckets) {
            for ((w, e) in bucket.unigrams) {
                append("U\t").append(lang).append('\t').append(w).append('\t').append(e.weight).append('\t').append(e.lastMs)
                    .append('\t').append(e.hits)
                e.surface?.let { append('\t').append(it) }
                append('\n')
            }
            for ((w, e) in bucket.starters) {
                append("S\t").append(lang).append('\t').append(w).append('\t').append(e.weight).append('\t').append(e.lastMs)
                    .append('\t').append(e.hits).append('\n')
            }
            for ((prev, row) in bucket.bigrams) {
                for ((w, e) in row) {
                    append("B\t").append(lang).append('\t').append(prev).append('\t').append(w).append('\t').append(e.weight)
                        .append('\t').append(e.lastMs).append('\t').append(e.hits).append('\n')
                }
            }
            for ((pair, row) in bucket.trigrams) {
                val sp = pair.indexOf(' ')
                if (sp <= 0) continue
                val p2 = pair.substring(0, sp)
                val p1 = pair.substring(sp + 1)
                for ((w, e) in row) {
                    append("T\t").append(lang).append('\t').append(p2).append('\t').append(p1).append('\t').append(w)
                        .append('\t').append(e.weight).append('\t').append(e.lastMs).append('\t').append(e.hits).append('\n')
                }
            }
            for ((prev, row) in bucket.skips) {
                for ((w, e) in row) {
                    append("K\t").append(lang).append('\t').append(prev).append('\t').append(w)
                        .append('\t').append(e.weight).append('\t').append(e.lastMs).append('\t').append(e.hits).append('\n')
                }
            }
        }
    }

    /** Bumps [key] and returns its entry and whether it was newly added. */
    private fun bump(map: HashMap<String, Entry>, key: String, now: Long, amount: Double = 1.0): Pair<Entry, Boolean> {
        val existing = map[key]
        if (existing != null) {
            existing.weight = minOf(MAX_COUNT, score(existing, now) + amount)
            existing.lastMs = now
            existing.hits = minOf(MAX_HITS, existing.hits + 1)
            return existing to false
        }
        val added = Entry(amount, now, 1)
        map[key] = added
        return added to true
    }

    private fun pruneMap(map: HashMap<String, Entry>, limit: Int, now: Long) {
        val drop = map.entries
            .sortedBy { score(it.value, now) }
            .take(map.size - (limit * 3 / 4))
        for (e in drop) map.remove(e.key)
    }

    private fun pruneRow(row: HashMap<String, Entry>, limit: Int, now: Long): Int {
        val drop = row.entries
            .sortedBy { score(it.value, now) }
            .take(row.size - (limit * 3 / 4))
        var removed = 0
        for (e in drop) if (row.remove(e.key) != null) removed++
        return removed
    }

    private fun pruneTable(table: HashMap<String, HashMap<String, Entry>>, limit: Int, now: Long): Int {
        val all = ArrayList<Triple<String, String, Double>>()
        for ((k, row) in table) {
            for ((w, e) in row) all.add(Triple(k, w, score(e, now)))
        }
        all.sortBy { it.third }
        val toRemove = (all.size - (limit * 3 / 4)).coerceAtLeast(0)
        for (i in 0 until toRemove) {
            val (k, w, _) = all[i]
            val row = table[k] ?: continue
            row.remove(w)
            if (row.isEmpty()) table.remove(k)
        }
        return table.values.sumOf { it.size }
    }

    companion object {
        /** One daemon thread for every instance's coalesced periodic saves. */
        private val saveExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "Hex personal language save").apply { isDaemon = true }
        }
        private const val DAY_MS = 86_400_000L
        private const val HALF_LIFE_DAYS = 21.0
        private const val HALF_LIFE_MS = HALF_LIFE_DAYS * DAY_MS
        private const val MAX_UNIGRAMS = 1_200
        private const val MAX_STARTERS = 200
        private const val MAX_BIGRAMS = 2_400
        private const val MAX_TRIGRAMS = 2_400
        private const val MAX_SKIPS = 1_200
        private const val MAX_FOLLOWERS_PER_WORD = 24
        private const val MAX_FOLLOWERS_PER_PAIR = 12
        private const val MAX_SKIP_FOLLOWERS = 16
        private const val SESSION_MAX = 64
        private const val SESSION_DECAY = 0.9
        private const val SESSION_NEXT_WEIGHT = 0.6
        private const val SESSION_COMPLETION_BASE = 1.5
        private const val SKIP_WEIGHT = 0.5
        private const val MIN_SKIP_HITS = 2
        private const val MAX_COUNT = 10_000.0
        private const val MAX_HITS = 10_000
        private const val MIN_UNIGRAM_HITS = 3
        private const val MIN_STARTER_HITS = 3
        private const val MIN_BIGRAM_HITS = 2
        private const val MIN_TRIGRAM_HITS = 2
        /** Anything decayed below this is too old to show or score until used again. */
        private const val MIN_VISIBLE_SCORE = 0.5
        /** A word known from two clean commits is yours to protect and complete; one use is still unsure. */
        const val LEARNED_MIN_SCORE = 2.0
        private const val TRIGRAM_BONUS = 20.0
        private const val TRIGRAM_WEIGHT = 4.5
        private const val BIGRAM_WEIGHT = 2.0
        private const val SAVE_EVERY = 12
        // Personal bonus weights for autocorrect ranking (see personalBonus): log-scaled, capped well
        // under the static correction margins so habit only settles close calls.
        private const val UNIGRAM_BONUS_WEIGHT = 0.4
        private const val CONTEXT_BONUS_WEIGHT = 0.6
        const val MAX_BONUS_NATS = 2.5

        private fun normalize(word: String): String? {
            val clean = word.trim().lowercase().replace('\u2019', '\'')
            if (clean.length !in 1..TypingWord.MAX_LENGTH) return null
            if (clean.any { !it.isLetter() && it != '\'' }) return null
            if (!clean.first().isLetter() || !clean.last().isLetter()) return null
            return clean
        }

        private fun foldBase(c: Char): Char = when (c) {
            'á', 'à', 'â', 'ä', 'ã', 'å' -> 'a'
            'é', 'è', 'ê', 'ë' -> 'e'
            'í', 'ì', 'î', 'ï' -> 'i'
            'ó', 'ò', 'ô', 'ö', 'õ', 'ø' -> 'o'
            'ú', 'ù', 'û', 'ü' -> 'u'
            'ñ' -> 'n'
            'ç' -> 'c'
            'ý', 'ÿ' -> 'y'
            else -> c
        }

        private fun matchesPrefix(word: String, prefix: String): Boolean {
            if (word.length <= prefix.length) return false
            for (i in prefix.indices) {
                val pc = prefix[i]
                val wc = word[i]
                if (wc == pc) continue
                if (foldBase(pc) != pc || foldBase(wc) != pc) return false
            }
            return true
        }

        /** Deserializes `v3` (continuous decay + surfaces), legacy `v2` and legacy `v1` data cleanly. */
        fun deserialize(data: String?, clockMs: () -> Long = System::currentTimeMillis): PersonalLanguageModel {
            val model = PersonalLanguageModel(clockMs)
            if (data.isNullOrEmpty()) return model
            val v3 = data.startsWith("v3\n")
            val v2 = data.startsWith("v2\n")
            val v1 = data.startsWith("v1\n")
            if (!v1 && !v2 && !v3) return model
            val defaultDay = (clockMs() / DAY_MS).toInt().coerceAtLeast(1)
            fun weightOf(raw: String?): Double? = if (v3) raw?.toDoubleOrNull() else raw?.toIntOrNull()?.toDouble()
            fun timeOf(raw: String?): Long =
                if (v3) raw?.toLongOrNull() ?: 0L else ((raw?.toIntOrNull() ?: defaultDay).toLong() * DAY_MS)
            fun hitsOf(raw: String?): Int = raw?.toIntOrNull()?.coerceIn(1, MAX_HITS) ?: 1
            for (line in data.lineSequence().drop(1)) {
                if (line.isEmpty()) continue
                val parts = line.split('\t')
                when (parts[0]) {
                    "U" -> if (parts.size >= if (v3) 6 else if (v2) 5 else 4) {
                        val lang = parts[1]; val w = parts[2]
                        val weight = weightOf(parts.getOrNull(3))
                        val time = timeOf(parts.getOrNull(4))
                        val hits = if (v3) hitsOf(parts.getOrNull(5)) else (parts[3].toIntOrNull() ?: 1).coerceIn(1, MAX_HITS)
                        val surface = if (v3) parts.getOrNull(6)?.takeIf { it.isNotEmpty() } else null
                        if (weight != null && weight > 0.0 && w.length in 1..TypingWord.MAX_LENGTH) {
                            val bucket = model.buckets.getOrPut(lang) { Bucket() }
                            if (bucket.unigrams.size < MAX_UNIGRAMS * 2)
                                bucket.unigrams[w] = Entry(minOf(MAX_COUNT, weight), time, hits, surface)
                        }
                    }
                    "S" -> if (parts.size >= if (v3) 6 else if (v2) 5 else 4) {
                        val lang = parts[1]; val w = parts[2]
                        val weight = weightOf(parts.getOrNull(3))
                        val time = timeOf(parts.getOrNull(4))
                        val hits = if (v3) hitsOf(parts.getOrNull(5)) else (parts[3].toIntOrNull() ?: 1).coerceIn(1, MAX_HITS)
                        if (weight != null && weight > 0.0 && w.length in 1..TypingWord.MAX_LENGTH) {
                            val bucket = model.buckets.getOrPut(lang) { Bucket() }
                            if (bucket.starters.size < MAX_STARTERS * 2)
                                bucket.starters[w] = Entry(minOf(MAX_COUNT, weight), time, hits)
                        }
                    }
                    "B" -> if (parts.size >= if (v3) 7 else if (v2) 6 else 5) {
                        val lang = parts[1]; val p = parts[2]; val w = parts[3]
                        val weight = weightOf(parts.getOrNull(4))
                        val time = timeOf(parts.getOrNull(5))
                        val hits = if (v3) hitsOf(parts.getOrNull(6)) else (parts[4].toIntOrNull() ?: 1).coerceIn(1, MAX_HITS)
                        if (weight != null && weight > 0.0 && p.length in 1..TypingWord.MAX_LENGTH && w.length in 1..TypingWord.MAX_LENGTH) {
                            val bucket = model.buckets.getOrPut(lang) { Bucket() }
                            if (bucket.totalBigrams >= MAX_BIGRAMS * 2) continue
                            val row = bucket.bigrams.getOrPut(p) { HashMap() }
                            if (w !in row) bucket.totalBigrams++
                            row[w] = Entry(minOf(MAX_COUNT, weight), time, hits)
                        }
                    }
                    "T" -> if (parts.size >= if (v3) 8 else if (v2) 7 else 6) {
                        val lang = parts[1]; val p2 = parts[2]; val p1 = parts[3]; val w = parts[4]
                        val weight = weightOf(parts.getOrNull(5))
                        val time = timeOf(parts.getOrNull(6))
                        val hits = if (v3) hitsOf(parts.getOrNull(7)) else (parts[5].toIntOrNull() ?: 1).coerceIn(1, MAX_HITS)
                        if (weight != null && weight > 0.0 && w.length in 1..TypingWord.MAX_LENGTH) {
                            val bucket = model.buckets.getOrPut(lang) { Bucket() }
                            if (bucket.totalTrigrams >= MAX_TRIGRAMS * 2) continue
                            val row = bucket.trigrams.getOrPut("$p2 $p1") { HashMap() }
                            if (w !in row) bucket.totalTrigrams++
                            row[w] = Entry(minOf(MAX_COUNT, weight), time, hits)
                        }
                    }
                    "K" -> if (v3 && parts.size >= 7) {
                        val lang = parts[1]; val p = parts[2]; val w = parts[3]
                        val weight = parts.getOrNull(4)?.toDoubleOrNull()
                        val time = parts.getOrNull(5)?.toLongOrNull() ?: 0L
                        val hits = hitsOf(parts.getOrNull(6))
                        if (weight != null && weight > 0.0 && p.length in 1..TypingWord.MAX_LENGTH && w.length in 1..TypingWord.MAX_LENGTH) {
                            val bucket = model.buckets.getOrPut(lang) { Bucket() }
                            if (bucket.totalSkips >= MAX_SKIPS * 2) continue
                            val row = bucket.skips.getOrPut(p) { HashMap() }
                            if (w !in row) bucket.totalSkips++
                            row[w] = Entry(minOf(MAX_COUNT, weight), time, hits)
                        }
                    }
                }
            }
            return model
        }
    }
}
