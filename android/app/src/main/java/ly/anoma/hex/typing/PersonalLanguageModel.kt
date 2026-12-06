package ly.anoma.hex.typing

/** Labs › Keyboard › Learn your phrases: on-device per-language unigram and bigram counts learned from
 * words you actually commit. Stays strictly local, bounded in size, and never records passwords, URLs,
 * terminals or incognito fields. */
internal class PersonalLanguageModel {
    private class Bucket {
        val unigrams = HashMap<String, Int>()
        val bigrams = HashMap<String, HashMap<String, Int>>()
        var totalBigrams = 0
    }

    private val buckets = HashMap<String, Bucket>()
    private var dirty = false
    @Volatile var onSave: ((String) -> Unit)? = null
    private var unsavedUpdates = 0

    @Synchronized fun record(language: String, previous: String?, word: String) {
        val w = normalize(word) ?: return
        val bucket = buckets.getOrPut(language) { Bucket() }
        val prevCount = bucket.unigrams[w] ?: 0
        bucket.unigrams[w] = minOf(MAX_COUNT, prevCount + 1)
        if (bucket.unigrams.size > MAX_UNIGRAMS) pruneUnigrams(bucket)

        val prev = previous?.let(::normalize)
        if (prev != null && prev != w) {
            val row = bucket.bigrams.getOrPut(prev) { HashMap() }
            val existing = row[w] ?: 0
            if (existing == 0) bucket.totalBigrams++
            row[w] = minOf(MAX_COUNT, existing + 1)
            if (row.size > MAX_FOLLOWERS_PER_WORD) pruneRow(bucket, row)
            if (bucket.totalBigrams > MAX_BIGRAMS) pruneBigrams(bucket)
        }
        dirty = true
        unsavedUpdates++
        if (unsavedUpdates >= SAVE_EVERY) save()
    }

    /** Likeliest next words you have used after [previous] in [language] (at least [MIN_BIGRAM_COUNT] times). */
    @Synchronized fun nextWords(language: String, previous: String?, limit: Int = 3): List<String> {
        val prev = previous?.let(::normalize) ?: return emptyList()
        val row = buckets[language]?.bigrams?.get(prev) ?: return emptyList()
        return row.entries.asSequence()
            .filter { it.value >= MIN_BIGRAM_COUNT }
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(limit)
            .map { it.key }
            .toList()
    }

    /** Personal completions for a 1..3 letter [prefix] in [language], preferring words that followed [previous]. */
    @Synchronized fun completions(language: String, prefix: String, previous: String?, limit: Int = 2): List<String> {
        val p = normalize(prefix) ?: return emptyList()
        val bucket = buckets[language] ?: return emptyList()
        val scored = HashMap<String, Double>()
        val prev = previous?.let(::normalize)
        if (prev != null) {
            bucket.bigrams[prev]?.forEach { (w, c) ->
                if (w.length > p.length && w.startsWith(p) && c >= MIN_BIGRAM_COUNT) {
                    scored[w] = 10.0 + c * 2.0
                }
            }
        }
        for ((w, c) in bucket.unigrams) {
            if (w.length > p.length && w.startsWith(p) && c >= MIN_UNIGRAM_COUNT) {
                val base = c.toDouble()
                scored[w] = maxOf(scored[w] ?: 0.0, base)
            }
        }
        return scored.entries.asSequence()
            .sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key })
            .take(limit)
            .map { it.key }
            .toList()
    }

    @Synchronized fun save() {
        if (!dirty) return
        val saver = onSave ?: return
        dirty = false
        unsavedUpdates = 0
        saver(serialize())
    }

    @Synchronized fun reset() {
        buckets.clear()
        dirty = false
        unsavedUpdates = 0
    }

    @Synchronized fun serialize(): String = buildString {
        append("v1\n")
        for ((lang, bucket) in buckets) {
            for ((w, c) in bucket.unigrams) {
                append("U\t").append(lang).append('\t').append(w).append('\t').append(c).append('\n')
            }
            for ((prev, row) in bucket.bigrams) {
                for ((w, c) in row) {
                    append("B\t").append(lang).append('\t').append(prev).append('\t').append(w).append('\t').append(c).append('\n')
                }
            }
        }
    }

    private fun pruneUnigrams(bucket: Bucket) {
        val drop = bucket.unigrams.entries
            .sortedBy { it.value }
            .take(bucket.unigrams.size - (MAX_UNIGRAMS * 3 / 4))
        for (e in drop) bucket.unigrams.remove(e.key)
    }

    private fun pruneRow(bucket: Bucket, row: HashMap<String, Int>) {
        val drop = row.entries.sortedBy { it.value }.take(row.size - (MAX_FOLLOWERS_PER_WORD * 3 / 4))
        for (e in drop) {
            if (row.remove(e.key) != null) bucket.totalBigrams--
        }
    }

    private fun pruneBigrams(bucket: Bucket) {
        val all = ArrayList<Triple<String, String, Int>>(bucket.totalBigrams)
        for ((prev, row) in bucket.bigrams) {
            for ((w, c) in row) all.add(Triple(prev, w, c))
        }
        all.sortBy { it.third }
        val toRemove = all.size - (MAX_BIGRAMS * 3 / 4)
        for (i in 0 until toRemove) {
            val (prev, w, _) = all[i]
            val row = bucket.bigrams[prev] ?: continue
            if (row.remove(w) != null) bucket.totalBigrams--
            if (row.isEmpty()) bucket.bigrams.remove(prev)
        }
    }

    companion object {
        private const val MAX_UNIGRAMS = 800
        private const val MAX_BIGRAMS = 1600
        private const val MAX_FOLLOWERS_PER_WORD = 24
        private const val MAX_COUNT = 10_000
        private const val MIN_UNIGRAM_COUNT = 3
        private const val MIN_BIGRAM_COUNT = 2
        private const val SAVE_EVERY = 12

        private fun normalize(word: String): String? {
            val clean = word.trim().lowercase().replace('\u2019', '\'')
            if (clean.length !in 1..TypingWord.MAX_LENGTH) return null
            if (clean.any { !it.isLetter() && it != '\'' }) return null
            if (!clean.first().isLetter() || !clean.last().isLetter()) return null
            return clean
        }

        fun deserialize(data: String?): PersonalLanguageModel {
            val model = PersonalLanguageModel()
            if (data.isNullOrEmpty() || !data.startsWith("v1\n")) return model
            for (line in data.lineSequence().drop(1)) {
                if (line.isEmpty()) continue
                val parts = line.split('\t')
                when {
                    parts.size == 4 && parts[0] == "U" -> {
                        val lang = parts[1]; val w = parts[2]; val c = parts[3].toIntOrNull() ?: continue
                        if (c > 0) model.buckets.getOrPut(lang) { Bucket() }.unigrams[w] = minOf(MAX_COUNT, c)
                    }
                    parts.size == 5 && parts[0] == "B" -> {
                        val lang = parts[1]; val p = parts[2]; val w = parts[3]; val c = parts[4].toIntOrNull() ?: continue
                        if (c > 0) {
                            val bucket = model.buckets.getOrPut(lang) { Bucket() }
                            val row = bucket.bigrams.getOrPut(p) { HashMap() }
                            if (w !in row) bucket.totalBigrams++
                            row[w] = minOf(MAX_COUNT, c)
                        }
                    }
                }
            }
            return model
        }
    }
}
