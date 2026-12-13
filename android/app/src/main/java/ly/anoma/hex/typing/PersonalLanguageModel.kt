package ly.anoma.hex.typing

import java.util.concurrent.Executors
import kotlin.math.ln
import kotlin.math.pow

/** Labs › Keyboard › Learn your phrases: on-device per-language unigram, bigram, trigram, and sentence-starter
 * model with recency decay (SwiftKey-style), learned from words you actually commit. Stays strictly local,
 * bounded in size, and never records passwords, URLs, terminals or incognito fields. */
internal class PersonalLanguageModel(private val clockMs: () -> Long = System::currentTimeMillis) {
    private data class Entry(var count: Int, var lastDay: Int)

    private class Bucket {
        val unigrams = HashMap<String, Entry>()
        val starters = HashMap<String, Entry>()
        val bigrams = HashMap<String, HashMap<String, Entry>>()
        val trigrams = HashMap<String, HashMap<String, Entry>>()
        var totalBigrams = 0
        var totalTrigrams = 0
    }

    private val buckets = HashMap<String, Bucket>()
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

    private fun today(): Int = (clockMs() / DAY_MS).toInt().coerceAtLeast(1)

    private fun score(entry: Entry, nowDay: Int): Double {
        val age = (nowDay - entry.lastDay).coerceAtLeast(0)
        if (age == 0) return entry.count.toDouble()
        return entry.count * 0.5.pow(age / HALF_LIFE_DAYS)
    }

    /** Records a committed [word] in [language], with up to two preceding words ([beforePrevious], [previous])
     * and whether [word] started a sentence ([sentenceStart]). */
    @Synchronized fun record(
        language: String,
        previous: String?,
        word: String,
        beforePrevious: String? = null,
        sentenceStart: Boolean = false,
    ) {
        val w = normalize(word) ?: return
        val day = today()
        val bucket = buckets.getOrPut(language) { Bucket() }

        bump(bucket.unigrams, w, day)
        if (bucket.unigrams.size > MAX_UNIGRAMS) pruneMap(bucket.unigrams, MAX_UNIGRAMS, day)

        if (sentenceStart) {
            bump(bucket.starters, w, day)
            if (bucket.starters.size > MAX_STARTERS) pruneMap(bucket.starters, MAX_STARTERS, day)
        }

        val prev = previous?.let(::normalize)
        if (prev != null && prev != w) {
            val row = bucket.bigrams.getOrPut(prev) { HashMap() }
            if (bump(row, w, day)) bucket.totalBigrams++
            if (row.size > MAX_FOLLOWERS_PER_WORD) bucket.totalBigrams -= pruneRow(row, MAX_FOLLOWERS_PER_WORD, day)
            if (bucket.totalBigrams > MAX_BIGRAMS) bucket.totalBigrams = pruneTable(bucket.bigrams, MAX_BIGRAMS, day)

            val prev2 = beforePrevious?.let(::normalize)
            if (prev2 != null && prev2 != prev) {
                val key = "$prev2 $prev"
                val triRow = bucket.trigrams.getOrPut(key) { HashMap() }
                if (bump(triRow, w, day)) bucket.totalTrigrams++
                if (triRow.size > MAX_FOLLOWERS_PER_PAIR) bucket.totalTrigrams -= pruneRow(triRow, MAX_FOLLOWERS_PER_PAIR, day)
                if (bucket.totalTrigrams > MAX_TRIGRAMS) bucket.totalTrigrams = pruneTable(bucket.trigrams, MAX_TRIGRAMS, day)
            }
        }
        dirty = true
        version++
        unsavedUpdates++
        if (unsavedUpdates >= SAVE_EVERY) scheduleSave()
    }

