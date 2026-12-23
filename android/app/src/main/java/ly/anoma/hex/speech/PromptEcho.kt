package ly.anoma.hex.speech

import java.util.Locale

/** Drops vocabulary/prompt echoes Whisper (and Parakeet's rescoring) can emit on silence or clip edges:
 * the prompt words themselves, a slice of them, or one term repeated — whole-text or as leading/trailing
 * clauses. Port of desktop's transcription/prompt_echo.rs to plain text (Android decodes return strings,
 * no segment/word structure to trim); CJK spaceless joining is unnecessary for Hex's languages, clauses
 * rejoin with a space. Genuine speech that merely contains a term mid-clause is never touched. */
internal object PromptEcho {
    private val spaces = Regex("\\s+")
    private val wrappers = listOf(
        "vocabulary", "glossary", "hotwords", "hotword list", "terms", "keywords", "context", "prompt",
    )
    private val digits = mapOf(
        "zero" to "0", "one" to "1", "two" to "2", "three" to "3", "four" to "4",
        "five" to "5", "six" to "6", "seven" to "7", "eight" to "8", "nine" to "9",
    )

    fun drop(text: String, terms: List<String>): String {
        val normalized = terms.flatMap { it.split(',', ';', '\n') }
            .map { normalizeChunk(it) }.filter { it.isNotEmpty() }
        if (normalized.isEmpty() || text.isBlank()) return text
        if (isEcho(text, normalized)) return ""
        val clauses = clauses(text)
        if (clauses.size < 2) return text
        var lead = 0
        while (lead < clauses.size && isEcho(clauses[lead], normalized)) lead++
        var tail = clauses.size
        while (tail > lead && isEcho(clauses[tail - 1], normalized)) tail--
        if (lead == 0 && tail == clauses.size) return text
        return clauses.subList(lead, tail).joinToString(" ")
    }

    private fun normalizeSpoken(text: String): String = text.split(spaces)
        .mapNotNull { raw ->
            val word = raw.trim { it.isLetterOrDigit().not() }
            if (word.isEmpty()) null else digits[word.lowercase(Locale.ROOT)] ?: word.lowercase(Locale.ROOT)
        }.joinToString(" ")

    private fun normalizeChunk(text: String): String =
        normalizeSpoken(text.replace(',', ' ').replace(';', ' ').replace('\n', ' '))

    private fun stripWrapper(text: String): String? {
        val trimmed = text.trimStart()
        for (prefix in wrappers) {
            if (trimmed.length >= prefix.length && trimmed.regionMatches(0, prefix, 0, prefix.length, ignoreCase = true)) {
                val rest = trimmed.substring(prefix.length).trimStart()
                if (rest.startsWith(':')) return rest.substring(1).trimStart()
            }
        }
        return null
    }

    private fun isEcho(text: String, terms: List<String>): Boolean {
        val wrapped = stripWrapper(text)
        val candidate = normalizeChunk(wrapped ?: text)
        if (candidate.isEmpty()) return false
        if (terms.size == 1) {
            val single = terms[0]
            // A bare single term matching a whole sentence of real speech ("Claude. ¿Qué opinas?") is not
            // an echo; only a wrapped prompt ("hotwords: Claude") or repeated term is dropped.
            return (wrapped != null && candidate == single) || isRepeatedTerm(candidate, single)
        }
        if (candidate == terms.joinToString(" ")) return true
        if (terms.size >= 3) {
            for (len in 2 until terms.size) {
                if (candidate == terms.subList(0, len).joinToString(" ") ||
                    candidate == terms.subList(terms.size - len, terms.size).joinToString(" ")) return true
            }
            for (len in 3 until terms.size) {
                for (start in 1..terms.size - len) {
                    if (candidate == terms.subList(start, start + len).joinToString(" ")) return true
                }
            }
        }
        return false
    }

    private fun isRepeatedTerm(candidate: String, single: String): Boolean {
        if (single.isEmpty() || candidate.length <= single.length) return false
        var rest = candidate
        var count = 0
        while (true) {
            if (!rest.startsWith(single)) return false
            count++
            rest = rest.substring(single.length)
            if (rest.isEmpty()) return count >= 2
            if (!rest.startsWith(" ")) return false
            rest = rest.substring(1)
        }
    }

    private fun clauses(text: String): List<String> {
        val out = mutableListOf<String>()
        var start = 0
        for (i in text.indices) {
            val c = text[i]
            if (c in ".!?\n") {
                val end = i + 1
                val next = text.getOrNull(end)
                if (next == null || next.isWhitespace() || c == '\n') {
                    val slice = text.substring(start, end).trim()
                    if (slice.isNotEmpty()) out += slice
                    start = end
                }
            }
        }
        val tail = text.substring(start).trim()
        if (tail.isNotEmpty()) out += tail
        return out
    }
}
