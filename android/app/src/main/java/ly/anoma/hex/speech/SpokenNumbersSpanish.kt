package ly.anoma.hex.speech

import java.text.Normalizer
import java.util.Locale

/** Spanish spoken numbers written in words become digits ("veinticinco años" → "25 años", "tres coma
 * cinco" → "3,5", "quince euros con cuarenta" → "15,40 €", "las tres y media" → "las 3:30"), with
 * string rules and no model: the Spanish sibling of [SpokenNumbers] (English dictation model output
 * is already mostly digits; Cohere/Whisper Spanish often writes words). Conservative on purpose, a
 * phrase goes to digits whole or not at all:
 * - cardinals from ten up and their compounds, hundreds, `mil`/`millón(es)` scales, decimal commas,
 *   percentages, money with euros/dólares (céntimos optional), times after `las`/`los`, and dates
 *   (`primero de mayo`, `quince de mayo`); small numbers (2–9) only before a plural-looking word;
 *   `uno/un/una` never on its own (it is an article); digit sequences of three or more single digits
 *   with nothing but spaces between them (a spoken list keeps its commas and stays a list).
 * - A capitalised phrase mid-sentence (a name: "Veinte Pacifico") and anything matching a protected
 *   term (custom vocabulary, learned fixes' heard words) stays exactly as said. */
internal object SpokenNumbersSpanish {
    private val units = mapOf(
        "cero" to 0, "un" to 1, "uno" to 1, "una" to 1, "dos" to 2, "tres" to 3, "cuatro" to 4, "cinco" to 5,
        "seis" to 6, "siete" to 7, "ocho" to 8, "nueve" to 9,
    )
    private val teens = mapOf(
        "diez" to 10, "once" to 11, "doce" to 12, "trece" to 13, "catorce" to 14, "quince" to 15,
        "dieciseis" to 16, "diecisiete" to 17, "dieciocho" to 18, "diecinueve" to 19,
    )
    private val twenties = mapOf(
        "veinte" to 20, "veintiuno" to 21, "veintiun" to 21, "veintidos" to 22, "veintitres" to 23,
        "veinticuatro" to 24, "veinticinco" to 25, "veintiseis" to 26, "veintisiete" to 27,
        "veintiocho" to 28, "veintinueve" to 29,
    )
    private val tens = mapOf(
        "treinta" to 30, "cuarenta" to 40, "cincuenta" to 50, "sesenta" to 60, "setenta" to 70,
        "ochenta" to 80, "noventa" to 90,
    )
    private val hundreds = mapOf(
        "cien" to 100, "ciento" to 100, "doscientos" to 200, "doscientas" to 200, "trescientos" to 300,
        "trescientas" to 300, "cuatrocientos" to 400, "cuatrocientas" to 400, "quinientos" to 500,
        "quinientas" to 500, "seiscientos" to 600, "seiscientas" to 600, "setecientos" to 700,
        "setecientas" to 700, "ochocientos" to 800, "ochocientas" to 800, "novecientos" to 900,
        "novecientas" to 900,
    )
    private val ordinals = mapOf(
        "primero" to 1, "primera" to 1, "segundo" to 2, "segunda" to 2, "tercero" to 3, "tercera" to 3,
        "cuarto" to 4, "cuarta" to 4, "quinto" to 5, "quinta" to 5, "sexto" to 6, "sexta" to 6,
        "septimo" to 7, "septima" to 7, "octavo" to 8, "octava" to 8, "noveno" to 9, "novena" to 9,
        "decimo" to 10, "decima" to 10,
    )
    private val months = setOf(
        "enero", "febrero", "marzo", "abril", "mayo", "junio", "julio", "agosto",
        "septiembre", "setiembre", "octubre", "noviembre", "diciembre",
    )
    private val currencies = mapOf(
        "euros" to "€", "euro" to "€", "dolares" to "$", "dolar" to "$",
        "pesos" to "$", "peso" to "$", "libras" to "£", "libra" to "£",
    )

    private val marks = Regex("\\p{Mn}+")
    private val wordTokens = Regex("[\\p{L}\\p{N}]+")
    private val spaces = Regex("\\s+")

    private class Tok(val start: Int, val end: Int, val raw: String) {
        val word: String = fold(raw)
        val capital = raw.isNotEmpty() && raw[0].isUpperCase()
        val digitsOnly = raw.isNotEmpty() && raw.all { it.isDigit() }
    }

    private fun fold(s: String): String =
        Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(marks, "").replace('’', '\'')

