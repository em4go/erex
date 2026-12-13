package ly.anoma.hex.typing

import java.text.Normalizer
import java.util.Locale
import ly.anoma.hex.speech.Spoken

/** Words that name an emoji (Labs › Keyboard › Emoji suggestions), folded the way the
 * iPhone keyboard folds them. Built from generated assets (`suggestions-en.txt`, `suggestions-es.txt`),
 * so a lookup is one whole-word, case- and accent-insensitive map read: "smile" -> 😊, "corazón" -> ❤️. */
internal class EmojiKeywords private constructor(private val byLanguage: Map<String, Map<String, String>>) {

    /** [word]'s emoji for a typing model in [language], or null. Each language uses its own index,
     * so another layout's model never offers an emoji for a word that merely looks English.
     * The current word is matched whole, never as a prefix, so continuing to type keeps the word. */
    fun match(word: String, language: String): String? {
        if (word.isEmpty()) return null
        val table = byLanguage[language] ?: return null
        return table[fold(word)]
    }

    companion object {
        const val ASSET = "emoji/suggestions-en.txt"
        val ASSETS = mapOf(
            Spoken.English.layoutCode to "emoji/suggestions-en.txt",
            Spoken.Spanish.layoutCode to "emoji/suggestions-es.txt",
        )

        private val marks = Regex("\\p{Mn}+")
        private fun fold(word: String): String {
            var upper = false
            for (i in 0 until word.length) {
                val c = word[i]
                if (c.code >= 128) return marks.replace(Normalizer.normalize(word.lowercase(), Normalizer.Form.NFD), "")
                if (c in 'A'..'Z') upper = true
            }
            return if (upper) word.lowercase(Locale.ROOT) else word
        }

        /** Reads [lines] ("word<TAB>emoji"), skipping comments and blanks. The first spelling wins,
         * so a bad duplicate never changes an established word. [drawable] keeps only emoji the
         * device can draw (the keyboard passes `Paint.hasGlyph`); it defaults to keeping all. */
        fun parse(lines: Sequence<String>, drawable: (String) -> Boolean = { true }): EmojiKeywords =
            EmojiKeywords(mapOf(Spoken.English.layoutCode to parseTable(lines, drawable)))

        fun parseMulti(sources: Map<String, Sequence<String>>, drawable: (String) -> Boolean = { true }): EmojiKeywords =
            EmojiKeywords(sources.mapValues { (_, lines) -> parseTable(lines, drawable) })

        private fun parseTable(lines: Sequence<String>, drawable: (String) -> Boolean): Map<String, String> {
            val words = HashMap<String, String>(1024)
            for (line in lines) {
                if (line.isEmpty() || line[0] == '#') continue
                val tab = line.indexOf('\t')
                if (tab <= 0 || tab == line.lastIndex) continue
                val emoji = line.substring(tab + 1)
                if (drawable(emoji)) words.putIfAbsent(fold(line.substring(0, tab)), emoji)
            }
            return words
        }
    }
}
