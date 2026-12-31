package ly.anoma.hex.speech

import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import ly.anoma.hex.typing.SpanishQuestionMarks

/** iOS's DictationPipeline and TranscriptFormatter: string rules and Labs › Learn from my fixes' local word
 * pairs, no remote rewriting. */
internal object SpokenText {
    private val spaces = Regex("[ \\t]+")
    private val fillersByPattern = ConcurrentHashMap<String, Regex>()
    // Spaces and tabs before punctuation are removed; a line break before a mark stays a line break.
    private val beforePunctuation = Regex("[ \\t]+([,.;:!?])(?!-?[()])")
    private val commaBeforeEndMark = Regex(",([!?])")
    private val trailingSpokenPuntoEs = Regex("(?iu)(?:^|[\\s,;.!?])punto(?:\\s+final)?\\s*$")
    private val leadingPunctuation = Regex("^[,;:]+\\s*")
    private fun pronounI(from: String) = Regex("(?<![\\p{L}\\p{N}@.'’])$from(?=(?:['’](?:m|ll|ve|d))?(?![\\p{L}\\p{N}@'’]|\\.\\p{L}))")
    private val lowerI = pronounI("i")
    private val upperI = pronounI("I")
    private val newParagraph = Regex("(?i)\\bnew paragraph\\b[,.]?\\s*")
    private val newLine = Regex("(?i)\\bnew line\\b[,.]?\\s*")
    private val bullet = Regex("(?i)(?:^|\\s+)(?:bullet point|next bullet|bullet)\\b[:,-]?\\s*")

    /** Custom vocabulary's Word replacements, Labs › Learn from my fixes' fixes (a Word replacement wins over a fix
     * for the same heard words), custom vocabulary, spoken symbols and counts, cleanup, the style,
     * the vocabulary's spellings again (a style can capitalize "iPhone"), then Lowercase, the same wherever Hex
     * dictates. Fixes go first, on the raw transcript, so a learned spelling reaches every later stage unchanged.
     * Translation already happened in Whisper, so a translated dictation is English. */
    fun format(raw: String, options: SpeechOptions, isKnownWord: ((String) -> Boolean)? = null,
               spellings: ((String) -> String?)? = null): String {
        val language = if (options.translate) "en" else options.spoken.code
        // A translated dictation is the model's English: none of this phone's Word replacements or learned fixes touch it.
        val fixed = if (options.translate) raw else DictationFixes.apply(
            WordReplacements.without(options.fixes, options.replacements), WordReplacements.apply(options.replacements, raw))
        val exact = VocabularySpelling.apply(options.vocabulary, fixed)
        val spelled = if (language == "es" && isKnownWord != null && options.vocabulary.isNotEmpty() && !options.translate)
            VocabularySpelling.applySpanishPhoneticFuzzy(options.vocabulary, exact, isKnownWord)
        else exact
        if (options.style == Style.Verbatim || raw.isBlank()) return finished(style(spelled, options.style, language), options, language)
        val spoken = SpokenCleanup.counts(SpokenCleanup.symbols(spelled.trim(), language), language)
        // Spanish numbers in words become digits before cleanup/style (so "tres coma cinco" reaches the
        // punctuation guards as a decimal, not as a blocked "coma"); English numbers already arrive as
        // digits from today's model or were converted at decode for the faster engines.
        val numbered = if (language == "es") SpokenNumbersSpanish.digits(spoken, options.recognitionHints) else spoken
        val cleaned = if (options.clean) SpokenCleanup.clean(numbered, language) else numbered
        val styled = style(cleaned, options.style, language, options.endWithPeriod, options.formatLists, options.spokenPunctuation)
        val keepExplicitPunto = if (!options.endWithPeriod && options.spokenPunctuation && language == "es" &&
            options.style != Style.Verbatim && trailingSpokenPuntoEs.containsMatchIn(cleaned) &&
            styled.isNotEmpty() && styled.last() !in ".!?…") styled + "." else styled
        // A Spanish question the model punctuated but did not open gets its ¿/¡ and accent back.
        val marked = if (language == "es") SpanishQuestionMarks.accentIndirect(SpanishQuestionMarks.applyToDictation(keepExplicitPunto)) else keepExplicitPunto
        // Repair spurious mid-sentence periods introduced by brief thinking pauses before Spanish clause continuations.
        val repaired = if (language == "es" && options.style != Style.Notes) repairSpanishPausePeriods(marked) else marked
        val grammar = if (language == "es") SpanishGrammar.apply(repaired) else repaired
        val phoneticallyRepaired = if (language == "es" && isKnownWord != null && !options.translate) {
            PhoneticRepair.repair(grammar, options.recognitionHints, isKnownWord, enableTier2 = false)
        } else grammar
        val canonical = if (language == "es" && !options.lowercase) {
            applyCanonicalSpellings(phoneticallyRepaired) { lower -> spellings?.invoke(lower) ?: spanishTechAcronyms[lower] }
        } else phoneticallyRepaired
        // French spacing goes last, since every style takes the spaces before marks out; Verbatim keeps the model's.
        return FrenchSpacing.apply(finished(canonical, options, language), language)
    }

