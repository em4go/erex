package ly.anoma.hex.speech

import java.text.BreakIterator
import java.text.Normalizer
import java.util.Locale

/** iOS's VocabularySpelling and CustomVocabularySettings.sanitize. Rewrites words a transcript
 * likely misheard to the vocabulary's spelling, matching across case, spaces, tabs, a single hyphen
 * and possessive apostrophes, and never changing anything outside a matched span. The listed
 * spelling is kept exactly, even at a sentence start. A term that spells its own boundaries
 * ("iPhone 7", "X-ray") matches them exactly, and a compound ("WeChat") also matches the plain
 * phrase ("we chat"). A word with its own apostrophe only matches a term that has one.
 * Characters are grapheme clusters, as in Swift. */
internal object VocabularySpelling {
    const val maxTermCount = 100
    const val maxTermLength = 64
    private const val maxWindow = 4
    private val quotes = setOf("'", "’", "‘", "\"", "“", "”", "`")

    private class Spelling(val text: String, val apostrophe: Boolean, val compound: Boolean)
    private class Word(val start: Int, val end: Int, val key: String, val foldKey: String, val apostrophe: Boolean,
        val possessive: String?, val stemKey: String?, val stemApostrophe: Boolean)
    private class Match(val count: Int, val spelling: String, val possessive: String?)

    /** The letters and digits that decide whether two terms are the same word, so a term is
     * judged the same way in settings, the editor and dictation. */
    fun normalizedKey(term: String) = normalize(term)

    /** Trims each term and drops blanks, terms over 64 characters, terms whose key is shorter
     * than two characters, duplicate keys, and anything past the 100-term limit. */
    fun sanitize(rawTerms: List<String>): List<String> {
        val seen = HashSet<String>()
        val result = ArrayList<String>()
        for (raw in rawTerms) {
            val term = raw.trim()
            if (term.isEmpty() || length(term) > maxTermLength) continue
            val key = normalize(term)
            if (length(key) < 2 || !seen.add(key)) continue
            result += term
            if (result.size == maxTermCount) break
        }
        return result
    }

    fun apply(terms: List<String>, text: String): String {
        val glued = HashMap<String, Spelling>()
        val phrases = HashMap<List<String>, Spelling>()
        // Secondary, accent-insensitive keys only for terms with diacritics and enough length; never for short
        // homographs ("él"/"el", "sí"/"si", "más"/"mas"), which would rewrite ordinary words.
        val gluedFold = HashMap<String, Spelling>()
        val phrasesFold = HashMap<List<String>, Spelling>()
        for (term in terms) {
            val key = normalize(term)
            if (length(key) < 2 || key in glued) continue
            val spelling = Spelling(term, graphemes(term).any(::apostrophe), compound(term))
            glued[key] = spelling
            val keys = termWordKeys(term)
            if (keys.size > 1) phrases[keys] = spelling
            val folded = foldKey(term)
            if (folded != key && length(folded) >= 4 && folded !in AMBIGUOUS_ACCENTS) {
                gluedFold[folded] = spelling
                val foldedKeys = keys.map(::foldKey)
                if (foldedKeys.size > 1) phrasesFold[foldedKeys] = spelling
            }
        }
        if (glued.isEmpty() || text.isEmpty()) return text
        val words = words(text)
        if (words.isEmpty()) return text

        val out = StringBuilder(text.length)
        var copied = 0
        var i = 0
        while (i < words.size) {
            val m = match(i, words, text, glued, gluedFold, phrases, phrasesFold)
            if (m == null) { i++; continue }
            val last = i + m.count - 1
            out.append(text, copied, words[i].start).append(m.spelling).append(m.possessive ?: "")
            copied = words[last].end
            i = last + 1
        }
        return out.append(text, copied, text.length).toString()
    }

    private data class FuzzyCandidate(val text: String, val norm: String, val fold: String, val phon: String)
    private data class FuzzyMatch(val dPhon: Int, val dPlain: Int, val ratio: Double, val text: String)

