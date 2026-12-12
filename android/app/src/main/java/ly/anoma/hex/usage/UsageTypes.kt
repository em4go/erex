package ly.anoma.hex.usage

import java.text.Normalizer
import java.util.Locale
import ly.anoma.hex.speech.DictationOutcome
import ly.anoma.hex.speech.Spoken
import ly.anoma.hex.typing.Suggestion

/** The kind of field a usage event happened in. Passwords, private fields and fields that ask not to be learned
 * from are never recorded at all, so they have no bucket here. */
internal enum class UsageField { Text, Email, Url, Other }

/** A strip slot's kind, flattened for counting. */
internal enum class PickKind {
    Typed, Fix, Word, Next, Emoji, Unknown;

    companion object {
        fun of(kind: Suggestion.Kind?): PickKind = when (kind) {
            Suggestion.Kind.Typed -> Typed
            Suggestion.Kind.Fix -> Fix
            Suggestion.Kind.Word -> Word
            Suggestion.Kind.Next -> Next
            Suggestion.Kind.Emoji -> Emoji
            null -> Unknown
        }
    }
}

/** Why an automatic correction changed a word, from the words alone. No text is kept for this: the category is
 * the only thing the counter and the report need. */
internal enum class FixCategory {
    Accent, Case, Apostrophe, Space, Transposition, ExtraLetter, MissingLetter, Substitution, Multiple, Other;

    companion object {
        private val MARKS = Regex("\\p{M}+")

        fun of(original: String, replacement: String): FixCategory {
            val a = original.replace('\u2019', '\'').replace('\u2018', '\'')
            val b = replacement.replace('\u2019', '\'').replace('\u2018', '\'')
            if (a == b) return Other
            if (a.equals(b, ignoreCase = true)) return Case
            if (bare(a) == bare(b)) return Accent
            if (a.replace("'", "").equals(b.replace("'", ""), ignoreCase = true)) return Apostrophe
            if (a.replace(" ", "").equals(b.replace(" ", ""), ignoreCase = true)) return Space
            if (transposed(a, b)) return Transposition
            if (oneEdit(a, b)) {
                return when {
                    a.length > b.length -> ExtraLetter
                    a.length < b.length -> MissingLetter
                    else -> Substitution
                }
            }
            return Multiple
        }

        private fun bare(text: String) = Normalizer.normalize(text, Normalizer.Form.NFD)
            .replace(MARKS, "").lowercase(Locale.ROOT)

        private fun transposed(a: String, b: String): Boolean {
            if (a.length != b.length || a.length < 2) return false
            val x = a.lowercase(Locale.ROOT); val y = b.lowercase(Locale.ROOT)
            val differing = x.indices.filter { x[it] != y[it] }
            return differing.size == 2 && differing[1] == differing[0] + 1 &&
                x[differing[0]] == y[differing[1]] && x[differing[1]] == y[differing[0]]
        }

        private fun oneEdit(a: String, b: String): Boolean {
            val x = a.lowercase(Locale.ROOT); val y = b.lowercase(Locale.ROOT)
            if (x.length == y.length) return x.indices.count { x[it] != y[it] } == 1
            val short = if (x.length < y.length) x else y
            val long = if (x.length < y.length) y else x
            if (long.length - short.length != 1) return false
            var i = 0
            while (i < short.length && short[i] == long[i]) i++
            return short.substring(i) == long.substring(i + 1)
        }

    }
}

/** How an automatic correction ended. Kept is only "not undone before the next word", not proof the fix was right. */
internal enum class FixOutcome { Kept, UndoneDelete, UndoneTool, Abandoned }

/** How a swipe ended. Kept is the reading that survived the next word. */
internal enum class SwipeOutcome { Kept, Alternative, Deleted, Abandoned, NoReading, Cancelled }

/** A fixed counter, one per day. Names are stable because the stored snapshot and the report use their order.
 * Append-only: never reorder or remove, or stored days would read back shifted. */
internal enum class Counter {
    Sessions, Words, Keys, Picks, Fixes, FixesUndone, SwipesStarted, Swipes, SwipesRead,
    NextShown, NextPicked, NextDismissed, Dictations, DictationUndos, Blocks, ExamplesDropped, PathsDropped,
    DictationChangedWords
}

/** A fixed histogram, one array per day. Buckets are named by their enum and never reordered. */
internal enum class Histogram(val buckets: Int) {
    WordsByLanguage(Spoken.entries.size),
    PicksByLanguage(Spoken.entries.size),
    FixesByLanguage(Spoken.entries.size),
    SwipesByLanguage(Spoken.entries.size),
    WordsByField(UsageField.entries.size),
    FixesByField(UsageField.entries.size),
    SwipesByField(UsageField.entries.size),
    PicksByKind(PickKind.entries.size),
    PickRanks(4),
    FixesByCategory(FixCategory.entries.size),
    FixOutcomes(FixOutcome.entries.size),
    SwipesByOutcome(SwipeOutcome.entries.size),
    WordLength(6),
    CommitMs(9),
    StripMs(9),
    SwipeMs(9),
    DictationsByLanguage(Spoken.entries.size),
    DictationOutcomes(DictationOutcome.entries.size),
    DecodeMs(8)
}

/** Milliseconds at the top of each latency bucket. */
internal val LATENCY_MS = longArrayOf(1, 2, 4, 8, 16, 33, 66, 132, 256)

internal fun latencyBucket(nanos: Long): Int {
    val ms = nanos / 1_000_000
    for (i in LATENCY_MS.indices) if (ms <= LATENCY_MS[i]) return i
    return LATENCY_MS.size - 1
}

/** Milliseconds at the top of each dictation-decode bucket: decodes run to seconds, so [LATENCY_MS] (to 256 ms)
 * would pile almost everything in its last bucket. */
internal val DECODE_MS = longArrayOf(250, 500, 1_000, 2_000, 4_000, 8_000, 16_000, 32_000)

internal fun decodeBucket(ms: Long): Int {
    for (i in DECODE_MS.indices) if (ms <= DECODE_MS[i]) return i
    return DECODE_MS.size - 1
}

/** The 1-based place a slot had in the strip, or 0 when it was not one of the three shown. */
internal fun rankBucket(rank: Int): Int = when (rank) {
    1 -> 0
    2 -> 1
    3 -> 2
    else -> 3
}

internal fun wordLengthBucket(length: Int): Int = when {
    length <= 2 -> 0
    length <= 4 -> 1
    length <= 6 -> 2
    length <= 9 -> 3
    length <= 14 -> 4
    else -> 5
}

internal fun languageBucket(code: String): Int = Spoken.entries.indexOfFirst { it.code == code }

internal fun Spoken.usageBucket(): Int = Spoken.entries.indexOf(this)
