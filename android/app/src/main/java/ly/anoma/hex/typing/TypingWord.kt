package ly.anoma.hex.typing

import java.util.Locale

/** What a space or closing mark does to the text before the cursor: [original], which that text
 * ends with, becomes [replacement]; the space or mark goes in after it. [original] may hold the
 * word before too ("well se" ... "well see" -> "we'll see"). */
internal data class Correction(val original: String, val replacement: String,
                                /** The word before that was revised too: wrong to right, for undo. */
                                val revised: Pair<String, String>? = null)

/** One slot of the suggestion strip. [Kind.Typed] keeps what was typed as typed; [Kind.Fix] is what
 * space will put in its place (shown highlighted); [Kind.Word] a completion or another reading;
 * [Kind.Next] a word that may follow, offered after a space; [Kind.Emoji] the word's own emoji
 * (Labs › Keyboard › Emoji suggestions), kept in the last slot. */
internal data class Suggestion(val text: String, val kind: Kind) {
    enum class Kind { Typed, Fix, Word, Next, Emoji }

    companion object {
        /** The strip shows three slots. */
        const val SLOTS = 3
        /** [slots] with [emoji] appended, dropping the least likely word to make room. A null
         * [emoji] leaves [slots] exactly as they were. */
        fun withEmoji(slots: List<Suggestion>, emoji: String?): List<Suggestion> =
            if (emoji == null) slots else slots.take(SLOTS - 1) + Suggestion(emoji, Kind.Emoji)

        /** The strip's [SLOTS] slots in display order. With a [Kind.Typed] slot they show as given,
         * except that the emoji is padded into the last slot (so `[Typed]` plus an emoji leaves the
         * middle empty rather than putting it there). Without one, the likeliest word takes the
         * middle and the next the left, as Gboard and iPhone place them; the emoji keeps the last. */
        fun place(slots: List<Suggestion>): List<Suggestion?> {
            val shown = arrayOfNulls<Suggestion>(SLOTS)
            val emoji = slots.firstOrNull { it.kind == Kind.Emoji }
            val words = slots.filter { it.kind != Kind.Emoji }
            if (slots.any { it.kind == Kind.Typed }) {
                words.take(if (emoji == null) SLOTS else SLOTS - 1).forEachIndexed { i, slot -> shown[i] = slot }
            } else {
                shown[1] = words.getOrNull(0); shown[0] = words.getOrNull(1)
                shown[2] = words.getOrNull(2)
            }
            if (emoji != null) shown[2] = emoji
            return shown.toList()
        }
    }
}

/** The current word, and the one a space just finished while the next is typed. Both the keyboard
 * and replay feed the real tap at each letter. */
internal class TypingWord(val decoder: SpatialDecoder, val spatial: Boolean) {
    private val model = decoder.model
    var token = ""
        private set
    private var previous = -1
    private var literalOnly = false
    private val taps = ArrayList<SpatialDecoder.Tap>()
    // The same taps read on the drawn keys. Labs › Keyboard › Adaptive touch reads [taps] on your own centres once it
    // has them ([personalized]); these decide which of its corrections space may make, and every join.
    private val drawn = ArrayList<SpatialDecoder.Tap>()
    private var personalized = false
    // Where each of [drawn] landed, on [pointGrid] (the drawn keys), and how loosely it was read: Labs › Keyboard › Whole
    // word one key off reads them again moved by one key.
    private val points = ArrayList<KeyPoint>()
    private val loosening = ArrayList<Double>()
    private var pointGrid: KeyGrid? = null
    // How fast each of [taps] came (FastTaps.fast), while Labs › Keyboard › Looser fast taps is on.
    private val speeds = ArrayList<Double>()
    private var decision: SpatialDecoder.Decision? = null
    private var secDecisionFor: SpatialDecoder? = null
    private var secDecision: SpatialDecoder.Decision? = null
    private var secDecisionComputed = false
    private val secTaps = ArrayList<SpatialDecoder.Tap>()
    private var secTapsFor: SpatialDecoder? = null
    private var secTapsGrid: KeyGrid? = null

    private fun invalidateDecisions() {
        decision = null
        secDecisionFor = null
        secDecision = null
        secDecisionComputed = false
    }
    // The text before the word, the word before it (lowercase, null after punctuation) and
    // whether the word starts a sentence.
    private var before = ""
    private var previousText: String? = null
    private var beforePreviousText: String? = null
    private var sentenceStart = true
    /** The word a space finished, as it reads and as typed, with its taps and its space tap, while the
     * next word may still revise or join it; [anchor] is the text before the cursor right after its space. */
    private class Finished(val text: String, val typed: String, val taps: List<SpatialDecoder.Tap>?,
                           val space: SpatialDecoder.Tap?, val reach: Double, val anchor: String,
                           val repair: RetroactiveRepair.Snapshot?)
    private data class Revised(val word: String, val fromSnapshot: Boolean)
    private var pending: Finished? = null
    private var finished: Finished? = null
    var suggestSwearWords = false
        set(value) {
            if (value != field) { field = value; invalidateDecisions() }
        }
    /** Labs › Keyboard › Letters over the space bar as spaces (#3233): several bottom-row taps over the space bar in one
     * word, and one ending it, read as the spaces the thumb missed. */
    var letterSpaces = false
        set(value) {
            if (value != field) { field = value; invalidateDecisions() }
        }
    /** Labs › Keyboard › Whole word one key off (#3378): a spelling no dictionary knows is also read with all its taps
     * moved by one key ([ShiftedHand]). */
    var shiftedWords = false
        set(value) {
            if (value != field) { field = value; invalidateDecisions() }
        }
    /** Settings › Keyboard › Auto-capitalisation (iOS AutocorrectEngine.addsCapitals). Off, nothing adds a
     * capital you didn't type: "i" stays "i", "monday" "monday", German nouns as typed, the strip and its
     * predictions lowercase; your own words and shortcuts keep theirs. */
    var addsCapitals = true
    /** English's word list standing in for a dictation language with no layout or typing model of its own
     * (Nederlands, Polski, Русский): the keys' geometry and your personal dictionary still work,
     * but the model's completions, next words, autocorrection, tap correction and emoji keywords are English's
     * and stay off. */
    var standIn = false
    /** Labs › Keyboard › Adaptive touch while it is on: taps are read on your own key centres once it has them. */
    var adaptive: AdaptiveTouch? = null
    /** Labs › Keyboard › Looser fast taps while it is on: a fast tap is read with a wider spread. Null reads every tap
     * as always. */
    var fastTaps: FastTaps? = null
    /** Labs › Keyboard › Learn your phrases: local per-language unigram/bigram counts for personalized next-word
     * predictions and prefix completions. */
    var personalLanguage: PersonalLanguageModel? = null
    /** Labs › Keyboard › Smart Spanish predictions: offline neural LSTM for full-sentence predictions and context. */
    var neuralLanguage: NeuralLanguageModel? = null
    /** Labs › Keyboard › Fix the word before you: the session's repair state, or null when the lab is off. */
    var repairMemory: RetroactiveRepair? = null
    /** Labs › Keyboard › Bilingual English: secondary English decoder active alongside a non-English layout so
     * English words stay uncorrected and get English fixes/completions. */
    var secondary: SpatialDecoder? = null
        set(value) {
            if (value !== field) {
                field = value
                secDecisionFor = null
                secDecision = null
                secDecisionComputed = false
                secTaps.clear()
                secTapsFor = null
                secTapsGrid = null
            }
        }
    /** Labs › Keyboard › Bilingual English: the shared language confidence (owned by the engine, which lives
     * for the IME process; this word is recreated per field). */
    var bilingualConfidence: BilingualConfidence? = null
    /** Words the user long-pressed in the suggestion strip to never suggest again. */
    var userBlocked: (String) -> Boolean = { false }
    /** How fast the word's taps came on average (0…1), while Looser fast taps is on; 0 without taps. */
    val speed get() = if (speeds.isEmpty()) 0.0 else speeds.average()
    /** Labs › Keyboard › Hardware keyboard: the letters came from a physical keyboard, so there are no taps to read and
     * space corrects the spelling alone ([HardwareFixes]). */
    private var physical = false
    /** What [HardwareFixes] last read for [token], once per word: the strip and space ask again and again. */
    private var physicalFix: Pair<String, String?>? = null
    /** Starts a word after `before`. The word a space just finished stays revisable only when
     * `before` is still the text it left; an empty `before` keeps it for the next call. */
    fun reset(before: String = "") {
        token = ""; taps.clear(); drawn.clear(); points.clear(); loosening.clear(); speeds.clear(); personalized = false; invalidateDecisions(); literalOnly = false
        secTaps.clear()
        physical = false; physicalFix = null
        this.before = before
        val (prev2, prev1) = previousTwoWords(before)
        beforePreviousText = prev2
        previousText = prev1
        previous = model.context(previousText.orEmpty())
        sentenceStart = startsSentence(before)
        finished = null
        if (before.isEmpty()) return
        finished = pending?.takeIf { sameText(before, it.anchor) }
        pending = null
    }
    fun restored(text: String, before: String) { reset(before); explicit(text) } // No taps: space keeps the undone spelling.
    /** Up to three words for the strip between words (iOS #2125): at a sentence's start three common
     * first words, after a comma or other mid-sentence mark words that start a clause, after a word
     * the likeliest next words from the word pairs with the language's commonest words filling the
     * rest; nothing after a handle, path, number or a second space, or before a space is typed.
     * `before` is the text before the cursor; a bare word counts as one just finished. Capitalised
     * as shift would be, by default at a sentence's start. */
    fun predictions(before: String, capitalize: Boolean? = null): List<String> {
        if (standIn) return emptyList()
        val text = if (endsBareWord(before)) "$before " else before
        // After an exclusively English word, the next words are English (starters at a sentence break,
        // continuations mid-sentence, the learned English phrases): a Spanish strip after "the " is wrong.
        val sec = secondary
        val (predPrev2, predPrev1) = previousTwoWords(text)
        val englishPred = sec != null && predPrev1 != null && !primaryKnows(predPrev1) && knowsSecondary(predPrev1)
        val words = when {
            englishPred -> {
                val secModel = sec!!.model
                val secPrev = secModel.context(predPrev1.orEmpty())
                fun keepSec(w: String) = w.lowercase() != predPrev1 &&
                    !secModel.neverSuggest.blocks(w.lowercase(), suggestSwearWords, secPrev) && !userBlocked(w.lowercase())
                val sources = ArrayList<PredictionRanker.RankedSource>()
                if (startsSentence(text)) {
                    val learnedStarters = personalLanguage?.sentenceStarters("en", 6).orEmpty().filter(::keepSec)
                    val staticStarters = sentenceStarters["en"].orEmpty().filter(::keepSec)
                    sources.add(PredictionRanker.RankedSource(learnedStarters, 0.40))
                    sources.add(PredictionRanker.RankedSource(staticStarters, 0.40))
                }
                val learnedEn = personalLanguage?.nextScores("en", predPrev1, 6, predPrev2).orEmpty()
                    .filter { keepSec(it.first) }
                val nextEn = if (secPrev >= 0) secModel.nextWords(secPrev, suggestSwearWords, fill = false).filter(::keepSec) else emptyList()
                val nextScores = if (nextEn.isNotEmpty()) nextEn.map { -(secModel.cost(it, predPrev1) ?: 15.0) } else null
                sources.add(PredictionRanker.RankedSource(learnedEn.map { it.first }, 0.08, learnedEn.map { it.second }))
                sources.add(PredictionRanker.RankedSource(nextEn, 0.065, nextScores))
                sources.add(PredictionRanker.RankedSource(commonWords["en"].orEmpty().filter(::keepSec), 0.015))
                PredictionRanker.mix(sources, 3).map { secShown(it) }
            }
            startsSentence(text) -> {
                fun keep(w: String) = !model.neverSuggest.blocks(w.lowercase(), suggestSwearWords, -1) && !userBlocked(w.lowercase())
                val learnedStarters = personalLanguage?.sentenceStarters(model.language, 6).orEmpty().filter(::keep)
                val staticStarters = sentenceStarters[model.language].orEmpty().filter(::keep)
                PredictionRanker.mix(listOf(
                    PredictionRanker.RankedSource(learnedStarters, 0.65),
                    PredictionRanker.RankedSource(staticStarters, 0.35),
                ), 3)
            }
            !text.last().isWhitespace() -> return emptyList()
            text.dropLast(1).lastOrNull()?.let { it in midSentenceMarks } == true -> clauseStarters[model.language]
            else -> {
                val finished = currentToken(text.dropLast(1)) ?: return emptyList()
                val previous = lookup(finished.lowercase())
                val (prev2Raw, _) = previousTwoWords(text)
                val beforePrev = prev2Raw?.let { lookup(it.lowercase()) }
                val index = model.context(previous)
                fun keep(w: String) = w.lowercase() != previous &&
                    !model.neverSuggest.blocks(w.lowercase(), suggestSwearWords, index) && !userBlocked(w.lowercase())
                val learnedNext = personalLanguage?.nextScores(model.language, previous, 6, beforePrev).orEmpty()
                    .filter { keep(it.first) }
                val neural = neuralLanguage?.takeIf { it.language == model.language }
                val contextWords = if (neural != null) NeuralContext.words(text) else emptyList()
                val neuralNext = if (neural != null) neural.predict(contextWords, "", 6).filter(::keep) else emptyList()
                val neuralScores = if (neural != null && neuralNext.isNotEmpty()) {
                    neural.scoreWords(contextWords, neuralNext).map { it.toDouble() }
                        .takeIf { list -> list.size == neuralNext.size && list.all { it.isFinite() } }
                } else null
                val staticNext = if (index >= 0) model.nextWords(index, suggestSwearWords, fill = false).filter(::keep) else emptyList()
                val staticScores = if (staticNext.isNotEmpty()) {
                    staticNext.map { -(model.cost(it, previous) ?: 15.0) }
                } else null
                val common = commonWords[model.language].orEmpty().filter(::keep)
                PredictionRanker.mix(listOf(
                    PredictionRanker.RankedSource(learnedNext.map { it.first }, 0.40, learnedNext.map { it.second }),
                    PredictionRanker.RankedSource(neuralNext, 0.54, neuralScores),
                    PredictionRanker.RankedSource(staticNext, 0.05, staticScores),
                    PredictionRanker.RankedSource(common, 0.01),
                ), 3)
            }
        }.orEmpty()
        val upper = addsCapitals && (capitalize ?: startsSentence(text))
        val out = ArrayList<String>(3)
        for (w in words) {
            val shown = if (upper) w.replaceFirstChar { it.uppercase() } else if (addsCapitals) displayed(w) else w.lowercase()
            if (out.none { it.equals(shown, ignoreCase = true) }) out.add(shown)
            if (out.size == 3) break
        }
        return out
    }