    /** Spanish-oriented phonetic key collapsing common ASR confusions (b/v, c/z/s, g/j, ll/y, qu/k, h).
     * Uses distinct sentinels for "ch" ('C') and hard "gu"+e/i ('G') so they never get corrupted by the
     * palatalization loop (c+e/i -> s, g+e/i -> j). */
    internal fun spanishPhoneticKey(word: String): String {
        var t = foldKey(word)
        t = t.replace("qu", "k").replace("ph", "f").replace("th", "t").replace("sh", "C")
            .replace("ch", "C").replace("ll", "y")
            .replace("gue", "Ge").replace("gui", "Gi")
            .replace("ck", "k").replace("tz", "ts")
            .replace("x", "j").replace("zz", "z").replace("ss", "s")
        val out = StringBuilder(t.length)
        for (i in t.indices) {
            var ch = t[i]
            if (!ch.isLetterOrDigit() || ch == 'h') continue
            ch = when {
                ch == 'C' -> 'C'
                ch == 'G' -> 'g'
                ch == 'v' -> 'b'
                ch == 'c' && i + 1 < t.length && (t[i + 1] == 'e' || t[i + 1] == 'i') -> 's'
                ch == 'c' -> 'k'
                ch == 'z' -> 's'
                ch == 'g' && i + 1 < t.length && (t[i + 1] == 'e' || t[i + 1] == 'i') -> 'j'
                ch == 'w' -> 'g'
                ch == 'y' -> 'i'
                else -> ch
            }
            if (out.isNotEmpty() && out[out.length - 1] == ch && ch !in '0'..'9') continue
            out.append(ch)
        }
        return out.toString()
    }

