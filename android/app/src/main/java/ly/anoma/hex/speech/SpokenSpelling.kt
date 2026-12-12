package ly.anoma.hex.speech

import java.text.Normalizer
import java.util.Locale

/** "Deletrea pe a ese" -> "pase": a dictation that is only the command plus letter names spells the
 * letters out (names, emails, codes). Only when every remaining token is a letter name (or a spelled
 * digit) does it convert; anything else is ordinary dictation and passes through untouched. */
internal object SpokenSpelling {
    fun spell(text: String): String? {
        val trimmed = text.trim()
        val folded = fold(trimmed)
        val prefix = when {
            folded.startsWith("deletrea ") -> "deletrea "
            folded.startsWith("deletrear ") -> "deletrear "
            folded.startsWith("deletreo ") -> "deletreo "
            else -> return null
        }
        // Cut the prefix from the unfolded text by length: the prefix is plain ASCII once folded, and
        // the original keeps "eñe" distinct from "ene" below.
        val rest = trimmed.substring(prefix.length)
        val tokens = rest.split(Regex("[\\s,]+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null
        val out = StringBuilder()
        var i = 0
        while (i < tokens.size) {
            val pair = tokens.getOrNull(i + 1)?.let { fold(tokens[i]) + " " + fold(it) }
            when (pair) {
                "doble uve", "uve doble" -> { out.append("w"); i += 2; continue }
                "i griega" -> { out.append("y"); i += 2; continue }
            }
            val token = tokens[i].lowercase(Locale.ROOT)
            val ch = letters[token] ?: digitWords[fold(token)] ?: token.takeIf { it.length == 1 && it[0].isLetter() }
                ?: return null
            out.append(ch)
            i++
        }
        return out.toString()
    }

    private fun fold(s: String): String =
        Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "").replace('’', '\'')

    // Keyed by the spoken name as the recognizer writes it (lowercased, accents kept, so "eñe" can be
    // told from "ene"); "cu" is how "q" is usually said.
    private val letters = mapOf(
        "a" to "a", "be" to "b", "ce" to "c", "de" to "d", "e" to "e", "efe" to "f", "ge" to "g",
        "hache" to "h", "i" to "i", "jota" to "j", "ka" to "k", "ele" to "l", "eme" to "m",
        "ene" to "n", "eñe" to "ñ", "o" to "o", "pe" to "p", "cu" to "q", "erre" to "r", "ere" to "r",
        "ese" to "s", "te" to "t", "u" to "u", "uve" to "v", "equis" to "x", "ye" to "y", "zeta" to "z",
    )
    private val digitWords = mapOf(
        "cero" to "0", "uno" to "1", "una" to "1", "dos" to "2", "tres" to "3", "cuatro" to "4",
        "cinco" to "5", "seis" to "6", "siete" to "7", "ocho" to "8", "nueve" to "9",
    )
}