    // A model word as the strip shows it: English "i" and its contractions with their capital, own
    // spellings ("ChatGPT", "iPhone"), and a name the books nearly always capitalise ("monday" -> "Monday").
    private fun displayed(word: String): String = modelCased(word, allowDeterminer = false) ?: word

    // An Italian or French elision typed without its apostrophe, joined back up ("laltro" ->
    // "l'altro", "dellanno" -> "dell'anno", "lheure" -> "l'heure"), or null. The longest elision the
    // language has whose remainder is a reasonably common word of its own of two letters or more
    // ("dellanno" gives "dell'anno", never "d'ellanno"); a spelling only the books have as typed is
    // read as an elision only when the word after it is much likelier than it. A word of the model's
    // own word list, and your own words, are no elision ("lago", "della"). The straight apostrophe is
    // the strip's spelling, as suggestOnly's contractions are: shown() and smartWord (KeyboardEngine)
    // make it ’ when Labs › Keyboard › Smart quotes is on. A suggestion only, like those: space never
    // applies it.
    private fun elided(word: String): String? {
        val elisions = ELISIONS[model.language] ?: return null
        if (model.index(word) >= 0 || (decoder.personal?.index(word) ?: -1) >= 0) return null
        // What the books charge for the spelling as typed, in nats, or null when they have no such word.
        val typed = model.validCost(word)
        for (cut in word.length - 2 downTo 1) {
            val prefix = word.substring(0, cut)
            if (prefix !in elisions) continue
            val rest = word.substring(cut)
            if (!elidesInto(model.language, rest)) continue
            if (truncated("$prefix'$rest")) continue
            val index = model.index(rest)
            if (index < 0 || model.frequencyCost(index) > ELISION_REST_COST) continue
            // "laltro" and "lanno" are the books' run-together spellings too, so a known spelling alone
            // can't rule the elision out: the word after it must be much likelier than it is
            // ("allodio" -> "all'odio" and "noh" -> "n'oh" are not that much likelier).
            if (typed != null && typed - model.unigramCost(index) < ELISION_MARGIN) continue
            // A listed slur or swear stays out of an elision too (your own words are yours to offer).
            if (model.neverSuggest.blocks(rest, suggestSwearWords, -1) && decoder.personal?.owns(rest) != true) continue
            return prefix + "'" + rest
        }
        return null
    }
    // Whether [word] is an Italian truncation written as an elision ("un'anno", "un'altro", "buon'anno"):
    // "un", "nessun" and "buon" take no apostrophe before a masculine word ("un anno"). An elided spelling
    // counts only where the model has it, and is dropped when the two words apart, as a stored pair, are
    // TRUNCATION_MARGIN nats cheaper than it: "un'altro" 13.6 against "un" + "altro" 8.4. A word of either
    // gender stays ("un'importante" 12.0 against 11.25, "un'ulteriore" 11.25 against 10.75), as do "un'ora",
    // "un'idea" and "nessun'altra", with no masculine pair. Your own words are yours.
    private fun truncated(word: String): Boolean {
        val lower = word.lowercase(Locale.ROOT)
        val cut = lower.indexOf('\'')
        if (cut <= 0 || lower.substring(0, cut) !in TRUNCATIONS[model.language].orEmpty()) return false
        if (decoder.personal?.owns(word) == true) return false
        val elided = model.index(lower)
        if (elided < 0) return true
        val prefix = model.index(lower.substring(0, cut))
        val pair = model.pairCost(prefix, model.index(lower.substring(cut + 1)))
        return pair >= 0 && model.unigramCost(prefix) + pair + TRUNCATION_MARGIN < model.unigramCost(elided)
    }
    // Whether an elision runs into [rest]: a vowel, accents and ligatures included ("un'altra",
    // "l'uomo", "l'heure"), and an h. Italian elides the h of the avere forms alone (l'ho, l'hai,
    // l'ha, l'hanno), never another ("l'hotel" is no elision); French elides h generally ("l'homme").
    private fun elidesInto(language: String, rest: String): Boolean {
        val c = rest[0].lowercaseChar()
        if (c in "aeiouàèéìíîòóùúâêëïôûüÿœæ") return true
        return c == 'h' && (language != "it" || rest in ITALIAN_AVERE)
    }

