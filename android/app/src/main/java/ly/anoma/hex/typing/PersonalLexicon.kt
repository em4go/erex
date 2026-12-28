package ly.anoma.hex.typing

import java.text.Normalizer
import java.util.Locale

/** Where a word in Settings › Your words came from. */
internal enum class WordSource { Learned, Dictionary, Imported, Blocked }

/** One word the keyboard uses, with enough information to show its origin and act on it. */
internal data class LexiconWord(
    val word: String,
    val source: WordSource,
    val language: String? = null,
    val shortcut: String? = null,
    val id: Long? = null,
)

internal data class LexiconGroup(val source: WordSource, val entries: List<LexiconWord>)

/** Pure core of Settings › Keyboard › Your words: one view over Erex's learned words, Android's
 * personal dictionary, imported SwiftKey words and blocked suggestions. */
internal object PersonalLexicon {
    const val ENTRY_MAX = 100
    const val SHORTCUT_MAX = 32
    const val SHOW_LIMIT = 50

    enum class Problem { Empty, TooLong, NotAWord, BadShortcut, ShortcutSameAsWord }

    /** The four sources in display order; empty sources stay present so callers can show their empty state. */
    fun groups(
        learned: List<LexiconWord>,
        dictionary: List<LexiconWord>,
        imported: List<LexiconWord>,
        blocked: List<LexiconWord>,
    ): List<LexiconGroup> = listOf(
        LexiconGroup(WordSource.Learned, learned),
        LexiconGroup(WordSource.Dictionary, dictionary),
        LexiconGroup(WordSource.Imported, imported),
        LexiconGroup(WordSource.Blocked, blocked),
    )

    /** Case- and accent-insensitive substring filter over the word, its shortcut and its language. */
    fun filter(entries: List<LexiconWord>, query: String): List<LexiconWord> {
        val q = fold(query.trim())
        if (q.isEmpty()) return entries
        return entries.filter { e ->
            fold(e.word).contains(q) ||
                e.shortcut?.let { fold(it).contains(q) } == true ||
                e.language?.let { fold(it).contains(q) } == true
        }
    }

    /** Validates a personal-dictionary entry: without a shortcut the word is one word of letters and
     * apostrophes (what [PersonalWords] reads); with one, the word may be a phrase Android expands and the
     * shortcut is a short boundary token without spaces. */
    fun dictionaryProblem(word: String, shortcut: String): Problem? {
        val w = word.trim()
        val s = shortcut.trim()
        if (w.isEmpty()) return Problem.Empty
        if (w.length > ENTRY_MAX) return Problem.TooLong
        if (w.any { it.isISOControl() }) return Problem.NotAWord
        if (s.isEmpty()) return if (ImportedWords.word(w) == null) Problem.NotAWord else null
        if (s.length > SHORTCUT_MAX) return Problem.TooLong
        if (s.any { it.isWhitespace() || it.isISOControl() }) return Problem.BadShortcut
        if (s.none { it.isLetterOrDigit() }) return Problem.BadShortcut
        if (s.equals(w, ignoreCase = true)) return Problem.ShortcutSameAsWord
        return null
    }

    /** Folds case and diacritics for [filter], so "manana" finds "mañana". */
    fun fold(text: String): String {
        val decomposed = Normalizer.normalize(text, Normalizer.Form.NFD)
        val out = StringBuilder(decomposed.length)
        for (c in decomposed) {
            if (Character.getType(c) != Character.NON_SPACING_MARK.toInt()) out.append(c)
        }
        return out.toString().lowercase(Locale.ROOT)
    }

    /** Whether [word] is a word the static dictionary does not have: only those can be taught to,
     * and forgotten from, the keyboard itself. A known word would still be suggested by the static
     * model after forgetting its personal counts, so listing it here would promise something false. */
    fun isNewWord(word: String, known: (String) -> Boolean): Boolean {
        val lower = word.lowercase(Locale.ROOT)
        return !known(lower)
    }
}
