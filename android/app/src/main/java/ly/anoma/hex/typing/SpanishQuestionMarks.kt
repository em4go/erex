package ly.anoma.hex.typing

import java.text.Normalizer
import java.util.Locale

/** Labs › Keyboard › Automatic ¿ and ¡: when typing `?` or `!` in Spanish, inserts the matching opening
 * mark (`¿` / `¡`) at the start of the clause and adds the interrogative/exclamative accent (`que` → `qué`,
 * `como` → `cómo`, `donde` → `dónde`, `por qué`, etc.) retroactively. One Backspace tap reverts it cleanly. */
internal object SpanishQuestionMarks {
    data class Rewrite(val original: String, val replacement: String)

    /** Longest sentence we rewrite as a whole. The keyboard reads this much context (plus a little) before
     * `?`/`!`; a longer sentence is left alone rather than opening the mark in the middle of a word. */
    const val MAX_CLAUSE = 1000

    private val SENTENCE_BREAKS = setOf('.', '!', '?', '\n', ';', ':', '—', '–', '…')
    private val LEADING_QUOTES = setOf('"', '«', '“', '‘', '\'', '(', '[', '¿', '¡')

    // Abbreviations whose final period does not end the sentence ("El Sr. García viene?").
    private val ABBREVIATIONS = setOf(
        "sr", "sra", "srta", "sres", "dr", "dra", "lic", "ing", "ud", "uds", "etc", "ej", "p.ej",
        "vs", "vol", "vols", "cap", "pag", "num", "art", "aprox", "tel", "max", "min", "avda",
        "av", "ctra", "pl", "pza", "izq", "dcha", "prof", "gral", "dto", "dna", "don", "dona",
        "ee.uu", "a.m", "p.m", "e.g", "i.e", "n.b", "apdo", "n.º", "nº",
    )