    /** The strip while a word is typed (iOS AutocorrectEngine.suggestions): what was typed
     * ([Suggestion.Kind.Typed]), then what space will put in ([Suggestion.Kind.Fix]) or the likeliest
     * candidate, then the runner-up. An unfinished word that space leaves alone (no word yet, "th")
     * gets three candidates instead. Candidates: a suggest-only English contraction ("ill" ->
     * "I'll") or an Italian or French elision typed without its apostrophe ("laltro" -> "l'altro"),
     * the likeliest completions of a 1–3 letter word after the word before, then, for a
     * word of three letters or more, the decoder's other readings of the taps before completions by
     * frequency (after two letters the word is usually unfinished: completions first). Never what was
     * typed again. [autocorrect] off: no fix and no readings, completions only, unless [nearWords]: then what
     * space would put in and the readings are offered too, as plain words space never puts in (Keyboard ›
     * Autocorrect off, as Gboard keeps its suggestions with auto-correction off). */
    @JvmOverloads
    fun strip(autocorrect: Boolean = true, nearWords: Boolean = autocorrect, useNeural: Boolean = true): List<Suggestion> {
        if (token.length !in 1..MAX_LENGTH) return emptyList()
        val typed = Suggestion(token, Suggestion.Kind.Typed)
        // Your shortcut: what you typed and its phrase, which space puts in whatever autocorrect does.
        decoder.personal?.shortcut(lookup(token))?.let { return listOf(typed, Suggestion(it, Suggestion.Kind.Fix)) }
        val fix = if (autocorrect && !standIn) replacement() else null
        val near = if (!autocorrect && nearWords && !standIn) replacement() else null
        val pool = ArrayList<String>(4)
        val lower = lookup(token.lowercase())
        val showTyped = standIn || fix != null || near != null || blocked(token) || knows(lower)
        val size = if (showTyped) 2 else 3
        val lowered = !addsCapitals && token.none { it.isUpperCase() }
        fun add(word: String) {
            val s = if (lowered && decoder.personal?.owns(word) != true) word.lowercase() else word
            if (pool.size < size && !s.equals(token, ignoreCase = true) && pool.none { it.equals(s, ignoreCase = true) } &&
                !blocked(s)) pool.add(s)
        }
        fix?.let { pool.add(it) }
        near?.let {
            val s = if (lowered && decoder.personal?.owns(it) != true) it.lowercase(Locale.ROOT) else it
            if (pool.size < size && s != token && pool.none { p -> p.equals(s, ignoreCase = true) } && !blocked(s)) pool.add(s)
        }
        if (nearWords && fix == null && !standIn && model.language == "en") suggestOnly[lower]?.let { add(matchCase(token, it)) }
        // An elision typed without its apostrophe ("laltro", "dellanno"): Italian and French write the
        // article against the word, so the strip offers the two joined up, as English's contractions are.
        // A whole-word decoder fix already reads the token ("diro" -> "dirò"), so the elision would only
        // be a second guess at it. A fix that splits the token must be the elision's own two words
        // ("l ho" for "l'ho", "lho"); another reading of the letters ("non c'è" for "nonce", "la e" for
        // "lae") is no elision at all.
        val elision = if (nearWords && !standIn && '\'' !in lower) elided(lower) else null
        if (elision != null && (fix == null || fix.equals(elision.replace('\'', ' '), ignoreCase = true)))
            add(matchCase(token, elision))
        // Your own word, completed once two letters match, before the dictionary's: a word you added is
        // likelier what you mean than a reading's runner-up ("zor" offers "Zorbex" beside the fix "or").
        val personalCompletions = if (pool.size < size) decoder.personal?.completions(lookup(token)).orEmpty() else emptyList()
        val fusion = fix == null && !standIn && (personalLanguage != null || neuralLanguage != null)
        val fused = if (fusion) fusedCompletions(lower, useNeural) else emptyList()
        val readings = nearWords && !standIn && spatial && token.length >= 2 && !protected()
        fun reading(text: String) = if (decoder.personal?.owns(text) == true) yours(text) else shown(text)
        // A reading of a token typed with no apostrophe gets no wrong truncation ("unaltro" never offers "un'altro"):
        // the primary readings are filtered that way in both the one-language and bilingual paths below.
        fun primaryReading(text: String) = '\'' in lower || !truncated(text)
        var learnedCompletions: List<String> = emptyList()
        var neuralCompletions: List<String> = emptyList()
        var short: List<String> = emptyList()
        if (fusion) {
            fused.firstOrNull { s -> pool.none { it.equals(s, ignoreCase = true) } }?.let(::add)
        } else {
            if (token.length >= 2) personalCompletions.firstOrNull()?.let { add(yours(it)) }
            // A prefix the primary model does not know at all: the secondary's likeliest completion comes
            // first, before the primary readings fill the strip — otherwise an English word being typed
            // ("meeti") never surfaces its completion ("meeting").
            if (!standIn && secondary != null && token.length >= 3 && model.index(lower) < 0 && !model.known(lower)) {
                val sec = secondary!!
                val secPrev = previousText?.let { sec.model.index(lookup(it)) } ?: -1
                sec.model.completions(lower, suggestSwearWords, secPrev).firstOrNull()
                    ?.let { add(matchCase(token, secShown(sec.model.text(it)))) }
            }
            if (fix == null) {
                learnedCompletions = if (!standIn && !stronglySecondary && token.length in 1..5 && pool.size < size)
                    personalLanguage?.completions(model.language, lower, previousText, 2, beforePreviousText).orEmpty().map(::shown)
                else emptyList()
                learnedCompletions.firstOrNull { s -> pool.none { it.equals(s, ignoreCase = true) } }?.let(::add)
                val neural = if (useNeural) neuralLanguage?.takeIf { it.language == model.language } else null
                neuralCompletions = if (!standIn && !stronglySecondary && neural != null && token.length in 1..4 && pool.size < size)
                    neural.predict(NeuralContext.words(before), lower, 3).map(::shown)
                else emptyList()
                neuralCompletions.firstOrNull { s -> pool.none { it.equals(s, ignoreCase = true) } }?.let(::add)
                short = if (!standIn && !stronglySecondary && token.length <= 3 && pool.size < size)
                    model.completionsAfter(lower, previous, suggestSwearWords).map { shown(model.text(it)) }
                else emptyList()
                short.firstOrNull { s -> pool.none { it.equals(s, ignoreCase = true) } }?.let(::add)
            }
        }
        if (readings && token.length >= 3) {
            val secForReadings = secondary
            if (secForReadings == null) {
                for (r in decision().readings) if (primaryReading(r.text)) add(reading(r.text))
            } else {
                // Both languages' tap readings in one cost-sorted list, secondary carrying the switch
                // penalty — an English reading ("working" for taps "wroking") no prefix completion reaches.
                val pen = penaltiesFor(previousText)
                val scoredReadings = ArrayList<Pair<Double, String>>()
                for (r in decision().readings) if (primaryReading(r.text)) scoredReadings.add((r.cost + pen.primary) to reading(r.text))
                secondaryDecision(secForReadings)?.readings?.forEach {
                    scoredReadings.add((it.cost + pen.secondary) to matchCase(token, secShown(it.text)))
                }
                for ((_, text) in scoredReadings.sortedBy { it.first }) add(text)
            }
        }
        if (fusion) {
            for (s in fused.drop(1)) add(s)
        } else {
            for (s in learnedCompletions) add(s)
            for (s in neuralCompletions) add(s)
            for (s in short) add(s)
            // Your own words before the rest of the dictionary's (iOS lists UILexicon terms with them).
            for (w in personalCompletions) add(yours(w))
        }
        if (!fusion && !standIn && pool.size < size) {
            val sec = secondary
            if (sec == null) {
                for (w in model.completions(lower, suggestSwearWords, previous)) add(shown(model.text(w)))
            } else {
                // Bilingual English: one merged list by language cost, the secondary carrying the switch
                // penalty the swipe merge uses, instead of secondary completions jumping the queue by
                // position or filling spare slots. A known primary word's own completions (cheaper, no
                // penalty) outrank the secondary's; an English word typed in a Spanish layout still enters
                // when its cost genuinely wins.
                val pen = penaltiesFor(previousText)
                val scored = ArrayList<Pair<Double, String>>()
                for (w in model.completions(lower, suggestSwearWords, previous))
                    scored.add(model.languageCost(previous, w) + pen.primary to shown(model.text(w)))
                val secPrev = previousText?.let { sec.model.index(lookup(it)) } ?: -1
                for (w in sec.model.completions(lower, suggestSwearWords, secPrev))
                    scored.add(sec.model.languageCost(secPrev, w) + pen.secondary to matchCase(token, secShown(sec.model.text(w))))
                for ((_, text) in scored.sortedBy { it.first }) add(text)
            }
        }
        if (readings && token.length < 3) for (r in decision().readings) if (primaryReading(r.text)) add(reading(r.text))
        if (pool.isEmpty()) return listOf(typed)
        val first = if (fix != null) Suggestion(fix, Suggestion.Kind.Fix) else Suggestion(pool[0], Suggestion.Kind.Word)
        val words = listOf(first) + pool.drop(1).map { Suggestion(it, Suggestion.Kind.Word) }
        return if (showTyped) listOf(typed) + words else words
    }

    // Scored union of completion experts: your own dictionary, learned personal n-grams (primary and,
    // in an English context, the English bucket), neural prefix predictions, short prefix pairs and
    // both static models. The result is a probability mixture rather than a fixed source order.
    private fun fusedCompletions(lower: String, useNeural: Boolean): List<String> {
        val sources = ArrayList<PredictionRanker.RankedSource>()
        val personal = decoder.personal?.completions(lookup(token)).orEmpty().map(::yours)
        sources.add(PredictionRanker.RankedSource(personal, 0.45))
        val sec = secondary
        val englishCtx = sec != null && (stronglySecondary || englishContext(lower))
        if (!stronglySecondary) {
            val primary = personalLanguage?.completions(model.language, lower, previousText, 5, beforePreviousText)
                .orEmpty().map(::shown)
            sources.add(PredictionRanker.RankedSource(primary, 0.40))
        }
        if (sec != null && englishCtx) {
            val english = personalLanguage?.completions("en", lower, previousText, 5, beforePreviousText)
                .orEmpty().map { matchCase(token, secShown(it)) }
            sources.add(PredictionRanker.RankedSource(english, 0.40))
        }
        val neural = if (useNeural) neuralLanguage?.takeIf { it.language == model.language } else null
        if (neural != null && !stronglySecondary && token.length in 1..4) {
            val nh = neural.predict(NeuralContext.words(before), lower, 4).map(::shown)
            sources.add(PredictionRanker.RankedSource(nh, 0.32))
        }
        if (!stronglySecondary && token.length <= 3) {
            val shortCandidates = model.completionsAfter(lower, previous, suggestSwearWords).map { shown(model.text(it)) }
            sources.add(PredictionRanker.RankedSource(shortCandidates, 0.28))
        }
        val primaryStatic = if (!(englishCtx && stronglySecondary))
            model.completions(lower, suggestSwearWords, previous).map { shown(model.text(it)) } else emptyList()
        sources.add(PredictionRanker.RankedSource(primaryStatic, if (englishCtx) 0.10 else 0.16))
        if (sec != null) {
            val secPrev = previousText?.let { sec.model.index(lookup(it)) } ?: -1
            val secondaryStatic = sec.model.completions(lower, suggestSwearWords, secPrev)
                .map { matchCase(token, secShown(sec.model.text(it))) }
            sources.add(PredictionRanker.RankedSource(secondaryStatic, if (englishCtx) 0.20 else 0.12))
        }
        return PredictionRanker.mix(sources, 8)
    }

