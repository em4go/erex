package ly.anoma.hex.typing

import java.util.Locale

/**
 * Repairs the word before the one just finished (t-1) once the next word (t) shows it was
 * misread. This is Android's port of iOS `RetroactiveWordRepair`: the taps of t-1 are kept as
 * up to six spatial runner-up words, then weighed with the word before and the word after at
 * t. It never writes a word the taps did not offer, never touches your own words or a name,
 * and never edits a field that must keep what was typed.
 *
 * The decision is a pure function of [Snapshot] and [Policy], so the shared keyboard core can
 * answer it later without changing the host. The state kept here is only undo suppression and
 * the field epoch, exactly as the Swift type keeps its `State`.
 */
internal class RetroactiveRepair {
    enum class Kind { Substitution, Transposition, Omission, Accent }

    data class Candidate(val word: String, val deltaTouch: Double, val kind: Kind)

    /** What t-1 left when it ended with a space. [before] is the text before it, without the space;
     * [after] is the text after the cursor then, so an app that changed it can stop the repair. */
    data class Snapshot(
        val text: String,
        val typed: String,
        val before: String,
        val previous: String?,
        val startsSentence: Boolean,
        val after: String?,
        val at: Long,
        val field: Long,
        val candidates: List<Candidate>,
        val language: String,
    )

    /** What a committed swipe left: the word it typed and the strip's other readings. */
    data class SwipeSnapshot(
        val word: String,
        val alternatives: List<String>,
        val before: String,
        val previous: String?,
        val after: String?,
        val at: Long,
        val field: Long,
        val language: String,
    )

    /** What only the host knows when t ends. */
    data class Policy(
        val allowed: Boolean,
        val selection: Boolean,
        val after: String?,
        val field: Long,
        val now: Long,
        /** A pair the user has turned down twice before, as iOS's rejected pairs. */
        val blocked: (language: String, wrong: String, right: String) -> Boolean = { _, _, _ -> false },
        /** The word a swipe just typed, for the next word to repair. */
        val swipe: SwipeSnapshot? = null,
    )

    data class Revision(val from: String, val to: String)

    private data class Blend(val total: Double, val left: Double, val right: Double, val neural: Boolean)

    private data class Suppressed(val language: String, val wrong: String, val right: String)

    private companion object {
        const val MAX_AGE_MS = 5_000L
        const val MAX_SUPPRESSED = 16
        const val MAX_CANDIDATES = 6
        const val NEURAL_WEIGHT = 0.65
        const val OOV_COST = 22.0
        const val ACCENT_COST = 1.5
        const val MAX_ACCENTS = 12
        /** Base letters and the marks the typing models may have for them; a mark the model lacks is skipped. */
        val ACCENTS = mapOf(
            'a' to "áàâäãå", 'e' to "éèêë", 'i' to "íìîï", 'o' to "óòôöõ", 'u' to "úùûü",
            'n' to "ñ", 'c' to "ç", 'y' to "ýÿ", 's' to "ś", 'z' to "źż", 'l' to "ł",
        )
        // Spanish question-embedding verbs before "por que" (keep as two words for indirect questions).
        val SPANISH_QUESTION_VERBS = setOf(
            "se", "sé", "saber", "sabes", "sabe", "sabemos", "saben",
            "di", "dime", "decime", "decir", "pregunta", "pregunto", "preguntar", "preguntó", "pregunté",
            "explica", "explico", "explicar", "explicó", "entiende", "entiendo", "entender",
            "imagina", "imagino", "imaginar", "averigua", "averiguar", "ver", "mira",
        )
        // Discourse/conjunction starters before an unpunctuated question ("y por que...", "pero por que...").
        val SPANISH_POR_QUE_STARTERS = setOf(
            "y", "o", "pero", "pues", "entonces", "oye", "hola", "bueno", "vale",
        )
    }

    private val suppressed = ArrayDeque<Suppressed>()
    private var epoch = 0L

    val fieldEpoch: Long get() = epoch