    fun digits(text: String, protectedTerms: List<String> = emptyList()): String {
        if (text.isEmpty()) return text
        val tokens = wordTokens.findAll(text).map { Tok(it.range.first, it.range.last + 1, it.value) }.toList()
        if (tokens.none { numberish(it) }) return text
        val protectedWords = protectedTerms.flatMap { it.split(spaces) }.map { fold(it.trim { c -> !c.isLetterOrDigit() }) }
            .filter { it.isNotEmpty() }.toSet()
        val edits = mutableListOf<Triple<Int, Int, String>>()
        var i = 0
        while (i < tokens.size) {
            val match = matchAt(text, tokens, i, protectedWords)
            if (match != null) {
                edits += Triple(tokens[i].start, tokens[match.first - 1].end, match.second)
                i = match.first
            } else {
                i = phraseEnd(tokens, i)
            }
        }
        if (edits.isEmpty()) return text
        val out = StringBuilder()
        var cursor = 0
        for ((start, end, replacement) in edits) {
            out.append(text, cursor, start).append(replacement)
            cursor = end
        }
        return out.append(text, cursor, text.length).toString()
    }

    // Tokens

    private fun numberish(tok: Tok): Boolean =
        tok.word in units || tok.word in teens || tok.word in twenties || tok.word in tens ||
            tok.word in hundreds || tok.word in ordinals || tok.word == "mil" ||
            tok.word == "millon" || tok.word == "millones" || tok.word == "menos" || tok.digitsOnly

    /** The single-space gap rule: phrase words join over exactly one space, never over punctuation. */
    private fun joined(text: String, tokens: List<Tok>, i: Int): Boolean =
        i > 0 && text.substring(tokens[i - 1].end, tokens[i].start) == " "

    private fun atSentenceStart(text: String, tokens: List<Tok>, i: Int): Boolean {
        if (i == 0) return true
        val gap = text.substring(tokens[i - 1].end, tokens[i].start)
        return gap.any { it in ".!?¿¡\n:;«»" }
    }

    /** A phrase with a capitalised word mid-sentence reads as a name, not a number. */
    private fun nameLike(text: String, tokens: List<Tok>, from: Int, toExclusive: Int): Boolean =
        (from until toExclusive).any { tokens[it].capital && !atSentenceStart(text, tokens, it) }

    /** Where a failed match resumes: past the whole number phrase, so it is never half-converted. */
    private fun phraseEnd(tokens: List<Tok>, i: Int): Int {
        val parsed = parseNumber(tokens, i, joinedText = null)
        if (parsed != null) return parsed.second
        val under = parseUnder1000(tokens, i, null)
        return if (under != null) under.second else i + 1
    }

    // Grammar: each parser returns value to next token index (exclusive), or null.

    private fun parseUnder100(tokens: List<Tok>, i: Int, text: String?): Pair<Int, Int>? {
        val tok = tokens.getOrNull(i) ?: return null
        if (tok.digitsOnly) return tok.raw.toIntOrNull()?.let { it to i + 1 }
        units[tok.word]?.let { return it to i + 1 }
        teens[tok.word]?.let { return it to i + 1 }
        twenties[tok.word]?.let { return it to i + 1 }
        tens[tok.word]?.let { tensValue ->
            val y = tokens.getOrNull(i + 1)
            val unit = tokens.getOrNull(i + 2)
            if (y != null && y.word == "y" && unit != null) {
                val unitValue = units[unit.word]
                if (unitValue != null && unitValue in 1..9 && joinOk(text, tokens, i + 1) && joinOk(text, tokens, i + 2))
                    return (tensValue + unitValue) to i + 3
            }
            return tensValue to i + 1
        }
        return null
    }

    private fun parseUnder1000(tokens: List<Tok>, i: Int, text: String?): Pair<Int, Int>? {
        val tok = tokens.getOrNull(i) ?: return null
        val hundred = hundreds[tok.word]
        if (hundred != null) {
            val nextTok = tokens.getOrNull(i + 1)
            if (nextTok != null && joinOk(text, tokens, i + 1)) {
                // Standard Spanish omits "y" after hundreds ("ciento cinco", "doscientos treinta"), while
                // tolerating colloquial "y" when spoken.
                val restIdx = if (nextTok.word == "y") i + 2 else i + 1
                if (restIdx == i + 1 || joinOk(text, tokens, restIdx)) {
                    parseUnder100(tokens, restIdx, text)?.let { (rest, next) ->
                        return (hundred + rest) to next
                    }
                }
            }
            return hundred to i + 1
        }
        return parseUnder100(tokens, i, text)
    }