    // A candidate cased as the word was typed, with the capital the strip shows for names and brand spellings.
    private fun shown(word: String) = matchCase(token, displayed(word))
    /** A letter tapped at (x, y); [fast] is how fast it came after the last key (FastTaps.fast), read only while
     * Labs › Keyboard › Looser fast taps is on. */
    fun letter(text: String, x: Double, y: Double, grid: KeyGrid, fast: Double = 0.0) {
        token += text; invalidateDecisions()
        if (spatial && !literalOnly && taps.size < MAX_LENGTH) {
            val loose = fastTaps?.loosening(fast) ?: 1.0
            val tap = decoder.score(grid, x, y, loose)
            val personal = adaptive?.personal(grid)
            taps.add(if (personal != null) decoder.score(personal, x, y, loose) else tap)
            drawn.add(tap)
            if (pointGrid !== grid) { pointGrid = grid; points.clear(); loosening.clear(); secTaps.clear() }
            points.add(KeyPoint(x, y)); loosening.add(loose)
            if (fastTaps != null) speeds.add(fast)
            if (personal != null) personalized = true
        }
    }
    /** An apostrophe typed inside a contraction ("don't", "o'clock") keeps the word and its earlier letter taps. */
    fun apostrophe(mark: String) {
        token += mark; invalidateDecisions(); physicalFix = null
    }
    /** Labs › Keyboard › Hardware keyboard: [text] as the physical keyboard made it (a capital, an accent). No tap says
     * which key was meant, so space and the closing marks read the spelling ([HardwareFixes]). */
    fun hardwareLetter(text: String) {
        physical = true; physicalFix = null
        token += text; invalidateDecisions()
    }
    fun explicit(text: String) {
        token += text; taps.clear(); drawn.clear(); points.clear(); loosening.clear(); speeds.clear(); invalidateDecisions(); literalOnly = true; physicalFix = null
        secTaps.clear()
    }
    fun pop() {
        if (token.isEmpty()) return
        physicalFix = null
        val last = token.last()
        val letterCount = token.count { it != '\'' && it != '\u2019' }
        if (last != '\'' && last != '\u2019' && taps.size == letterCount) {
            taps.removeAt(taps.lastIndex); drawn.removeAt(drawn.lastIndex)
            if (points.isNotEmpty()) {
                points.removeAt(points.lastIndex); loosening.removeAt(loosening.lastIndex)
                if (secTaps.size > points.size) secTaps.removeAt(secTaps.lastIndex)
            }
            if (speeds.size > taps.size) speeds.removeAt(speeds.lastIndex)
        }
        token = token.dropLast(1); invalidateDecisions()
    }
    private fun decision(): SpatialDecoder.Decision {
        decoder.personalLanguage = personalLanguage
        return decision ?: guarded(decoder.decide(lookup(token.lowercase()), taps, previous, suggestSwearWords,
            letterSpaces, shifted(), beforePreviousText)).also { decision = it }
    }
    // The word's taps moved by one key, read on the drawn keys whether or not Adaptive touch reads [taps] on your own, made
    // only when the decoder asks; null while Whole word one key off is off or a tap's place on the keys isn't known.
    private fun shifted(): (() -> List<List<SpatialDecoder.Tap>>)? {
        val grid = pointGrid
        if (!shiftedWords || grid == null || points.size != drawn.size || drawn.size != token.length) return null
        var made: List<List<SpatialDecoder.Tap>>? = null
        return { made ?: ShiftedHand.taps(decoder, grid, points, loosening).also { made = it } }
    }
    // Adaptive touch's centres rank the readings, but space corrects a word only when the drawn centres would correct it
    // too, and puts in their reading unless yours also clears their margin: never a correction the keyboard wouldn't make
    // without them. Stricter than iPhone's AutocorrectEngine.decoderBaselineKeys, whose margin check alone let a reading
    // the drawn centres never consider change a word they leave ("sun" to "su", "Mary" to "Matt" in the gate).
    private fun guarded(personal: SpatialDecoder.Decision): SpatialDecoder.Decision {
        val replace = personal.replace
        if (!personalized || replace == null || adaptive?.guards == false) return personal
        val typed = lookup(token.lowercase())
        val own = decoder.decide(typed, drawn, previous, suggestSwearWords, letterSpaces, shifted(), beforePreviousText).replace
        val kept = when {
            own == null -> null
            own.equals(replace, ignoreCase = true) -> replace
            decoder.replaces(replace, typed, drawn, previous, suggestSwearWords, beforePreviousText) == true -> replace
            else -> own
        }
        return if (kept == replace) personal else SpatialDecoder.Decision(kept, personal.readings)
    }
    // Your own words are always yours to offer, unless explicitly blocked by long-pressing a suggestion.
    private fun blocked(spelling: String): Boolean {
        val low = lookup(spelling.lowercase())
        if (userBlocked(low)) return true
        return model.neverSuggest.blocks(low, suggestSwearWords, previous) && decoder.personal?.owns(spelling) != true
    }
    /** The key a touch near a key's edge presses (iOS FullKeyboardEngine.key(at:), #2091): the key it
     * landed on ([hit]), or a neighbouring letter whose touch area is within [REACH] of it and which
     * is enough likelier to come next in the word, by the word list ("th" then a touch on the e/d
     * border types e). [near] gives each neighbouring letter's distance from the touch to its touch
     * area, in dp (iOS's points), only those under [REACH]; [keys] is every letter on the keyboard,
     * so a letter without a key of its own counts as its base letter's (é as e). Only while
     * autocorrect is on in a word field, never with caps lock; the keyboard decides that. */
    fun likelierKey(before: String, hit: Char, near: Map<Char, Double>, keys: Collection<Char>): Char {
        if (standIn || near.isEmpty()) return hit
        val token = currentToken(before)
        if (token == null && before.lastOrNull()?.let { it.isLetterOrDigit() || it == '\'' || it == '\u2019' } == true) return hit
        return likelierKey(token, if (token == null) before else before.dropLast(token.length), hit, near, keys)
    }
    /** [likelierKey]'s letter from the word this keyboard is already typing ([token]) and the text before it ([before],
     * as [reset] was given it), so the app's field is never read for it: getTextBeforeCursor waits on the app's main
     * thread, up to 2 s on a busy app. The keyboard resets the word whenever the caret moves where it did not expect it
     * ([KeyboardEngine.updateSelection]), so it is the field's word whenever this is asked. */
    fun likelierKey(hit: Char, near: Map<Char, Double>, keys: Collection<Char>): Char {
        if (standIn || near.isEmpty()) return hit
        val typed = token.takeIf { it.isNotEmpty() }
        if (typed == null && before.lastOrNull()?.let { it.isLetterOrDigit() || it == '\'' || it == '\u2019' } == true) return hit
        return likelierKey(typed, before, hit, near, keys)
    }
    // [token] is the word right before the cursor, or null; [rest] is the text before it.
    private fun likelierKey(token: String?, rest: String, hit: Char, near: Map<Char, Double>,
                            keys: Collection<Char>): Char {
        var continuations = model.continuations(lookup((token ?: "").lowercase()))
        if (continuations == null) {
            // No primary continuation for this prefix: the secondary's masses, remapped by letter onto
            // this model's codes, still say which neighbour the touch likely meant.
            val sec = secondary ?: return hit
            val secCont = sec.model.continuations(lookup((token ?: "").lowercase())) ?: return hit
            val remapped = DoubleArray(model.alphabet + 1)
            for (code in 1 until secCont.size) if (secCont[code] > 0) {
                val pc = model.code(sec.model.character(code).lowercaseChar())
                if (pc > 0) remapped[pc] += secCont[code]
            }
            continuations = remapped
        }
        val keyed = keys.mapTo(HashSet()) { model.code(it.lowercaseChar()) }
        val mass = DoubleArray(continuations.size)
        for (code in 1 until continuations.size) if (continuations[code] > 0)
            mass[if (code in keyed) code else model.bases[code]] += continuations[code]
        val total = mass.sum()
        // Right after an elided article or pronoun ("l", "qu"), the apostrophe key is the likeliest: the
        // books split the commonest elisions off ("l'", "d'"), so the word list can't say so itself.
        val elided = token != null && lookup(token.lowercase()) in ELISIONS[model.language].orEmpty() &&
            rest.lastOrNull().let { boundary(it) }
        if (elided && model.apostrophe != 0) mass[model.apostrophe] = maxOf(mass[model.apostrophe], total)
        fun odds(c: Char) = model.code(c.lowercaseChar()).takeIf { it != 0 }?.let { kotlin.math.ln(mass[it] + total * 1e-4) }
        var best = hit
        var bestScore = odds(hit) ?: return hit
        for ((c, distance) in near) {
            if (distance >= REACH) continue
            val score = (odds(c) ?: continue) - ODDS_PER_DP * distance
            if (score > bestScore) { best = c; bestScore = score }
        }
        return if (hit.isUpperCase()) best.uppercaseChar() else best
    }

    /** Whether a letter typed after `before` starts a word the keyboard should read: after a space or
     * an opening mark (`boundary`), and in French and Italian also right after an elided article
     * or pronoun ("l'", "qu'", "dell'"), so "l'hpmme" is read as "homme" after "l'". */
    fun startsWord(before: String): Boolean {
        val last = before.lastOrNull()
        if (last == '\'' || last == '\u2019') {
            val prev = before.getOrNull(before.length - 2)
            if (prev == null || !prev.isLetterOrDigit()) return true
            val elisions = ELISIONS[model.language] ?: return false
            val prefix = before.dropLast(1).takeLastWhile { it.isLetter() }.lowercase(Locale.ROOT)
            return prefix in elisions && before.dropLast(1 + prefix.length).lastOrNull().let { boundary(it) }
        }
        return boundary(last)
    }