    /** Your most-used words in [language] (decayed unigram score, at least [MIN_UNIGRAM_COUNT] commits),
     * most used first: the words swipe typing may read beside the model's, so a word you keep typing
     * with the keys can also be swiped. */
    @Synchronized fun frequentWords(language: String, limit: Int = 300): List<String> {
        val bucket = buckets[language] ?: return emptyList()
        val day = today()
        // Decorate-sort-undecorate: score() (a pow) once per entry, not once per comparison.
        return bucket.unigrams.entries.asSequence()
            .filter { it.value.count >= MIN_UNIGRAM_COUNT }
            .map { score(it.value, day) to it.key }
            .sortedWith(compareByDescending<Pair<Double, String>> { it.first }.thenBy { it.second })
            .take(limit)
            .map { it.second }
            .toList()
    }

    /** Same as [frequentWords], paired with each word's standalone unigram bonus ([personalBonus] with no
     * previous word), computed under one lock acquisition so swipe preparation does not re-lock per word. */
    @Synchronized fun frequentWordsWithBonus(language: String, limit: Int = 300): List<Pair<String, Double>> {
        val bucket = buckets[language] ?: return emptyList()
        val day = today()
        return bucket.unigrams.entries.asSequence()
            .filter { it.value.count >= MIN_UNIGRAM_COUNT }
            .map { score(it.value, day) to it.key }
            .sortedWith(compareByDescending<Pair<Double, String>> { it.first }.thenBy { it.second })
            .take(limit)
            .map { (s, w) -> w to (UNIGRAM_BONUS_WEIGHT * ln(1.0 + s)).coerceIn(0.0, MAX_BONUS_NATS) }
            .toList()
    }