    /** Whether [policy] is still the fresh, allowed context for [snapshot]. */
    fun allows(snapshot: Snapshot, policy: Policy): Boolean =
        policy.allowed && !policy.selection && policy.field == snapshot.field &&
            (policy.after ?: "") == (snapshot.after ?: "") &&
            (policy.now - snapshot.at) in 0..MAX_AGE_MS

    /** A new field: nothing from the old one may be repaired. Its suppressed pairs stay, as iOS's do. */
    fun resetForField() {
        epoch++
    }

    /** The keyboard's language changed: its pairs are no longer this language's. */
    fun resetForLanguage() {
        epoch++
        suppressed.clear()
    }

    fun undone(language: String, wrong: String, right: String) {
        val pair = Suppressed(language, wrong.lowercase(Locale.ROOT), right.lowercase(Locale.ROOT))
        suppressed.removeAll { it == pair }
        suppressed.addLast(pair)
        while (suppressed.size > MAX_SUPPRESSED) suppressed.removeFirst()
    }

    private fun isSuppressed(language: String, wrong: String, right: String? = null): Boolean {
        val w = wrong.lowercase(Locale.ROOT)
        return suppressed.any {
            it.language == language && it.wrong == w && (right == null || it.right == right.lowercase(Locale.ROOT))
        }
    }

    /**
     * The snapshot of [typed] when it ends with a space. Nothing is kept for a word with taps or
     * letters the models cannot read back, or with no spatial runner-up at all.
     */
    fun snapshot(
        typed: String,
        taps: List<SpatialDecoder.Tap>?,
        decoder: SpatialDecoder,
        before: String,
        previous: String?,
        startsSentence: Boolean,
        after: String?,
        at: Long,
        suggestSwearWords: Boolean,
    ): Snapshot? {
        if (taps == null || taps.size != typed.length || typed.length !in 2..24) return null
        if (typed.any { !it.isLetter() && it != '\'' && it != '\u2019' }) return null
        val lower = typed.lowercase(Locale.ROOT)
        if ('\'' in lower || '\u2019' in lower) return null
        val model = decoder.model
        if (lower.any { model.code(it) == 0 }) return null
        val candidates = candidates(lower, taps, decoder, suggestSwearWords, model.context(previous.orEmpty()))
        if (candidates.isEmpty()) return null
        return Snapshot(typed, typed, before, previous, startsSentence, after, at, epoch, candidates, model.language)
    }