    /** Your text replacement whose shortcut ends `before` (the text before the cursor), from the personal
     * dictionary: on space, a closing mark or return, put it in before anything else, autocorrect on
     * or off (iOS #2152, #2173). Null when no shortcut ends the text. */
    fun textReplacement(before: String): Correction? = decoder.personal?.replacement(before)
    // A capitalised word of yours that is also an ordinary lowercase word ("Will", "Bill") stays
    // lowercase when typed so, as iOS's withoutStrayCapital.
    private fun ordinary(word: String) = word.lowercase().let { model.index(it) >= 0 && (model.capitals?.percent(it) ?: -1) < 95 }
    private fun yours(word: String): String =
        if (token.firstOrNull()?.isUpperCase() != true && word.drop(1).none { it.isUpperCase() } && ordinary(word)) word.lowercase()
        else matchCase(token, word)
    fun literalChip(suggestions: List<String>) = token.takeIf { it.isNotEmpty() && (suggestions.isEmpty() || blocked(it)) }
    private fun protected() = token.drop(1).any { it.isUpperCase() } ||
        (model.language == "en" && token.lowercase() in shorthand) ||
        (model.language == "es" && token.lowercase() in spanishShorthand)
    private fun cased(s: String) =
        if (token.firstOrNull()?.isUpperCase() == true && s.drop(1).none { it.isUpperCase() })
            s.replaceFirstChar { it.uppercase(Locale.ROOT) }
        else s
    /** What [ending] (space or a closing mark) puts in place of the word alone, or null. */
    fun replacement(ending: Char = ' '): String? {
        val fix = withCapitals(ending) ?: return null
        if (addsCapitals || token.any { it.isUpperCase() } || decoder.personal?.owns(fix) == true) return fix
        return fix.lowercase(Locale.ROOT).takeIf { it != token }
    }
    private fun withCapitals(ending: Char = ' '): String? {
        // A stand-in changes nothing on space or a mark: English's fixes and your own spellings alike wait
        // for a layout or a language with a model. Your shortcuts go in through textReplacement before it.
        if (standIn || token.isEmpty()) return null
        val personal = decoder.personal
        personal?.shortcut(lookup(token))?.let { return it }
        val lower = lookup(token.lowercase(Locale.ROOT))
        // A word you explicitly blocked stays blocked even if it is in the personal dictionary.
        if (userBlocked(lower)) return null
        // Your own word: never corrected into another, and spelled your way ("github" -> "GitHub").
        personal?.index(lookup(token))?.takeIf { it >= 0 }?.let { return yours(personal.text(it)).takeIf { s -> s != token } }
        // A word you have kept committing (Labs › Learn your phrases) is yours as well: leave it as typed.
        if (learnedWord(model.language, lower)) return null
        val allCaps = token.length >= 2 && token.all { it.isUpperCase() }
        // English context (previous word exclusively English, or this word known only in English): the
        // primary language's grammar and accent fixes must not fire on an English sentence.
        val engCtx = englishContext(lower)
        val strongSec = stronglySecondary
        if (literalOnly) {
            if (!allCaps && !engCtx && model.language == "es" && lower == "tí" && !blocked(token)) {
                return spanishFixes["tí"]?.takeUnless(::blocked)?.let(::cased)
            }
            // A held accent is an explicit spelling, not a reason to lose the name's capital:
            // "josé" at a sentence's start becomes "José", "tomás" "Tomás".
            return if (model.language == "es") capitalised(token)?.takeIf { it != token } else null
        }
        if (blocked(token)) return null
        if (token.drop(1).any { it.isUpperCase() } && !allCaps) return null
        if (model.language == "en" && lower in shorthand) return null
        if (model.language == "es" && lower in spanishShorthand) return null
        if (model.language == "es" && !allCaps && !engCtx) {
            SpanishGrammar.fixCurrent(token, before, ending, model)?.takeUnless(::blocked)?.let { return it }
        }
        // A Portuguese verb after a word that says a verb follows stays the verb ("ela pratica", not "prática").
        if (!engCtx && ContextWords.keepsVerb(model.language, lower, previousText)) return null
        // In an English context, English's own context words decide ("its" after "the" -> "it's");
        // otherwise the primary language's choice stands ("yes id" -> "yes I'd", "the id" stays).
        val secNow = secondary
        if (!allCaps && '\'' !in token && '\u2019' !in token && engCtx && secNow != null) {
            ContextWords.choice(
                secNow.model, token, previousText, null, sentenceStart,
                personal = personalLanguage, beforePrevious = beforePreviousText,
            )?.takeUnless(::blocked)?.let { return cased(it) }
        }
        if (!allCaps && '\'' !in token && '\u2019' !in token && !engCtx &&
            !ContextWords.keepsTypedAccent(model.language, token)) {
            val neuralForWord = neuralLanguage?.takeIf { it.language == model.language && ContextWords.hasGroup(model.language, lower) }
            val sentenceCtx = if (neuralForWord != null) NeuralContext.words(before) else emptyList()
            ContextWords.choice(
                model, token, previousText, null, sentenceStart,
                neural = neuralForWord, sentenceContext = sentenceCtx,
                personal = personalLanguage, beforePrevious = beforePreviousText,
            )?.takeUnless(::blocked)?.let { return capitalised(it) ?: it }
        }
        if (model.language == "en") {
            englishFixes[lower]?.takeUnless(::blocked)?.let { return if (allCaps) {
                if (token.length >= 3) it.uppercase(Locale.ROOT) else null
            } else cased(it) }
        }
        if (model.language == "es" && !engCtx) {
            spanishFixes[lower]?.takeUnless(::blocked)?.let { return if (allCaps) {
                if (token.length >= 3) it.uppercase(Locale.ROOT) else null
            } else capitalised(it) ?: cased(it) }
            if ((model.index(lower) < 0 && !model.known(lower)) || lower == "osea") {
                spanishSplits[lower]?.takeUnless(::blocked)?.let { return if (allCaps) {
                    if (token.length >= 3) it.uppercase(Locale.ROOT) else null
                } else cased(it) }
            }
            SpanishEnclitics.fix(lower, model)?.takeUnless(::blocked)?.let { return if (allCaps) {
                if (token.length >= 3) it.uppercase(Locale.ROOT) else null
            } else capitalised(it) ?: cased(it) }
        }
        // Labs › Keyboard › Bilingual English: when a word is not in the primary model's core vocabulary,
        // recognize English words (leave them uncorrected, keep their casing) and apply English fixes.
        val sec = secondary
        val primaryKnown = model.index(lower) >= 0
        if (sec != null && !primaryKnown) {
            englishFixes[lower]?.takeUnless(::blocked)?.let { return if (allCaps) {
                if (token.length >= 3) it.uppercase(Locale.ROOT) else null
            } else cased(it) }
            // English recognition vetoes the primary spatial reading when the primary model does not list
            // the word either — or when recent words are strongly English: a word known in both languages
            // is otherwise arbitrated by cost below.
            if (knowsSecondary(lower) && (!model.known(lower) || strongSec)) {
                if (allCaps) return null
                sec.model.spellings?.of(lower)?.let { return it.takeIf { s -> s != token } }
                return null
            }
        }
        if (allCaps) return null
        // A word typed on a physical keyboard has no taps to read: its spelling, the word before and the lists decide,
        // never the keys (Labs › Keyboard › Hardware keyboard).
        if (physical && taps.isEmpty()) return spellingFix() ?: capitalised(token)
        if (!spatial) return capitalised(token)
        // A name, day or place typed in lowercase takes its capital ("mary" -> "Mary", "paros" -> "Paris"),
        // a German noun takes its capital ("haus" -> "Haus"), English "i'm"/"i'll" take "I", and a word with
        // a spelling of its own takes it ("github" -> "GitHub", "Chatgpt" -> "ChatGPT").
        val primDec = decision()
        // In an English context a primary spatial reading of a word the primary does not know never
        // corrects on space (it stays a strip candidate): "meeti" after "the" must not become "metí".
        val primaryFix = (if (engCtx && !primaryKnows(lower)) null else primDec.replace?.takeUnless(::blocked))
            ?: if (model.language == "es" && !primaryKnown && !model.known(lower) && !strongSec && !engCtx) spanishSmartSplit(lower)?.takeUnless(::blocked) else null
        // The secondary spatial reading competes on cost, switch penalties included (both decoders score
        // the same taps in comparable nats, as the swipe merge assumes): it wins only by beating the
        // primary reading that produced the primary fix. A listed primary spelling ("realmen") keeps its
        // protection outside an English context; the fixed English corrections above still apply.
        if (sec != null && !primaryKnown) {
            val secDec = secondaryDecision(sec)
            val secFix = secDec?.replace?.takeUnless(::blocked)
            if (secFix != null && secDec != null && (!model.known(lower) || engCtx)) {
                val primBest = primDec.readings.firstOrNull { primaryFix != null && it.text.equals(primaryFix, ignoreCase = true) }?.cost
                    ?: primDec.readings.firstOrNull()?.cost ?: Double.POSITIVE_INFINITY
                val secCost = secDec.readings.firstOrNull { it.text.equals(secFix, ignoreCase = true) }?.cost
                    ?: secDec.readings.firstOrNull()?.cost ?: Double.POSITIVE_INFINITY
                val pen = penaltiesFor(previousText)
                if (secCost + pen.secondary < primBest + pen.primary) return cased(secFix)
            }
        }
        val fix = primaryFix?.let { if (decoder.personal?.owns(it) == true) yours(it) else cased(it) } ?: return capitalised(token)
        if (' ' in fix) {
            val words = fix.split(' ')
            return words.mapIndexed { i, w ->
                val prev = if (i == 0) previousText else words[i - 1].lowercase(Locale.ROOT)
                val allowDet = letterSpaces && model.language == "de"
                modelCased(w, prev, allowDeterminer = allowDet) ?: w
            }.joinToString(" ")
        }
        return (capitalised(fix) ?: fix).takeUnless(::blocked)
    }

    /** Bigram- and neural-validated missing-space splitter for Spanish when [SpatialDecoder] finds no single word. */
    private fun spanishSmartSplit(lower: String): String? {
        if (lower.length < 5 || lower.any { !it.isLetter() }) return null
        var best: String? = null
        var bestScore = Double.POSITIVE_INFINITY
        var deferredNeural: ArrayList<Triple<String, String, Double>>? = null

        fun evaluate(raw1: String, raw2: String, penalty: Double, maxFreq: Int, maxPair: Double) {
            val c1 = if (model.index(raw1) >= 0) raw1 else (spanishFixes[raw1] ?: raw1)
            val c2 = if (model.index(raw2) >= 0) raw2 else (spanishFixes[raw2] ?: raw2)
            val w1 = model.index(c1)
            val w2 = model.index(c2)
            if (w1 < 0 || w2 < 0) return
            if (model.frequencyCost(w1) > maxFreq || model.frequencyCost(w2) > maxFreq) return
            if (model.neverSuggest.blocks(w1, suggestSwearWords, previous) ||
                model.neverSuggest.blocksFollowing(w2, suggestSwearWords, w1)) return
            val pair = model.pairCost(w1, w2)
            val limit = if (c1.length <= 2 || c2.length <= 2) minOf(maxPair, 8.5) else maxPair
            if (pair >= 0.0 && pair <= limit) {
                val score = pair + 0.5 * (model.unigramCost(w1) + model.unigramCost(w2)) + penalty
                if (score < bestScore) {
                    bestScore = score
                    best = "$c1 $c2"
                }
            } else if (pair < 0.0 && penalty == 0.0 && c1.length >= 3 && c2.length >= 3) {
                if (deferredNeural == null) deferredNeural = ArrayList(4)
                val baseScore = 8.0 + 0.5 * (model.unigramCost(w1) + model.unigramCost(w2))
                deferredNeural!!.add(Triple(c1, c2, baseScore))
            }
        }

        for (i in 2..(lower.length - 2)) {
            evaluate(lower.substring(0, i), lower.substring(i), penalty = 0.0, maxFreq = 96, maxPair = 10.5)
        }
        if (best == null) {
            val neural = neuralLanguage?.takeIf { it.language == "es" }
            val candidates = deferredNeural
            if (neural != null && candidates != null) {
                for ((c1, c2, score) in candidates) {
                    if (score < bestScore && neural.predict(listOf(c1), "", 3).contains(c2)) {
                        bestScore = score
                        best = "$c1 $c2"
                    }
                }
            }
        }
        if (best == null && lower.length >= 6) {
            for (i in 2..(lower.length - 3)) {
                if (lower[i] in "cvbnm") {
                    evaluate(lower.substring(0, i), lower.substring(i + 1), penalty = 2.0, maxFreq = 80, maxPair = 9.0)
                }
            }
        }
        return best
    }

    /** Labs › Keyboard › Hardware keyboard: the word as space should spell it ([HardwareFixes]), cased as the strip shows
     * it — a name or a brand with its own spelling, a capital typed kept — or null to leave it exactly as typed. */
    private fun spellingFix(): String? {
        physicalFix?.let { if (it.first == token) return it.second }
        val lower = lookup(token.lowercase(Locale.ROOT))
        if (learnedWord(model.language, lower)) return null
        val prim = HardwareFixes.fixScored(model, decoder.personal, lower, previousText,
            suggestSwearWords) { blocked(it) }
        val sec = secondary
        val now = if (sec == null) prim?.let { capitalised(it.first) ?: cased(it.first) }
        else {
            // Both languages' one-edit candidates compete on cost (switch penalty included): an English
            // fragment typed on a Spanish layout is fixed in English, not into the nearest Spanish word.
            val secFix = HardwareFixes.fixScored(sec.model, sec.personal, lower, previousText,
                suggestSwearWords) { blocked(it) }
            val pen = penaltiesFor(previousText)
            when {
                prim != null && secFix != null ->
                    if (secFix.second + pen.secondary < prim.second + pen.primary) secShown(secFix.first)
                    else capitalised(prim.first) ?: cased(prim.first)
                secFix != null -> secShown(secFix.first)
                prim != null -> capitalised(prim.first) ?: cased(prim.first)
                else -> null
            }
        }
        physicalFix = token to now
        return now
    }

    /** A swiped reading ([SwipeReader]'s: the model's lowercase spelling, a contraction such as "I'm", or your own
     * word) as it goes in mid-sentence after [previous] (lowercase, or null), iPhone Hex's swipeCased: "i" and its
     * contractions, names the books nearly always capitalise and German nouns take their capital (as the tap decoder
     * gives them), your own words keep your spelling unless that is an ordinary word with a stray capital ("Will").
     * With Auto-capitalisation off, no capital you didn't type, your own spellings aside. */
    fun swiped(reading: String, previous: String?): String {
        val own = decoder.personal?.owns(reading) == true
        if (!addsCapitals) return if (own) reading else reading.lowercase(Locale.ROOT)
        if (own) return if (reading.drop(1).none { it.isUpperCase() } && ordinary(reading)) reading.lowercase(Locale.ROOT) else reading
        val lower = reading.lowercase(Locale.ROOT)
        modelCased(lower, previous, allowDeterminer = true)?.let { return it }
        val sec = secondary?.model
        if (sec != null) {
            if (sec.language == "en" && lower.startsWith("i'")) return "I" + lower.drop(1)
            val share = sec.capitals?.percent(lower) ?: -1
            if (model.index(lower) < 0 || share >= 95) sec.spellings?.of(lower)?.let { return it }
            if ((model.index(lower) < 0 || share >= 95) && share >= 95 && lower.length >= 2) {
                val first = lower.first().uppercase(Locale.ROOT)
                if (first.length == 1) return first + lower.drop(1)
            }
        }
        return lower
    }

