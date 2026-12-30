package ly.anoma.hex.speech

import java.util.Locale

/** Selects personal domain terms from the keyboard's already-loaded [ly.anoma.hex.typing.PersonalLanguageModel]
 * to pass as gentle TinyASR context hints during Spanish dictation (never as forced spellings).
 * Keeps only words the user has repeatedly committed that are outside the standard Spanish lexicon
 * (English code-switching, technical/domain terms, proper names) or carry intentional inner capitals
 * (`GitHub`, `TypeScript`, `FastAPI`), respecting blocked words and existing hints. */
internal object PersonalDictationHints {
    const val MAX_TERMS = 25
    const val SOURCE_LIMIT = 150

    fun extract(
        learnedWords: List<String>,
        isSpanishWord: (String) -> Boolean,
        isBlocked: (String) -> Boolean = { false },
        existing: Collection<String> = emptyList(),
        limit: Int = MAX_TERMS,
    ): List<String> {
        if (learnedWords.isEmpty() || limit <= 0) return emptyList()
        val seen = existing.mapTo(HashSet()) { keyOf(it) }
        val out = ArrayList<String>(minOf(limit, learnedWords.size))
        for (raw in learnedWords) {
            if (out.size >= limit) break
            val word = raw.trim()
            if (word.length !in 3..32) continue
            if (word.any { it.isWhitespace() } || '@' in word || "://" in word || '/' in word) continue
            if (!word.all { it.isLetterOrDigit() || it == '-' || it == '\'' || it == '\u2019' || it == '.' }) continue
            val letters = word.filter(Char::isLetter)
            if (letters.length < 2) continue
            if (isBlocked(word)) continue
            val lower = word.lowercase(Locale.ROOT)
            val hasInnerCapital = letters.drop(1).any(Char::isUpperCase)
            if (!hasInnerCapital && isSpanishWord(lower)) continue
            val key = keyOf(word)
            if (key.isEmpty() || !seen.add(key)) continue
            out += word
        }
        return out
    }

    private fun keyOf(word: String): String =
        VocabularySpelling.normalizedKey(word).ifEmpty { word.lowercase(Locale.ROOT) }
}