    /**
     * The word t-1 should read as, or null. Mirrors `chooseCandidate` in iOS: it only takes a
     * runner-up whose taps are close, whose left pair does not get worse, and whose right pair
     * gets clearly better with t. The neural model, when the language has one, reads the whole
     * sentence and is blended with the word pairs at [NEURAL_WEIGHT].
     */
    fun revise(
        snapshot: Snapshot,
        next: String,
        policy: Policy,
        decoder: SpatialDecoder,
        neural: NeuralLanguageModel?,
        suggestSwearWords: Boolean,
    ): Revision? {
        if (!policy.allowed || policy.selection) return null
        if (policy.field != snapshot.field) return null
        if ((policy.after ?: "") != (snapshot.after ?: "")) return null
        val elapsed = policy.now - snapshot.at
        if (elapsed < 0 || elapsed > MAX_AGE_MS) return null
        if (snapshot.candidates.isEmpty()) return null
        if (!safeLeft(snapshot.before)) return null
        if (!plainWord(snapshot.text, snapshot.startsSentence)) return null

        val nextLower = next.lowercase(Locale.ROOT).substringBefore(' ')
        if (nextLower.isEmpty() || nextLower.any { !it.isLetter() && it != '\'' && it != '\u2019' }) return null
        val model = decoder.model
        val lit = snapshot.text.lowercase(Locale.ROOT)
        if (isSuppressed(snapshot.language, lit)) return null

        val previous = snapshot.previous
        val previousIndex = previous?.let(model::index) ?: -1
        val litIndex = model.index(lit)
        val nextIndex = model.index(nextLower)
        val hasLeftLit = previous != null && model.hasPair(previous, lit)
        val hasRightLit = model.hasPair(lit, nextLower)
        val clLit = pairCost(model, lit, litIndex, previousIndex)
        val crLit = pairCost(model, nextLower, nextIndex, litIndex)
        val personal = decoder.personalLanguage
        val (beforePrevious, _) = TypingWord.previousTwoWords(snapshot.before)
        val litBonus = personal?.personalBonus(snapshot.language, lit, previous, beforePrevious) ?: 0.0

        var best: Candidate? = null
        var bestScore = Double.NEGATIVE_INFINITY
        val filtered = ArrayList<Pair<Candidate, Int>>(snapshot.candidates.size)
        for (candidate in snapshot.candidates) {
            val wordIndex = model.index(candidate.word)
            if (wordIndex < 0) continue
            if (model.neverSuggest.blocks(wordIndex, suggestSwearWords, model.neverSuggest.restrictedContext(previousIndex))) continue
            if (nextIndex >= 0 && model.neverSuggest.blocksFollowing(nextIndex, suggestSwearWords, wordIndex)) continue
            filtered.add(candidate to wordIndex)
        }
        val neuralScores = if (filtered.isNotEmpty() && neural != null && neural.language == snapshot.language) {
            val words = ArrayList<String>(filtered.size + 1)
            words.add(lit)
            for ((cand, _) in filtered) words.add(cand.word)
            neural.scoreReplacements(NeuralContext.words(snapshot.before), words, nextLower)
        } else null
        val nWords = filtered.size + 1

        for ((idx, entry) in filtered.withIndex()) {
            val (candidate, wordIndex) = entry
            val word = candidate.word
            val hasRightPair = model.hasPair(word, nextLower)
            val clCand = pairCost(model, word, wordIndex, previousIndex)
            val crCand = pairCost(model, nextLower, nextIndex, wordIndex)
            val candBonus = personal?.personalBonus(snapshot.language, word, previous, beforePrevious) ?: 0.0
            val leftGain = clLit - clCand + (candBonus - litBonus)
            val rightGain = crLit - crCand
            val blended = blendScores(leftGain + rightGain, leftGain, rightGain, neuralScores, nWords, idx + 1)
            // The pair model must know the pair; the neural model may answer for it instead.
            if (!hasRightPair && !blended.neural) continue
            if (previous != null && hasLeftLit && !model.hasPair(previous, word) && !blended.neural) continue
            // An accent is a tiny edit the taps cannot show; the left context may be the
            // whole evidence ("yo sabia" -> "sabía"), where a spelling runner-up needs the right word.
            val strongRight = if (candidate.kind == Kind.Accent)
                blended.right >= 1.0 || blended.left >= 3.0
            else blended.right >= 1.5 || (!hasRightLit && blended.right >= 1.0 && blended.total >= 5.5)
            if (!strongRight || blended.left < -0.25) continue

            val net = decoder.languageWeight * blended.total - candidate.deltaTouch
            val passes = when (candidate.kind) {
                Kind.Substitution -> blended.total >= 4.5 && net >= 5.5
                Kind.Transposition -> blended.total >= 4.2 && net >= 2.75 &&
                    (!hasRightLit || previous != null || blended.right >= 1.9)
                Kind.Omission -> blended.total >= 9.0 && net >= 6.5
                Kind.Accent -> blended.total >= 4.5 && net >= 5.5
            }
            if (passes && net > bestScore) {
                best = candidate
                bestScore = net
            }
        }
        val chosen = best ?: return null
        val cased = matchCase(snapshot.text, chosen.word)
        if (cased == snapshot.text) return null
        if (isSuppressed(snapshot.language, lit, cased)) return null
        if (policy.blocked(snapshot.language, snapshot.text, cased)) return null
        return Revision(snapshot.text, cased)
    }