    private val spanishPauseContinuations = setOf("y", "o", "ni", "sino", "que", "porque", "donde", "sin", "incluso", "con")
    /** Spanish function words that cannot grammatically end a sentence before a pause-inserted period. */
    private val spanishNonTerminal = setOf(
        "de", "del", "para", "con", "por", "sin", "en", "a", "al", "y", "o", "ni",
        "que", "porque", "aunque", "mientras", "cuando", "donde", "como", "pero", "sino",
        "el", "la", "los", "las", "un", "una", "unos", "unas", "mi", "tu", "su",
        "he", "has", "ha", "hemos", "han",
    )
    private val spanishTechAcronyms = mapOf(
        "api" to "API", "apis" to "APIs", "sql" to "SQL", "json" to "JSON", "html" to "HTML",
        "css" to "CSS", "llm" to "LLM", "cpu" to "CPU", "gpu" to "GPU", "ram" to "RAM",
        "url" to "URL", "urls" to "URLs", "apk" to "APK", "sdk" to "SDK", "ndk" to "NDK",
        "adb" to "ADB", "ssh" to "SSH", "vpn" to "VPN", "cli" to "CLI", "ide" to "IDE",
        "pdf" to "PDF", "pdfs" to "PDFs", "usb" to "USB", "ui" to "UI", "ux" to "UX",
        "wer" to "WER", "cer" to "CER",
    )

    /** Removes a spurious internal period inserted at a brief thinking pause before an unambiguous Spanish
     * clause continuation (e.g. `"...repositorio. Y hago..."` -> `"...repositorio y hago..."`).
     * Never touches ellipses (`..`/`...`), abbreviations (`etc.`, `Dr.`), single-letter initials (`U.S.`),
     * digits, line breaks, questions (`". ¿Y tú?"`), or continuations followed by punctuation (`". Y, ..."`). */
    internal fun repairSpanishPausePeriods(text: String): String {
        if (". " !in text) return text
        val out = StringBuilder(text.length)
        var copied = 0
        var i = 0
        val len = text.length
        while (i < len - 3) {
            if (text[i] != '.' || text[i + 1] != ' ') { i++; continue }
            // Must follow a lowercase letter inside a word of >= 2 letters (not an ellipsis, digit, or initial).
            if (i == 0 || !text[i - 1].isLowerCase()) { i++; continue }
            var prevStart = i
            while (prevStart > 0 && text[prevStart - 1].isLetter()) prevStart--
            val prevWord = text.substring(prevStart, i)
            if (prevWord.length < 1) { i++; continue }
            if (prevStart > 0 && text[prevStart - 1] == '.') { i++; continue }
            val prevLower = prevWord.lowercase(Locale.ROOT)
            if (prevLower in abbreviations) { i++; continue }

            val nextStart = i + 2
            var nextEnd = nextStart
            while (nextEnd < len && text[nextEnd].isLetter()) nextEnd++
            if (nextEnd == nextStart || (nextEnd < len && text[nextEnd] != ' ')) { i++; continue }
            val nextWord = text.substring(nextStart, nextEnd)
            // Keep multi-letter all-caps acronyms untouched.
            if (nextWord.length >= 2 && nextWord.all(Char::isUpperCase)) { i++; continue }
            val lower = nextWord.lowercase(Locale.ROOT)
            if (prevLower !in spanishNonTerminal && lower !in spanishPauseContinuations) { i++; continue }

            // Guard `sin embargo/duda/miedo`, `con todo/esto/eso/ello/respecto`, `incluso así/si/ahora/entonces`.
            if (lower == "sin" || lower == "con" || lower == "incluso") {
                val next2Start = nextEnd + 1
                var next2End = next2Start
                while (next2End < len && text[next2End].isLetter()) next2End++
                val next2 = if (next2End > next2Start) text.substring(next2Start, next2End).lowercase(Locale.ROOT) else ""
                val guarded = when (lower) {
                    "sin" -> next2 in setOf("embargo", "duda", "miedo")
                    "con" -> next2 in setOf("todo", "esto", "eso", "ello", "respecto")
                    else -> next2 in setOf("así", "asi", "si", "ahora", "entonces")
                }
                if (guarded) { i++; continue }
            }
            out.append(text, copied, i).append(' ').append(lower)
            copied = nextEnd
            i = nextEnd
        }
        return if (copied == 0) text else out.append(text, copied, len).toString()
    }