    private fun parseNumber(tokens: List<Tok>, i: Int, joinedText: String?): Pair<Long, Int>? {
        val tok = tokens.getOrNull(i) ?: return null
        if (tok.word == "mil") {
            val rest = parseUnder1000(tokens, i + 1, joinedText)
            return if (rest != null && joinOk(joinedText, tokens, i + 1)) (1000L + rest.first) to rest.second
            else 1000L to i + 1
        }
        val base = parseUnder1000(tokens, i, joinedText) ?: return null
        val (value, next) = base
        val scale = tokens.getOrNull(next)
        if (scale != null && joinOk(joinedText, tokens, next)) {
            if (scale.word == "mil") {
                val rest = parseUnder1000(tokens, next + 1, joinedText)
                val afterMil = if (rest != null && joinOk(joinedText, tokens, next + 1))
                    (value.toLong() * 1000L + rest.first) to rest.second
                else (value.toLong() * 1000L) to next + 1
                val millon = tokens.getOrNull(afterMil.second)
                if (millon != null && (millon.word == "millon" || millon.word == "millones") &&
                    joinOk(joinedText, tokens, afterMil.second)) {
                    val tail = parseNumberUnderBillion(tokens, afterMil.second + 1, joinedText)
                    return if (tail != null && joinOk(joinedText, tokens, afterMil.second + 1))
                        (afterMil.first * 1_000_000L + tail.first) to tail.second
                    else (afterMil.first * 1_000_000L) to afterMil.second + 1
                }
                return afterMil
            }
            if (scale.word == "millon" || scale.word == "millones") {
                val tail = parseNumberUnderBillion(tokens, next + 1, joinedText)
                return if (tail != null && joinOk(joinedText, tokens, next + 1))
                    (value.toLong() * 1_000_000L + tail.first) to tail.second
                else (value.toLong() * 1_000_000L) to next + 1
            }
        }
        return value.toLong() to next
    }

    private fun parseNumberUnderBillion(tokens: List<Tok>, i: Int, joinedText: String?): Pair<Long, Int>? {
        val tok = tokens.getOrNull(i) ?: return null
        if (tok.word == "mil") {
            val rest = parseUnder1000(tokens, i + 1, joinedText)
            return if (rest != null && joinOk(joinedText, tokens, i + 1)) (1000L + rest.first) to rest.second
            else 1000L to i + 1
        }
        val base = parseUnder1000(tokens, i, joinedText) ?: return null
        val (value, next) = base
        val scale = tokens.getOrNull(next)
        if (scale != null && scale.word == "mil" && joinOk(joinedText, tokens, next)) {
            val rest = parseUnder1000(tokens, next + 1, joinedText)
            return if (rest != null && joinOk(joinedText, tokens, next + 1))
                (value.toLong() * 1000L + rest.first) to rest.second
            else (value.toLong() * 1000L) to next + 1
        }
        return value.toLong() to next
    }

    private fun joinOk(text: String?, tokens: List<Tok>, i: Int): Boolean =
        text == null || joined(text, tokens, i)

    // Matching at a token: special patterns first (longest), then the generic cardinal rules.

