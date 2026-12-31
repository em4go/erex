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
            if (word.length !in 2..32) continue
            if ('@' in word || "://" in word || '/' in word) continue
            val parts = word.split(Regex("\\s+"))
            if (parts.size > 2) continue
            if (!word.all { it.isLetterOrDigit() || it == ' ' || it == '-' || it == '\'' || it == '\u2019' || it == '.' }) continue
            val letters = word.filter(Char::isLetter)
            val isShortAcronym = word.length == 2 && word.all(Char::isUpperCase) && word in SHORT_TECH_ACRONYMS
            if (!isShortAcronym && (word.length < 3 || letters.length < 2)) continue
            if (isBlocked(word)) continue
            val lower = word.lowercase(Locale.ROOT)
            val hasInnerCapital = letters.drop(1).any(Char::isUpperCase)
            if (parts.size == 1 && !hasInnerCapital && !isShortAcronym && isSpanishWord(lower)) continue
            val key = keyOf(word)
            if (key.isEmpty() || !seen.add(key)) continue
            out += word
        }
        return out
    }

    private val SHORT_TECH_ACRONYMS = setOf("PR", "AI", "UI", "UX", "CI", "DB", "JS", "TS", "ML", "OS", "IA")

    private fun keyOf(word: String): String =
        VocabularySpelling.normalizedKey(word).ifEmpty { word.lowercase(Locale.ROOT) }
}