    /** Applies curated brand/acronym spellings (e.g. GitHub, WhatsApp, TypeScript, API) to whole standalone words
     * outside URLs, emails, paths and underscore identifiers; custom vocabulary runs afterward and still wins. */
    internal fun applyCanonicalSpellings(text: String, lookup: (String) -> String?): String {
        if (text.isEmpty()) return text
        val out = StringBuilder(text.length)
        var copied = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (!Character.isLetter(cp)) { i += Character.charCount(cp); continue }
            val start = i
            while (i < text.length && Character.isLetter(text.codePointAt(i))) i += Character.charCount(text.codePointAt(i))
            val end = i
            val prev = if (start > 0) text[start - 1] else '\u0000'
            val next = if (end < text.length) text[end] else '\u0000'
            if (prev == '@' || prev == '/' || prev == '_' || next == '@' || next == '/' || next == '_' ||
                (prev == '.' && start >= 2 && text[start - 2].isLetterOrDigit()) ||
                (next == '.' && end + 1 < text.length && text[end + 1].isLetterOrDigit())) continue
            val word = text.substring(start, end)
            val canonical = lookup(word.lowercase(Locale.ROOT)) ?: continue
            if (canonical != word) {
                out.append(text, copied, start).append(canonical)
                copied = end
            }
        }
        return if (copied == 0) text else out.append(text, copied, text.length).toString()
    }

    /** Lowercase follows the language's own case: Turkish İ is i and I is ı. */
    private fun finished(styled: String, options: SpeechOptions, language: String): String {
        val text = VocabularySpelling.apply(options.vocabulary, styled)
        return if (options.lowercase) text.lowercase(LetterCase.locale(language)) else text
    }

    /** TranscriptFormatter.format. [lists] (SpokenLists) then [punctuation] (SpokenPunctuation) run
     * after the fillers, in every style but Verbatim. With [endsWithPeriod] off no line ends with a
     * full stop, though "?" and "!" stay; Verbatim keeps the model's. */
    fun style(raw: String, style: Style, language: String? = null, endsWithPeriod: Boolean = true,
              lists: Boolean = false, punctuation: Boolean = false): String {
        val styled = styled(raw, style, language, lists, punctuation)
        if (endsWithPeriod || style == Style.Verbatim) return styled
        return styled.split('\n').joinToString("\n", transform = ::droppingFinalFullStop)
    }

    private fun styled(raw: String, style: Style, language: String?, lists: Boolean, punctuation: Boolean): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val english = code(language) == "en"
        if (style == Style.Verbatim) return collapse(trimmed)
        // Greek asks with ";": the Greek question mark U+037E is the same mark (its canonical form), so it is written as
        // the one the keys type and every rule below reads.
        val marked = if (code(language) == "el") trimmed.replace('\u037E', ';') else trimmed
        // Lists first, so "dash … dash …" stays a list and "comma, new line" keeps its comma.
        val stripped = stripFillers(marked, fillers(language), greek = code(language) == "el")
        val listed = if (lists) SpokenLists.format(stripped, language) else stripped
        val cleaned = if (punctuation) SpokenPunctuation.format(listed, language) else listed
        return when (style) {
            Style.Polished -> polish(cleaned, english, language)
            Style.Casual -> casual(cleaned, english, language)
            else -> notes(cleaned, english, language)
        }
    }

    private fun code(language: String?) = language?.substringBefore('-')?.substringBefore('_')?.lowercase(Locale.ROOT) ?: "en"

    /** Each language trims only its own hesitation sounds: English "er" is Norwegian "is". */
    fun fillers(language: String?) = when (code(language)) {
        "en" -> "um+|uh+|er+m*|ah+"
        "nb", "nn", "no", "da", "sv" -> "e+h+m*|ø+h+m*|ö+h+m*|hm+"
        "es" -> "e+h+m*|e+m+|m{3,}|hm+"
        "de" -> "ä+h+m*|ö+h+m*|hm+"
        // Turkish "ııı", "eee", "ımm", "hımm" and "hmm", but never "e", "ee" or the numeral II: case-sensitive, since
        // ignoring case would read I as ı and i alike. A sentence's capital may lead.
        "tr" -> "(?-i:[ıI]ı+|[eE]ee+|[ıI]mm+|[hH]ımm+|[hH]mm*)"
        // Indonesian "eee", "emm" and "hmm", but never "e" or "eh", which are interjections ("eh, kamu di mana?").
        "id" -> indonesianSounds
        // Greek "εεε", "εμ", "μμ" and "χμ", but never "ε" alone, an interjection ("ε, τι λες;").
        "el" -> "ε{2,}μ*|ε+μ+|μ{2,}|χμ+"
        else -> null
    }

    const val indonesianSounds = "e{3,}|e+m{2,}|hm{2,}"

    /** [greek]: Greek's question mark ";" may follow a hesitation too ("εεε;"). */
    private fun stripFillers(text: String, fillers: String?, greek: Boolean = false): String {
        if (fillers == null) return collapse(text)
        val after = if (greek) "[\\s,.!?;]" else "[\\s,.!?]"
        val pattern = fillersByPattern.getOrPut(if (greek) "el:$fillers" else fillers) {
            Regex("(?iu)(?:^|(?<=[\\s,]))(?:$fillers)(?=$after|$),?\\s*")
        }
        return collapse(text.replace(pattern, " "))
    }

    private fun collapse(text: String) =
        text.split('\n').joinToString("\n") { it.replace(spaces, " ").trim(' ', '\t') }.trim()

    private fun fixSpacing(text: String) = text
        .replace(beforePunctuation, "$1")
        .replace(commaBeforeEndMark, "$1")
        .replace(leadingPunctuation, "").trim()

    // Polished

    private fun polish(text: String, english: Boolean, language: String?): String {
        if (text.isEmpty()) return ""
        var normalized = fixSpacing(collapse(text))
        if (english) normalized = expandingContractions(normalized)
        normalized = capitalizeSentenceStarts(normalized, language)
        if (english) normalized = recasingI(normalized, "i", "I")
        return normalized.split('\n').joinToString("\n", transform = ::endingSentence)
    }

    private const val sentenceClosers = ".!?…\"”)]:,;。！？」』）"

    private fun endingSentence(line: String): String {
        val last = line.lastOrNull() ?: return line
        if (last in sentenceClosers) return line
        if ('@' in line && line.none(Char::isWhitespace)) return line
        return line + if (ideographic(last)) "。" else "."
    }

    private val abbreviations = setOf("mr", "mrs", "ms", "dr", "st", "jr", "sr", "prof", "vs", "etc", "inc", "ltd", "approx", "e.g", "i.e",
        "sra", "sres", "srta", "dra", "drs", "ud", "uds", "pag", "num", "av", "aprox", "ej",
        "ing", "lic", "ctra", "pl", "pza", "tel", "dto", "ext", "min", "max", "art", "cap", "vol", "dcha", "izq")

    /** [line] without the full stop that ends it; an ellipsis, "etc." or "U.S." keeps it. */
    fun droppingFinalFullStop(line: String): String {
        var stop = line.length - 1
        while (stop >= 0 && line[stop] in "\"”’')]」』）") stop--
        if (stop < 0 || line[stop] !in ".。．｡") return line
        if (line[stop] == '.') {
            var start = stop
            while (start > 0 && !line[start - 1].isWhitespace()) start--
            val word = line.substring(start, stop).lowercase(Locale.ROOT)
            val initials = word.split('.')
            val initialism = initials.size >= 2 && initials.all { it.length == 1 && it[0].isLetter() }
            if (word.endsWith('.') || initialism || word in abbreviations) return line
        }
        return line.removeRange(stop, stop + 1)
    }

    private fun endsSentence(chars: CharSequence, i: Int): Boolean {
        val c = chars[i]
        if (c in "。！？") return true
        if (c !in ".!?…") return false
        return i + 1 == chars.length || chars[i + 1].isWhitespace()
    }

    /** Greek's question mark ";" ending a sentence: followed by a space or the end, as "." is. */
    private fun endsGreekQuestion(chars: CharSequence, i: Int) =
        chars[i] == ';' && (i + 1 == chars.length || chars[i + 1].isWhitespace())

    private fun ideographic(c: Char) = c.code in 0x4E00..0x9FFF || c.code in 0x3400..0x4DBF ||
        c.code in 0x3040..0x30FF || c.code in 0xF900..0xFAFF

    private val contractions = mapOf("gonna" to "going to", "wanna" to "want to", "gotta" to "got to",
        "kinda" to "kind of", "lemme" to "let me")

    /** Never inside quotes, nor a capitalized word mid-sentence, which is a name or a title. */
    private fun expandingContractions(text: String): String {
        val lowered = text.lowercase(Locale.ROOT)
        if (contractions.keys.none { it in lowered }) return text
        val out = StringBuilder()
        val word = StringBuilder()
        var straight = false
        var curly = 0
        fun flush() {
            val w = word.toString(); word.clear()
            val lower = w.lowercase(Locale.ROOT)
            val expansion = contractions[lower]
            when {
                expansion == null || straight || curly > 0 -> out.append(w)
                w == lower -> out.append(expansion)
                w == lower.replaceFirstChar { it.uppercaseChar() } && startsSentenceOrItem(out.toString()) ->
                    out.append(expansion.replaceFirstChar { it.uppercaseChar() })
                else -> out.append(w)
            }
        }
        for (c in text) {
            if (c.isLetterOrDigit() || c == '\'' || c == '’') { word.append(c); continue }
            flush()
            when (c) { '"' -> straight = !straight; '“' -> curly++; '”' -> curly = maxOf(0, curly - 1) }
            out.append(c)
        }
        flush()
        return out.toString()
    }

    private fun startsSentenceOrItem(text: String): Boolean {
        if (startsSentence(text)) return true
        val marker = text.substringAfterLast('\n').trim(' ', '\t')
        return marker == "-" || marker == "•"
    }

    /** The English pronoun "I" (alone or in "I'm", "I'll", "I've", "I'd"); never "i.e." or an address. */
    private fun recasingI(text: String, from: String, to: String): String {
        if (from !in text) return text
        return when (from) {
            "i" -> lowerI.replace(text, to)
            "I" -> upperI.replace(text, to)
            else -> text.replace(pronounI(from), to)
        }
    }

    private fun capitalizeSentenceStarts(text: String, language: String?): String {
        val chars = text.toCharArray()
        var next = true
        var ended = false
        // Greek's ";" is its question mark, so the word after it starts a sentence too.
        val enders = if (code(language) == "el") ".!?;" else ".!?"
        for (i in chars.indices) {
            val c = chars[i]
            when {
                next && c.isLetter() -> {
                    if (!isAddress(chars, i)) chars[i] = LetterCase.upper(c, language)
                    next = false
                }
                c == '\n' -> { next = true; ended = false }
                c in enders -> { ended = true; next = false }
                c.isWhitespace() -> if (ended) { next = true; ended = false }
                c in "\"”’')]" && ended -> {}
                c !in "\"“(¿¡" -> { next = false; ended = false }
            }
        }
        return String(chars)
    }

    private fun isAddress(chars: CharArray, index: Int): Boolean {
        var end = index
        while (end < chars.size && !chars[end].isWhitespace()) {
            if (chars[end] == '@') return true
            end++
        }
        return false
    }

    // Casual

    private val interjections = setOf("yeah", "yes", "yep", "yup", "no", "nope", "nah", "ok", "okay", "oh", "hey",
        "hi", "hello", "so", "well", "sure", "alright", "cool", "thanks")

    private fun casual(text: String, english: Boolean, language: String?): String {
        var message = fixSpacing(collapse(text))
        if (english) message = droppingInterjectionCommas(message)
        message = lowercasingSentenceStarts(message, language)
        if (english) message = recasingI(message, "I", "i")
        val greek = code(language) == "el"
        val sentences = message.indices.count { endsSentence(message, it) || (greek && endsGreekQuestion(message, it)) }
        if ('\n' !in message && sentences <= 3 && message.lastOrNull().let { it == '.' || it == '。' })
            message = message.dropLast(1)
        return message.trim()
    }

    private fun droppingInterjectionCommas(text: String): String {
        val words = text.split(' ').toMutableList()
        var atStart = true
        for (i in words.indices) {
            val word = words[i]
            if (atStart && word.endsWith(',') && i + 1 < words.size &&
                word.dropLast(1).lowercase(Locale.ROOT) in interjections) words[i] = word.dropLast(1)
            atStart = '\n' in word || (word.isNotEmpty() && endsSentence("$word ", word.length - 1))
        }
        return words.joinToString(" ")
    }

    private fun lowercasingSentenceStarts(text: String, language: String?): String {
        val greek = code(language) == "el"
        val chars = text.toCharArray()
        var atStart = true
        var i = 0
        while (i < chars.size) {
            if (i == 0 || chars[i - 1] == '\n') {
                val marker = listMarkerLength(chars, i)
                if (marker != null) { i += marker; atStart = false; continue }
            }
            val c = chars[i]
            if (atStart && c.isLetter()) {
                var end = i
                while (end < chars.size && (chars[end].isLetter() || chars[end] == '\'' || chars[end] == '’')) end++
                val word = String(chars, i, end - i)
                // Lowering never changes the length of the first letter or of "OK".
                if (!keepsCapital(word) && !isAddress(chars, i)) chars[i] = LetterCase.lower(chars[i], language)
                if (word == "OK") chars[i + 1] = 'k'
                atStart = false
                i = end
                continue
            }
            if (c == '\n' || endsSentence(text, i) || (greek && endsGreekQuestion(text, i))) atStart = true
            else if (!c.isWhitespace() && c !in "\"“'‘(¿¡”’)]") atStart = false
            i++
        }
        return String(chars)
    }

    private fun listMarkerLength(chars: CharArray, i: Int): Int? {
        if (i + 1 < chars.size && (chars[i] == '-' || chars[i] == '•') && chars[i + 1] == ' ') return 2
        var end = i
        while (end < chars.size && end - i < 2 && chars[end] in '0'..'9') end++
        if (end == i || end + 1 >= chars.size || chars[end] != '.' || chars[end + 1] != ' ') return null
        return end + 2 - i
    }

    private fun keepsCapital(word: String): Boolean {
        if (word == "OK") return false
        val letters = word.filter(Char::isLetter)
        if (letters.length >= 2 && letters == letters.uppercase(Locale.ROOT)) return true
        return letters.drop(1).any(Char::isUpperCase)
    }

    // Notes

    private fun notes(text: String, english: Boolean, language: String?): String {
        if (text.isEmpty()) return ""
        val working = newParagraph.replace(text, "\n\n")
            .let { newLine.replace(it, "\n") }
            .let { bullet.replace(it, "\n- ") }
        var lines = working.split('\n')
        if (lines.size == 1) {
            val line = fixSpacing(collapse(lines[0]))
            val sentences = noteSentences(line)
            val list = colonList(line, english)
            if (sentences.size >= 2) lines = sentences.map { "- $it" }
            else if (list != null) lines = listOf(list.first + ":") + list.second.map { "- $it" }
        }
        return lines.joinToString("\n") { line ->
            val trimmed = collapse(line)
            if (trimmed.startsWith("- ")) {
                val note = conciseNote(trimmed.drop(2).trim(), english, language)
                if (note.isEmpty()) "" else "- $note"
            } else conciseNote(trimmed, english, language)
        }.trim()
    }

    private fun conciseNote(line: String, english: Boolean, language: String?): String {
        var note = fixSpacing(line)
        if (english) note = droppingConnectives(note)
        if ((note.endsWith('.') || note.endsWith('。')) && !note.endsWith("...")) note = note.dropLast(1)
        return capitalizeFirstLetter(note.trim(' ', '\t'), language)
    }

    private val connectives = listOf("and then", "and also", "and", "also", "then", "plus", "so", "okay", "ok", "yeah",
        "oh", "well", "anyway", "alright", "basically", "first", "firstly", "second", "secondly", "third", "thirdly",
        "next", "finally", "lastly")
    private val bareConnectives = setOf("and then", "and also", "and", "also", "then", "plus")

    private fun droppingConnectives(line: String): String {
        var note = line
        var changed = true
        while (changed) {
            changed = false
            val lowered = note.lowercase(Locale.ROOT)
            for (connective in connectives) {
                if (!lowered.startsWith(connective)) continue
                val rest = note.drop(connective.length)
                val next = when {
                    rest.startsWith(", ") -> rest.drop(2)
                    rest.startsWith(" ") && connective in bareConnectives -> rest.drop(1)
                    else -> continue
                }
                val first = next.firstOrNull() ?: continue
                if (!first.isLetterOrDigit()) continue
                note = next
                changed = true
                break
            }
        }
        return note
    }

    private fun noteSentences(line: String): List<String> {
        val sentences = mutableListOf<String>()
        var start = 0
        for (i in line.indices) {
            if (!endsSentence(line, i)) continue
            if (line[i] == '.') {
                var wordStart = i
                while (wordStart > start && !line[wordStart - 1].isWhitespace()) wordStart--
                val word = line.substring(wordStart, i).lowercase(Locale.ROOT)
                if (word in abbreviations || (word.length == 1 && word[0].isLetter())) continue
            }
            val sentence = line.substring(start, i + 1).trim(' ', '\t')
            if (sentence.isNotEmpty()) sentences += sentence
            start = i + 1
        }
        val rest = line.substring(start).trim(' ', '\t')
        if (rest.isNotEmpty()) sentences += rest
        return sentences.ifEmpty { listOf(line) }
    }

    /** "Shopping list: eggs, milk and bread." becomes three items after its colon. English
     * splits the last "and" or "or" off too; other languages take commas only. */
    private fun colonList(line: String, english: Boolean): Pair<String, List<String>>? {
        val colon = line.indexOf(": ")
        if (colon < 0) return null
        val intro = line.substring(0, colon).trim(' ', '\t')
        var body = line.substring(colon + 2).trim(' ', '\t')
        if (intro.isEmpty() || ": " in body) return null
        if (body.endsWith('.') || body.endsWith('。')) body = body.dropLast(1)
        val items = body.split(", ").map { it.trim(' ', '\t') }.toMutableList()
        if (english) {
            var tail = items.removeAt(items.lastIndex)
            for (joiner in listOf("and ", "or ")) if (tail.lowercase(Locale.ROOT).startsWith(joiner)) tail = tail.drop(joiner.length)
            val and = tail.indexOf(" and ")
            val split = if (and >= 0) and to 5 else tail.indexOf(" or ").takeIf { it >= 0 }?.let { it to 4 }
            if (split != null) { items += tail.substring(0, split.first); items += tail.substring(split.first + split.second) }
            else items += tail
        }
        if (items.size < 3 || items.any { it.split(' ').count(String::isNotEmpty) !in 1..4 } ||
            items.any { item -> item.any { it in ".!?。！？" } }) return null
        return intro to items
    }

    private fun capitalizeFirstLetter(text: String, language: String?): String {
        val i = text.indexOfFirst(Char::isLetter)
        if (i < 0 || isAddress(text.toCharArray(), i)) return text
        return text.substring(0, i) + text[i].uppercase(LetterCase.locale(language)) + text.substring(i + 1)
    }

    /** The dictation as it goes in after [before] (iOS insertionText's case rule): mid-sentence, its
     * first word is lowercased unless it is "I", an acronym, has inner capitals or [isWord] doesn't
     * know its lowercase form (likely a name). German capitalizes nouns, so it keeps the case. */
    fun continuing(text: String, before: String?, language: String?,
                   isWord: (String) -> Boolean = { commonWord(it, language) }): String {
        if (startsSentence(before) || code(language) in setOf("de", "lb")) return text
        // Greek asks with ";" (or U+037E, the same mark), so a dictation after a question starts a sentence.
        if (code(language) == "el" && endsWithGreekQuestion(before)) return text
        return continuingSentence(text, isWord, language)
    }

    /** Lowercasing follows [language]'s case, so a Turkish "Işık" becomes "ışık" and "İçin" "için".
     * Skips leading opening marks/quotes ("¿Qué tal?", "¡Qué bien!", "“Hola”") just like sentence casing does. */
    fun continuingSentence(text: String, isWord: (String) -> Boolean, language: String? = null): String {
        var idx = 0
        while (idx < text.length && text[idx] in "¿¡\"“'‘(«") idx++
        if (idx >= text.length) return text
        val first = text[idx]
        if (!first.isUpperCase()) return text
        val rest = text.substring(idx)
        val word = rest.takeWhile { it.isLetter() || it == '\'' || it == '’' }
        if (word == "I" || word.startsWith("I'") || word.startsWith("I’")) return text
        val letters = word.filter(Char::isLetter)
        if (letters.length >= 2 && letters == letters.uppercase(Locale.ROOT)) return text
        if (letters.drop(1).any(Char::isUpperCase)) return text
        val locale = LetterCase.locale(language)
        if (!isWord(word.lowercase(locale))) return text
        return text.substring(0, idx) + first.lowercase(locale) + text.substring(idx + 1)
    }

    /** Words that are never names, so a capital on them only came from Whisper starting a segment.
     * Android has no synchronous system dictionary and the typing models are case-folded. */
    fun commonWord(word: String, language: String?) = word in (commonWords[code(language)] ?: emptySet())

    private val commonWords = mapOf(
        "en" to ("a about after again all also am an and another any are as at be because been before being but by " +
            "can could did do does doing don't done each even every few for from get gets getting go goes going gonna got " +
            "had has have having he her here hers him his how however if in into is it it's its just let let's like made " +
            "make many maybe me might more most much must my need no not now of off oh ok okay on once one only or other our " +
            "out over please so some still such than thank thanks that that's the their them then there there's these they " +
            "this those though through to too under until up us very was we well were what when where which while who why " +
            "will with would yeah yes yet you your").split(' ').toSet(),
        "es" to ("a al algo así aunque bien cada como con cuando de del desde donde el ella ellas ellos en entonces era es " +
            "esa ese eso esta este esto está están estoy fue gracias ha hay la las le les lo los me mi mientras muy más nada " +
            "ni no nos o otra otro para pero poco por porque pues que qué se si sin sobre solo son su sus también tan te " +
            "tengo tiene todo todos tu un una uno vale vamos y ya yo").split(' ').toSet(),
        "fr" to ("à au aux avec ce cela ces cette c'est comme dans de des donc du elle elles en est et était il ils je j'ai la le les leur lui mais me merci moi mon ne nous on ou où oui par pas peut plus pour quand que qui sa sans se ses si son sont sur ta te tes toi ton tout tous très tu un une vous vos votre y ça").split(' ').toSet(),
        "it" to ("a al alla anche che chi ci come con da dal del della di e è gli grazie ha hanno i il in io la le li lo lui ma mi mio mia ne nel nella no non noi per perché più poi qui se si sì sono su sua suo ti tu tutto tutti un una uno voi").split(' ').toSet(),
        "pt" to ("a à ao aos as com como da das de do dos e é ela elas ele eles em então essa esse esta este eu foi isso já mas me meu minha muito na nas não no nos o obrigado obrigada os ou para pela pelo por porque pra quando que se sem seu sua também tem tudo um uma você vocês").split(' ').toSet(),
        "pl" to ("a ale bo by być był była było co czy dla do dobrze dziękuję gdy gdzie i ich im jak jakie jaki jest jestem jeszcze już ja jej jego kiedy która które który ma mam mi mnie może my na nas nie nic no o od on ona oni po pod przez przy się są ta tak tam te teraz to tu ty tylko w we wszystko z za ze że żeby").split(' ').toSet(),
        "ru" to ("а без бы был была было в вам вас во вот все всё вы где да для до его ее её если есть еще ещё же за и из или им их к как когда кто ли мне мы на нас не нет ну о он она они от по под пожалуйста потому почему при с со спасибо так там тебе то тоже только ты у уже что чтобы это я").split(' ').toSet(),
        "hu" to ("a abban akkor aki ami amikor az azt azért be csak de egy el ez ezt ha hogy hol hogyan igen is itt jó ki kell köszönöm meg mert még mi miért mint most már nagyon nem nincs ott sem szia te ti vagy van volt én és ő ők").split(' ').toSet(),
        "tr" to ("acaba ama ancak artık aslında az bana bazen bazı belki ben beni benim bile bir biraz biz bize bizi bizim bu buna bunu bunun burada çok çünkü da daha de değil diye en evet gibi göre hayır hem hemen hep hepsi her hiç için ile ise işte kadar ki kim mi mı mu mü nasıl ne neden nerede o olan olarak oldu olur ona onu onun orada sana sen seni senin siz size sizi sizin sonra şey şimdi şu tamam teşekkürler ve veya ya yani yine yok zaten").split(' ').toSet(),
        "sv" to ("att av alla alltid aldrig andra bara både blev blir bra då de dem den denna deras dessa det detta dig du där efter eller en er ett faktiskt fler från för hans har henne hennes hon honom hur här i igen inte jag ju kan kanske med men mig mindre mot mycket måste när ni nu någon något och också om oss på redan sedan sig sin sina sitt ska skulle som så till under upp ut vad var vara varför vem vi vid vilken vilket väl än ännu är över").split(' ').toSet(),
        // Indonesian, leaving out words that are also names ("Ada", "Indah") and "Anda", which Indonesian spelling
        // always capitalises, mid-sentence too.
        "id" to ("adalah agar akan aku apa apakah atau bagaimana bahwa banyak baru begitu belum benar bisa buat bukan " +
            "dalam dan dari dengan deh di dia dong enggak gak harus hanya ini itu jadi jangan jika juga kalau kami kamu kapan " +
            "karena kasih kenapa ke kita kok lagi lebih mau mereka masih mungkin nanti nggak oke pada para saja sama sangat " +
            "saya sedang sekarang semua siapa sih sudah supaya tapi terima tetapi tidak tolong udah untuk yang ya").split(' ').toSet(),
        // Greek, leaving out words that are also names. Mid-sentence, Greek writes all of these in small letters.
        "el" to ("αλλά αν από αυτά αυτές αυτή αυτό αυτοί αυτός γιατί για δεν είμαι είναι είσαι εγώ εδώ εκεί εμείς " +
            "ένα ενώ εσείς εσύ ευχαριστώ έχει έχεις έχουμε έχω η ή ήταν θα και κάτι με μας μετά μη μην μια μία μου να ναι " +
            "ο οι όμως όταν όχι πάρα πιο πολύ που πού πως πώς σας σε σου στα στη στην στις στο στον στους τα τη την της " +
            "τι τίποτα το τον τότε του τους τώρα των ως").split(' ').toSet(),
        "nl" to ("aan als bij dan dat de die dit door een en er het hij hem hun ik in is je jij kan maar me met mijn naar niet nog nu of om ook op te toch tot u uit van voor wat we wij wel zal ze zij zijn").split(' ').toSet(),
        "no" to ("alle at av bare da de del dem den denne der det dette du eller en er et etter for fordi fra går ha han " +
            "har hun hva hvis hvor i igjen ikke inn ja jeg kan kanskje med men mer meg min nei når og også om opp på så " +
            "seg skal som til takk uten var vi vil være å").split(' ').toSet(),
    ).let { it + ("nb" to it.getValue("no")) + ("nn" to it.getValue("no")) }

    /** Whether [before] ends with Greek's question mark, closing quotes or brackets after it and spaces aside. */
    private fun endsWithGreekQuestion(before: String?): Boolean {
        val last = before?.lastOrNull { !it.isWhitespace() && it !in "\"”’')]»" } ?: return false
        return last == ';' || last == '\u037E'
    }

    /** Whether text before the cursor leaves the next words at a sentence start: none (or only
     * spaces), a line break, or a sentence's mark (closing quotes or brackets after it count too). */
    fun startsSentence(before: String?): Boolean {
        if (before == null) return true
        for (c in before.reversed()) {
            if (c == '\n' || c == '\r') return true
            if (c.isWhitespace() || c in "\"”’')]»") continue
            return c in ".!?…。"
        }
        return true
    }
}