    private fun matchAt(text: String, tokens: List<Tok>, i: Int, protectedWords: Set<String>): Pair<Int, String>? {
        val tok = tokens[i]
        // Times after la/las/los: "la una y media", "las tres y media", "las tres menos cuarto/diez", "las tres dos puntos treinta".
        val prevWord = tokens.getOrNull(i - 1)?.word
        val hourParsed = parseUnder100(tokens, i, text)
        val hourMatch = hourParsed != null && !nameLike(text, tokens, i, hourParsed.second) && (
            ((prevWord == "las" || prevWord == "los") && hourParsed.first in 0..23) ||
                (prevWord == "la" && hourParsed.first == 1)
            )
        if (hourMatch) {
            val hour = hourParsed!!.first
            val next = tokens.getOrNull(hourParsed.second)
            val after = tokens.getOrNull(hourParsed.second + 1)
            if (next != null && joinOk(text, tokens, hourParsed.second)) {
                if (next.word == "en" && after?.word == "punto" && joinOk(text, tokens, hourParsed.second + 1))
                    return (hourParsed.second + 2) to "$hour:00"
                if (next.word == "y" && after?.word == "media" && joinOk(text, tokens, hourParsed.second + 1))
                    return (hourParsed.second + 2) to "$hour:30"
                if (next.word == "y" && after?.word == "cuarto" && joinOk(text, tokens, hourParsed.second + 1))
                    return (hourParsed.second + 2) to "$hour:15"
                if (hour in 1..12 && next.word == "menos" && after?.word == "cuarto" && joinOk(text, tokens, hourParsed.second + 1)) {
                    val h = if (hour == 1) 12 else hour - 1
                    return (hourParsed.second + 2) to "$h:45"
                }
                if (hour in 1..12 && next.word == "menos") {
                    parseUnder100(tokens, hourParsed.second + 1, text)?.let { (mins, nextIdx) ->
                        if (mins in setOf(5, 10, 20, 25) && joinOk(text, tokens, hourParsed.second + 1)) {
                            val h = if (hour == 1) 12 else hour - 1
                            return nextIdx to "$h:${(60 - mins).toString().padStart(2, '0')}"
                        }
                    }
                }
                if (next.word == "y") {
                    parseUnder100(tokens, hourParsed.second + 1, text)?.let { (mins, nextIdx) ->
                        if (mins in 0..59 && joinOk(text, tokens, hourParsed.second + 1))
                            return nextIdx to "$hour:${mins.toString().padStart(2, '0')}"
                    }
                }
                if (next.word == "dos" && after?.word == "puntos" && joinOk(text, tokens, hourParsed.second + 1)) {
                    parseUnder100(tokens, hourParsed.second + 2, text)?.let { (mins, nextIdx) ->
                        if (mins in 0..59 && joinOk(text, tokens, hourParsed.second + 2))
                            return nextIdx to "$hour:${mins.toString().padStart(2, '0')}"
                    }
                }
            }
        }
        // Ordinal dates: "primero de mayo".
        val ordinal = ordinals[tok.word]
        if (ordinal != null) {
            val de = tokens.getOrNull(i + 1)
            val month = tokens.getOrNull(i + 2)
            if (de?.word == "de" && month != null && month.word in months &&
                joinOk(text, tokens, i + 1) && joinOk(text, tokens, i + 2) && !nameLike(text, tokens, i, i + 1))
                return (i + 1) to ordinal.toString()
            return null
        }
        // Negative: "menos cinco grados" (only when the number itself converts below).
        if (tok.word == "menos") {
            val inner = parseNumber(tokens, i + 1, text)
            if (inner != null && joinOk(text, tokens, i + 1) && converts(text, tokens, i + 1, inner, protectedWords))
                return inner.second to "-${formatEs(inner.first)}"
            return null
        }
        // Digit sequences: three or more single digits joined by single spaces ("cinco cinco cinco").
        if (tok.word in units && units[tok.word]!! in 0..9 && tok.digitsOnly.not()) {
            var j = i
            val digits = StringBuilder()
            while (j < tokens.size && tokens[j].word in units && units[tokens[j].word] in 0..9 &&
                (j == i || joined(text, tokens, j))) {
                digits.append(units[tokens[j].word])
                j++
            }
            if (j - i >= 3 && !nameLike(text, tokens, i, j)) return j to digits.toString()
        }
        val parsed = parseNumber(tokens, i, text) ?: return null
        val (value, next) = parsed
        if (nameLike(text, tokens, i, next)) return null
        // Decimal comma: "<int> coma <digit words or under-100 decimal>" ("tres coma cinco", "tres coma veinticinco").
        val coma = tokens.getOrNull(next)
        if (coma?.word == "coma" && joinOk(text, tokens, next)) {
            var j = next + 1
            val dec = StringBuilder()
            while (j < tokens.size) {
                val d = tokens[j]
                if (!joinOk(text, tokens, j)) break
                if (d.digitsOnly) { dec.append(d.raw); j++; continue }
                val digit = units[d.word]
                if (digit != null) { dec.append(digit); j++; continue }
                if (dec.isEmpty()) {
                    val multi = parseUnder100(tokens, j, text)
                    if (multi != null && multi.first >= 10) {
                        dec.append(multi.first)
                        j = multi.second
                    }
                }
                break
            }
            if (dec.isNotEmpty()) {
                val formatted = "${formatEs(value)},$dec"
                val suffix = matchPercentOrCurrency(text, tokens, j, formatted)
                return suffix ?: (j to formatted)
            }
        }
        // Version numbers: "versión dos punto uno", "v uno punto dos", "cero punto seis punto siete".
        if (coma?.word == "punto" && joinOk(text, tokens, next)) {
            val prev = tokens.getOrNull(i - 1)?.word
            val hasVersionCue = prev == "version" || prev == "v" || prev == "ve" || prev == "uve"
            val parts = mutableListOf(value.toString())
            var j = next
            while (j < tokens.size && tokens[j].word == "punto" && joinOk(text, tokens, j)) {
                val rhs = parseUnder100(tokens, j + 1, text) ?: break
                if (!joinOk(text, tokens, j + 1)) break
                parts += rhs.first.toString()
                j = rhs.second
            }
            if (parts.size >= 3 || (hasVersionCue && parts.size >= 2)) {
                return j to parts.joinToString(".")
            }
        }
        // Money and percent ride on the same cardinal.
        val pc = matchPercentOrCurrency(text, tokens, next, formatEs(value))
        if (pc != null) return pc
        // "dos puntos" is the spoken colon command (the time form "las tres dos puntos treinta" is handled
        // above), never the number two before "puntos" — unless "puntos" is followed by a word that keeps
        // it a plural noun ("tengo dos puntos en el examen").
        val following = tokens.getOrNull(next)
        if (tok.word == "dos" && following?.word == "puntos" && joinOk(text, tokens, next)) {
            val after = tokens.getOrNull(next + 1)
            if (after != null && joinOk(text, tokens, next + 1) &&
                after.word !in setOf("de", "del", "es", "era", "fue", "son", "esta", "estaba", "para", "en", "que"))
                return null
        }
        if (!converts(text, tokens, i, value to next, protectedWords)) return null
        return next to formatEs(value)
    }