    /**
     * The word a swipe should have been, once the next word shows it. Like [revise] but the
     * alternatives are the strip's own readings, so there is no spatial delta to weigh: only
     * the words before and after (and the neural model) decide.
     */
    fun reviseSwipe(
        snapshot: SwipeSnapshot,
        next: String,
        policy: Policy,
        decoder: SpatialDecoder,
        neural: NeuralLanguageModel?,
        suggestSwearWords: Boolean,
    ): Revision? {
        if (!policy.allowed || policy.selection) return null
        if (policy.field != snapshot.field) return null
        if ((policy.after ?: "") != (snapshot.after ?: "")) return null
        val elapsed = policy.now - snapshot.at
        if (elapsed < 0 || elapsed > MAX_AGE_MS) return null
        if (snapshot.word.isEmpty() || ' ' in snapshot.word) return null
        if (!plainWord(snapshot.word, TypingWord.startsSentence(snapshot.before))) return null
        if (!safeLeft(snapshot.before)) return null

        val nextLower = next.lowercase(Locale.ROOT).substringBefore(' ')
        if (nextLower.isEmpty() || nextLower.any { !it.isLetter() && it != '\'' && it != '\u2019' }) return null
        val model = decoder.model
        val lit = snapshot.word.lowercase(Locale.ROOT)
        if (isSuppressed(snapshot.language, lit)) return null

        val previous = snapshot.previous
        val previousIndex = previous?.let(model::index) ?: -1
        val litIndex = model.index(lit)
        val nextIndex = model.index(nextLower)
        val (beforePrevious, _) = TypingWord.previousTwoWords(snapshot.before)
        val hasLeftLit = previous != null && model.hasPair(previous, lit)
        val hasRightLit = model.hasPair(lit, nextLower)
        val clLit = pairCost(model, lit, litIndex, previousIndex)
        val crLit = pairCost(model, nextLower, nextIndex, litIndex)
        val personal = decoder.personalLanguage
        val litBonus = personal?.personalBonus(snapshot.language, lit, previous, beforePrevious) ?: 0.0

        var best: String? = null
        var bestScore = Double.NEGATIVE_INFINITY
        val filtered = ArrayList<Triple<String, String, Int>>(snapshot.alternatives.size)
        for (reading in snapshot.alternatives) {
            if (reading.isEmpty() || ' ' in reading || reading.equals(snapshot.word, ignoreCase = true)) continue
            val word = reading.lowercase(Locale.ROOT)
            val wordIndex = model.index(word)
            if (wordIndex < 0) continue
            if (model.neverSuggest.blocks(wordIndex, suggestSwearWords, model.neverSuggest.restrictedContext(previousIndex))) continue
            if (nextIndex >= 0 && model.neverSuggest.blocksFollowing(nextIndex, suggestSwearWords, wordIndex)) continue
            filtered.add(Triple(reading, word, wordIndex))
        }
        if (model.language == "es") {
            val grammar = SpanishGrammar.revisePrevious(snapshot.word, previous, beforePrevious, nextLower,
                TypingWord.startsSentence(snapshot.before), model)
            if (grammar != null && !grammar.equals(snapshot.word, ignoreCase = true)) {
                val reading = filtered.firstOrNull { it.first.equals(grammar, ignoreCase = true) }?.first
                if (reading != null) {
                    val cased = matchCase(snapshot.word, reading)
                    if (!cased.equals(snapshot.word, ignoreCase = true) &&
                        !isSuppressed(snapshot.language, lit, cased) &&
                        !policy.blocked(snapshot.language, snapshot.word, cased)) {
                        return Revision(snapshot.word, cased)
                    }
                }
            }
        }
        val neuralScores = if (filtered.isNotEmpty() && neural != null && neural.language == snapshot.language) {
            val words = ArrayList<String>(filtered.size + 1)
            words.add(lit)
            for ((_, word, _) in filtered) words.add(word)
            neural.scoreReplacements(NeuralContext.words(snapshot.before), words, nextLower)
        } else null
        val nWords = filtered.size + 1

        for ((idx, entry) in filtered.withIndex()) {
            val (reading, word, wordIndex) = entry
            val hasRightPair = model.hasPair(word, nextLower)
            val candBonus = personal?.personalBonus(snapshot.language, word, previous, beforePrevious) ?: 0.0
            val leftGain = clLit - pairCost(model, word, wordIndex, previousIndex) + (candBonus - litBonus)
            val rightGain = crLit - pairCost(model, nextLower, nextIndex, wordIndex)
            val blended = blendScores(leftGain + rightGain, leftGain, rightGain, neuralScores, nWords, idx + 1)
            if (!hasRightPair && !blended.neural) continue
            if (previous != null && hasLeftLit && !model.hasPair(previous, word) && !blended.neural) continue
            // The Spanish pair model alone over-corrected correct swipes on the held-out replay; require
            // a much clearer win when no neural sentence model supports a Spanish replacement. With the
            // neural model (and for the other layouts that passed their existing checks) keep the old
            // calibrated thresholds.
            val strictSpanish = model.language == "es" && !blended.neural
            val strongRight = if (strictSpanish) {
                blended.right >= 5.0
            } else {
                blended.right >= 1.5 || (!hasRightLit && blended.right >= 1.0 && blended.total >= 5.5)
            }
            val minLeft = if (strictSpanish) 0.0 else -0.25
            if (!strongRight || blended.left < minLeft) continue

            val net = decoder.languageWeight * blended.total
            val minTotal = if (strictSpanish) 8.0 else 4.5
            val minNet = if (strictSpanish) 8.0 else 5.5
            if (blended.total >= minTotal && net >= minNet && net > bestScore) {
                best = reading
                bestScore = net
            }
        }
        val chosen = best ?: return null
        val cased = matchCase(snapshot.word, chosen)
        if (cased.equals(snapshot.word, ignoreCase = true)) return null
        if (isSuppressed(snapshot.language, lit, cased)) return null
        if (policy.blocked(snapshot.language, snapshot.word, cased)) return null
        return Revision(snapshot.word, cased)
    }