    /** Likeliest next words you have used after ([beforePrevious], [previous]) in [language],
     * combining trigram matches (highest priority) and bigram matches weighted by recency. */
    @Synchronized fun nextWords(
        language: String,
        previous: String?,
        limit: Int = 3,
        beforePrevious: String? = null,
    ): List<String> {
        val prev = previous?.let(::normalize) ?: return emptyList()
        val bucket = buckets[language] ?: return emptyList()
        val day = today()
        val scored = HashMap<String, Double>()

        val prev2 = beforePrevious?.let(::normalize)
        if (prev2 != null && prev2 != prev) {
            bucket.trigrams["$prev2 $prev"]?.forEach { (w, e) ->
                if (w != prev && e.count >= MIN_TRIGRAM_COUNT) {
                    scored[w] = TRIGRAM_BONUS + score(e, day) * TRIGRAM_WEIGHT
                }
            }
        }
        bucket.bigrams[prev]?.forEach { (w, e) ->
            if (w != prev && e.count >= MIN_BIGRAM_COUNT) {
                scored[w] = (scored[w] ?: 0.0) + score(e, day) * BIGRAM_WEIGHT
            }
        }
        return scored.entries.asSequence()
            .sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key })
            .take(limit)
            .map { it.key }
            .toList()
    }

    /** Your most frequent sentence/message starters in [language], weighted by recency. */
    @Synchronized fun sentenceStarters(language: String, limit: Int = 3): List<String> {
        val bucket = buckets[language] ?: return emptyList()
        val day = today()
        return bucket.starters.entries.asSequence()
            .filter { it.value.count >= MIN_STARTER_COUNT }
            .sortedWith(compareByDescending<Map.Entry<String, Entry>> { score(it.value, day) }.thenBy { it.key })
            .take(limit)
            .map { it.key }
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
        val day = today()
        val scored = HashMap<String, Double>()
        val prev = previous?.let(::normalize)
        val prev2 = beforePrevious?.let(::normalize)
        fun exactBonus(w: String): Double = if (w.startsWith(p)) 0.01 else 0.0
        if (prev2 != null && prev != null && prev2 != prev) {
            bucket.trigrams["$prev2 $prev"]?.forEach { (w, e) ->
                if (matchesPrefix(w, p) && e.count >= MIN_TRIGRAM_COUNT) {
                    scored[w] = 30.0 + score(e, day) * TRIGRAM_WEIGHT + exactBonus(w)
                }
            }
        }
        if (prev != null) {
            bucket.bigrams[prev]?.forEach { (w, e) ->
                if (matchesPrefix(w, p) && e.count >= MIN_BIGRAM_COUNT) {
                    val bi = 10.0 + score(e, day) * BIGRAM_WEIGHT + exactBonus(w)
                    scored[w] = maxOf(scored[w] ?: 0.0, bi)
                }
            }
        }
        for ((w, e) in bucket.unigrams) {
            if (w.length > p.length && e.count >= MIN_UNIGRAM_COUNT && matchesPrefix(w, p)) {
                scored[w] = maxOf(scored[w] ?: 0.0, score(e, day) + exactBonus(w))
            }
        }
        return scored.entries.asSequence()
            .sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key })
            .take(limit)
            .map { it.key }
            .toList()
    }

    /**
     * How much cheaper [word] should score after [previous]/[beforePrevious] because you have committed
     * it there before, in nats (0 or more, capped at [MAX_BONUS_NATS]): the decayed unigram count plus
     * the bigram count (and trigram, when both previous words are known), each log-scaled so the first
     * uses move the needle a little and repetition saturates. Subtraction from a candidate's cost must
     * never beat a clear static margin: with the cap below the correction margins (3.0/1.5 nats in
     * `ContextWords`), learned evidence only wins close calls. Unknown words and counts of one (bigram /
     * trigram) earn nothing.
     */
    @Synchronized fun personalBonus(language: String, word: String, previous: String?, beforePrevious: String? = null): Double {
        val w = normalize(word) ?: return 0.0
        val bucket = buckets[language] ?: return 0.0
        val day = today()
        var bonus = 0.0
        bucket.unigrams[w]?.let { bonus += UNIGRAM_BONUS_WEIGHT * ln(1.0 + score(it, day)) }
        val prev = previous?.let(::normalize)
        if (prev != null && prev != w) {
            bucket.bigrams[prev]?.get(w)?.takeIf { it.count >= MIN_BIGRAM_COUNT }
                ?.let { bonus += CONTEXT_BONUS_WEIGHT * ln(1.0 + score(it, day)) }
            val prev2 = beforePrevious?.let(::normalize)
            if (prev2 != null && prev2 != prev) {
                bucket.trigrams["$prev2 $prev"]?.get(w)?.takeIf { it.count >= MIN_TRIGRAM_COUNT }
                    ?.let { bonus += CONTEXT_BONUS_WEIGHT * ln(1.0 + score(it, day)) }
            }
        }
        return bonus.coerceIn(0.0, MAX_BONUS_NATS)
    }

    /** Takes back one [record] of [word] after [previous] (an autocorrection the user undid): decrements
     * the same counts [record] bumped, dropping entries that reach zero. Floors at removal, never negative. */
    @Synchronized fun unrecord(language: String, previous: String?, word: String, beforePrevious: String? = null,
                               sentenceStart: Boolean = false) {
        val w = normalize(word) ?: return
        val bucket = buckets[language] ?: return
        fun decrement(map: MutableMap<String, Entry>, key: String): Boolean {
            val e = map[key] ?: return false
            if (e.count <= 1) map.remove(key) else e.count--
            return true
        }
        var removed = decrement(bucket.unigrams, w)
        if (sentenceStart) removed = decrement(bucket.starters, w) || removed
        val prev = previous?.let(::normalize)
        if (prev != null && prev != w) {
            val row = bucket.bigrams[prev]
            if (row != null && decrement(row, w)) {
                removed = true
                bucket.totalBigrams--
                if (row.isEmpty()) bucket.bigrams.remove(prev)
            }
            val prev2 = beforePrevious?.let(::normalize)
            if (prev2 != null && prev2 != prev) {
                val key = "$prev2 $prev"
                val triRow = bucket.trigrams[key]
                if (triRow != null && decrement(triRow, w)) {
                    removed = true
                    bucket.totalTrigrams--
                    if (triRow.isEmpty()) bucket.trigrams.remove(key)
                }
            }
        }
        if (removed) {
            dirty = true
            version++
            scheduleSave()
        }
    }

    /** Removes [word] from every table in [language] (e.g. if the user explicitly forgets a word). */
    @Synchronized fun forget(language: String, word: String) {
        val w = normalize(word) ?: return
        val bucket = buckets[language] ?: return
        var removed = bucket.unigrams.remove(w) != null
        if (bucket.starters.remove(w) != null) removed = true
        if (bucket.bigrams.remove(w) != null) {
            removed = true
            bucket.totalBigrams = bucket.bigrams.values.sumOf { it.size }
        }
        val biIter = bucket.bigrams.entries.iterator()
        while (biIter.hasNext()) {
            val row = biIter.next().value
            if (row.remove(w) != null) {
                bucket.totalBigrams--
                removed = true
                if (row.isEmpty()) biIter.remove()
            }
        }
        val triIter = bucket.trigrams.entries.iterator()
        while (triIter.hasNext()) {
            val entry = triIter.next()
            val parts = entry.key.split(' ')
            if (parts.any { it == w }) {
                bucket.totalTrigrams -= entry.value.size
                triIter.remove()
                removed = true
            } else if (entry.value.remove(w) != null) {
                bucket.totalTrigrams--
                removed = true
                if (entry.value.isEmpty()) triIter.remove()
            }
        }
        if (removed) {
            dirty = true
            version++
            scheduleSave()
        }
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
        dirty = false
        unsavedUpdates = 0
        version++
    }

    @Synchronized fun serialize(): String = buildString {
        append("v2\n")
        for ((lang, bucket) in buckets) {
            for ((w, e) in bucket.unigrams) {
                append("U\t").append(lang).append('\t').append(w).append('\t').append(e.count).append('\t').append(e.lastDay).append('\n')
            }
            for ((w, e) in bucket.starters) {
                append("S\t").append(lang).append('\t').append(w).append('\t').append(e.count).append('\t').append(e.lastDay).append('\n')
            }
            for ((prev, row) in bucket.bigrams) {
                for ((w, e) in row) {
                    append("B\t").append(lang).append('\t').append(prev).append('\t').append(w).append('\t').append(e.count).append('\t').append(e.lastDay).append('\n')
                }
            }
            for ((pair, row) in bucket.trigrams) {
                val sp = pair.indexOf(' ')
                if (sp <= 0) continue
                val p2 = pair.substring(0, sp)
                val p1 = pair.substring(sp + 1)
                for ((w, e) in row) {
                    append("T\t").append(lang).append('\t').append(p2).append('\t').append(p1).append('\t').append(w).append('\t').append(e.count).append('\t').append(e.lastDay).append('\n')
                }
            }
        }
    }

    /** Returns true if [key] was newly added to [map]. */
    private fun bump(map: HashMap<String, Entry>, key: String, day: Int): Boolean {
        val existing = map[key]
        if (existing != null) {
            existing.count = minOf(MAX_COUNT, existing.count + 1)
            existing.lastDay = maxOf(existing.lastDay, day)
            return false
        }
        map[key] = Entry(1, day)
        return true
    }

    private fun pruneMap(map: HashMap<String, Entry>, limit: Int, nowDay: Int) {
        val drop = map.entries
            .sortedBy { score(it.value, nowDay) }
            .take(map.size - (limit * 3 / 4))
        for (e in drop) map.remove(e.key)
    }

    private fun pruneRow(row: HashMap<String, Entry>, limit: Int, nowDay: Int): Int {
        val drop = row.entries
            .sortedBy { score(it.value, nowDay) }
            .take(row.size - (limit * 3 / 4))
        var removed = 0
        for (e in drop) if (row.remove(e.key) != null) removed++
        return removed
    }

    private fun pruneTable(table: HashMap<String, HashMap<String, Entry>>, limit: Int, nowDay: Int): Int {
        val all = ArrayList<Triple<String, String, Double>>()
        for ((k, row) in table) {
            for ((w, e) in row) all.add(Triple(k, w, score(e, nowDay)))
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
        private const val MAX_UNIGRAMS = 1_200
        private const val MAX_STARTERS = 200
        private const val MAX_BIGRAMS = 2_400
        private const val MAX_TRIGRAMS = 2_400
        private const val MAX_FOLLOWERS_PER_WORD = 24
        private const val MAX_FOLLOWERS_PER_PAIR = 12
        private const val MAX_COUNT = 10_000
        private const val MIN_UNIGRAM_COUNT = 3
        private const val MIN_STARTER_COUNT = 3
        private const val MIN_BIGRAM_COUNT = 2
        private const val MIN_TRIGRAM_COUNT = 2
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

        /** Deserializes both `v2` (trigrams + starters + recency days) and legacy `v1` data cleanly. */
        fun deserialize(data: String?, clockMs: () -> Long = System::currentTimeMillis): PersonalLanguageModel {
            val model = PersonalLanguageModel(clockMs)
            if (data.isNullOrEmpty()) return model
            val isV2 = data.startsWith("v2\n")
            val isV1 = data.startsWith("v1\n")
            if (!isV1 && !isV2) return model
            val defaultDay = (clockMs() / DAY_MS).toInt().coerceAtLeast(1)
            for (line in data.lineSequence().drop(1)) {
                if (line.isEmpty()) continue
                val parts = line.split('\t')
                when (parts[0]) {
                    "U" -> if (parts.size >= 4) {
                        val lang = parts[1]; val w = parts[2]
                        val c = parts[3].toIntOrNull() ?: continue
                        val d = parts.getOrNull(4)?.toIntOrNull() ?: defaultDay
                        if (c > 0) model.buckets.getOrPut(lang) { Bucket() }.unigrams[w] = Entry(minOf(MAX_COUNT, c), d)
                    }
                    "S" -> if (parts.size >= 4) {
                        val lang = parts[1]; val w = parts[2]
                        val c = parts[3].toIntOrNull() ?: continue
                        val d = parts.getOrNull(4)?.toIntOrNull() ?: defaultDay
                        if (c > 0) model.buckets.getOrPut(lang) { Bucket() }.starters[w] = Entry(minOf(MAX_COUNT, c), d)
                    }
                    "B" -> if (parts.size >= 5) {
                        val lang = parts[1]; val p = parts[2]; val w = parts[3]
                        val c = parts[4].toIntOrNull() ?: continue
                        val d = parts.getOrNull(5)?.toIntOrNull() ?: defaultDay
                        if (c > 0) {
                            val bucket = model.buckets.getOrPut(lang) { Bucket() }
                            val row = bucket.bigrams.getOrPut(p) { HashMap() }
                            if (w !in row) bucket.totalBigrams++
                            row[w] = Entry(minOf(MAX_COUNT, c), d)
                        }
                    }
                    "T" -> if (parts.size >= 6) {
                        val lang = parts[1]; val p2 = parts[2]; val p1 = parts[3]; val w = parts[4]
                        val c = parts[5].toIntOrNull() ?: continue
                        val d = parts.getOrNull(6)?.toIntOrNull() ?: defaultDay
                        if (c > 0) {
                            val bucket = model.buckets.getOrPut(lang) { Bucket() }
                            val row = bucket.trigrams.getOrPut("$p2 $p1") { HashMap() }
                            if (w !in row) bucket.totalTrigrams++
                            row[w] = Entry(minOf(MAX_COUNT, c), d)
                        }
                    }
                }
            }
            return model
        }
    }
}