    /** Lowercase without diacritics, for matching accented words already present in the text. */
    private fun fold(s: String): String = Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}+"), "")

    private val NON_LETTER_SPACE = Regex("[^\\p{L}\\s]+")
    private val SPACES = Regex("\\s+")

    private fun normalizePhrase(s: String): String =
        fold(s.replace(NON_LETTER_SPACE, " ").trim()).replace(SPACES, " ")

    private val PREPOSITIONS = setOf(
        "a", "de", "en", "por", "para", "con", "desde", "hasta", "hacia", "sobre", "entre", "según", "segun", "sin",
    )

    // Vocatives / greetings / discourse markers before a comma where ¿ / ¡ belongs AFTER the comma
    // ("Oye, ¿vienes?", "Hola, ¿qué tal?", "Perdona, ¿dónde está?").
    private val VOCATIVE_STARTERS = setOf(
        "hola", "oye", "ey", "hey", "buenas", "buenos", "perdona", "perdón", "perdon",
        "disculpa", "mira", "escucha", "vale", "bueno", "pues", "entonces", "dime",
        "tío", "tio", "tía", "tia", "mamá", "mama", "papá", "papa", "cariño", "amor",
        "amigo", "amiga", "jefe", "profe", "che", "nada", "ah", "oh", "eh",
        "gracias", "perfecto", "genial", "ok", "okay",
        "listo", "jaja", "tranquilo", "tranquila",
    )

    // Phrases that can sit before the comma outside the question/exclamation.
    private val DISCOURSE_PHRASES = setOf(
        "por cierto", "a ver", "o sea", "es decir", "buenos dias", "buenas tardes", "buenas noches",
        "por favor", "en fin", "de todas formas", "de todas maneras", "sin embargo", "ademas",
    )

    // A comma followed by a question is a clause break for these short introductory frames; a comma in a
    // subordinated clause ("Me dijo que, cuando llegara, qué haría") is not.
    private val SUBORDINATORS = setOf(
        "que", "si", "cuando", "como", "donde", "mientras", "aunque", "porque", "pues", "para", "por", "de", "con", "en",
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

    // Words that commonly introduce a question or exclamation ("Dime qué quieres", "Sabes dónde está").
    private val QUESTION_INTRODUCERS = setOf(
        "dime", "decir", "di", "diga", "digan", "saber", "sabes", "sabe", "saben", "sabemos",
        "preguntar", "pregunta", "pregunto", "preguntas", "mira", "miren", "ver", "ves", "ve",
        "explica", "explícame", "explicame", "cuenta", "cuéntame", "cuentame", "oye", "escucha",
        "considera", "imagina", "supon", "supón", "recuerda", "piensa", "crees", "cree", "creen",
        "dices", "dijiste", "preguntó", "pregunté", "sabías", "sabía", "supiste",
        "entiendes", "entiende", "viste", "recuerdas", "acuerdas", "imaginas", "conoces",
        "averiguar", "comprobar", "confirmar", "contaste", "enseñar",
    )

    // Short particles/pronouns that keep an interrogative in its accented reading ("Y tú qué haces").
    private val QUESTION_PARTICLES = setOf(
        "y", "o", "pero", "pues", "entonces", "ahora", "también", "tambien", "tampoco", "aun", "aún",
        "incluso", "solo", "sólo", "justo", "precisamente", "exactamente", "claro", "vale", "bueno",
        "hola", "oye", "mira", "escucha", "además", "ademas", "luego", "después", "despues", "ya",
    )

    private val PRONOUNS = setOf(
        "yo", "tú", "tu", "él", "ella", "usted", "nosotros", "nosotras", "vosotros", "vosotras",
        "ustedes", "ellos", "ellas", "esto", "eso", "aquello", "ti", "mí", "sí",
    )

    // "el qué", "el cómo": an echo question nominalizes the interrogative after an article.
    private val NOMINALIZING_DETERMINERS = setOf(
        "el", "la", "lo", "un", "una", "este", "esta", "ese", "esa", "aquel", "aquella",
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

    // In "¡Que tengas buen día!" / "¡Que viva!" / "¡Que no se te olvide!", "que" is a conjunction, not "qué".
    private val EXCLAMATIVE_QUE_CONJUNCTION_NEXT = setOf(
        "te", "me", "le", "les", "nos", "os", "se",
        "viva", "vivan", "tengas", "tenga", "tengan", "descanses", "aproveche",
        "vaya", "sea", "siga", "pases", "disfrutes", "duermas", "mejores",
        "no", "nunca", "nadie", "nada", "dios", "cumplas", "cumplan", "bendiga",
        "guarde", "ayude", "prospere", "encuentres", "llegues", "consigas",
        "aprendas", "crezcas", "brilles", "triunfes",
    )

    // In "¡Como siempre!" / "¡Como te decía!" / "¡Como quieras!", "como" is a conjunction.
    private val EXCLAMATIVE_COMO_CONJUNCTION_NEXT = setOf(
        "quieras", "prefieras", "digas", "veas", "gustes", "siempre", "nunca", "mucho", "poco",
        "mínimo", "minimo", "máximo", "maximo", "tal", "sea", "te", "me", "le", "les", "nos", "os", "se",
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

    /** Closed-class indirect-interrogative accent pass requiring no `?`/`!` mark:
     * "No sé que hacer" -> "No sé qué hacer", "No entiendo porque no vino" -> "No entiendo por qué no vino",
     * "Dime donde está" -> "Dime dónde está". Guards `lo que`, affirmative `sabe/sabes`, and subjunctive `cuando`. */
    private val INDIRECT_TRIGGERS_2 = setOf(
        "no se", "no sabes", "no sabe", "no sabemos", "no saben",
        "no entiendo", "no entendemos", "no recuerdo", "me pregunto",
        "quiero saber", "necesito saber", "para saber", "sin saber", "a ver",
    )
    private val INDIRECT_TRIGGERS_1 = setOf("dime", "digan", "preguntale", "preguntate", "averigua")
    private val INDIRECT_WORD = Regex("[\\p{L}]+")
    private class IndirectToken(val start: Int, val endExclusive: Int, val text: String)

    fun accentIndirect(text: String): String {
        if (text.isEmpty()) return text
        val toks = INDIRECT_WORD.findAll(text).map { IndirectToken(it.range.first, it.range.last + 1, it.value) }.toList()
        if (toks.size < 2) return text
        val out = StringBuilder(text.length + 8)
        var copied = 0
        for (i in 1 until toks.size) {
            val cur = toks[i]
            val lower = cur.text.lowercase(Locale.ROOT)
            if (lower !in INTERROGATIVES && lower != "porque") continue
            val prev = toks[i - 1]
            // A comma or sentence break cancels the indirect frame.
            val gapPrev = text.substring(prev.endExclusive, cur.start)
            if (gapPrev.any { !it.isWhitespace() }) continue
            val f1 = fold(prev.text)
            val trigger = if (f1 in INDIRECT_TRIGGERS_1) {
                true
            } else if (i >= 2) {
                val p2 = toks[i - 2]
                val gap2 = text.substring(p2.endExclusive, prev.start)
                gap2.all(Char::isWhitespace) && "${fold(p2.text)} $f1" in INDIRECT_TRIGGERS_2
            } else false
            if (!trigger) continue
            val nextFold = toks.getOrNull(i + 1)?.let { fold(it.text) }
            if (lower == "cuando" && nextFold in CUANDO_SUBJUNCTIVE_NEXT) continue
            if (lower == "que" && f1 == "lo") continue
            val repl = if (lower == "porque") matchCase(cur.text, "por qué")
            else INTERROGATIVES[lower]?.let { matchCase(cur.text, it) } ?: continue
            if (repl != cur.text) {
                out.append(text, copied, cur.start).append(repl)
                copied = cur.endExclusive
            }
        }
        return if (copied == 0) text else out.append(text, copied, text.length).toString()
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
            val idxChar = result[idx]
            // A '?' immediately followed by a letter/digit/underscore is a query string ("?page=2"), not a question.
            if (idxChar == '?' && idx + 1 < result.length &&
                (result[idx + 1].isLetterOrDigit() || result[idx + 1] == '_')) {
                searchFrom = idx + 1
                continue
            }
            val before = result.substring(0, idx)
            val rewrite = rewrite(before, idxChar)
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
                // Don't split after a common abbreviation ("El Sr. García viene?").
                if (c == '.' && isAbbreviation(before, i)) {
                    i--
                    continue
                }
                return i + 1
            }
            i--
        }
        return 0
    }

    private fun isAbbreviation(text: String, dot: Int): Boolean {
        var start = dot
        while (start > 0 && !text[start - 1].isWhitespace()) start--
        val token = text.substring(start, dot)
        if (token.isEmpty() || token.length > 12) return false
        val trimmed = token.trim { !it.isLetter() && it != '.' }
        if (trimmed.isEmpty()) return false
        if (fold(trimmed) in ABBREVIATIONS) return true
        // An initial ("J. Pérez") is not a sentence end either.
        return trimmed.length == 1 && trimmed[0].isUpperCase()
    }

    private fun chooseInsertOffset(sentence: String, mark: Char): Int {
        // If there is an unclosed quote inside the sentence (e.g. Dijo "que pasa), start right after it.
        val openQuote = unclosedQuoteAfter(sentence)
        if (openQuote >= 0) return skipLeading(sentence, openQuote)

        val comma = sentence.lastIndexOf(',')
        if (comma > 0) {
            val head = sentence.substring(0, comma).trim()
            val tail = sentence.substring(comma + 1).trimStart()
            if (tail.any { it.isLetter() }) {
                val headSegments = head.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                val firstSegment = normalizePhrase(headSegments.firstOrNull().orEmpty())
                val firstWord = firstSegment.substringBefore(' ')
                val headNorm = normalizePhrase(head)
                val isVocativeOrDiscourse = firstSegment.isNotEmpty() && (
                    firstWord in VOCATIVE_STARTERS ||
                        firstSegment in DISCOURSE_PHRASES ||
                        headNorm in DISCOURSE_PHRASES
                    )
                val tailFirst = firstWord(tail)?.let(::fold)
                val tailSecond = secondWord(tail)?.let(::fold)
                val headLast = headSegments.lastOrNull()?.split(SPACES)?.lastOrNull()?.let(::normalizePhrase).orEmpty()
                val tailStartsInterrogative = mark == '?' && (
                    tailFirst == "porque" ||
                        (tailFirst in PREPOSITIONS && tailSecond in INTERROGATIVES) ||
                        (tailFirst in INTERROGATIVES && headSegments.size == 1 && headLast !in SUBORDINATORS &&
                            (tailFirst != "que" || firstWord in QUESTION_PARTICLES || firstWord in VOCATIVE_STARTERS ||
                                firstWord in setOf("si", "cuando", "mientras", "aunque", "porque", "para")))
                    )
                if (isVocativeOrDiscourse || tailStartsInterrogative) {
                    return skipLeading(sentence, comma + 1)
                }
            }
        }
        return skipLeading(sentence, 0)
    }

    private fun unclosedQuoteAfter(sentence: String): Int {
        val lastDouble = sentence.lastIndexOf('"')
        if (lastDouble >= 0 && sentence.count { it == '"' } % 2 == 1) return lastDouble + 1
        val lastOpenCurly = sentence.lastIndexOf('“')
        if (lastOpenCurly >= 0 && sentence.indexOf('”', lastOpenCurly + 1) < 0) return lastOpenCurly + 1
        val lastOpenSingle = sentence.lastIndexOf('‘')
        if (lastOpenSingle >= 0 && sentence.indexOf('’', lastOpenSingle + 1) < 0) return lastOpenSingle + 1
        val lastGuillemet = sentence.lastIndexOf('«')
        if (lastGuillemet >= 0 && sentence.indexOf('»', lastGuillemet + 1) < 0) return lastGuillemet + 1
        return -1
    }

    private fun skipLeading(s: String, from: Int): Int {
        var i = from
        while (i < s.length && (s[i].isWhitespace() || s[i] in LEADING_QUOTES)) i++
        return i
    }

    private data class Word(val start: Int, val endExclusive: Int, val text: String)

    private fun words(s: String): List<Word> {
        val out = ArrayList<Word>()
        var i = 0
        while (i < s.length) {
            if (!s[i].isLetter()) { i++; continue }
            val start = i
            while (i < s.length && s[i].isLetter()) i++
            out.add(Word(start, i, s.substring(start, i)))
        }
        return out
    }

    internal fun accentInterrogative(clause: String, mark: Char): String {
        // "Cuando tenga el qué": the nominalized interrogative at the end is the question word,
        // so the leading "cuando" is a conjunction and keeps its plain spelling.
        val ending = lastNominalizedInterrogative(clause)?.let { (range, replacement) ->
            replaceWord(clause, range, replacement)
        } ?: clause

        val tokens = words(ending)
        if (tokens.isEmpty()) return ending
        val replacements = HashMap<Int, String>()
        fun lower(i: Int) = tokens[i].text.lowercase(Locale.ROOT)
        fun folded(i: Int) = fold(tokens[i].text)

        val w1Lower = lower(0)
        val w2Fold = if (tokens.size > 1) folded(1) else null
        // "porque no vienes" + "?" -> "¿Por qué no vienes?"
        if (mark == '?' && w1Lower == "porque") {
            replacements[0] = matchCase(tokens[0].text, "por qué")
        } else {
            val direct = INTERROGATIVES[w1Lower]
            if (direct != null) {
                val skip = when {
                    mark == '!' && w1Lower == "que" && w2Fold in EXCLAMATIVE_QUE_CONJUNCTION_NEXT -> true
                    mark == '!' && w1Lower == "como" && w2Fold in EXCLAMATIVE_COMO_CONJUNCTION_NEXT -> true
                    w1Lower == "cuando" && w2Fold in CUANDO_SUBJUNCTIVE_NEXT -> true
                    else -> false
                }
                if (!skip) replacements[0] = matchCase(tokens[0].text, direct)
            }
        }

        for (i in 1 until tokens.size) {
            val wordLower = lower(i)
            if (wordLower !in INTERROGATIVES && wordLower != "porque") continue
            val prevLower = lower(i - 1)
            val prevFold = folded(i - 1)
            val prevPrevFold = if (i >= 2) folded(i - 2) else null
            val nextFold = if (i + 1 < tokens.size) folded(i + 1) else null
            val afterBreak = ending.substring(tokens[i - 1].endExclusive, tokens[i].start).any { it in ",;:—–" } &&
                prevFold !in SUBORDINATORS && prevLower !in SUBORDINATORS
            val allowedContext = afterBreak ||
                prevFold in PREPOSITIONS || prevLower in PREPOSITIONS ||
                prevFold in QUESTION_INTRODUCERS || prevLower in QUESTION_INTRODUCERS ||
                prevFold in VOCATIVE_STARTERS ||
                prevLower in QUESTION_PARTICLES || prevFold in QUESTION_PARTICLES ||
                prevLower in PRONOUNS ||
                (prevFold == "se" && prevPrevFold == "no")
            if (!allowedContext) continue

            if (wordLower == "porque") {
                replacements[i] = matchCase(tokens[i].text, "por qué")
                continue
            }
            val target = INTERROGATIVES[wordLower] ?: continue
            if (mark == '!' && wordLower == "que" && nextFold in EXCLAMATIVE_QUE_CONJUNCTION_NEXT) continue
            if (mark == '!' && wordLower == "como" && nextFold in EXCLAMATIVE_COMO_CONJUNCTION_NEXT) continue
            if (wordLower == "cuando" && nextFold in CUANDO_SUBJUNCTIVE_NEXT) continue
            // Guard "para que" / "a que sí/no" introducing a subordinate clause ("¿Vienes para que te ayude?", "¡A que sí!").
            if (wordLower == "que" && (prevFold == "para" || (prevFold == "a" && nextFold in setOf("si", "no")))) {
                val keepAccented = prevFold == "para" && (nextFold == null || nextFold in setOf(
                    "sirve", "sirves", "sirven", "vale", "vales", "valen", "es", "son", "fue",
                    "era", "quieres", "quiere", "quiero", "necesitas", "necesito", "lo",
                    "hacer", "hacemos", "hacen", "haces", "viene", "vienes", "vas", "voy",
                    "hablar", "hablas", "dices", "dice", "preguntas", "pregunta", "llamas",
                ))
                if (!keepAccented) continue
            }
            replacements[i] = matchCase(tokens[i].text, target)
        }

        if (replacements.isEmpty()) return ending
        val out = StringBuilder(ending)
        for (i in replacements.keys.sortedDescending()) {
            out.replace(tokens[i].start, tokens[i].endExclusive, replacements.getValue(i))
        }
        return out.toString()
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

    private val DOMAIN = Regex(
        """(?i)(?:^|[\s"«“(])(?:[a-z0-9-]+\.)+(?:com|es|org|net|io|dev|app|ly|co|edu|gov|info|biz|me|tv|ai|cloud|site|online|store)(?=$|[\s.,;:!?"»”)?])"""
    )

    private val QUERY_PATH = Regex("""(?i)(?:localhost:\d+[^\s?]*|(?:^|[\s"«“(])/[^\s?]+|\b[a-z0-9_-]+\.[a-z0-9]{1,5})\s*$""")

    private fun looksLikeUrlOrEmail(s: String): Boolean =
        "://" in s || "www." in s.lowercase(Locale.ROOT) || '@' in s || DOMAIN.containsMatchIn(s) || QUERY_PATH.containsMatchIn(s)
}