    // Canonical mid-sentence model casing across display, tap autocorrect, multi-word splits and swipes.
    private fun modelCased(word: String, before: String? = previousText, allowDeterminer: Boolean = true): String? {
        val lower = lookup(word.lowercase(Locale.ROOT))
        if (model.language == "en" && (lower == "i" || lower.startsWith("i'")))
            return ("I" + word.drop(1)).takeIf { it != word }
        if (lower.length < 2) return null
        model.spellings?.of(lower)?.let { return it.takeIf { s -> s != word } }
        if (word != word.lowercase(Locale.ROOT)) return null
        val share = model.capitals?.percent(lower) ?: return null
        if (share < 95 && !(allowDeterminer && model.language == "de" && share >= 50 && before in germanDeterminers)) return null
        val first = word.first().uppercase(Locale.ROOT)
        return if (first.length == 1) (first + word.drop(1)).takeIf { it != word } else null
    }

    private fun capitalised(word: String, before: String? = previousText): String? =
        modelCased(word, before, allowDeterminer = true)

    /** What a space (or a closing mark, [ending]) does as it finishes the word: the word's own fix,
     * the word before revised now that this one follows ("well see" -> "we'll see"), or both words
     * joined when the space between them was tapped for a letter ("deli ate" -> "delicate"). Null
     * leaves the text as typed. [space] is where the space bar was tapped, in [grid]'s coordinates.
     * [commit] spells a replacement as it will actually go in (Labs › Keyboard › Smart quotes turns
     * its apostrophes into ’), so the word kept for the next word's revision is the one inserted.
     * Call it once per space or mark, then `reset` with the text after it. */
    @JvmOverloads
    fun finish(ending: Char = ' ', space: KeyPoint? = null, grid: KeyGrid? = null,
               commit: (String) -> String = { it },
               blocked: (String, String) -> Boolean = { _, _ -> false },
               repair: RetroactiveRepair.Policy? = null): Correction? {
        decoder.personalLanguage = personalLanguage
        val word = finished
        finished = null; pending = null
        if (standIn || token.isEmpty() || (ending == '.' && token.lowercase(Locale.ROOT) in abbreviations)) return null
        var result: Correction? = null
        // Joins read the taps on the drawn keys alone: Adaptive touch never joins two words its own way.
        if (word?.taps != null && word.space != null && spatial && !literalOnly && drawn.size == token.length &&
            listOf(word.typed, token).none {
                val low = it.lowercase(Locale.ROOT)
                low in shorthand || (model.language == "es" && low in spanishShorthand) || decoder.personal?.owns(it) == true
            }) {
            val prev = previousWord(before.dropLast(word.text.length + 1)).takeIf { it.isNotEmpty() }
            decoder.merge(word.typed.lowercase(Locale.ROOT), word.taps, word.space, word.reach, token.lowercase(Locale.ROOT), drawn,
                model.context(prev.orEmpty()), knows(word.typed), knows(token), suggestSwearWords)?.let { merged ->
                val joined = Correction(word.text + " " + token, matchCase(word.typed, merged))
                if (!blocked(joined.original, commit(joined.replacement))) result = joined
            }
        }
        var swipeRepairApplied = false
        if (result == null) {
            val fix = replacement(ending)?.takeUnless { blocked(token, commit(it)) }
            val now = fix ?: token
            // Retroactive merge of accidentally split Spanish words (e.g. "tam bien" -> "también").
            val joinedSpan = if (fix == null && model.language == "es" && word != null &&
                !isExclusiveSecondary(word.text) && !isExclusiveSecondary(now) &&
                repair?.allowed == true && !repair.selection &&
                before.endsWith("${word.text} ")) {
                val rest = before.dropLast(word.text.length + 1)
                val clause = rest.substringAfterLast('\n').substringAfterLast('.').substringAfterLast('!').substringAfterLast('?')
                val inQuestion = '¿' in clause
                val beforePrev = previousWord(rest).takeIf { it.isNotEmpty() }
                repairMemory?.reviseJoin(model, word.text, now, beforePrev, inQuestion, suggestSwearWords)?.let { joined ->
                    val casedJoined = matchCase(word.text, joined)
                    if (!blocked("${word.text} $token", commit(casedJoined))) casedJoined else null
                }
            } else null
            if (joinedSpan != null) {
                result = Correction("${word!!.text} $token", joinedSpan, revised = ("${word.text} $token" to joinedSpan))
            } else {
            // A word typed or corrected with an apostrophe is left as it is, whether that apostrophe
            // is straight or the smart ’ (Labs › Keyboard › Smart quotes), and so is a Portuguese word
            // typed with an accent held for it.
            val revised = if (word != null && '\'' !in lookup(word.typed) &&
                !ContextWords.keepsTypedAccent(model.language, word.typed))
                revision(word.text, now, word.repair, repair)?.takeUnless {
                    blocked(word.text + " " + token, commit("${it.word} $now"))
                }
            else null
            val swipeRevised = if (word == null) repair?.swipe?.let { s ->
                val rest = before.dropLast((s.word.length + 1).coerceAtMost(before.length))
                if (rest == s.before && !isExclusiveSecondary(s.word))
                    repairMemory?.reviseSwipe(s, now, repair, decoder, neuralLanguage, suggestSwearWords)
                else null
            } else null
            swipeRepairApplied = swipeRevised != null
            if (fix != null || revised != null || swipeRevised != null) {
                val from = when {
                    swipeRevised != null -> swipeRevised.from
                    revised != null -> word!!.text
                    else -> null
                }
                val to = when {
                    swipeRevised != null -> swipeRevised.to
                    revised != null -> revised.word
                    else -> null
                }
                result = Correction(
                    (if (from != null) "$from " else "") + token,
                    (if (to != null) "$to " else "") + now,
                    revised = when {
                        swipeRevised != null -> swipeRevised.from to swipeRevised.to
                        revised?.fromSnapshot == true -> word!!.text to revised.word
                        else -> null
                    },
                )
            }
            }
        }
        result = result?.let { Correction(it.original, commit(it.replacement), it.revised) }
            ?.takeUnless { blocked(it.original, it.replacement) }
        if (ending == ' ') remember(result, space, grid, repair)
        return result
    }

    // The word before, revised now that `next` follows it, or null: words the context decides
    // (`ContextWords`); a word typed with its own apostrophe never gets here.
    private fun revision(
        text: String,
        next: String,
        snapshot: RetroactiveRepair.Snapshot? = null,
        policy: RetroactiveRepair.Policy? = null,
    ): Revised? {
        if (text.isEmpty() || (model.language == "en" && text.length < 2)) return null
        // ContextWords knows the straight spellings, so a word inserted with a smart apostrophe
        // ("it’s") is looked up by the straight one ("it's").
        val key = lookup(text)
        // Typed in capitals, left alone; one capital letter is a sentence's start ("E andato" -> "È andato").
        if (text.length >= 2 && text == text.uppercase() && text != text.lowercase() && !key.startsWith("I'")) return null
        // An exclusively English word is never revised with Spanish evidence.
        if (isExclusiveSecondary(key)) return null
        val rest = before.dropLast(text.length + 1)
        val (prev2, prev) = previousTwoWords(rest)
        val nextWord = next.substringBefore(' ')
        val contextAllowed = policy == null || (policy.allowed && !policy.selection &&
            (snapshot == null || (snapshot.before == rest && repairMemory?.allows(snapshot, policy) == true)))
        if (!contextAllowed) return null
        val grammarChoice = if (model.language == "es")
            SpanishGrammar.revisePrevious(text, prev, prev2, nextWord, startsSentence(rest), model)
        else null
        val protectedByGrammar = model.language == "es" && SpanishGrammar.protects(text, rest, model)
        if (grammarChoice == null && protectedByGrammar) return null
        val contextChoice = if (grammarChoice == null && ContextWords.decides(model.language))
            ContextWords.choice(model, key, prev, nextWord.lowercase(), startsSentence(rest),
                personal = personalLanguage, beforePrevious = prev2)
        else null
        val snapshotChoice = if (grammarChoice == null && contextChoice == null && snapshot != null && policy != null && snapshot.before == rest)
            repairMemory?.revise(snapshot, next, policy, decoder, neuralLanguage, suggestSwearWords)?.to
        else null
        val fromSnapshot = grammarChoice == null && contextChoice == null && snapshotChoice != null
        val choice = grammarChoice ?: contextChoice ?: snapshotChoice ?: return null
        if (choice.lowercase().split(' ').any {
                model.neverSuggest.blocks(it, suggestSwearWords, model.context(prev.orEmpty()))
            }) return null
        val word = when {
            grammarChoice != null -> choice
            addsCapitals || text.first().isUpperCase() -> choice
            else -> choice.lowercase().takeIf { it != key } ?: return null
        }
        return Revised(word, fromSnapshot)
    }

    /** Whether the primary model or your own words know [word] (lowercase, lookup applied by the caller). */
    private fun primaryKnows(word: String): Boolean =
        model.index(word) >= 0 || model.known(word) || (decoder.personal?.index(word) ?: -1) >= 0 ||
            learnedWord(model.language, word)

    /** Whether recent committed words are strongly the secondary language's (see [BilingualConfidence]). */
    val stronglySecondary: Boolean get() = bilingualConfidence?.stronglySecondary() == true

    /** Whether [word] is known only in the secondary language (core, listed, own spelling or personal). */
    fun isExclusiveSecondary(word: String): Boolean =
        secondary != null && knowsSecondary(word) && !primaryKnows(lookup(word.lowercase(Locale.ROOT)))

    /** Whether this word sits in an English context: the word before is exclusively English, or the word
     * itself is known only in English with no primary-known word before it (after "el", "album" is Spanish
     * and takes its accent). Spanish grammar and accent fixes must not fire in an English context. */
    private fun englishContext(lower: String): Boolean {
        if (secondary == null) return false
        val prev = previousText
        if (prev != null && primaryKnows(prev)) return false
        if (prev != null && knowsSecondary(prev)) return true
        return knowsSecondary(lower) && !primaryKnows(lower)
    }