    /**
     * Retroactively joins two Spanish words split by an accidental space (e.g. `tam bien -> también`,
     * `en tonces -> entonces`, `aun que -> aunque`, `por que -> porque` outside questions).
     * Never joins valid common bigrams or words the user previously undid.
     */
    fun reviseJoin(
        model: TypingModel,
        previous: String,
        current: String,
        beforePrevious: String? = null,
        inQuestion: Boolean = false,
        suggestSwearWords: Boolean = false,
    ): String? {
        if (model.language != "es") return null
        if (previous.length < 2 || current.length < 2) return null
        if (previous.any { !it.isLetter() } || current.any { !it.isLetter() }) return null
        val p = previous.lowercase(Locale.ROOT)
        val c = current.lowercase(Locale.ROOT)
        if (p in spanishShorthand || c in spanishShorthand) return null
        if (isSuppressed("es", "$p $c")) return null

        // Special case: "por que" -> "porque" only mid-sentence outside direct/indirect/unopened questions.
        if (p == "por" && c == "que") {
            val prevLower = beforePrevious?.lowercase(Locale.ROOT)
            val keepSplit = prevLower == null || inQuestion ||
                prevLower in SPANISH_QUESTION_VERBS || prevLower in SPANISH_POR_QUE_STARTERS
            return if (keepSplit) null else "porque"
        }

        val combined = p + c
        val resolved = if (combined == "aunque") "aunque"
        else spanishFixes[combined] ?: SpanishEnclitics.fix(combined, model) ?: combined

        val idx = model.index(resolved)
        if (idx < 0 || model.frequencyCost(idx) > 88) return null
        if (model.neverSuggest.blocks(idx, suggestSwearWords, -1)) return null

        // Explicit safe split-typo exceptions (e.g. "aun que").
        if (combined == "aunque") return resolved

        // Require that at least one half is not a common standalone word and the bigram isn't valid.
        if (model.hasPair(p, c)) return null
        val pIdx = model.index(p)
        val cIdx = model.index(c)
        val bothCommon = pIdx >= 0 && cIdx >= 0 &&
            model.frequencyCost(pIdx) <= 72 && model.frequencyCost(cIdx) <= 72
        if (bothCommon) return null

        return resolved
    }

