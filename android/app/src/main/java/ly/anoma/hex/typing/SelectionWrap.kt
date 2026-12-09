package ly.anoma.hex.typing

/** Wraps selected text with paired punctuation (`¿?`, `¡!`, `""`/`“”`, `«»`, `()`) when either the
 * opening or closing symbol is typed. Re-triggering on an already-wrapped single span unwraps it. */
internal object SelectionWrap {
    const val MAX_LENGTH = 500

    private data class PairSpec(val open: Char, val close: Char, val spanishPair: Boolean)

    /** Returns the wrapped (or unwrapped) replacement for [selected] when [trigger] is typed,
     * or `null` when [trigger] should fall back to normal character insertion. */
    fun wrap(
        selected: String,
        trigger: Char,
        language: String?,
        smartQuotes: Boolean = false,
        accentSpanish: Boolean = true,
    ): String? {
        if (selected.isBlank() || selected.length > MAX_LENGTH) return null
        val spec = pairFor(trigger, language, smartQuotes) ?: return null

        val lead = selected.takeWhile { it.isWhitespace() }
        val trail = selected.takeLastWhile { it.isWhitespace() }
        val core = selected.substring(lead.length, selected.length - trail.length)
        if (core.isEmpty()) return null
        if (spec.spanishPair && ('\n' in core || core.none { it.isLetter() })) return null

        if (isSingleWrappedSpan(core, spec.open, spec.close)) {
            return lead + core.substring(1, core.length - 1) + trail
        }

        var inner = core
        if (spec.spanishPair) {
            if (inner.startsWith(spec.open) && !inner.endsWith(spec.close)) {
                inner = inner.substring(1).trimStart()
            } else if (!inner.startsWith(spec.open) && inner.endsWith(spec.close)) {
                inner = inner.dropLast(1).trimEnd()
            }
            if (inner.none { it.isLetter() }) return null
            if (accentSpanish && language == "es") {
                inner = SpanishQuestionMarks.accentInterrogative(inner, spec.close)
            }
        }
        return "$lead${spec.open}$inner${spec.close}$trail"
    }

    private fun pairFor(trigger: Char, language: String?, smartQuotes: Boolean): PairSpec? = when (trigger) {
        '¿' -> PairSpec('¿', '?', spanishPair = true)
        '?' -> if (language == "es") PairSpec('¿', '?', spanishPair = true) else null
        '¡' -> PairSpec('¡', '!', spanishPair = true)
        '!' -> if (language == "es") PairSpec('¡', '!', spanishPair = true) else null
        '"' -> if (smartQuotes) PairSpec(SmartQuotes.OPENING_DOUBLE, SmartQuotes.CLOSING_DOUBLE, spanishPair = false)
        else PairSpec('"', '"', spanishPair = false)
        SmartQuotes.OPENING_DOUBLE, SmartQuotes.CLOSING_DOUBLE ->
            PairSpec(SmartQuotes.OPENING_DOUBLE, SmartQuotes.CLOSING_DOUBLE, spanishPair = false)
        '«', '»' -> PairSpec('«', '»', spanishPair = false)
        '(', ')' -> PairSpec('(', ')', spanishPair = false)
        else -> null
    }

    private fun isSingleWrappedSpan(core: String, open: Char, close: Char): Boolean {
        if (core.length < 2 || core.first() != open || core.last() != close) return false
        if (open == close) {
            for (i in 1 until core.length - 1) {
                if (core[i] == open) return false
            }
            return true
        }
        var depth = 0
        for (i in core.indices) {
            when (core[i]) {
                open -> depth++
                close -> {
                    depth--
                    if (depth == 0) return i == core.lastIndex
                    if (depth < 0) return false
                }
            }
        }
        return false
    }
}