    /** The switch penalties for a candidate after [previous] (the word before, lowercase or null): the
     * shared confidence's split when present, else the legacy binary rule (full bias, halved after an
     * exclusively secondary previous word). */
    fun penaltiesFor(previous: String?): BilingualPenalties {
        if (secondary == null) return BilingualPenalties(0.0, 0.0)
        val prev = previous?.let { lookup(it.lowercase(Locale.ROOT)) }
        val cls = when {
            prev == null -> BilingualPrevClass.OTHER
            !primaryKnows(prev) && knowsSecondary(prev) -> BilingualPrevClass.SECONDARY_ONLY
            primaryKnows(prev) && !knowsSecondary(prev) -> BilingualPrevClass.PRIMARY_ONLY
            else -> BilingualPrevClass.OTHER
        }
        bilingualConfidence?.let { return it.penalties(cls) }
        return BilingualPenalties(
            primary = 0.0,
            secondary = if (cls == BilingualPrevClass.SECONDARY_ONLY) SwipeReader.BILINGUAL_CONTINUATION_PENALTY
            else SwipeReader.BILINGUAL_PENALTY,
        )
    }

    /** The switch penalty a secondary candidate carries after the word before this one. */
    private fun secondaryPenalty(): Double = penaltiesFor(previousText).secondary

    /** Records [committed] as language evidence (see [BilingualConfidence.note]): each word's core
     * membership in each model decides its delta; protected tokens (all-caps, internal capitals,
     * one-letter and non-letter tokens) count for nothing. */
    fun noteBilingualCommit(committed: String, mode: BilingualMode) {
        val conf = bilingualConfidence ?: return
        val sec = secondary ?: return
        for (part in committed.split(' ')) {
            val clean = part.trim()
            if (clean.isEmpty()) continue
            val lower = lookup(clean.lowercase(Locale.ROOT))
            if (lower.count { it.isLetter() } < 2 || lower.any { !it.isLetter() && it != '\'' }) continue
            if (clean.any { it.isUpperCase() } &&
                !(clean.first().isUpperCase() && clean.drop(1).none { it.isUpperCase() })) continue
            val primCore = model.index(lower) >= 0 || (decoder.personal?.index(lower) ?: -1) >= 0
            val secCore = sec.model.index(lower) >= 0 || (sec.personal?.index(lower) ?: -1) >= 0
            val delta = when {
                secCore && !primCore -> 0.80
                primCore && !secCore -> -1.10
                else -> 0.0
            }
            conf.note(delta, mode)
        }
    }

    /** The confidence snapshot an undo/snapshot restore returns to (null without the lab). */
    fun bilingualSnapshot(): Double? = bilingualConfidence?.snapshot()

    fun restoreBilingual(value: Double?) {
        if (value != null) bilingualConfidence?.restore(value)
    }

    /** A secondary word as the secondary model writes it: its own spelling ("GitHub") or capital ("Friday"),
     * as [shown] does for the primary — the strip must not offer "friday" while a swipe commits "Friday". */
    private fun secShown(word: String): String {
        val sec = secondary?.model ?: return word
        val lower = lookup(word.lowercase(Locale.ROOT))
        if (lower == "i" || lower.startsWith("i'")) return "I" + word.drop(1)
        sec.spellings?.of(lower)?.let { return it }
        if (word == lower && (sec.capitals?.percent(lower) ?: -1) >= 95) {
            val first = word.first().uppercase(Locale.ROOT)
            if (first.length == 1) return first + word.drop(1)
        }
        return word
    }

    private fun knowsSecondary(spelling: String): Boolean {
        val sec = secondary ?: return false
        val low = lookup(spelling.lowercase(Locale.ROOT))
        return sec.model.index(low) >= 0 || sec.model.known(low) || low in shorthand ||
            sec.model.spellings?.of(low) != null || (sec.personal?.index(low) ?: -1) >= 0 ||
            learnedWord("en", low)
    }

    private fun secondaryDecision(sec: SpatialDecoder): SpatialDecoder.Decision? {
        if (secDecisionComputed && secDecisionFor === sec) return secDecision
        sec.personalLanguage = personalLanguage
        val grid = pointGrid ?: return null.also { secDecisionFor = sec; secDecision = null; secDecisionComputed = true }
        if (points.size != token.length) return null.also { secDecisionFor = sec; secDecision = null; secDecisionComputed = true }
        if (secTapsFor !== sec || secTapsGrid !== grid || secTaps.size > points.size) {
            secTaps.clear()
            secTapsFor = sec
            secTapsGrid = grid
        }
        while (secTaps.size < points.size) {
            val i = secTaps.size
            secTaps.add(sec.score(grid, points[i].x, points[i].y, loosening.getOrElse(i) { 1.0 }))
        }
        val secPrev = previousText?.let { sec.model.index(lookup(it)) } ?: -1
        return sec.decide(lookup(token.lowercase(Locale.ROOT)), secTaps, secPrev, suggestSwearWords, letterSpaces = false,
            beforePrevious = beforePreviousText)
            .also { secDecisionFor = sec; secDecision = it; secDecisionComputed = true }
    }

    /** Whether a dictionary has this spelling: the model's words, its spellings list, its shorthand or your own words. */
    fun knows(spelling: String) = lookup(spelling.lowercase()).let {
        model.index(it) >= 0 || model.known(it) || it in shorthand ||
            (model.language == "es" && it in spanishShorthand) || knowsSecondary(it) ||
            (decoder.personal?.index(it) ?: -1) >= 0 || learnedWord(model.language, it)
    }

    private fun learnedWord(language: String, word: String): Boolean =
        personalLanguage?.isLearned(language, word) == true

