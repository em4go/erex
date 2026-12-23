package ly.anoma.hex.typing

import java.text.Normalizer
import java.util.Locale

/** Labs › Keyboard › Automatic ¿ and ¡: when typing `?` or `!` in Spanish, inserts the matching opening
 * mark (`¿` / `¡`) at the start of the clause and adds the interrogative/exclamative accent (`que` → `qué`,
 * `como` → `cómo`, `donde` → `dónde`, `por qué`, etc.) retroactively. One Backspace tap reverts it cleanly. */
internal object SpanishQuestionMarks {
    data class Rewrite(val original: String, val replacement: String)

    private const val MAX_CLAUSE = 160

    private val SENTENCE_BREAKS = setOf('.', '!', '?', '\n', ';', ':', '—', '–', '…')
    private val LEADING_QUOTES = setOf('"', '«', '“', '‘', '\'', '(', '[', '¿', '¡')

    /** Lowercase without diacritics, for matching accented words already present in the text. */
    private fun fold(s: String): String = Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}+"), "")

    private val PREPOSITIONS = setOf(
        "a", "de", "en", "por", "para", "con", "desde", "hasta", "hacia", "sobre", "entre", "según", "segun",
    )

    // Vocatives / greetings / discourse markers before a comma where ¿ / ¡ belongs AFTER the comma
    // ("Oye, ¿vienes?", "Hola, ¿qué tal?", "Perdona, ¿dónde está?").
    private val VOCATIVE_STARTERS = setOf(
        "hola", "oye", "ey", "hey", "buenas", "buenos", "perdona", "perdón", "perdon",
        "disculpa", "mira", "escucha", "vale", "bueno", "pues", "entonces", "dime",
        "tío", "tio", "tía", "tia", "mamá", "mama", "papá", "papa", "cariño", "amor",
        "amigo", "amiga", "jefe", "profe", "che", "nada", "ah", "oh", "eh",
    )

    private val INTERROGATIVES = mapOf(
        "que" to "qué",
        "como" to "cómo",
        "donde" to "dónde",
        "adonde" to "adónde",
        "cuando" to "cuándo",
        "cuanto" to "cuánto",
        "cuanta" to "cuánta",
        "cuantos" to "cuántos",
        "cuantas" to "cuántas",
        "quien" to "quién",
        "quienes" to "quiénes",
        "cual" to "cuál",
        "cuales" to "cuáles",
    )

    // A subjunctive after "cuando" marks the temporal conjunction ("Cuando tenga tiempo",
    // "Cuando llegue el momento"), never the interrogative "cuándo". These are the everyday
    // forms; a form outside the set keeps the old direct-question reading.
    private val CUANDO_SUBJUNCTIVE_NEXT = setOf(
        "tenga", "tengas", "tengamos", "tengáis", "tengan",
        "llegue", "llegues", "lleguemos", "lleguéis", "lleguen",
        "pueda", "puedas", "podamos", "podáis", "puedan",
        "sea", "seas", "seamos", "seáis", "sean",
        "esté", "estés", "estemos", "estéis", "estén",
        "vaya", "vayas", "vayamos", "vayáis", "vayan",
        "venga", "vengas", "vengamos", "vengáis", "vengan",
        "haga", "hagas", "hagamos", "hagáis", "hagan",
        "haya", "hayas", "hayamos", "hayáis", "hayan",
        "quiera", "quieras", "queramos", "queráis", "quieran",
        "sepa", "sepas", "sepamos", "sepáis", "sepan",
        "diga", "digas", "digamos", "digáis", "digan",
        "vea", "veas", "veamos", "veáis", "vean",
        "salga", "salgas", "salgamos", "salgáis", "salgan",
        "termine", "termines", "terminemos", "terminéis", "terminen",
        "acabe", "acabes", "acabemos", "acabéis", "acaben",
        "empiece", "empieces", "empecemos", "empecéis", "empiecen",
        "vuelva", "vuelvas", "volvamos", "volváis", "vuelvan",
        "pase", "pases", "pasemos", "paséis", "pasen",
        "ocurra", "ocurras", "ocurramos", "ocurráis", "ocurran",
    )

    // "el qué", "el cómo": an echo question nominalizes the interrogative after an article.
    private val NOMINALIZING_DETERMINERS = setOf(
        "el", "la", "lo", "un", "una", "este", "esta", "ese", "esa", "aquel", "aquella",
    )

    // In "¡Que tengas buen día!" / "¡Que viva!" / "¡Que te vaya bien!", "que" is a conjunction, not "qué".
    private val EXCLAMATIVE_QUE_CONJUNCTION_NEXT = setOf(
        "te", "me", "le", "les", "nos", "os", "se",
        "viva", "vivan", "tengas", "tenga", "tengan", "descanses", "aproveche",
        "vaya", "sea", "siga", "pases", "disfrutes", "duermas", "mejores",
    )

    private val EXCLAMATIVE_COMO_CONJUNCTION_NEXT = setOf(
        "quieras", "prefieras", "digas", "veas", "gustes",
    )

    /** Given the text [before] the cursor right before [mark] (`?` or `!`) is committed, returns a [Rewrite]
     * replacing the tail [Rewrite.original] of [before] with [Rewrite.replacement] (which includes [mark]),
     * or null when no opening mark should be added. */
    fun rewrite(before: String, mark: Char): Rewrite? {
        if (mark != '?' && mark != '!') return null
        val opening = if (mark == '?') '¿' else '¡'
        if (before.isEmpty()) return null
        // Never double-wrap repeated marks ("??", "!!") or empty trailing whitespace.
        val last = before.last()
        if (last == '?' || last == '!' || last == opening) return null

        val sentenceStart = findSentenceStart(before)
        if (before.length - sentenceStart > MAX_CLAUSE) return null
        val sentence = before.substring(sentenceStart)
        if (opening in sentence) return null
        if (sentence.none { it.isLetter() }) return null
        if (looksLikeUrlOrEmail(sentence)) return null

        val insertOffset = chooseInsertOffset(sentence, mark)
        val absStart = sentenceStart + insertOffset
        val clause = before.substring(absStart)
        if (clause.none { it.isLetter() }) return null

        val accented = accentInterrogative(clause, mark)
        val replacement = "$opening$accented$mark"
        return Rewrite(original = clause, replacement = replacement)
    }

    /** Dictation (Fase 3): every clause in a finished text that ends in `?`/`!` without its opening mark
     * gets `¿`/`¡` and the interrogative accent, via the same [rewrite] typing uses when the mark is
     * typed — the model heard the question but often drops the opening mark (and the accent). Clauses
     * the model already opened correctly are left alone ([rewrite] returns null for them). */
    fun applyToDictation(text: String): String {
        var result = text
        var searchFrom = 0
        while (true) {
            var idx = -1
            for (i in searchFrom until result.length) {
                if (result[i] == '?' || result[i] == '!') { idx = i; break }
            }
            if (idx < 0) return result
            val before = result.substring(0, idx)
            val rewrite = rewrite(before, result[idx])
            if (rewrite == null) {
                searchFrom = idx + 1
                continue
            }
            val clauseStart = before.length - rewrite.original.length
            result = result.substring(0, clauseStart) + rewrite.replacement + result.substring(idx + 1)
            searchFrom = clauseStart + rewrite.replacement.length
        }
    }

    private fun findSentenceStart(before: String): Int {
        var i = before.length - 1
        while (i >= 0) {
            val c = before[i]
            if (c in SENTENCE_BREAKS) {
                // Don't split inside URLs or decimals like "example.com/search" or "https://..."
                val next = before.getOrNull(i + 1)
                if ((c == '.' || c == ':') && next != null && !next.isWhitespace()) {
                    i--
                    continue
                }
                return i + 1
            }
            i--
        }
        return 0
    }

    private fun chooseInsertOffset(sentence: String, mark: Char): Int {
        // If there is an unclosed quote inside the sentence (e.g. Dijo "que pasa), start right after it.
        val openQuote = unclosedQuoteAfter(sentence)
        if (openQuote >= 0) return skipLeading(sentence, openQuote)

        val comma = sentence.lastIndexOf(',')
        if (comma > 0) {
            val head = sentence.substring(0, comma).trim()
            val tail = sentence.substring(comma + 1).trimStart()
            val headWords = head.split(' ').filter { it.isNotEmpty() }
            val tailFirstRaw = firstWord(tail)?.lowercase(Locale.ROOT)
            val tailFirst = tailFirstRaw?.let(::fold)
            val isVocative = (headWords.size <= 2 && headWords.firstOrNull()?.let { fold(it.trimStart { c -> c in LEADING_QUOTES }) } in VOCATIVE_STARTERS) ||
                head.equals("por cierto", ignoreCase = true) ||
                head.equals("a ver", ignoreCase = true) ||
                head.equals("buenos días", ignoreCase = true) ||
                head.equals("buenos dias", ignoreCase = true) ||
                head.equals("buenas tardes", ignoreCase = true) ||
                head.equals("buenas noches", ignoreCase = true)
            val tailStartsInterrogative = mark == '?' && (tailFirst in INTERROGATIVES || tailFirst == "porque" ||
                (tailFirst in PREPOSITIONS && secondWord(tail)?.let(::fold) in INTERROGATIVES))
            if (tail.any { it.isLetter() } && (isVocative || tailStartsInterrogative)) {
                return skipLeading(sentence, comma + 1)
            }
        }
        return skipLeading(sentence, 0)
    }

    private fun unclosedQuoteAfter(sentence: String): Int {
        val lastDouble = sentence.lastIndexOf('"')
        if (lastDouble >= 0 && sentence.count { it == '"' } % 2 == 1) return lastDouble + 1
        val lastOpenCurly = sentence.lastIndexOf('“')
        if (lastOpenCurly >= 0 && sentence.indexOf('”', lastOpenCurly + 1) < 0) return lastOpenCurly + 1
        val lastGuillemet = sentence.lastIndexOf('«')
        if (lastGuillemet >= 0 && sentence.indexOf('»', lastGuillemet + 1) < 0) return lastGuillemet + 1
        return -1
    }

    private fun skipLeading(s: String, from: Int): Int {
        var i = from
        while (i < s.length && (s[i].isWhitespace() || s[i] in LEADING_QUOTES)) i++
        return i
    }

    internal fun accentInterrogative(clause: String, mark: Char): String {
        // "Cuando tenga el qué": the nominalized interrogative at the end is the question word,
        // so the leading "cuando" is a conjunction and keeps its plain spelling.
        val ending = lastNominalizedInterrogative(clause)?.let { (range, replacement) ->
            replaceWord(clause, range, replacement)
        } ?: clause

        val w1Range = wordRange(ending, 0) ?: return ending
        val w1 = ending.substring(w1Range)
        val w1Lower = w1.lowercase(Locale.ROOT)
        val w2Range = wordRange(ending, w1Range.last + 1)
        val w2Lower = w2Range?.let { ending.substring(it).lowercase(Locale.ROOT) }

        // "porque no vienes" + "?" -> "¿Por qué no vienes?"
        if (mark == '?' && w1Lower == "porque") {
            return replaceWord(ending, w1Range, matchCase(w1, "por qué"))
        }

        // First word is an interrogative/exclamative ("Que hora es" -> "Qué hora es")
        val direct = INTERROGATIVES[w1Lower]
        if (direct != null) {
            if (mark == '!' && w1Lower == "que" && w2Lower in EXCLAMATIVE_QUE_CONJUNCTION_NEXT) return ending
            if (mark == '!' && w1Lower == "como" && w2Lower in EXCLAMATIVE_COMO_CONJUNCTION_NEXT) return ending
            if (w1Lower == "cuando" && w2Lower in CUANDO_SUBJUNCTIVE_NEXT) return ending
            return replaceWord(ending, w1Range, matchCase(w1, direct))
        }

        // Preposition + interrogative ("De donde eres" -> "De dónde eres", "Por que" -> "Por qué")
        if (w1Lower in PREPOSITIONS && w2Range != null && w2Lower != null) {
            val second = INTERROGATIVES[w2Lower]
            if (second != null) {
                val w2 = ending.substring(w2Range)
                return replaceWord(ending, w2Range, matchCase(w2, second))
            }
        }
        return ending
    }

    /** The last word when it is an interrogative nominalized by an article ("el qué", "el cómo"),
     * with the word it replaces and its accented form. A bare "El que" is left alone. */
    private fun lastNominalizedInterrogative(clause: String): Pair<IntRange, String>? {
        val last = lastWordRange(clause) ?: return null
        val word = clause.substring(last)
        val accented = INTERROGATIVES[word.lowercase(Locale.ROOT)] ?: return null
        val head = clause.substring(0, last.first).trimEnd()
        val previous = lastWordRange(head) ?: return null
        if (head.substring(previous).lowercase(Locale.ROOT) !in NOMINALIZING_DETERMINERS) return null
        if (head.substring(0, previous.first).none { it.isLetter() }) return null
        return last to matchCase(word, accented)
    }

    private fun lastWordRange(s: String): IntRange? {
        var end = s.length - 1
        while (end >= 0 && !s[end].isLetter()) end--
        if (end < 0) return null
        var start = end
        while (start > 0 && s[start - 1].isLetter()) start--
        return start..end
    }

    private fun wordRange(s: String, from: Int): IntRange? {
        var i = from
        while (i < s.length && !s[i].isLetter()) {
            // Stop if punctuation separates the first and second words.
            if (from > 0 && !s[i].isWhitespace()) return null
            i++
        }
        if (i >= s.length) return null
        val start = i
        while (i < s.length && s[i].isLetter()) i++
        return start until i
    }

    private fun firstWord(s: String): String? = wordRange(s, 0)?.let { s.substring(it) }

    private fun secondWord(s: String): String? {
        val r1 = wordRange(s, 0) ?: return null
        return wordRange(s, r1.last + 1)?.let { s.substring(it) }
    }

    private fun replaceWord(s: String, range: IntRange, replacement: String): String =
        s.substring(0, range.first) + replacement + s.substring(range.last + 1)

    private fun matchCase(source: String, target: String): String = when {
        source.length >= 2 && source.all { !it.isLetter() || it.isUpperCase() } -> target.uppercase(Locale.ROOT)
        source.firstOrNull()?.isUpperCase() == true -> target.replaceFirstChar { it.uppercase(Locale.ROOT) }
        else -> target
    }

    private fun looksLikeUrlOrEmail(s: String): Boolean =
        "://" in s || "www." in s.lowercase(Locale.ROOT) || '@' in s
}