    private fun pairCost(model: TypingModel, word: String, index: Int, previousIndex: Int): Double =
        if (index >= 0) model.languageCost(previousIndex, index) else (model.validCost(word) ?: OOV_COST)

    private fun blendScores(
        totalHextm: Double,
        leftHextm: Double,
        rightHextm: Double,
        scores: FloatArray?,
        nWords: Int,
        candPos: Int,
    ): Blend {
        if (scores == null || scores.size < nWords * 2) {
            return Blend(totalHextm, leftHextm, rightHextm, neural = false)
        }
        val litLeft = scores[0]
        val candLeft = scores[candPos]
        val litRight = scores[nWords]
        val candRight = scores[nWords + candPos]
        if (!litLeft.isFinite() || !candLeft.isFinite() || !litRight.isFinite() || !candRight.isFinite()) {
            return Blend(totalHextm, leftHextm, rightHextm, neural = false)
        }
        val leftGain = (candLeft - litLeft).toDouble()
        val rightGain = (candRight - litRight).toDouble()
        val w = NEURAL_WEIGHT
        return Blend(
            total = w * (leftGain + rightGain) + (1.0 - w) * totalHextm,
            left = w * leftGain + (1.0 - w) * leftHextm,
            right = w * rightGain + (1.0 - w) * rightHextm,
            neural = true,
        )
    }

    /** Where a span may start: after a space, a line break or an opening mark, never inside a
     * handle, path, URL or code run, and never over an inline attachment. */
    private fun safeLeft(before: String): Boolean {
        val previous = before.lastOrNull()
        if (previous != null && previous !in " \n\t([{\"'\u201C\u2018¿¡") return false
        if (before.takeLast(4).contains('\uFFFC')) return false
        if (before.count { it == '`' } % 2 != 0) return false
        return true
    }

    private fun plainWord(text: String, startsSentence: Boolean): Boolean {
        if (text.length !in 2..24) return false
        if (text.drop(1).any { it.isUpperCase() }) return false
        if (text == text.uppercase(Locale.ROOT) && text != text.lowercase(Locale.ROOT)) return false
        if (text.first().isUpperCase() && !startsSentence && text.length > 1 &&
            text != "I" && !text.startsWith("I'") && !text.startsWith("I\u2019")) return false
        return true
    }

    private fun matchCase(typed: String, target: String): String = when {
        typed.isEmpty() -> target
        typed == typed.uppercase(Locale.ROOT) && typed != typed.lowercase(Locale.ROOT) -> target.uppercase(Locale.ROOT)
        typed.first().isUpperCase() -> target.replaceFirstChar { it.uppercaseChar() }
        else -> target
    }