    // Keeps the word this space finished for the next word's revision or join. After a split or a
    // join it reads other letters than were typed: kept as it reads, without taps.
    private fun remember(result: Correction?, space: KeyPoint?, grid: KeyGrid?, repair: RetroactiveRepair.Policy?) {
        val full = before + token
        val after = (if (result == null) full else full.dropLast(result.original.length) + result.replacement) + " "
        val text = after.dropLast(1).takeLastWhile { it.isLetter() || it == '\'' || it == '\u2019' }
        if (text.isEmpty()) return
        val sameLetters = text.count { it != '\'' && it != '\u2019' } == token.length
        val wordTaps = if (sameLetters && spatial && !literalOnly && drawn.size == token.length) ArrayList(drawn) else null
        val spaceTap = if (wordTaps != null && space != null && grid != null) decoder.score(grid, space.x, space.y) else null
        val reach = if (spaceTap != null) decoder.rowCost(grid!!, space!!.x, space.y) else Double.POSITIVE_INFINITY
        val owned = decoder.personal?.owns(text) == true || text.lowercase(Locale.ROOT) in shorthand ||
            (model.language == "es" && text.lowercase(Locale.ROOT) in spanishShorthand) ||
            knowsSecondary(text) || userBlocked(text.lowercase(Locale.ROOT)) || learnedWord(model.language, text)
        val snapshot = if (repair?.allowed == true && result == null && sameLetters && wordTaps != null && !owned) {
            repairMemory?.snapshot(
                typed = text,
                taps = wordTaps,
                decoder = decoder,
                before = before,
                previous = previousWord(before).takeIf { it.isNotEmpty() },
                startsSentence = startsSentence(before),
                after = repair.after,
                at = repair.now,
                suggestSwearWords = suggestSwearWords,
            )
        } else null
        pending = Finished(text, if (sameLetters) token else text, wordTaps, spaceTap, reach, after, snapshot)
    }
    fun suggestions(): List<String> {
        if (standIn || token.length !in 1..MAX_LENGTH) return emptyList()
        val options = LinkedHashMap<String, Int>()
        for (w in model.completions(lookup(token.lowercase()), suggestSwearWords, previous)) options[model.text(w)] = model.frequencyCost(w)
        if (spatial && options.size < 3 && token.length >= 2 && !protected()) for (r in decision().readings)
            options.putIfAbsent(r.text, r.frequency)
        return options.entries.sortedWith(compareBy<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(3).map { cased(it.key) }
    }

    /** Up to 3 replacement alternatives for an already-written [wordText] when the user taps on it
     * (re-suggest on tap): context siblings, language fixes, enclitics, accent variants, and frequent
     * 1-edit dictionary neighbors. */
    fun alternativesFor(wordText: String, beforeWord: String): List<String> {
        if (standIn || wordText.length !in 2..MAX_LENGTH) return emptyList()
        val lower = lookup(wordText.lowercase(Locale.ROOT))
        val exclusiveEn = isExclusiveSecondary(lower)
        val prev = previousWord(beforeWord).takeIf { it.isNotEmpty() }
        val prevIndex = if (exclusiveEn) (secondary?.model?.context(prev.orEmpty()) ?: -1) else model.context(prev.orEmpty())
        val out = ArrayList<String>(Suggestion.SLOTS)
        fun offer(cand: String) {
            if (out.size >= Suggestion.SLOTS) return
            val shown = matchCase(wordText, cand)
            if (shown.equals(wordText, ignoreCase = false) && shown == wordText) return
            if (shown.equals(wordText, ignoreCase = true) && shown == wordText) return
            if (out.any { it == shown }) return
            val low = lookup(cand.lowercase(Locale.ROOT))
            if (userBlocked(low)) return
            val ns = if (exclusiveEn) secondary?.model?.neverSuggest else model.neverSuggest
            if (ns != null && ns.blocks(low, suggestSwearWords, prevIndex) &&
                decoder.personal?.owns(cand) != true) return
            out.add(shown)
        }

        for (sib in ContextWords.siblings(if (exclusiveEn) "en" else model.language, lower)) offer(sib)

        if (model.language == "es" && !exclusiveEn) {
            spanishFixes[lower]?.let(::offer)
            spanishSplits[lower]?.let(::offer)
            SpanishEnclitics.fix(lower, model)?.let(::offer)
        } else if (model.language == "en" || exclusiveEn) {
            englishFixes[lower]?.let(::offer)
            suggestOnly[lower]?.let(::offer)
        }

        // Accented and unaccented single-mark variants in the model (e.g. público <-> publico <-> publicó).
        val unaccented = lower.map {
            when (it) {
                'á' -> 'a'; 'é' -> 'e'; 'í' -> 'i'; 'ó' -> 'o'; 'ú', 'ü' -> 'u'; 'ñ' -> 'n'
                'à', 'â', 'ä', 'ã', 'å' -> 'a'; 'è', 'ê', 'ë' -> 'e'; 'ì', 'î', 'ï' -> 'i'
                'ò', 'ô', 'ö', 'õ' -> 'o'; 'ù', 'û' -> 'u'; 'ç' -> 'c'
                else -> it
            }
        }.joinToString("")
        if (!exclusiveEn && unaccented != lower && model.index(unaccented) >= 0) offer(unaccented)
        val marks = mapOf('a' to "áàâ", 'e' to "éèê", 'i' to "íìî", 'o' to "óòô", 'u' to "úüù", 'n' to "ñ", 'c' to "ç")
        for (i in unaccented.indices) {
            if (exclusiveEn) continue
            val alts = marks[unaccented[i]] ?: continue
            for (m in alts) {
                if (model.code(m) == 0) continue
                val cand = unaccented.substring(0, i) + m + unaccented.substring(i + 1)
                if (cand != lower && model.index(cand) >= 0) offer(cand)
            }
        }

        // Frequent 1-edit neighbors (transposition, omission, insertion) if slots remain.
        if (out.size < Suggestion.SLOTS && lower.all { it.isLetter() }) {
            val neighbors = LinkedHashMap<String, Double>()
            val language = if (exclusiveEn) "en" else model.language
            fun check(cand: String) {
                if (cand == lower) return
                val idx = model.index(cand)
                if (idx >= 0) neighbors.putIfAbsent(cand, model.frequencyCost(idx).toDouble() -
                    (personalLanguage?.personalBonus(language, cand, prev, null) ?: 0.0) * 8.0)
            }
            for (i in 0 until lower.length - 1) {
                if (lower[i] != lower[i + 1]) {
                    check(lower.substring(0, i) + lower[i + 1] + lower[i] + lower.substring(i + 2))
                }
            }
            if (lower.length >= 3) {
                for (i in lower.indices) check(lower.removeRange(i, i + 1))
            }
            for (i in 0..lower.length) {
                for (c in 'a'..'z') check(lower.substring(0, i) + c + lower.substring(i))
            }
            for ((cand, _) in neighbors.entries.sortedWith(compareBy<Map.Entry<String, Double>> { it.value }.thenBy { it.key })) {
                offer(cand)
                if (out.size >= Suggestion.SLOTS) break
            }
        }
        return out
    }
    companion object {
        const val MAX_LENGTH = 32
        /** How far past its own touch area a likelier letter may reach, in dp, and the nats of odds
         * (ln of how many times likelier) it needs for each dp it claims (iOS letterReach, letterOddsPerPoint). */
        const val REACH = 5.0
        const val ODDS_PER_DP = .8
        // Words the strip offers in place of these, but space never puts in: each is a word too.
        val suggestOnly = mapOf("ill" to "I'll", "id" to "I'd", "were" to "we're", "wed" to "we'd",
            "well" to "we'll", "its" to "it's", "lets" to "let's", "hell" to "he'll", "shell" to "she'll")
        // Hex's own short lists, as iOS: a sentence's common first words, a clause's after a comma, and
        // the commonest words for next-word slots the model can't fill.
        private val sentenceStarters = mapOf("en" to listOf("I", "the", "I'm"), "es" to listOf("yo", "el", "la"),
            "de" to listOf("ich", "das", "die"), "nb" to listOf("jeg", "det", "vi"), "fr" to listOf("je", "le", "la"),
            "it" to listOf("io", "il", "la"), "pt" to listOf("eu", "o", "a"))
        private val clauseStarters = mapOf("en" to listOf("I", "but", "and"), "es" to listOf("que", "pero", "y"),
            "de" to listOf("und", "aber", "ich"), "nb" to listOf("og", "men", "jeg"), "fr" to listOf("et", "mais", "je"),
            "it" to listOf("e", "ma", "che"), "pt" to listOf("e", "mas", "que"))
        private val commonWords = mapOf("en" to listOf("the", "to", "and", "a", "I", "of"),
            "es" to listOf("de", "que", "y", "la", "el", "en"), "de" to listOf("und", "die", "der", "ich", "ist", "das"),
            "nb" to listOf("og", "i", "det", "er", "på", "som"), "fr" to listOf("de", "la", "et", "le", "je", "à"),
            "it" to listOf("di", "e", "che", "la", "il", "a"), "pt" to listOf("de", "a", "o", "que", "e", "em"))
        private val midSentenceMarks = ",;:)\"'\u201D\u2019\u2014"
        /** The word right before the cursor, or null inside a handle, path, address or number. */
        fun currentToken(before: CharSequence): String? {
            var start = before.length
            while (start > 0) {
                val c = before[start - 1]
                if (c.isLetter() || ((c == '\'' || c == '\u2019') && start < before.length && start >= 2 &&
                        before[start - 2].isLetter())) start-- else break
            }
            if (start == before.length) return null
            if (start > 0 && before[start - 1].let { it in "@/.#_-:" || it.isDigit() }) return null
            return before.substring(start).takeIf { it.first().isLetter() }
        }
        /** Marks that close a word and correct it as space does. */
        fun endsWord(c: Char) = c in ",.!?;:)\"\u201D"
        // A period after these makes an abbreviation ("approx.", "etc.", "sr.", "ud."), never a typo.
        private val abbreviations = ("approx appt apt assn asst ave blvd cf co corp dept dr eg est etc fig govt ie inc jr lb " +
            "lbs ltd misc mr mrs ms mt no nr oz pp prof pt rd sr st vol vs wk yr " +
            "sra srta dra ud uds vd vds pág pag núm num tel ej av avda cía dpto atte sres sras dña").split(' ').toSet()
        // Whether the next word starts a sentence: the start, a new line, or . ! ? (and closing quotes
        // or brackets) and a space, or Spanish opening ¿ / ¡ at a sentence start.
        fun startsSentence(before: String): Boolean {
            val last = before.lastOrNull() ?: return true
            if (last == '\n') return true
            if (last == '¿' || last == '¡') return startsSentence(before.trimEnd { it == '¿' || it == '¡' })
            if (!last.isWhitespace()) return false
            var rest = before.trimEnd { it.isWhitespace() && it != '\n' }
            val written = rest.lastOrNull() ?: return true
            if (written == '\n') return true
            rest = rest.trimEnd { it in "\"')]\u201D\u2019" }
            return rest.lastOrNull()?.let { it in ".!?" } ?: false
        }
        // After these German writes the noun with a capital ("das Haus", "im Haus", "mein Haus"), so
        // a word the books write both ways is a noun here (iOS GermanCapitals.determiners).
        private val germanDeterminers = ("der die das den dem des ein eine einen einem einer eines kein keine keinen keinem " +
            "keiner keines mein meine meinen meinem meiner meines dein deine deinen deinem deiner deines sein seine " +
            "seinen seinem seiner seines ihre ihren ihrem ihrer ihres unser unsere unseren unserem unserer unseres euer " +
            "eure euren eurem eurer eures dies dieser diese dieses diesem diesen jeder jede jedes jedem jeden im in am " +
            "zum zur vom beim ins ans").split(' ').toSet()
        // Hosts give a window of the text: compare its last 64 characters once both are that long.
        private fun sameText(a: String, b: String) =
            if (a.length >= 64 && b.length >= 64) a.takeLast(64) == b.takeLast(64) else a == b
        // `target` cased as `typed` was: all capitals, or a capital first letter unless `target` has internal capitals ("iPhone").
        private fun matchCase(typed: String, target: String) = when {
            typed.length >= 2 && typed.all { it.isUpperCase() } -> target.uppercase(Locale.ROOT)
            typed.firstOrNull()?.isUpperCase() == true && target.drop(1).none { it.isUpperCase() } ->
                target.replaceFirstChar { it.uppercase(Locale.ROOT) }
            else -> target
        }
        private val shorthand = "ok okay ty thx pls plz tmrw tbh idk imo imho lol lmao omg brb btw afaik fyi nvm rn irl jk np yw smh ikr ngl fr gg dm pr prs ci ui ux ios macos api apis url urls json sql ssh cli gpu cpu ram sdk hex wisp seer rune kit gonna wanna gotta kinda sorta yeah yep nope nah hey yo".split(' ').toSet()
        /** [text] with a smart apostrophe as the straight one the model and the personal dictionary store, so
         * a word typed with ’ completes and corrects as the same word typed with '. */
        private fun lookup(text: String) = text.replace('\u2019', '\'')
        // The word before the cursor, lowercase; an elided one without its apostrophe ("l'" as "l").
        fun previousWord(before: String) = before.trimEnd().takeLastWhile { it.isLetter() || it == '\'' || it == '\u2019' }
            .lowercase(Locale.ROOT).replace('\u2019', '\'').trimEnd('\'')

        /** Up to two preceding words before the cursor (`beforePrevious` to `previous`), stopping at
         * newlines or punctuation so cross-sentence boundaries never pollute trigram context. */
        fun previousTwoWords(before: String): Pair<String?, String?> {
            var end = before.length
            while (end > 0 && (before[end - 1] == ' ' || before[end - 1] == '\t')) end--
            if (end == 0) return null to null
            var start1 = end
            while (start1 > 0 && (before[start1 - 1].isLetter() || before[start1 - 1] == '\'' || before[start1 - 1] == '\u2019')) start1--
            val w1 = before.substring(start1, end).lowercase(Locale.ROOT).replace('\u2019', '\'').trimEnd('\'').ifEmpty { return null to null }
            var gap = start1
            while (gap > 0 && (before[gap - 1] == ' ' || before[gap - 1] == '\t')) gap--
            if (gap == start1 || gap == 0) return null to w1
            var start2 = gap
            while (start2 > 0 && (before[start2 - 1].isLetter() || before[start2 - 1] == '\'' || before[start2 - 1] == '\u2019')) start2--
            val w2 = before.substring(start2, gap).lowercase(Locale.ROOT).replace('\u2019', '\'').trimEnd('\'').ifEmpty { null }
            return w2 to w1
        }
        // The remainder of an elision must be one of the model's reasonably common words: its unigram
        // cost in eighths of a nat at most this. "uva" (93) and "insalata" (98) fit; the junk report's
        // "om" (99), "ae" (100), "ol" (104) and the rest (114 to 120) do not.
        private const val ELISION_REST_COST = 98
        // A run-together spelling the books list ("laltro", "lanno") is read as an elision only when the
        // word after it is much likelier: at least this many nats, about 1,450 times, since a books cost
        // already includes a 0.92-nat backoff. It sits between the lowest wanted case ("lanno", 8.55
        // nats) and the highest unwanted one ("noh", 8.05).
        private const val ELISION_MARGIN = 8.2
        // The only Italian words whose h an elision takes.
        private val ITALIAN_AVERE = setOf("ho", "hai", "ha", "hanno")
        // The articles and pronouns French and Italian elide before a vowel; a word starts after them.
        private val ELISIONS = mapOf(
            "fr" to setOf("c", "d", "j", "l", "m", "n", "s", "t", "qu", "jusqu", "lorsqu", "puisqu", "quoiqu", "presqu"),
            "it" to setOf("c", "d", "l", "m", "n", "s", "t", "v", "un", "all", "dall", "dell", "nell", "sull", "coll",
                "quest", "quell", "bell", "sant", "tutt", "nessun", "buon"))
        // Elisions that are also a masculine truncation, which takes no apostrophe ("un amico").
        private val TRUNCATIONS = mapOf("it" to setOf("un", "nessun", "buon"))
        // How much cheaper, in nats, the two words apart must be than an elided spelling to drop it
        // ("un'altro" by 5.25); words of either gender stay under it (the most, "un'ex", by 2.5).
        private const val TRUNCATION_MARGIN = 3.0
        fun boundary(c: Char?) = c == null || c.isWhitespace() || c in "([{“‘'«‹„¿¡\",;!?—–"
        /** Whether [before] ends in a word with no space after it yet ("up to", "you'll"): next words
         * follow it as if the space were typed, and a next word picked there puts that space in first. */
        fun endsBareWord(before: String) = before.lastOrNull()?.let { it.isLetter() || it == '\'' || it == '\u2019' } == true
    }
}