    /** Common Spanish function/adverb/verb words ending in 's' that are not plural nouns ("dos más", "los dos vamos"). */
    private val nonPluralFollowers = setOf(
        "mas", "menos", "ademas", "despues", "antes", "nos", "los", "las", "sus", "mis", "tus",
        "pues", "es", "gris", "atras", "detras", "jamas", "quizas", "apenas", "mientras", "entonces",
        "vamos", "vienes", "tienes", "puedes", "eres", "somos", "estas", "estamos",
        "fuimos", "ibamos", "quieres", "sabes", "dices", "haces", "ves", "das", "vas",
    )

    private fun matchPercentOrCurrency(text: String, tokens: List<Tok>, next: Int, formatted: String): Pair<Int, String>? {
        val after = tokens.getOrNull(next) ?: return null
        if (!joinOk(text, tokens, next)) return null
        val currency = currencies[after.word]
        if (currency != null) {
            var end = next + 1
            var dec: String? = null
            val con = tokens.getOrNull(end)
            if (con != null && (con.word == "con" || con.word == "y") && joinOk(text, tokens, end)) {
                val cents = parseUnder100(tokens, end + 1, text)
                if (cents != null && joinOk(text, tokens, end + 1) && ',' !in formatted) {
                    dec = cents.first.toString().padStart(2, '0')
                    end = cents.second
                    val centWord = tokens.getOrNull(end)?.word
                    if ((centWord == "centimos" || centWord == "centimo" || centWord == "centavos" || centWord == "centavo") &&
                        joinOk(text, tokens, end)) end++
                }
            }
            val amount = if (dec != null) "$formatted,$dec" else formatted
            // Spanish money writes the symbol after the amount for euros; dollars/pounds keep it before.
            return if (currency == "€") end to "$amount €" else end to "$currency$amount"
        }
        if (after.word == "por" && tokens.getOrNull(next + 1)?.word == "ciento" &&
            joinOk(text, tokens, next + 1))
            return (next + 2) to "$formatted%"
        if (after.word == "porciento")
            return (next + 1) to "$formatted%"
        return null
    }

    /** Whether a parsed cardinal may go to digits: protected terms and names never, `uno` never alone,
     * ten-plus always, small numbers only before a plural-looking word. */
    private fun converts(text: String, tokens: List<Tok>, from: Int, parsed: Pair<Long, Int>,
                         protectedWords: Set<String>): Boolean {
        val (value, next) = parsed
        if ((from until next).any { tokens[it].word in protectedWords }) return false
        if (value == 1L) return false
        if (value >= 10L) return true
        val following = tokens.getOrNull(next) ?: return false
        return !following.digitsOnly && following.word.length > 2 &&
            following.word.endsWith("s") && following.word !in nonPluralFollowers
    }

    private fun formatEs(value: Long): String {
        if (value < 10_000L) return value.toString()
        val digits = value.toString().reversed()
        return digits.chunked(3).joinToString(".").reversed()
    }
}