    /** Guarded Spanish phonetic + bounded edit-distance rescue for single-word vocabulary terms.
     * Never touches words accepted by [isKnownWord] (backed by es.hextm + es.valid + es.capitals)
     * or tokens adjacent to URL/email/path joiners (`@`, `/`, `.`, `_`). */
    fun applySpanishPhoneticFuzzy(terms: List<String>, text: String, isKnownWord: (String) -> Boolean): String {
        if (terms.isEmpty() || text.isEmpty()) return text
        val termNorms = HashSet<String>()
        val candidates = ArrayList<FuzzyCandidate>()
        val byPhon = HashMap<String, ArrayList<FuzzyCandidate>>()
        for (term in terms) {
            if (term.any { it == ' ' || it == '\t' || it == '-' || it == '.' || it == '/' || it == '+' || it == '#' }) continue
            val norm = normalize(term)
            if (length(norm) < 4 || !termNorms.add(norm)) continue
            val cand = FuzzyCandidate(term, norm, foldKey(norm), spanishPhoneticKey(term))
            candidates += cand
            byPhon.getOrPut(cand.phon) { ArrayList() } += cand
        }
        if (candidates.isEmpty()) return text

        val out = StringBuilder(text.length)
        var copied = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (!isLetterOrMark(cp)) {
                i += Character.charCount(cp)
                continue
            }
            val start = i
            while (i < text.length) {
                val c = text.codePointAt(i)
                if (isLetterOrMark(c)) i += Character.charCount(c) else break
            }
            val end = i
            if (isJoinerAdjacent(text, start, end)) continue
            val word = text.substring(start, end)
            val wl = Normalizer.normalize(word.lowercase(Locale.ROOT), Normalizer.Form.NFC)
            if (wl.length < 4 || wl in termNorms) continue
            val wfold = foldKey(wl)
            if (isKnownWord(wl) || (wfold != wl && isKnownWord(wfold))) continue

            val wpk = spanishPhoneticKey(wl)
            val phonHits = byPhon[wpk]
            if (phonHits != null && phonHits.size == 1) {
                val cand = phonHits[0]
                val denom = maxOf(wfold.length, cand.fold.length)
                if (kotlin.math.abs(wfold.length - cand.fold.length) <= 2 &&
                    levenshtein(wfold, cand.fold) <= maxOf(2, denom / 3) &&
                    cand.norm != wl) {
                    out.append(text, copied, start).append(cand.text)
                    copied = end
                    continue
                }
            }

            if (wl.length < 5) continue
            var best: FuzzyMatch? = null
            var tied = false
            for (cand in candidates) {
                if (kotlin.math.abs(wfold.length - cand.fold.length) > 2) continue
                val dp = levenshtein(wfold, cand.fold)
                val dph = levenshtein(wpk, cand.phon)
                val dmin = minOf(dp, dph)
                if (dmin > 2) continue
                val denom = maxOf(wfold.length, cand.fold.length)
                val ratio = dmin.toDouble() / denom
                if (ratio > 0.22) continue
                if (dph > 1 && dp > 1) continue
                val match = FuzzyMatch(dph, dp, ratio, cand.text)
                val prev = best
                if (prev == null || compareFuzzy(match, prev) < 0) {
                    tied = prev != null && match.dPhon == prev.dPhon && match.dPlain == prev.dPlain
                    best = match
                } else if (match.dPhon == prev.dPhon && match.dPlain == prev.dPlain) {
                    tied = true
                }
            }
            if (best != null && !tied) {
                out.append(text, copied, start).append(best.text)
                copied = end
            }
        }
        return if (copied == 0) text else out.append(text, copied, text.length).toString()
    }

    private fun compareFuzzy(a: FuzzyMatch, b: FuzzyMatch): Int {
        if (a.dPhon != b.dPhon) return a.dPhon.compareTo(b.dPhon)
        if (a.dPlain != b.dPlain) return a.dPlain.compareTo(b.dPlain)
        if (a.ratio != b.ratio) return a.ratio.compareTo(b.ratio)
        return a.text.compareTo(b.text)
    }

    private fun isLetterOrMark(cp: Int) = Character.isLetter(cp) ||
        Character.getType(cp) == Character.NON_SPACING_MARK.toInt()

    private fun isJoinerAdjacent(text: String, start: Int, end: Int): Boolean {
        if (start > 0) {
            val prev = text[start - 1]
            if (prev == '@' || prev == '/') return true
            if ((prev == '.' || prev == '_') && start >= 2 && text[start - 2].isLetterOrDigit()) return true
        }
        if (end < text.length) {
            val next = text[end]
            if ((next == '@' || next == '/' || next == '.' || next == '_') &&
                end + 1 < text.length && text[end + 1].isLetterOrDigit()) return true
        }
        return false
    }

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        val prev = IntArray(b.length + 1) { it }
        val curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            val ca = a[i - 1]
            for (j in 1..b.length) {
                val cost = if (ca == b[j - 1]) 0 else 1
                curr[j] = minOf(prev[j] + 1, curr[j - 1] + 1, prev[j - 1] + cost)
            }
            System.arraycopy(curr, 0, prev, 0, prev.size)
        }
        return prev[b.length]
    }

    private fun match(i: Int, words: List<Word>, text: String,
                      glued: Map<String, Spelling>, gluedFold: Map<String, Spelling>,
                      phrases: Map<List<String>, Spelling>, phrasesFold: Map<List<String>, Spelling>): Match? {
        for (count in minOf(maxWindow, words.size - i) downTo 1) {
            if (!joinable(i, count, words, text)) continue
            val window = words.subList(i, i + count)
            val keys = window.map { it.key }
            val foldKeys = window.map { it.foldKey }
            val apostrophe = window.any { it.apostrophe }
            val last = window.last()
            val possessive = last.possessive
            val stemKeys = last.stemKey?.let { keys.dropLast(1) + it }
            val stemApostrophe = window.dropLast(1).any { it.apostrophe } || last.stemApostrophe
            // A term that spells its own boundaries matches them exactly, even one-letter words.
            if (count > 1) {
                phrases[keys]?.takeIf { accepts(it, apostrophe, false) }?.let { return Match(count, it.text, null) }
                if (stemKeys != null && possessive != null) phrases[stemKeys]
                    ?.takeIf { accepts(it, stemApostrophe, false) }?.let { return Match(count, it.text, possessive) }
            }
            // A glued match never spans a one-letter word: ordinary speech would match by accident.
            if (count > 1 && keys.any { length(it) < 2 }) continue
            glued[keys.joinToString("")]
                ?.takeIf { accepts(it, apostrophe, count > 1) }?.let { return Match(count, it.text, null) }
            if (stemKeys != null && possessive != null) glued[stemKeys.joinToString("")]
                ?.takeIf { accepts(it, stemApostrophe, count > 1) }?.let { return Match(count, it.text, possessive) }
            // Accent-folded fallback for longer terms with diacritics.
            if (foldKeys.sumOf { length(it) } >= 4) {
                if (count > 1) {
                    phrasesFold[foldKeys]?.takeIf { accepts(it, apostrophe, false) }
                        ?.let { return Match(count, it.text, null) }
                }
                gluedFold[foldKeys.joinToString("")]
                    ?.takeIf { accepts(it, apostrophe, count > 1) }
                    ?.let { return Match(count, it.text, null) }
            }
        }
        return null
    }

    // "she'll" never matches "Shell"; a possessive goes through its stem, whose apostrophe is
    // tracked separately. Gluing ordinary words together is only safe for a compound term.
    private fun accepts(s: Spelling, apostrophe: Boolean, needsCompound: Boolean) =
        (!apostrophe || s.apostrophe) && (!needsCompound || s.compound)

    private fun joinable(i: Int, count: Int, words: List<Word>, text: String) = (i + 1 until i + count).all { n ->
        val gap = text.substring(words[n - 1].end, words[n].start)
        gap == "-" || gap.all { it == ' ' || it == '\t' }
    }

    private fun words(text: String): List<Word> {
        val words = ArrayList<Word>()
        val it = BreakIterator.getCharacterInstance().apply { setText(text) }
        var wordStart = -1
        var start = it.first()
        var end = it.next()
        while (end != BreakIterator.DONE) {
            val g = text.substring(start, end)
            if (letter(g) || number(g) || apostrophe(g)) { if (wordStart < 0) wordStart = start }
            else if (wordStart >= 0) { addWord(text, wordStart, start, words); wordStart = -1 }
            start = end
            end = it.next()
        }
        if (wordStart >= 0) addWord(text, wordStart, text.length, words)
        return words
    }

    private fun addWord(text: String, from: Int, to: Int, words: MutableList<Word>) {
        var s = from
        var e = to
        while (s < e && text[s].toString() in quotes) s++
        while (s < e && text[e - 1].toString() in quotes) e--
        if (s >= e) return
        val word = text.substring(s, e)
        val key = normalize(word)
        if (key.isEmpty()) return
        val suffix = listOf("'s", "’s").firstOrNull(word::endsWith)
        val stem = suffix?.let { word.dropLast(it.length) }
        val stemKey = stem?.let(::normalize)?.takeIf(String::isNotEmpty)
        words += Word(s, e, key, foldKey(word), word.any { apostrophe(it.toString()) }, suffix.takeIf { stemKey != null }, stemKey,
            stemKey != null && stem.any { apostrophe(it.toString()) })
    }

    /** Splits a term on its own spaces and hyphens, so "iPhone 7", "Plan B" and "X-ray" match
     * one-letter words exactly where the term puts them. */
    private fun termWordKeys(term: String): List<String> {
        val parts = mutableListOf(StringBuilder())
        for (g in graphemes(term)) if (space(g) || g == "-") parts += StringBuilder() else parts.last().append(g)
        return parts.map { normalize(it.toString()) }.filter(String::isNotEmpty)
    }

    /** Said as one word: a space, a hyphen, a digit, or a capital after a lowercase letter
     * ("OpenCode", "iPhone 17"). */
    private fun compound(term: String): Boolean {
        var previous: String? = null
        for (g in graphemes(term)) {
            if (space(g) || g == "-" || number(g)) return true
            if (previous != null && lowercase(previous) && uppercase(g)) return true
            previous = g
        }
        return false
    }

    // Swift compares strings by canonical equivalence, so keys are NFC.
    private fun normalize(text: String) = Normalizer.normalize(
        graphemes(text.lowercase(Locale.ROOT)).filter { letter(it) || number(it) }.joinToString(""), Normalizer.Form.NFC)

    private val marks = Regex("\\p{Mn}+")
    private fun foldKey(text: String) = Normalizer.normalize(
        Normalizer.normalize(normalize(text), Normalizer.Form.NFD).replace(marks, ""), Normalizer.Form.NFC)

    /** Short Spanish words where an accent change alone is a different everyday word, not a spelling fix. */
    internal val AMBIGUOUS_ACCENTS = setOf("esta", "este", "ese", "el", "tu", "mi", "si", "se", "mas", "de", "te",
        "me", "le", "que", "como", "cuando", "donde")

    private fun length(s: String) = graphemes(s).size

    private fun graphemes(s: String): List<String> {
        val it = BreakIterator.getCharacterInstance().apply { setText(s) }
        val out = ArrayList<String>()
        var start = it.first()
        var end = it.next()
        while (end != BreakIterator.DONE) { out += s.substring(start, end); start = end; end = it.next() }
        return out
    }

    private fun letter(g: String) = Character.isAlphabetic(g.codePointAt(0))
    private fun number(g: String) = Character.getType(g.codePointAt(0)).toByte().let {
        it == Character.DECIMAL_DIGIT_NUMBER || it == Character.LETTER_NUMBER || it == Character.OTHER_NUMBER
    }
    private fun space(g: String) = g[0].isWhitespace()
    private fun apostrophe(g: String) = g == "'" || g == "’"
    private fun lowercase(g: String) = g.lowercase(Locale.ROOT) == g && g.uppercase(Locale.ROOT) != g
    private fun uppercase(g: String) = g.uppercase(Locale.ROOT) == g && g.lowercase(Locale.ROOT) != g
}