    /**
     * Up to [MAX_CANDIDATES] words that t-1's own taps could have meant, by the same three
     * families iOS keeps: a letter on a key border (a substitution), an adjacent transposition,
     * and one omitted letter in a longer word. The costs are deltas against the literal, so a
     * dead-centre tap never moves.
     */
    private fun candidates(
        typed: String,
        taps: List<SpatialDecoder.Tap>,
        decoder: SpatialDecoder,
        suggestSwearWords: Boolean,
        previous: Int,
    ): List<Candidate> {
        val model = decoder.model
        val n = typed.length
        val literalCodes = IntArray(n) { model.code(typed[it]) }
        if (literalCodes.any { it == 0 }) return emptyList()
        var literalSpatial = 0.0
        for (i in 0 until n) {
            val cost = taps[i].cost[literalCodes[i]]
            if (!cost.isFinite()) return emptyList()
            literalSpatial += cost
        }
        val literalIndex = model.index(typed)
        val apostrophe = model.apostrophe
        val found = HashMap<Int, Pair<Double, Kind>>()

        fun keep(word: Int, delta: Double, kind: Kind) {
            if (!delta.isFinite() || word == literalIndex || model.length(word) == 0) return
            val spelling = model.text(word)
            if (model.neverSuggest.blocks(spelling.lowercase(Locale.ROOT), suggestSwearWords, previous)) return
            val old = found[word]
            if (old == null || delta < old.first) found[word] = delta to kind
        }

        val choices = Array(n) { i ->
            (1..model.alphabet)
                .filter { it != apostrophe && taps[i].cost[it] <= 4.5 }
                .sortedBy { taps[i].cost[it] }
                .take(4)
        }

        fun substitute(depth: Int, lo: Int, hi: Int, spatial: Double) {
            if (spatial - literalSpatial > 3.6) return
            if (depth == n) {
                if (model.length(lo) == n) keep(lo, spatial - literalSpatial, Kind.Substitution)
                return
            }
            for (code in choices[depth]) {
                val packed = model.child(lo, hi, depth, code)
                if (packed == 0L) continue
                substitute(depth + 1, (packed ushr 32).toInt(), (packed and 0xffffffffL).toInt(),
                    spatial + taps[depth].cost[code])
            }
        }
        substitute(0, 0, model.size, 0.0)

        if (n >= 4) {
            for (swap in 0 until n - 1) {
                if (literalCodes[swap] == literalCodes[swap + 1]) continue
                var lo = 0
                var hi = model.size
                var spatial = 0.0
                var valid = true
                for (depth in 0 until n) {
                    val source = when (depth) {
                        swap -> swap + 1
                        swap + 1 -> swap
                        else -> depth
                    }
                    val code = literalCodes[source]
                    val packed = model.child(lo, hi, depth, code)
                    if (packed == 0L) { valid = false; break }
                    lo = (packed ushr 32).toInt()
                    hi = (packed and 0xffffffffL).toInt()
                    spatial += taps[source].cost[code]
                }
                if (valid && model.length(lo) == n) keep(lo, spatial - literalSpatial + 3.5, Kind.Transposition)
            }
        }

        if (n >= 5 && literalSpatial <= 4.0) {
            for (at in 1..n) {
                var lo = 0
                var hi = model.size
                var prefix = true
                for (depth in 0 until at) {
                    val packed = model.child(lo, hi, depth, literalCodes[depth])
                    if (packed == 0L) { prefix = false; break }
                    lo = (packed ushr 32).toInt()
                    hi = (packed and 0xffffffffL).toInt()
                }
                if (!prefix) continue
                for (extra in 1..model.alphabet) {
                    if (extra == apostrophe) continue
                    val withExtra = model.child(lo, hi, at, extra)
                    if (withExtra == 0L) continue
                    var lo2 = (withExtra ushr 32).toInt()
                    var hi2 = (withExtra and 0xffffffffL).toInt()
                    var suffix = true
                    for (depth in at until n) {
                        val packed = model.child(lo2, hi2, depth + 1, literalCodes[depth])
                        if (packed == 0L) { suffix = false; break }
                        lo2 = (packed ushr 32).toInt()
                        hi2 = (packed and 0xffffffffL).toInt()
                    }
                    if (suffix && model.length(lo2) == n + 1) keep(lo2, 6.5, Kind.Omission)
                }
            }
        }

        // An accent the taps cannot show: the same letters with one tilde or diaeresis,
        // when the model has that word. "sabia" -> "sabía", "mama" -> "mamá".
        var accents = 0
        for (at in typed.indices) {
            val accented = ACCENTS[typed[at]] ?: continue
            for (mark in accented) {
                if (model.code(mark) == 0) continue
                val variant = typed.replaceRange(at, at + 1, mark.toString())
                val index = model.index(variant)
                if (index >= 0) keep(index, ACCENT_COST, Kind.Accent)
                if (++accents >= MAX_ACCENTS) break
            }
            if (accents >= MAX_ACCENTS) break
        }

        return found.entries
            .sortedBy { it.value.first }
            .take(MAX_CANDIDATES)
            .map { Candidate(model.text(it.key), it.value.first, it.value.second) }
    }
}
