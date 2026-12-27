package ly.anoma.hex.keyboard

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import java.util.concurrent.Executor
import ly.anoma.hex.speech.DictationEdit
import ly.anoma.hex.speech.DictationEdits
import ly.anoma.hex.speech.DictationText
import ly.anoma.hex.speech.Spoken
import ly.anoma.hex.speech.SpokenText
import ly.anoma.hex.typing.AdaptiveTouch
import ly.anoma.hex.typing.BilingualConfidence
import ly.anoma.hex.typing.BilingualMode
import ly.anoma.hex.typing.Correction
import ly.anoma.hex.usage.FixCategory
import ly.anoma.hex.usage.SwipeOutcome
import ly.anoma.hex.usage.PickKind
import ly.anoma.hex.usage.Usage
import ly.anoma.hex.usage.UsageField
import ly.anoma.hex.typing.FastTaps
import ly.anoma.hex.typing.KeyGrid
import ly.anoma.hex.typing.KeyPoint
import ly.anoma.hex.typing.LearnedWords
import ly.anoma.hex.typing.NeuralContext
import ly.anoma.hex.typing.NeuralLanguageModel
import ly.anoma.hex.typing.PendingKeep
import ly.anoma.hex.typing.PersonalLanguageModel
import ly.anoma.hex.typing.SpanishQuestionMarks
import ly.anoma.hex.typing.PersonalWords
import ly.anoma.hex.typing.OwnProfile
import ly.anoma.hex.typing.RememberedEmails
import ly.anoma.hex.typing.RetroactiveRepair
import ly.anoma.hex.typing.SelectionWrap
import ly.anoma.hex.typing.SmartQuotes
import ly.anoma.hex.typing.SpatialDecoder
import ly.anoma.hex.typing.Suggestion
import ly.anoma.hex.typing.SwipeReader
import ly.anoma.hex.typing.TypingModel
import ly.anoma.hex.typing.TypingPreferences
import ly.anoma.hex.typing.TypingWord

/** Keys in, text out: the current word, autocorrection and its undo, spaces, shift and the key pages.
 * It talks to the editor only through [KeyboardTextTarget] and to the views through [KeyboardSurface]. */
internal class KeyboardEngine(
    private val target: KeyboardTextTarget,
    private val feedback: TypingPreferences,
    private val layoutLanguage: () -> Spoken,
    /** The typing model's language, or null when the keys are only English's stand-in for a dictation language
     * with no layout: they keep English's keys and accents, but must not suggest or correct English words. */
    private val typingLanguage: () -> String?,
    private val loadDecoder: (String) -> SpatialDecoder,
    /** Reads Android's personal dictionary for a model; runs on [background]. */
    private val readPersonal: ((TypingModel) -> PersonalWords)? = null,
    private val background: Executor = Executor { it.run() },
    /** The bundled emoji words (Labs › Keyboard › Emoji suggestions), read lazily. */
    private val emoji: EmojiWords? = null,
    /** A swipe that can't be read ([swipeUnreadable]) went down: the strip says why, the first time in a field. */
    private val swipeUnavailable: () -> Unit = {},
    private val clock: () -> Long = { SystemClock.uptimeMillis() },
    private val main: Handler? = runCatching { Handler(Looper.getMainLooper()) }.getOrNull(),
    /** Labs › Learn from my fixes: what became of a tracked dictation. Null reports nothing; the tracker
     * only follows a dictation when [insertDictation] is told to learn. */
    private val learned: ((DictationEdit) -> Unit)? = null,
    /** Labs › Keyboard › Adaptive touch while it is on, else null. */
    private val adaptiveTouch: () -> AdaptiveTouch? = { null },
    /** Labs › Keyboard › Looser fast taps while it is on, else null. */
    private val fastTaps: () -> FastTaps? = { null },
    /** Labs › Keyboard › Learn new words: adds a spelling (and its model's language) to Android's personal dictionary. */
    private val learnWord: ((String, String) -> Unit)? = null,
    /** Labs › Keyboard › Learn your phrases: local per-language unigram/bigram counts while the lab is on. */
    private val personalLanguage: () -> PersonalLanguageModel? = { null },
    /** Labs › Keyboard › Smart Spanish predictions: offline neural next-word LSTM model. */
    private val neuralLanguage: (String) -> NeuralLanguageModel? = { null },
    /** User-blocked suggestions (long-pressed in the suggestion strip to never suggest again). */
    private val userBlocked: (String, String) -> Boolean = { _, _ -> false },
    private val onBlockWord: (String, String) -> Unit = { _, _ -> },
    /** Labs › Keyboard › Bilingual English: the shared language confidence (engine-owned, per IME process). */
    private val bilingualConfidence: () -> BilingualConfidence? = { null },
    /** Labs › Keyboard › Remember my details: the remembered addresses, remembering/forgetting one, and your
     * own profile name's parts for a person-name field. */
    private val rememberedEmails: () -> List<String> = { emptyList() },
    private val learnEmail: (String) -> Unit = {},
    private val forgetEmail: (String) -> Unit = {},
    private val ownParts: () -> List<String> = { emptyList() },
) {
    private companion object {
        /** The fix and the decoder's readings wait for this pause after the last key: working them out
         * costs a search (2 ms median, 16 ms p95 per letter on the API 31 emulator), so 40 ms keeps the
         * strip responsive without running that work on every key. */
        const val CHIP_PAUSE_MS = 40L
        /** Undo dictation stays this long unless something else happens first (iPhone Hex: 12 s). */
        const val UNDO_MS = 12_000L
    }
    private var pendingChip: Runnable? = null
    private val steady = SteadyStrip()
    var surface: KeyboardSurface? = null
    private val models = HashMap<String, SpatialDecoder>()
    private var word: TypingWord? = null
    private var editor: EditorInfo? = null
    // Whether the field reads words at all (suggestions, next words, swipes, tap correction) and whether it
    // also autocorrects on space and punctuation: a field asking for no suggestions keeps the words, not the fix.
    private var wordField = false
    // An email field (FieldTyping.email): no word of the model's is read or fixed there; the strip offers the
    // remembered addresses instead (Labs › Keyboard › Remember my details).
    private var emailField = false
    // A person-name field (FieldTyping.personName): its strip offers your own profile name part by part.
    private var personNameField = false
    // The last address handed to [learnEmail], so typing on does not hand the same one over again.
    private var lastLearnedEmail: String? = null
    private var correctingField = false
    // A URL or web search field (FieldTyping.exact): no double-space period, text replacement or nearby letter, and
    // a picked word's space gives way to any joining mark ("github." and "github/").
    private var exactField = false
    private var searchLikeField = false
    // A field that keeps its own text (TYPE_NULL, a terminal's): nothing can be read back or edited as text, so
    // delete, the cursor and Enter go in as key events.
    private var keyEventEditor = false
    // A field that asks not to be learned from (IME_FLAG_NO_PERSONALIZED_LEARNING): suggestions stay, but
    // nothing typed there is remembered (an undone correction, an emoji pick). Incognito is the same fence for
    // the whole keyboard: [fieldLearns] keeps what the field asked for, and [learnsTyping] adds the setting.
    private var fieldLearns = true
    var learnsTyping = true
        private set
    private var prefix = ""
    private var expectedCaret = -1
    private val pendingCarets = ArrayDeque<Int>()
    private var selectionSeq = 0
    internal val selectionStart get() = selStart
    internal val selectionEnd get() = selEnd
    // [speed]: how fast the corrected word was typed (Labs › Keyboard › Looser fast taps).
    private data class Undo(
        val language: String,
        val original: String,
        val replacement: String,
        val speed: Double = 0.0,
        val trailing: String = " ",
        /** The word before, when this undo restores it too. */
        val revised: Pair<String, String>? = null,
        /** The usage record's id, 0 when the study is off. */
        val usageId: Long = 0,
        /** Language confidence before this correction, restored when it is undone. */
        val confidenceBefore: Double? = null,
    ) {
        val committed get() = replacement + trailing
    }
    private var undo: Undo? = null
    // The strip as it was last shown, for the usage study's rank and candidates; never persisted.
    private var shownSlots: List<Suggestion?> = emptyList()
    // Next words are on the strip and the person has not picked one yet.
    private var nextPending = false
    // Whether this field may be recorded at all: the study is on, the field learns, and it is not private.
    private var usageAllowed = false
    private var usageField = UsageField.Other
    private var swipeUsageId = 0L
    private val editHistory = EditHistory()
    private var deletedUndo: String? = null
    private data class InspectedWord(
        val word: String,
        val beforeLen: Int,
        val afterLen: Int,
        val beforeWord: String,
        val anchorBefore: String,
        val anchorAfter: String,
    )
    private var inspected: InspectedWord? = null
    /** The word before, repaired once the next one showed it was misread (iOS RetroactiveWordRepair). */
    private val repair = RetroactiveRepair()
    /** A swipe just typed, waiting for the next word to tell whether another reading was the one. */
    private var swipeRepair: RetroactiveRepair.SwipeSnapshot? = null
    private var openingMarkUndo: Pair<String, String>? = null
    private data class WrapUndo(val wrapped: String, val original: String, val start: Int)
    private var wrapUndo: WrapUndo? = null
    // Labs › Keyboard › Learn new words: the spelling an undone autocorrection put back, the text before it then
    // ([before]) and right after it ([anchor]). It is learned only once that same word ends unchanged (space or a
    // closing mark); any delete, letter or other edit drops it, so holding Delete never teaches a typo.
    private val kept = PendingKeep()
    private val shift = ShiftState()
    private val symbolReturn = SymbolReturn()
    private var symbols = false
    private var more = false
    // A number, phone or date field's pad, or the number pad the symbol page's 1234 key opens.
    private var pad: Pad? = null
    // Whether the keys' emoji key was on the page the strip's Emoji tool mirrors (the letters).
    private var lastEmojiAvailable = true
    private var selStart = -1
    private var selEnd = -1
    // Labs › Keyboard › Hardware keyboard: the word a physical keyboard is typing is the editor's composing text,
    // replaced whole at each letter ([composeToTarget]), from [composingStart] in the field.
    private var composing = false
    private var composingStart = -1
    // Fase 2 step 3: a dictation's in-field preview is composing text too ([dictationPreview]), replaced whole
    // by the final commit. [dictationPreviewLost] is ours once something finished it as real text: the final
    // insertion then adds only what is not already in the field. Anchors are the field context the preview was
    // shaped against, kept so the final text shapes identically instead of against its own preview.
    private var dictationPreviewText: String? = null
    private var dictationPreviewLost: String? = null
    /** Which dictation (its MicCapture job) each of those belongs to: cancelling one dictation must never
     * clear another's still-pending preview state, and insertions only consume their own. */
    private var previewOwner = 0L
    private var lostOwner = 0L
    private var previewAnchorBefore: String? = null
    private var previewAnchorAfter: String? = null
    private var previewStandalone = false
    private var lostAnchorBefore: String? = null
    private var lostAnchorAfter: String? = null
    private var lostStandalone = false
    private var previewFailed = false
    // Labs › Keyboard › Korean layout: the jamo typed since the last commit, shown as composing text from [composingStart].
    private val hangul = HangulComposer()

    private fun recordExpectedCaret(caret: Int) {
        expectedCaret = caret
        if (caret < 0) { pendingCarets.clear(); return }
        if (pendingCarets.size >= 16) pendingCarets.removeFirst()
        pendingCarets.addLast(caret)
    }

    private fun advanceBefore(before: String, deleted: Int, inserted: String): String =
        (before.dropLast(deleted.coerceIn(0, before.length)) + inserted).takeLast(96)

    private fun sameAnchor(anchor: String?, current: String): Boolean {
        if (anchor == null) return false
        return if (anchor.length >= 64 && current.length >= 64) anchor.takeLast(64) == current.takeLast(64)
        else anchor == current
    }

    private fun wordBeforeCursorMatches(w: TypingWord, before: String? = null): Boolean {
        val token = w.token
        if (token.isEmpty() || secure) return false
        // A text the caller already read is used when it ends with the word: reading the field again waits on the app's
        // main thread for what the caller has. One that no longer does is a field that changed under it, read afresh.
        val window = before?.takeIf { it.endsWith(token) } ?: target.before(token.length + 16) ?: return false
        if (!window.endsWith(token)) return false
        if (window.length == token.length) return true
        return w.startsWord(window.dropLast(token.length))
    }

    private fun commitToTarget(text: String): Boolean {
        val started = Usage.nano()
        val seq = selectionSeq
        val hadKnown = selStart >= 0 && selEnd >= 0
        val base = minOf(selStart, selEnd)
        if (!target.commit(text)) { Usage.commit(started); return false }
        if (selectionSeq == seq && hadKnown) {
            val caret = base + text.length
            selStart = caret; selEnd = caret
        }
        Usage.commit(started)
        return true
    }

    /** Records a replacement after it went in, with the caret it left. The caret before it follows
     * from the lengths, so undo and redo can refuse to run if the field moved in between. */
    private fun recordEdit(before: String, after: String) {
        if (secure || keyEventEditor) return
        val afterCaret = if (selStart >= 0 && selStart == selEnd) selStart else return
        editHistory.record(before, after, afterCaret - after.length + before.length, afterCaret)
    }

    private fun recordTypingInsertion(text: String, newGroup: Boolean, cursorBefore: Int, cursorAfter: Int) {
        if (secure || keyEventEditor) return
        editHistory.recordInsertion(text, newGroup, cursorBefore, cursorAfter)
    }

    private fun recordTypingDeletion(text: String, cursorBefore: Int, cursorAfter: Int) {
        if (secure || keyEventEditor) return
        editHistory.recordDeletion(text, cursorBefore, cursorAfter)
    }

    private fun deleteBeforeTarget(length: Int, codePoints: Boolean = false): Boolean {
        val seq = selectionSeq
        val hadKnown = selStart >= 0 && selEnd >= 0 && selStart == selEnd
        val beforeCaret = selStart
        val ok = if (codePoints) target.deleteCodePointsBefore(length) else target.deleteBefore(length)
        if (!ok) return false
        if (selectionSeq == seq && hadKnown) {
            val delta = if (codePoints) 1 else length
            val caret = (beforeCaret - delta).coerceAtLeast(0)
            selStart = caret; selEnd = caret
        }
        return true
    }

    /** Sets [text] as the editor's composing text from [at] on: the word a physical keyboard is typing, which each letter
     * replaces whole and space or a mark replaces with what it spells. */
    private fun composeToTarget(text: String, at: Int): Boolean {
        val seq = selectionSeq
        if (!target.compose(text)) return false
        if (selectionSeq == seq) { selStart = at + text.length; selEnd = selStart }
        return true
    }

    /** The word a physical keyboard was composing is done: the editor keeps it as text, never as a stale region.
     * Ours (a dictation preview) becomes finished text the final insertion must not duplicate: see [dictationPreviewLost]. */
    private fun endComposing() {
        if (!composing) return
        composing = false; composingStart = -1; hangul.reset()
        dictationPreviewText?.let { lost ->
            dictationPreviewLost = lost; dictationPreviewText = null; lostOwner = previewOwner
            lostAnchorBefore = previewAnchorBefore; lostAnchorAfter = previewAnchorAfter; lostStandalone = previewStandalone
            previewAnchorBefore = null; previewAnchorAfter = null; previewStandalone = false; previewOwner = 0L
        }
        target.finishComposing()
    }

    /** Labs › Keyboard › Korean layout: [jamo] joins the syllables being composed (null takes the last jamo back), which
     * the editor shows as its composing text until space, a mark, Enter or a cursor move finishes them. */
    private fun composeHangul(jamo: Char?): Boolean {
        if (jamo == null && (!composing || hangul.isEmpty || hasSelection())) return false
        keyIn(); edited(); kept.drop(); undo = null; clearSpaces()
        if (hangul.isEmpty) { endComposing(); composing = true; composingStart = minOf(selStart, selEnd) }
        val shown = if (jamo != null) hangul.type(jamo) else hangul.backspace().orEmpty()
        val at = composingStart
        if (if (at >= 0) !composeToTarget(shown, at) else !target.compose(shown)) { resetTyping(); return true }
        recordExpectedCaret(if (at >= 0) at + shown.length else -1)
        if (shown.isEmpty()) endComposing()
        inputDone()
        return true
    }
    private fun hangulKey(text: String) = !symbols && !secure && !keyEventEditor && text.length == 1 &&
        HangulComposer.isJamo(text[0]) && layoutLanguage() == Spoken.Korean
    // Spaces, each remembered with the text before the cursor it left, so anything else in between
    // (another key, a tap in the text) cancels it: a space for double-space, a picked suggestion's
    // own space, and a space a pick held because the text after the cursor already separates it.
    private var spaceAnchor: String? = null
    private var spaceAt = 0L
    private var pickedAnchor: String? = null
    // With Labs › Keyboard › Punctuation after autocorrect on, the space an autocorrection or a text replacement typed
    // with its fix on space: a clause mark takes it as it takes a pick's ("keyboadr", space, "." gives "keyboard.").
    // A space typed after an unchanged word keeps it. Off, it is never set, so nothing changes.
    private var fixedAnchor: String? = null
    private var autoSpaceAnchor: String? = null
    private var heldAnchor: String? = null
    var secure = true
        private set
    // Undo dictation, as iPhone Hex's: the dictation just inserted and the text after it then, offered
    // back until the next edit, 12 s, or the cursor leaving its end, so the chip never does nothing.
    private data class Dictated(val text: String, val after: String)
    private var dictated: Dictated? = null
    private val dropDictation = Runnable { offerUndo(null) }
    private val continuation = DictationContinuation()
    // Labs › Learn from my fixes: the dictation just inserted, followed by anchors until it settles (60 s, a new
    // dictation, or leaving the field). It holds text only in memory and reports only what it saw in place.
    // Counting an outcome for the study is separate from learning from it: the study reads numbers only, and
    // its own gate (usageAllowed at settle time, itself off in private fields and incognito) decides.
    private val tracker = DictationTracker(target, clock) { edit ->
        // Learning follows the eligibility captured when the dictation went in (edit.learn), never the
        // settings at settle time; counting is the study's own gate.
        if (edit.learn) learned?.invoke(edit)
        if (usageAllowed) Usage.dictationOutcome(edit.outcome, edit.changedWords)
    }
    private val checkDictation = object : Runnable {
        override fun run() {
            tracker.observe()
            if (tracker.isTracking) main?.postDelayed(this, DictationTracker.checkInterval)
        }
    }
    private var dictationObservePending = false
    private val pendingDictationObserve = Runnable {
        dictationObservePending = false
        tracker.observe()
    }
    private fun flushDictationObserve() {
        if (!dictationObservePending) return
        dictationObservePending = false
        main?.removeCallbacks(pendingDictationObserve)
        tracker.observe()
    }
    // Keyboard › Swipe typing (SwipeTyping.kt). The word a swipe just typed, until anything else changes the text:
    // the strip offers its other readings, any of which takes its place, and delete takes it back.
    private data class Swiped(val word: String, val alternatives: List<String>, val usageId: Long = 0,
                              val confidenceBefore: Double? = null)
    private var swiped: Swiped? = null
    // The text before the cursor right after a swiped word: a letter, digit or opening mark tapped next goes in after
    // a space, as Gboard keeps one pending; closing marks go against the word (SpaceRules.JOINERS).
    private var swipeAnchor: String? = null
    // The word delete just took back and the text before the cursor then: the strip offers it again (Gboard).
    private var takenBack: Pair<String, String>? = null
    private val retries = SwipeRetries()
    /** A swipe is under way: from the touch becoming one until it ends. */
    var swiping = false
        private set
    /** The strip already said, in this field, that its swipes can't be read. */
    private var toldSwipe = false

    @JvmOverloads
    fun startInput(attribute: EditorInfo, keepState: Boolean = false) {
        if (keepState) {
            editor = attribute
            selStart = attribute.initialSelStart; selEnd = attribute.initialSelEnd
            return
        }
        flushDictationObserve()
        tracker.finish()
        edited()
        repair.resetForField()
        swipeRepair = null
        // The previous field's word, composing region and all, is gone with it.
        composing = false; composingStart = -1; hangul.reset()
        dictationPreviewText = null; dictationPreviewLost = null; previewOwner = 0L; lostOwner = 0L
        previewAnchorBefore = null; previewAnchorAfter = null; previewStandalone = false
        lostAnchorBefore = null; lostAnchorAfter = null; lostStandalone = false; previewFailed = false
        editor = attribute
        val field = FieldTyping.of(attribute.inputType, attribute.imeOptions, feedback.searchAutocorrect)
        secure = field.secure
        wordField = field.words
        emailField = field.email
        personNameField = field.personName
        lastLearnedEmail = null
        correctingField = field.corrects
        exactField = field.exact
        searchLikeField = field.searchLike
        keyEventEditor = field.keyEvents
        fieldLearns = field.learns
        learnsTyping = fieldLearns && !feedback.incognito
        confidence = bilingualConfidence()
        val fieldSig = attribute.packageName + "|" + (attribute.inputType and InputType.TYPE_MASK_CLASS)
        if (lastFieldSignature != null && lastFieldSignature != fieldSig) confidence?.attenuate(0.5)
        lastFieldSignature = fieldSig
        syncConfidenceGate()
        resetTyping(); word = null; clearSpaces(); forgetSwipe(); toldSwipe = false
        editHistory.clear(); deletedUndo = null; surface?.undoDelete(null)
        adaptive = adaptiveTouch(); adaptive?.beginSession()
        phrases = personalLanguage()
        fast = fastTaps()
        pad = Pad.of(attribute.inputType)
        symbols = pad != null
        more = false; shift.reset(); symbolReturn.reset()
        selStart = attribute.initialSelStart; selEnd = attribute.initialSelEnd
        configureUsage(field)
        refreshCaps(force = true)
    }

    fun updateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int) {
        if (tracker.isTracking) {
            val clearedToStart = newSelStart == 0 && newSelEnd == 0 && (oldSelStart > 0 || oldSelEnd > 0)
            val mainHandler = main
            if (mainHandler == null || tracker.needsInitialLocate || clearedToStart) {
                dictationObservePending = false
                mainHandler?.removeCallbacks(pendingDictationObserve)
                tracker.observe()
            } else {
                dictationObservePending = true
                mainHandler.removeCallbacks(pendingDictationObserve)
                mainHandler.postDelayed(pendingDictationObserve, 750L)
            }
        }
        selectionSeq++
        val prevEngineSelStart = selStart
        val prevEngineSelEnd = selEnd
        selStart = newSelStart; selEnd = newSelEnd
        dictated?.let { if (!undoable(it)) offerUndo(null) }
        if (oldSelStart != newSelStart || oldSelEnd != newSelEnd) {
            val externalMove = newSelStart != prevEngineSelStart || newSelEnd != prevEngineSelEnd
            if (externalMove || newSelStart != newSelEnd) afterRead = false
            if (deletedUndo != null && externalMove) {
                deletedUndo = null
                surface?.undoDelete(null)
            }
            if (expectedCaret >= 0) {
                if (newSelStart == expectedCaret && newSelEnd == expectedCaret) {
                    pendingCarets.clear()
                } else if (newSelStart != newSelEnd || oldSelStart == expectedCaret) {
                    adaptive?.forget(); resetTyping(); showStrip(emptyList())
                } else {
                    val idx = pendingCarets.indexOf(newSelStart)
                    if (idx >= 0) {
                        repeat(idx + 1) { pendingCarets.removeFirst() }
                    } else {
                        val lastUndo = undo
                        val activeWord = word?.takeIf { it.token.isNotEmpty() }
                        val matchesHost = when {
                            lastUndo != null -> endsWith(lastUndo.committed)
                            activeWord != null -> wordBeforeCursorMatches(activeWord)
                            else -> false
                        }
                        if (!matchesHost) {
                            adaptive?.forget(); resetTyping(); showStrip(emptyList())
                        } else {
                            expectedCaret = newSelStart
                            pendingCarets.clear()
                        }
                    }
                }
            }
            // The cursor left the word a swipe typed (or the place delete took it back from): its strip goes.
            val s = swiped; val back = takenBack
            if (!swiping && ((s != null && (newSelStart != newSelEnd || !endsWith(s.word))) ||
                    (back != null && (newSelStart != newSelEnd || !sameAnchor(back.second, before()))))) {
                forgetSwipe(); retries.forget(); showStrip(emptyList())
            }
            if (inspected != null && externalMove) {
                inspected = null
                showStrip(emptyList())
            }
            if (externalMove) wrapUndo = null
            if (externalMove && newSelStart == newSelEnd && newSelStart >= 0 && expectedCaret < 0 &&
                canInspectWordAtCursor()) {
                inspectWordAtCursor()
            }
            // Mid-word, our own echo cannot have changed what the field asks: the shift state was settled
            // when the word began, and re-asking costs a synchronous wait on the app's main thread per letter.
            if (externalMove || word?.token.isNullOrEmpty()) refreshCaps()
            // The strip's Undo/Redo tools follow the edit history and autocorrection state.
            if (feedback.keyboardTools && (undo != null || editHistory.canUndo || editHistory.canRedo)) surface?.toolsChanged()
        }
    }

    /** Whether the word at the cursor can own the strip: a prose field, with no word being typed, swipe,
     * undo or dictation keeping it. */
    private fun canInspectWordAtCursor() =
        wordField && !secure && !keyEventEditor && !symbols && pad == null && !swiping &&
            word?.token.isNullOrEmpty() && swiped == null && takenBack == null && dictated == null && deletedUndo == null

    private fun inspectWordAtCursor() {
        val w = word ?: return
        if (w.standIn || !target.connected) return
        val b = target.before(64).orEmpty()
        val a = target.after(64).orEmpty()
        val leftPart = b.takeLastWhile { it.isLetter() || it == '\'' || it == '\u2019' }
        val rightPart = a.takeWhile { it.isLetter() || it == '\'' || it == '\u2019' }
        val full = leftPart + rightPart
        if (full.length < 2 || full.none { it.isLetter() }) return
        val beforeWord = b.dropLast(leftPart.length)
        val charBefore = beforeWord.lastOrNull()
        val charAfter = a.drop(rightPart.length).firstOrNull()
        if (charBefore != null && (charBefore in "@/.#_-:" || charBefore.isDigit())) return
        if (charAfter != null && (charAfter in "@/.#_-:" || charAfter.isDigit())) return
        val alts = w.alternativesFor(full, beforeWord)
        if (alts.isEmpty()) return
        inspected = InspectedWord(full, leftPart.length, rightPart.length, b.dropLast(leftPart.length),
            b.takeLast(32), a.take(32))
        showStrip(alts.map { Suggestion(it, Suggestion.Kind.Word) })
    }

    /** The number row changed (Labs › Keyboard › Number row): the keys redraw with it at once. */
    fun numberRowChanged() { showPlane() }

    /** Labs › Keyboard › SwiftKey layout changed: the keys redraw with it, or without it, at once. */
    fun swiftKeyLayoutChanged() { showPlane() }

    /** Labs › Keyboard › Compact German layout changed: German's keys redraw with or without their umlaut keys. */
    fun compactGermanChanged() { showPlane() }
    fun hungarianQwertyChanged() { showPlane() }

    /** The local currency changed (Labs › Keyboard › Local currency): the ?123 page and d's held symbol
     * redraw with the phone's own. */
    fun localCurrencyChanged() { showPlane() }

    /** Suggest swear words changed: the current word's suggestions follow at once. */
    fun swearWordsChanged() {
        word?.let {
            it.suggestSwearWords = feedback.suggestSwearWords
            showSuggestions(it)
        }
    }

    fun letterSpacesChanged() {
        word?.let {
            it.letterSpaces = feedback.letterSpaces
            showSuggestions(it)
        }
    }

    fun shiftedWordsChanged() {
        word?.let {
            it.shiftedWords = feedback.shiftedWords
            showSuggestions(it)
        }
    }

    fun searchAutocorrectChanged() {
        val attr = editor ?: return
        val field = FieldTyping.of(attr.inputType, attr.imeOptions, feedback.searchAutocorrect)
        correctingField = field.corrects
        exactField = field.exact
        searchLikeField = field.searchLike
        word?.let(::showSuggestions)
    }

    private fun allowsCorrectionNow(beforeText: String? = null): Boolean {
        if (!correctingField) return false
        if (!searchLikeField) return true
        return !FieldTyping.looksLikeUrl(beforeText ?: before())
    }

    /** Labs › Keyboard › Emoji suggestions changed: the current word's strip follows at once,
     * reading the bundled list then if it was never read. */
    fun emojiSuggestionsChanged() { word?.let { showSuggestions(it) } }

    /** Labs › Keyboard › Keyboard tools (or Keyboard tools between words) changed: the strip's tools follow at once,
     * and a field with nothing before the cursor or a sentence's end before it asks for its predictions again
     * because its sentence starters depend on the labs. A word being typed, a swipe's readings and a word Delete
     * took back own the strip, so they are left alone. */
    fun keyboardToolsChanged() {
        val w = word
        if (w != null && w.token.isEmpty() && !secure && !symbols && !swiping &&
            swiped == null && takenBack == null && selStart == selEnd) {
            val b = before()
            if (b.isEmpty() || TypingWord.startsSentence(b)) showPredictions(b)
        }
        surface?.toolsChanged()
    }

    /** The clipboard changed: the strip's Paste tool comes or goes at once. */
    fun clipboardChanged() { surface?.toolsChanged() }

    /** Android's personal dictionary changed: every loaded language reads it again, off the main thread. */
    fun personalWordsChanged() { for (decoder in models.values) loadPersonal(decoder) }
    private fun loadPersonal(decoder: SpatialDecoder) {
        val read = readPersonal ?: return
        background.execute { decoder.personal = read(decoder.model) }
    }

    // The caps mode the field last answered, for this cursor, this mask and this edit: a space asks for the next words it
    // offers and again when the app reports the space, and getCursorCapsMode waits on the app's main thread like every
    // other call. Any edit of ours asks again ([edits]).
    private var capsCaret = -2
    private var capsMask = -1
    private var capsEdits = -1
    private var capsAnswer = false
    private var edits = 0
    /** Whether the field asks for a capital here (with Auto-capitalisation on), or caps lock is on: what shift would show. */
    private fun capsWanted(): Boolean {
        if (shift.locked) return true
        // Korean has no capitals: its shift doubles a consonant, so it never comes on by itself.
        if (!feedback.autoCapitalize || layoutLanguage() == Spoken.Korean) return false
        val mask = (editor?.inputType ?: 0) and
            (InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_CAP_WORDS or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        if (emojiQuery != null || secure || mask == 0) return false
        // A field that never told us where its cursor is has no "same cursor" to keep: ask it every time.
        if (selStart < 0) return target.capsMode(mask) != 0
        if (capsCaret == selStart && capsMask == mask && capsEdits == edits) return capsAnswer
        capsAnswer = target.capsMode(mask) != 0
        capsCaret = selStart; capsMask = mask; capsEdits = edits
        return capsAnswer
    }
    internal fun refreshCaps(force: Boolean = false) {
        val was = shift.uppercase
        shift.auto(capsWanted())
        if (force || was != shift.uppercase) showPlane()
    }
    private fun showPlane() {
        // A number, phone or date pad never draws a currency, so it never reads the phone's. The letters
        // page reads it for d's held symbol, as the ?123 page does for its $.
        surface?.showPage(KeyboardPage(layoutLanguage(), symbols, more, shift.uppercase, shift.locked, EnterKey.from(editor),
            FieldKind.of(editor?.inputType ?: 0), pad, feedback.numberRow,
            if (feedback.localCurrency && pad == null) LocalCurrency.local() else null, feedback.swiftKeyLayout,
            feedback.compactGerman, symbolsLocked = symbols && symbolReturn.locked, hungarianQwerty = feedback.hungarianQwerty))
        // The strip's Emoji tool follows the page (Labs › Keyboard › Keyboard tools): the keys' emoji key is
        // on the letters only, never on a symbol page or a pad.
        val emoji = emojiAvailable
        val changed = emoji != lastEmojiAvailable
        lastEmojiAvailable = emoji
        if (changed && feedback.keyboardTools) surface?.toolsChanged()
    }
    /** Shift went down: when text is selected, cycles its case (lower -> Title -> UPPER -> lower);
     * otherwise acts at once so a held shift and a letter type a capital. */
    fun shiftDown() {
        if (symbols) return
        if (target.connected && !secure && !keyEventEditor && hasSelection()) {
            val selected = target.selected()
            if (!selected.isNullOrEmpty() && selected.length <= 500) {
                val locale = word?.decoder?.model?.language?.let { java.util.Locale.forLanguageTag(it) }
                    ?: java.util.Locale.ROOT
                val next = ShiftState.cycleCase(selected, locale)
                if (next != null && next != selected) {
                    val start = if (selStart >= 0 && selEnd >= 0) minOf(selStart, selEnd) else -1
                    edited(); clearSpaces(); resetTyping()
                    target.beginBatch()
                    val committed = target.commit(next)
                    val selectedAgain = if (committed && start >= 0) target.setSelection(start, start + next.length) else false
                    target.endBatch()
                    if (committed) {
                        if (selectedAgain) {
                            selStart = start
                            selEnd = start + next.length
                        }
                        expectedCaret = -1
                        shift.reset()
                        showPlane()
                        inputDone()
                        return
                    }
                }
            }
        }
        shift.down(clock()); showPlane()
    }
    /** Shift lifted: releases a held shift or tap, never toggling symbol pages. */
    fun shiftUp() {
        val was = shift.uppercase
        shift.up()
        if (!symbols && was != shift.uppercase) showPlane()
    }
    /** Symbol page switch (=< and ?123 on row 3 of the symbol pages). */
    fun moreSymbols() {
        if (!symbols) return
        more = !more
        symbolReturn.onMoreSymbols()
        showPlane()
    }
    /** Cancels a held shift without locking or toggling symbol pages. */
    fun cancelShift() {
        if (!shift.held) return
        val was = shift.uppercase
        shift.typed()
        shift.up()
        if (!shift.locked) shift.auto(capsWanted())
        if (!symbols && was != shift.uppercase) showPlane()
    }
    private fun returnToLettersFromSymbols() {
        symbols = false; more = false; symbolReturn.reset(); shift.forgetTap(); refreshCaps(force = true)
    }
    /** ?123 and ABC. A word being typed goes along, as on Gboard and iPhone Hex: its strip stays, a mark on the
     * symbol page ends it as on the letters ("teh" ?123 "?" is "the?"), and back on the letters it goes on.
     * Double-tapping ?123 locks the symbol page until ABC is tapped. */
    fun mode() {
        if (shift.held) {
            shift.typed()
            shift.up()
            if (!shift.locked) shift.auto(capsWanted())
        }
        val wasPad = pad != null
        if (!wasPad) {
            val wasSymbols = symbols
            val nextSymbols = symbolReturn.onModeTap(wasSymbols, clock())
            if (wasSymbols && nextSymbols) { showPlane(); return }
            symbols = nextSymbols
        } else {
            symbols = !symbols
            symbolReturn.reset()
        }
        more = false; shift.forgetTap(); showPlane()
        val w = word
        if (w != null && w.token.isNotEmpty() && wordBeforeCursorMatches(w)) { showSuggestions(w); return }
        resetTyping()
        // Keep space anchors across ?123 / ABC toggles so punctuation typed on the symbol page
        // still takes a picked suggestion's (or autocorrect's) trailing space.
        if (wasPad) clearSpaces()
        showStrip(emptyList())
    }
    /** Back to the letters page from wherever (the emoji panel's and the symbol pad's ABC). */
    fun letters() {
        if (pad == null && !symbols) return
        adaptive?.forget(); resetTyping(); clearSpaces(); showStrip(emptyList())
        pad = null; symbols = false; more = false; symbolReturn.reset(); shift.forgetTap(); showPlane()
    }
    /** A pad's own switches: the phone pad's symbols and back, the symbol page's 1234 key. */
    fun pad(next: Pad) { adaptive?.forget(); resetTyping(); clearSpaces(); showStrip(emptyList()); pad = next; symbols = true; more = false; symbolReturn.reset(); showPlane() }
    /** The symbol pad's !?#: back to the symbol page. */
    fun symbolsPage() { adaptive?.forget(); resetTyping(); pad = null; symbols = true; more = false; symbolReturn.reset(); showPlane() }
    private fun resetTyping() {
        settleFix()
        endComposing()
        cancelChip(); word?.reset(); undo = null; openingMarkUndo = null; wrapUndo = null; inspected = null; expectedCaret = -1; pendingCarets.clear(); prefix = ""; kept.drop()
    }

    /** The study's gate for this field, for the service's session call and live setting changes. */
    fun usageAllowed(): Boolean = usageAllowed
    fun usageField(): UsageField = usageField
    fun usageChanged() = configureUsage()

    /** The study's gate for this field: on, learning, and neither private nor literal. */
    private fun configureUsage(field: FieldTyping? = null) {
        syncConfidenceGate()
        usageAllowed = Usage.enabled && (field?.learns ?: fieldLearns) && !secure && !keyEventEditor && !feedback.incognito
        usageField = when {
            field?.exact == true || exactField -> UsageField.Url
            FieldKind.of(editor?.inputType ?: 0) == FieldKind.Email -> UsageField.Email
            field?.words == true || wordField -> UsageField.Text
            else -> UsageField.Other
        }
    }

    /** One word the person typed and ended, for the suggestion and correction rates. */
    private fun countWord() {
        if (!usageAllowed) return
        val w = word ?: return
        if (w.token.isEmpty()) return
        Usage.wordTyped(w.decoder.model.language, usageField, w.token.length)
    }

    /** A correction not undone by the next word is kept, the closest thing to "the fix was right" we can know. */
    private fun settleFix() {
        val last = undo ?: return
        if (last.usageId > 0) Usage.fixKept(last.usageId)
        undo = null
    }

    /** A swipe's final state, settled once: kept at the next word, replaced, deleted or abandoned. */
    private fun settleSwipe(outcome: SwipeOutcome) {
        val s = swiped ?: return
        if (s.usageId > 0) Usage.swipeOutcome(s.usageId, outcome)
        swiped = null
    }

    private fun settleNext() {
        if (!nextPending) return
        nextPending = false
        if (usageAllowed) Usage.nextDismissed()
    }
    private fun clearSpaces() { spaceAnchor = null; pickedAnchor = null; fixedAnchor = null; autoSpaceAnchor = null; heldAnchor = null; swipeAnchor = null }

    // Labs › Keyboard › Adaptive touch while it is on: the word reads your own key centres once it has them.
    private var adaptive: AdaptiveTouch? = null
    // It learns only where autocorrect reads words: a field that takes corrections and lets Hex learn, never a password
    // or a terminal, with Autocorrect and Spatial autocorrect on and a typing model of the layout's own.
    private val teacher get() = adaptive?.takeIf {
        correctingField && learnsTyping && !secure && !keyEventEditor && feedback.autocorrect && feedback.spatial &&
            word?.standIn == false
    }
    /** Labs › Keyboard › Adaptive touch was turned on or off: the word in progress reads with it, or without it, now. */
    fun adaptiveTouchChanged() {
        adaptive?.save(); adaptive?.forget()
        adaptive = adaptiveTouch()
        word?.adaptive = adaptive
    }
    /** Labs › Keyboard › Incognito was turned on or off: the same gates a no-learning field uses stop or resume
     * at once, and what was learned before stays readable. */
    fun incognitoChanged() {
        learnsTyping = fieldLearns && !feedback.incognito
        syncConfidenceGate()
        configureUsage()
        if (!learnsTyping) {
            adaptive?.save(); adaptive?.forget()
            kept.drop()
            dictationObservePending = false; main?.removeCallbacks(pendingDictationObserve)
            tracker.drop()
        }
    }
    // Labs › Keyboard › Bilingual English: the shared language confidence for this IME process, frozen in
    // fields that may not be learned from (the same fence recordPhrase uses), so an incognito or secure
    // field neither updates nor reads another field's streak.
    private var confidence: BilingualConfidence? = null
    private var confidenceLearningEnabled = false
    private var lastFieldSignature: String? = null
    private fun syncConfidenceGate() {
        confidenceLearningEnabled = learnsTyping && !secure && !keyEventEditor && !exactField && feedback.bilingualEnglish
        confidence?.learningEnabled = confidenceLearningEnabled
    }
    private fun noteBilingual(w: TypingWord?, committed: String, mode: BilingualMode) {
        if (w == null || !confidenceLearningEnabled) return
        w.noteBilingualCommit(committed, mode)
    }
    private fun bilingualSnapshot(): Double? =
        if (confidenceLearningEnabled) confidence?.snapshot() else null
    private fun restoreBilingual(value: Double?) {
        if (value != null && confidenceLearningEnabled) confidence?.restore(value)
    }
    /** The snapshot [HexKeyboard] persists when the editor goes away (nothing when frozen here). */
    fun bilingualPersistSnapshot(): BilingualConfidence.Stored? =
        if (confidenceLearningEnabled) confidence?.persistSnapshot() else null

    private var phrases: PersonalLanguageModel? = null
    /** Labs › Keyboard › Learn your phrases was turned on or off. */
    fun learnPhrasesChanged() {
        phrases?.saveAsync()
        phrases = personalLanguage()
        word?.personalLanguage = phrases
    }
    /** Labs › Keyboard › Bilingual English was turned on or off. */
    fun bilingualEnglishChanged() {
        confidence = bilingualConfidence()
        syncConfidenceGate()
        val w = word ?: return
        w.bilingualConfidence = confidence
        w.secondary = secondaryDecoder(w.decoder.model.language, w.standIn)
        showSuggestions(w)
    }
    /** Labs › Keyboard › Smart Spanish predictions was turned on, off, or finished loading. */
    fun spanishNeuralLmChanged() {
        val w = word ?: return
        w.neuralLanguage = if (w.standIn) null else neuralLanguage(w.decoder.model.language)
        showSuggestions(w)
    }
    private fun secondaryDecoder(language: String, standIn: Boolean): SpatialDecoder? =
        if (feedback.bilingualEnglish && !standIn && language != "en")
            runCatching { models.getOrPut("en") { loadDecoder("en").also(::loadPersonal) } }.getOrNull()
        else null
    private fun recordPhrase(w: TypingWord?, contextBefore: String, committed: String) {
        val p = phrases ?: return
        if (w == null || w.standIn || !feedback.learnPhrases || !correctingField || !learnsTyping || secure || exactField || keyEventEditor) return
        val lang = w.decoder.model.language
        var starts = TypingWord.startsSentence(contextBefore)
        var (prev2, prev1) = if (starts) (null to null) else TypingWord.previousTwoWords(contextBefore)
        for (part in committed.split(' ')) {
            val clean = part.trim()
            if (clean.isEmpty()) continue
            val lower = clean.lowercase()
            if (!w.decoder.model.neverSuggest.blocks(lower, false, -1)) {
                // An exclusively English word is learned in the English bucket, not the primary's.
                val wordLang = if (w.secondary != null && w.isExclusiveSecondary(clean)) "en" else lang
                p.record(wordLang, prev1, clean, beforePrevious = prev2, sentenceStart = starts)
            }
            prev2 = prev1
            prev1 = lower
            starts = false
        }
    }
    // What a space, mark or Return tells Adaptive touch about the word it ends, [before] the text still ending in it: the
    // word as typed, or what autocorrect made of it ([fix]). Two words joined teach nothing, and neither does a word the
    // keys lost track of or, left as typed, one no dictionary has.
    private fun teachEnd(before: String, fix: Correction? = null) {
        val t = teacher ?: return
        val token = word?.token.orEmpty()
        if (token.isNotEmpty() && !before.endsWith(token)) return t.forget()
        // A word left as typed teaches only when a dictionary has it: a typo left in place would teach its misses.
        val known = token.isNotEmpty() && word?.knows(token) == true
        if (fix == null) return t.finish(token.ifEmpty { null }, before, known = known)
        if (' ' in fix.original && ' ' !in fix.replacement) return t.forget()
        val kept = fix.replacement == token || fix.replacement.endsWith(" $token")
        t.finish(token.ifEmpty { null }, before, if (kept) null else fix.replacement, ' ' in fix.original, known)
    }
    // Labs › Keyboard › Looser fast taps while it is on: fast taps read looser, tuned only where Adaptive touch learns.
    private var fast: FastTaps? = null
    private val tuner get() = fast?.takeIf {
        correctingField && learnsTyping && !secure && !keyEventEditor && feedback.autocorrect && feedback.spatial &&
            word?.standIn == false
    }
    /** Labs › Keyboard › Looser fast taps was turned on or off: the next taps read with it, or without it. */
    fun fastTapsChanged() { fast = fastTaps(); word?.fastTaps = fast }
    /** Looser fast taps' saved gain changed (reset in Settings, or its own step): the keys read with [saved] now. */
    fun fastTapsGainChanged(saved: Double) { fast?.retune(saved) }
    // A key went in now: how fast it came after the last one (0 with Looser fast taps off).
    private fun keyIn(): Double = fast?.key(clock()) ?: 0.0
    private fun forgetSwipe() { swiped = null; takenBack = null }
    private fun cancelChip() { pendingChip?.let { main?.removeCallbacks(it) }; pendingChip = null }
    fun configureTyping(keepWord: Boolean = false) {
        val typing = typingLanguage()
        // No model of its own: English's word list still gives the keys their geometry and your personal
        // dictionary, marked as a stand-in so none of English's words reach the strip or autocorrect. A layout
        // with keys of its own but no model yet (Русский) reads no words: its letters type as tapped.
        val layout = layoutLanguage()
        val language = typing ?: layout.layoutCode
        val standIn = typing == null
        confidence?.attach(language)
        literalLayout = typing == null && !layout.hasModel
        val active = word
        if (active != null && active.decoder.model.language != language) repair.resetForLanguage()
        if (wordField && keepWord && active != null && active.standIn == standIn && active.decoder.model.language == language &&
            active.spatial == feedback.spatial && active.token.isNotEmpty() && wordBeforeCursorMatches(active)) {
            active.addsCapitals = feedback.autoCapitalize
            showPlane(); showSuggestions(active); return
        }
        resetTyping()
        word = if (wordField && !literalLayout) {
            try {
                TypingWord(models.getOrPut(language) { loadDecoder(language).also(::loadPersonal) }, feedback.spatial)
                    .also {
                        it.standIn = standIn
                        it.suggestSwearWords = feedback.suggestSwearWords
                        it.letterSpaces = feedback.letterSpaces
                        it.shiftedWords = feedback.shiftedWords
                        it.addsCapitals = feedback.autoCapitalize
                        it.adaptive = adaptive
                        it.fastTaps = fast
                        it.personalLanguage = phrases
                        it.neuralLanguage = if (standIn) null else neuralLanguage(language)
                        it.repairMemory = repair
                        it.userBlocked = { candidate ->
                            userBlocked(language, candidate) ||
                                (feedback.bilingualEnglish && language != "en" && userBlocked("en", candidate))
                        }
                        it.secondary = secondaryDecoder(language, standIn)
                        it.bilingualConfidence = confidence
                    }
            } catch (_: java.io.IOException) { null } // The editor can still type if its assets cannot be read.
        } else null
        showPlane()
        showSuggestions(word)
    }

    /** Drops inactive language decoders and trims in-memory prefix/trie caches on Android memory pressure. */
    fun trimMemory(evictInactive: Boolean) {
        val keep = LinkedHashSet<String>(2)
        word?.decoder?.model?.language?.let(keep::add)
        word?.secondary?.model?.language?.let(keep::add)
        if (evictInactive) {
            models.keys.retainAll(keep)
            TypingModel.trimMemory(keep)
        } else {
            models.values.forEach { it.model.trimCaches() }
        }
    }

    // The strip while a word is typed: completions at once, then, after a pause, the model's whole
    // strip with what space will put in. A fix you turned down twice shows as a plain word. Words keep
    // their slots from one strip to the next while the same word is typed ([SteadyStrip]).
    private fun showSuggestions(w: TypingWord?) {
        cancelChip()
        if (w != null && w.token.isNotEmpty()) {
            // A stand-in's strip already is the finished one: nothing there changes after the pause.
            // A field that asked for no suggestions of its own gets no fix: space leaves its words alone.
            // With Keyboard › Autocorrect off the near words still come, as plain words space never puts in.
            val pause = allowsCorrectionNow() && !w.standIn && canEndWord()
            val token = w.token
            val typed = shown(Suggestion(token, Suggestion.Kind.Typed))
            showWord(token, Suggestion.withEmoji(w.strip(autocorrect = false, useNeural = !pause).map(::shown), emojiFor(w)),
                if (pause) typed else null, early = pause)
            if (!pause) return
            val fixes = feedback.autocorrect
            pendingChip = Runnable {
                pendingChip = null
                if (word === w && w.token == token) {
                    val started = Usage.nano()
                    val slots = w.strip(fixes, nearWords = true).map {
                        if (it.kind == Suggestion.Kind.Fix && feedback.blocked(w.decoder.model.language, token, it.text))
                            Suggestion(it.text, Suggestion.Kind.Word) else it
                    }.map(::shown)
                    Usage.strip(started)
                    showWord(token, Suggestion.withEmoji(slots, emojiFor(w)), typed)
                }
            }.also { main?.postDelayed(it, CHIP_PAUSE_MS) ?: it.run() }
            return
        }
        val b = if (w != null && !symbols && selStart == selEnd) before() else null
        showPredictions(if (b != null && w?.startsWord(b) == true && TypingWord.boundary(b.lastOrNull())) b else null)
    }
    /** The word being typed's strip, its words kept in their slots ([SteadyStrip]). */
    private fun showWord(token: String, slots: List<Suggestion>, typed: Suggestion?, early: Boolean = false) {
        val arranged = steady.arrange(token, slots, typed, early)
        shownSlots = arranged
        nextPending = false
        surface?.shown(arranged)
    }
    /** Any other strip (next words, a swipe's, nothing): the next word's strip is laid out afresh. */
    private fun showStrip(slots: List<Suggestion>) {
        steady.forget()
        shownSlots = Suggestion.place(slots)
        surface?.suggestions(slots)
    }
    /** The current word's emoji when Labs › Keyboard › Emoji suggestions is on and the word names
     * one. The bundled list is read off the main thread the first time; once it is in memory this
     * word's strip is shown again. */
    private fun emojiFor(w: TypingWord): String? {
        if (w.standIn || !feedback.emojiSuggestions) return null
        val list = emoji ?: return null
        val hit = list.match(w.token, w.decoder.model.language)
        if (hit == null && !list.requested) list.load {
            // A pending autocorrect runnable draws this word again with the emoji when it fires.
            // Re-rendering now would cancel and restart its delay, flickering the Fix chip.
            val refresh = Runnable {
                if (pendingChip == null && word === w && w.token.isNotEmpty() && feedback.emojiSuggestions)
                    showSuggestions(w)
            }
            main?.post(refresh) ?: refresh.run()
        }
        return hit
    }

    /** Next words for the text before the cursor, capitalised as shift would be. An empty field with
     * Keyboard tools on leaves the strip's line to the tools instead of sentence starters, and so does a
     * sentence's end with Labs › Keyboard › Keyboard tools between words on too. */
    /** Labs › Keyboard › Remember my details: the complete address [b] ends with, in a field Hex may learn from,
     * is remembered once (typing on in the same field hands it over no more). Never a password, incognito or
     * TYPE_NULL field, and never while the lab is off. */
    private fun learnCompleteEmail(b: String) {
        if (!feedback.rememberEmails || !learnsTyping || secure || keyEventEditor) return
        val email = RememberedEmails.completeAtEnd(b) ?: return
        if (email.equals(lastLearnedEmail, ignoreCase = true)) return
        lastLearnedEmail = email
        learnEmail(email)
    }

    /** An email field's strip: the remembered addresses completing the token before the cursor (all of them,
     * newest first, in an empty field), so a pick replaces that token — no space follows an address. */
    private fun showEmailSuggestions(bText: String? = null) {
        val b = bText ?: before()
        learnCompleteEmail(b)
        if (!feedback.rememberEmails || secure || keyEventEditor) { showStrip(emptyList()); return }
        val token = RememberedEmails.tokenBefore(b)
        showStrip(RememberedEmails.completions(token, rememberedEmails()).map { Suggestion(it, Suggestion.Kind.Word) })
    }

    /** Labs › Keyboard › Remember my details toggled while the keyboard is up: an email field's strip follows. */
    fun rememberEmailsChanged() { if (emailField) showEmailSuggestions() else if (personNameField) showPredictions(before()) }

    private fun showPredictions(before: String?) {
        // An email field's strip is the remembered addresses', never the model's next words; in any other
        // field an address just ended is remembered here, where words end.
        if (emailField) { showEmailSuggestions(before); return }
        if (before != null) learnCompleteEmail(before)
        // A person-name field offers your own name part by part (Labs › Keyboard › Remember my details, from
        // your device profile): the next part after the parts already typed, so the field gets "Ernesto", then
        // "Martínez", then "Gómez", and stops wherever the user stops — a given-name-only field never receives
        // the surnames. Someone else's name (no match) falls through to the ordinary suggestions.
        if (personNameField && feedback.rememberEmails) {
            val next = OwnProfile.nextPart(ownParts(), before ?: before())
            if (next != null) {
                showStrip(listOf(Suggestion(next, Suggestion.Kind.Next)))
                nextPending = usageAllowed
                return
            }
        }
        val w = word
        val slots = if (w != null && before != null && !symbols && canEndWord() &&
            !KeyboardTools.showsInEmptyField(feedback.keyboardTools, before) { afterOnce() } &&
            !KeyboardTools.showsAfterSentence(feedback.keyboardTools && feedback.toolsBetweenWords, before))
            w.predictions(before, capitalize = capsWanted()).map { shown(Suggestion(it, Suggestion.Kind.Next)) } else emptyList()
        showStrip(slots)
        nextPending = usageAllowed && slots.any { it.kind == Suggestion.Kind.Next }
        if (nextPending) Usage.nextShown()
    }

    /** A slot as the strip shows it: with Labs › Keyboard › Smart quotes on, a word shows the ’ it
     * will insert ("I'm" shows "I’m"). A pick runs [smartWord] over this text again, which leaves a
     * curly apostrophe unchanged. */
    private fun shown(slot: Suggestion) =
        if (smartQuotesHere()) Suggestion(SmartQuotes.word(slot.text), slot.kind) else slot
    private fun before() = if (secure) "" else target.before(96).orEmpty()
    /** The text before the cursor for Labs › Keyboard › Automatic ¿ and ¡: enough to rewrite a whole
     * sentence (and undo that rewrite) without opening the mark in the middle of a word. */
    private fun beforeOpeningContext() =
        if (secure) "" else target.before(SpanishQuestionMarks.MAX_CLAUSE + 8).orEmpty()
    private fun endsWith(suffix: String, knownBefore: String? = null): Boolean {
        if (secure) return false
        if (knownBefore != null && knownBefore.length >= suffix.length) return knownBefore.endsWith(suffix)
        return target.before(suffix.length) == suffix
    }
    /** Whether text is selected, from the selection the field last reported ([updateSelection], or its own when the
     * keyboard started on it): getSelectedText waits on the app's main thread (up to 2 s), so it is asked only while
     * that selection is unknown, either end below 0. */
    private fun hasSelection() = if (selStart >= 0 && selEnd >= 0) selStart != selEnd
        else !secure && target.selected()?.isNotEmpty() == true
    // The text after the cursor for one key press: getTextAfterCursor waits on the app's main thread (up to 2 s),
    // and one press asked up to three times (canEndWord, then the strip's fix and its tools).
    private var afterRead = false
    private var afterText: String? = null
    private fun afterOnce(): String? {
        if (!afterRead) { afterRead = true; afterText = target.after(1) }
        return afterText
    }
    private fun canEndWord() = !secure && (afterOnce()?.firstOrNull()?.let {
        !it.isLetterOrDigit() && it !in "'’_/@#"
    } ?: true)
    /** What the word-before repair may read now: a prose field that corrects, nothing selected, and the
     * text after the cursor as t-1 left it. Labs › Keyboard › Fix the word before you decides whether it runs. */
    private fun repairPolicy(): RetroactiveRepair.Policy {
        val swipe = swipeRepair
        swipeRepair = null
        return RetroactiveRepair.Policy(
            allowed = feedback.retroactiveRepair && feedback.autocorrect && allowsCorrectionNow() &&
                !secure && !exactField && !keyEventEditor,
            selection = hasSelection(),
            after = afterOnce(),
            field = repair.fieldEpoch,
            now = clock(),
            blocked = { language, wrong, right -> feedback.blocked(language, wrong, right) },
            swipe = swipe,
        )
    }
    private fun inputDone() {
        val was = shift.uppercase
        shift.typed()
        if (was != shift.uppercase) showPlane()
    }
    /** The letter a touch near a key's edge types: the key it landed on, or a neighbour within
     * TypingWord.REACH dp ([near], distances in dp) that the word list makes clearly likelier next. Only
     * while autocorrect is on in a word field on the letters page, never in a URL field, and never with caps lock. */
    fun likelierLetter(hit: Char, near: Map<Char, Double>, keys: Collection<Char>): Char {
        val w = word ?: return hit
        if (emojiQuery != null || w.standIn || exactField || near.isEmpty() || symbols || shift.locked || !feedback.autocorrect || !target.connected) return hit
        return w.likelierKey(hit, near, keys)
    }
    /** Shift as the keys show it: letters type capitals while it is on or held. */
    val uppercase get() = shift.uppercase

    /** Labs › Keyboard › Emoji search's query while its field is open: every key types into it instead of the app's
     * field, and nothing typed there is suggested, corrected, learned or remembered ([searchEmoji]). */
    var emojiQuery: EmojiQuery? = null
        private set

    /** The emoji search opened ([query]) or closed (null): the word in progress ends, and shift follows the search
     * (no capital to start it) or the field again. */
    fun searchEmoji(query: EmojiQuery?) {
        emojiQuery = query
        adaptive?.forget(); resetTyping(); clearSpaces(); showStrip(emptyList())
        refreshCaps(force = true)
    }

    /** A pick from the emoji search goes into the app's field, as a pick from the panel does. */
    fun typeIntoField(value: String) {
        val query = emojiQuery
        emojiQuery = null
        try { type(value) } finally { emojiQuery = query }
    }

    /** While the emoji search is open, [text] goes into its query: true when it did. */
    private fun searched(text: String): Boolean {
        val query = emojiQuery ?: return false
        query.type(text); inputDone()
        return true
    }

    /** Whether the keys' emoji key is there to open the panel: on the letters page only, never on the
     * symbol pages or a number, phone or date pad, where it is the pad key or absent. */
    val emojiAvailable get() = pad == null && !symbols

    /** A letter key typed [text] at (x, y) on [grid]'s keys; [explicit] when it was a held option, [aimed] false when the
     * touch slid onto the key, so where it went down says nothing of where you aim. */
    fun letter(text: String, x: Double, y: Double, grid: KeyGrid, explicit: Boolean = false, aimed: Boolean = true) {
        if (searched(text)) return
        if (!target.connected) return
        if (hangulKey(text) && composeHangul(text[0])) return
        val speed = keyIn()
        settleNext()
        settleSwipe(SwipeOutcome.Kept)
        val w = word
        val midWord = w != null && !symbols && text.length == 1 && text[0].isLetter() && w.token.isNotEmpty() && !hasSelection()
        edited(invalidateAfter = !midWord); kept.drop()
        if (usageAllowed) Usage.keyTyped()
        if (w == null || symbols || text.length != 1 || !text[0].isLetter()) { type(text); return }
        settleFix(); openingMarkUndo = null; wrapUndo = null
        if (w.token.isEmpty()) {
            val b = takeHeldSpace(before())
            prefix = b.takeLast(40); w.reset(b)
            if (!w.startsWord(b) || !canEndWord()) { type(text); return }
        }
        clearSpaces()
        if (w.token.length >= TypingWord.MAX_LENGTH) { type(text); return }
        val start = if (expectedCaret >= 0) expectedCaret else minOf(selStart, selEnd)
        val newGroup = w.token.isEmpty()
        val selected = if (hasSelection()) target.selected().orEmpty() else ""
        recordExpectedCaret(if (start >= 0) start + text.length else -1)
        if (commitToTarget(text)) {
            if (selected.isNotEmpty()) recordEdit(selected, text)
            else if (start >= 0) recordTypingInsertion(text, newGroup, start, start + text.length)
            if (explicit) { w.explicit(text); teacher?.untapped() }
            else { w.letter(text, x, y, grid, speed); teacher?.typed(text.single(), x, y, grid, aimed) }
            showSuggestions(w)
        } else resetTyping()
        inputDone()
    }
    /** Labs › Keyboard › Hardware keyboard: whether a physical keyboard's letters and spaces are typed through the word
     * model here — a plain word field whose language has a typing model of its own. A password field, an email, URL or
     * no-suggestion field, a terminal's own text, a number pad and a language English only stands in for all keep their
     * keys exactly as they were: Hex reads none of them. */
    val hardwareTyping get() = correctingField && !secure && !keyEventEditor && !symbols && !literalLayout &&
        word?.standIn == false && target.connected

    /** Labs › Keyboard › Hardware keyboard: [text] is one letter typed on a physical keyboard, as its layout made it (a
     * capital, an accent). It joins the word in progress as the editor's composing text, so the strip offers its fixes
     * and space or a mark puts one in. False when Hex must not type it — no model, no editor, or a caret inside a word
     * Hex didn't start — and the app's own key handling types it as it always did. */
    fun hardwareLetter(text: String): Boolean {
        if (!hardwareTyping || text.length != 1 || !text[0].isLetter()) return false
        val w = word ?: return false
        var b = ""
        if (w.token.isEmpty()) {
            b = before()
            if (!w.startsWord(b) || !canEndWord()) { resetTyping(); return false }
        } else if (!wordBeforeCursorMatches(w)) {
            resetTyping(); return false
        }
        edited(); kept.drop(); undo = null
        if (w.token.isEmpty()) {
            b = takeHeldSpace(b)
            prefix = b.takeLast(40); w.reset(b)
        }
        clearSpaces()
        // Longer than the word the keys read: the letter goes in as text, and the word in progress is left as typed.
        if (w.token.length >= TypingWord.MAX_LENGTH) { type(text); return true }
        val at = when {
            composing && composingStart >= 0 -> composingStart
            expectedCaret >= 0 -> expectedCaret
            else -> minOf(selStart, selEnd)
        }
        // The editor never said where its cursor is: the letter is committed as text, and space still reads the spelling
        // from the text before it.
        if (at < 0) {
            if (!commitToTarget(text)) { resetTyping(); return false }
        } else if (composeToTarget(w.token + text, at)) {
            composing = true; composingStart = at
            recordExpectedCaret(at + w.token.length + text.length)
        } else {
            resetTyping(); return false
        }
        w.hardwareLetter(text)
        showSuggestions(w)
        inputDone()
        return true
    }

    /** Backspace on a physical keyboard: while a word is composing its last letter goes; otherwise it is the keys'
     * own Delete, which reverts a correction still right before the cursor first ("teh" comes back from "the "). */
    fun hardwareBackspace(): Boolean {
        if (!hardwareTyping) return false
        val w = word
        if (composing && w != null && w.token.isNotEmpty() && !hasSelection()) {
            edited(); kept.drop(); clearSpaces()
            w.pop()
            if (w.token.isEmpty()) {
                deleteBeforeTarget(1, codePoints = true)
                endComposing()
                showStrip(emptyList())
            } else {
                composeToTarget(w.token, composingStart)
                recordExpectedCaret(composingStart + w.token.length)
                showSuggestions(w)
            }
            return true
        }
        delete()
        return true
    }

    /** A key that ends the word in progress (Enter, Tab, an arrow, a shortcut): its composing text is finished as typed —
     * never corrected — and the app takes the key as its own. */
    fun hardwareFinish() {
        if (!composing) return
        word?.token?.takeIf { it.isNotEmpty() }?.let { noteBilingual(word, it, BilingualMode.SPACE) }
        resetTyping(); clearSpaces(); showStrip(emptyList())
    }

    // A space a pick held goes in before the next word starts; returns the text before the cursor.
    private fun takeHeldSpace(before: String): String {
        val held = sameAnchor(heldAnchor, before)
        if (!held && !sameAnchor(swipeAnchor, before)) return before
        heldAnchor = null; swipeAnchor = null
        if (!commitToTarget(" ")) return before
        if (expectedCaret >= 0) recordExpectedCaret(expectedCaret + 1)
        return advanceBefore(before, 0, " ")
    }
    private fun replace(old: String, new: String, knownBefore: String? = null): Boolean {
        if (secure || !target.connected) return false
        // A physical keyboard's word is composing text: it becomes plain text before it is replaced, so the delete and
        // the commit act on what the editor holds.
        endComposing()
        // With a non-empty selection deleteSurroundingText would remove text outside the selection.
        if (hasSelection() || (old.isNotEmpty() && !endsWith(old, knownBefore))) return false
        val started = Usage.nano()
        val seq = selectionSeq
        val hadKnown = selStart >= 0 && selEnd >= 0
        val base = selStart
        target.beginBatch()
        val ok = try {
            (old.isEmpty() || target.deleteBefore(old.length)) && target.commit(new)
        } finally { target.endBatch() }
        Usage.commit(started)
        if (ok && selectionSeq == seq && hadKnown) {
            val caret = (base - old.length).coerceAtLeast(0) + new.length
            selStart = caret; selEnd = caret
        }
        return ok
    }

    /** A strip slot was tapped. What was typed, a fix or a word goes in with its space, unless the text
     * after the cursor already starts with a space or closing mark: then the space waits for the next
     * key that starts a word. A space right after a picked word is swallowed (it still counts towards
     * double-space), and a closing mark takes its place (in a URL field, also / and the other joiners).
     * A next word picked right after a word with no space yet ("up to‸ best") puts that space in first,
     * where the strip offers next words ([showPredictions]: nothing letter-like after the cursor, so never
     * inside a word); and a word being typed with a letter after the cursor (Gmail's Smart Compose text)
     * goes in with its space before that text rather than a tap that does nothing. */
    fun pickSuggestion(text: String) {
        // An email field has no word of the model's: the pick replaces the address token before the cursor
        // and is itself remembered, with no space after it.
        if (emailField) {
            edited()
            if (!feedback.rememberEmails || secure || keyEventEditor || !target.connected) return
            val b = before()
            val token = RememberedEmails.tokenBefore(b)
            if (replace(token, text, b)) {
                recordEdit(token, text)
                if (learnsTyping) { lastLearnedEmail = text; learnEmail(text) }
                resetTyping()
                showEmailSuggestions()
                inputDone()
            }
            return
        }
        // Your own name's next part (a person-name field's offer): it goes in with its space, so the following
        // part is offered at once, whether or not this field has a typing model.
        if (personNameField && feedback.rememberEmails) {
            val b = before()
            if (text == OwnProfile.nextPart(ownParts(), b)) {
                edited()
                if (secure || keyEventEditor || !target.connected || hasSelection() || !canEndWord()) return
                val inserted = if (SpaceRules.separates(afterOnce())) text else "$text "
                if (replace("", inserted)) {
                    recordEdit("", inserted)
                    recordPhrase(word, b, text)
                    resetTyping()
                    showPredictions(before())
                    inputDone()
                }
                return
            }
        }
        val w = word ?: return
        val insp = inspected
        if (insp != null) {
            inspected = null
            edited()
            if (secure || keyEventEditor || !target.connected) return
            val bNow = target.before(insp.beforeLen).orEmpty()
            val aNow = target.after(insp.afterLen).orEmpty()
            if ((insp.beforeLen > 0 && bNow != insp.anchorBefore.takeLast(insp.beforeLen)) ||
                (insp.afterLen > 0 && aNow != insp.anchorAfter.take(insp.afterLen))) {
                showStrip(emptyList())
                return
            }
            val committed = smartWord(text)
            val seq = selectionSeq
            val hadKnown = selStart >= 0 && selEnd >= 0
            val base = minOf(selStart, selEnd)
            target.beginBatch()
            val ok = try {
                (insp.beforeLen == 0 && insp.afterLen == 0 || target.deleteSurrounding(insp.beforeLen, insp.afterLen)) &&
                    target.commit(committed)
            } finally { target.endBatch() }
            if (ok) {
                if (selectionSeq == seq && hadKnown) {
                    val caret = (base - insp.beforeLen).coerceAtLeast(0) + committed.length
                    selStart = caret; selEnd = caret
                }
                recordEdit(insp.word, committed)
                resetTyping()
                // The caret stays before the word's existing separator. Give the next-word model that
                // separator, so picking an alternative offers what can follow it at once.
                val after = insp.beforeWord + committed
                val separator = aNow.firstOrNull()?.takeIf { it.isWhitespace() }
                showPredictions(if (separator != null) after + separator else if (aNow.isEmpty()) "$after " else after)
                if (feedback.keyboardTools) surface?.toolsChanged()
                inputDone()
            }
            return
        }
        swipeRepair = null
        if (pickSwiped(text)) return
        edited()
        if (secure || (symbols && w.token.isEmpty())) return
        val old = w.token
        val b = before()
        if (old.isNotEmpty() && !wordBeforeCursorMatches(w, b)) { resetTyping(); showStrip(emptyList()); return }
        val lead = old.isEmpty() && canEndWord() && !w.startsWord(b) && TypingWord.endsBareWord(b)
        // A next word goes in only where the strip offers next words: never before a letter, as inside a word.
        if (old.isEmpty() && (!canEndWord() || (!lead && !w.startsWord(b)))) return
        val holds = SpaceRules.separates(afterOnce())
        clearSpaces()
        val committed = smartWord(text)
        // Adaptive touch: a pick of the same length teaches the letters it changed, and tapping what was typed over the
        // fix space would make teaches all of them.
        teacher?.let { t ->
            if (old.isNotEmpty()) t.picked(old, text, overCorrection = text == old && feedback.autocorrect && correctingField &&
                w.replacement() != null, before = b)
        }
        // Labs › Keyboard › Learn new words: what was typed, tapped as typed, is a spelling you keep.
        val keptBefore = if (old.isNotEmpty() && sameSpelling(text, old)) b.dropLast(old.length) else null
        val inserted = (if (lead) " " else "") + (if (holds) committed else "$committed ")
        if (replace(old, inserted, b)) {
            recordEdit(old, inserted)
            if (keptBefore != null) learn(w, old, keptBefore)
            if (usageAllowed) {
                val rank = shownSlots.indexOfFirst { it?.text == text } + 1
                val kind = shownSlots.getOrNull(rank - 1)?.kind
                Usage.pick(PickKind.of(kind), rank, shownSlots.mapNotNull { it?.text }, old, text,
                    TypingWord.previousWord(b.dropLast(old.length.coerceAtMost(b.length))).takeIf { it.isNotEmpty() },
                    w.decoder.model.language, usageField)
                if (kind == Suggestion.Kind.Next) { Usage.nextPicked(); nextPending = false }
            }
            recordPhrase(w, if (old.isNotEmpty()) b.dropLast(old.length) else b, committed)
            noteBilingual(w, committed, BilingualMode.PICK)
            // Looser fast taps: a correction picked for a fast word says its taps strayed further than they were read.
            if (old.isNotEmpty()) tuner?.picked(old, text, w.speed)
            resetTyping()
            val after = advanceBefore(b, old.length, inserted)
            if (holds) heldAnchor = after else pickedAnchor = after
            showPredictions(after)
            if (feedback.keyboardTools) surface?.toolsChanged()
            inputDone()
        }
    }

    /** Long-pressing a suggestion in the strip blocks it for the active language, forgets it from the
     * personal phrase model, and refreshes the strip immediately. */
    fun blockSuggestion(suggestion: String) {
        // An email field has no word: long-pressing an address forgets it instead.
        if (emailField) {
            if (RememberedEmails.isAddress(suggestion)) {
                forgetEmail(suggestion)
                if (suggestion.equals(lastLearnedEmail, ignoreCase = true)) lastLearnedEmail = null
                showEmailSuggestions()
            }
            return
        }
        val w = word ?: return
        if (usageAllowed) Usage.blockSuggestion()
        val lang = w.decoder.model.language
        onBlockWord(lang, suggestion)
        phrases?.forget(lang, suggestion)
        if (w.token.isNotEmpty()) showSuggestions(w) else showPredictions(before())
    }

    private fun sameSpelling(a: String, b: String) = a.replace('\u2019', '\'') == b.replace('\u2019', '\'')

    /** Labs › Keyboard › Learn new words: the word an undone autocorrection put back ends unchanged here, [b] the text
     * before the cursor as it ends: it is a spelling you kept. */
    private fun learnKept(b: String) {
        val w = word
        val k = kept.ended(b, w?.token, w?.decoder?.model?.language) ?: return
        learn(w ?: return, k.word, k.before)
    }

    /** Labs › Keyboard › Learn new words: [typed], kept as typed after [before], joins the personal dictionary when no
     * dictionary knows it. Only in a field Hex may learn from that reads words with a model of its own: never a
     * password, URL or incognito field, nor a stand-in's keys. */
    private fun learn(w: TypingWord, typed: String, before: String) {
        val add = learnWord ?: return
        if (!LearnedWords.allowed(feedback.learnWords, secure, exactField, keyEventEditor, learnsTyping, w.standIn)) return
        val spelling = LearnedWords.candidate(typed, before, { w.decoder.model.code(it) != 0 }, w::knows,
            blocked = { w.decoder.model.neverSuggest.blocks(it, false, -1) }) ?: return
        add(spelling, w.decoder.model.language)
    }

    /** A word a pick, autocorrection or swipe commits: with Labs › Keyboard › Smart quotes on, its
     * straight apostrophes go in as ’ ("don't" becomes "don’t"). Off, it is exactly the text offered. */
    private fun smartWord(text: String) = if (smartQuotesHere()) SmartQuotes.word(text) else text

    /** Whether Labs › Keyboard › Smart quotes applies at the cursor: its toggle on, in a plain text
     * field, and not in a password, email, URL or TYPE_NULL field (a terminal), whose text must keep
     * the straight quotes it has always taken. */
    private fun smartQuotesHere(): Boolean = feedback.smartQuotes && plainTextField()

    /** Labs › Keyboard › Closing quotes take the space (#3001): a " or ” typed while a quote is open in the
     * paragraph replaces the one space before the cursor, whoever typed it ("see you soon " then " gives
     * "see you soon"), going in as ” with Smart quotes. It reads only the text, so the space survives the
     * switch to ?123. Off, or outside a plain text field, the quote goes in as before. */
    private fun closeQuote(mark: Char): Boolean {
        val b = before()
        if (!feedback.closingQuoteTakesSpace || exactField || !plainTextField() || !b.endsWith(" ")) return false
        if (!SpaceRules.closingQuoteTakesSpace(target.before(SpaceRules.QUOTE_LOOKBACK).orEmpty())) return false
        edited()
        val placed = (if (mark == '"' && smartQuotesHere()) SmartQuotes.CLOSING_DOUBLE else mark).toString()
        clearSpaces()
        if (!replace(" ", placed, b)) return false
        recordEdit(" ", placed)
        resetTyping(); showPredictions(advanceBefore(b, 1, placed)); inputDone()
        if (symbols && pad == null && symbolReturn.onTyped(placed, autoSpaced = false, wrapped = false)) returnToLettersFromSymbols()
        return true
    }

    private fun shouldGeneralAutoSpace(mark: Char, textBefore: String): Boolean =
        feedback.marksKeepSpace && !secure && !keyEventEditor && !exactField && pad == null &&
            emojiQuery == null && plainTextField() && !(searchLikeField && FieldTyping.looksLikeUrl(textBefore)) &&
            SpaceRules.shouldAutoSpaceAfter(mark, textBefore, afterOnce())

    /** A plain text field: not a password, email, URL or TYPE_NULL field (a terminal). */
    private fun plainTextField(): Boolean {
        if (secure) return false
        val type = editor?.inputType ?: 0
        return (type and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT && FieldKind.of(type) == FieldKind.Text
    }

    /** The space bar, tapped at [point] in [grid]'s coordinates (null off the letters page). */
    fun space(point: KeyPoint? = null, grid: KeyGrid? = null) {
        if (searched(" ")) return
        if (!target.connected) return
        keyIn()
        settleNext()
        settleSwipe(SwipeOutcome.Kept)
        edited()
        // The word a physical keyboard typed is composing text: a space replaces it, so it becomes plain text first.
        endComposing()
        countWord()
        val now = clock()
        val b = before()
        when {
            // The text after the cursor already separates the picked word: the first space keeps the held
            // space for the next word, and a second one goes in.
            sameAnchor(heldAnchor, b) && !sameAnchor(spaceAnchor, b) -> {
                spaceAnchor = b; spaceAt = now; showPredictions(b); return
            }
            sameAnchor(heldAnchor, b) -> {
                clearSpaces(); resetTyping()
                if (commitToTarget(" ")) afterSpace(now, advanceBefore(b, 0, " "))
                return
            }
            sameAnchor(pickedAnchor, b) || sameAnchor(autoSpaceAnchor, b) -> {
                clearSpaces(); spaceAnchor = b; spaceAt = now; showPredictions(b)
                if (symbols && pad == null && symbolReturn.onSpace()) returnToLettersFromSymbols()
                return
            }
            (word != null || (wordField && literalLayout)) && !exactField && sameAnchor(spaceAnchor, b) &&
                now - spaceAt <= SpaceRules.DOUBLE_SPACE_MS && SpaceRules.periodFits(b) -> {
                clearSpaces()
                if (replace(" ", ". ", b)) { recordEdit(" ", ". "); resetTyping(); showPredictions(advanceBefore(b, 1, ". ")); inputDone(); return }
            }
        }
        // Space never changes a swiped word: it is a reading, not a typo (iPhone Hex).
        val afterSwipe = sameAnchor(swipeAnchor, b)
        if (afterSwipe) swipeRepair = null
        clearSpaces()
        val w = word
        if (w != null && !symbols && canEndWord() && !afterSwipe && (!exactField || searchLikeField)) {
            val old = w.token; val lang = w.decoder.model.language
            if (!exactField) {
                // Your text replacements first, whatever autocorrect is set to; they never offer an undo.
                val swap = w.textReplacement(b)
                if (swap != null) {
                    val inserted = smartWord(swap.replacement) + " "
                    if (replace(swap.original, inserted, b)) {
                        recordEdit(swap.original, inserted)
                        teachEnd(b, swap); resetTyping()
                        afterSpace(now, advanceBefore(b, swap.original.length, inserted))
                        if (feedback.marksTakeFixSpace) fixedAnchor = spaceAnchor
                        if (feedback.keyboardTools) surface?.toolsChanged()
                        return
                    }
                }
            }
            if (feedback.autocorrect && allowsCorrectionNow(b) && old.isNotEmpty() && wordBeforeCursorMatches(w, b)) {
                val speed = w.speed
                val fix = w.finish(' ', point, grid, ::smartWord,
                    blocked = { orig, repl -> feedback.blocked(lang, orig, repl) },
                    repair = repairPolicy())
                if (fix != null && replace(fix.original, fix.replacement + " ", b)) {
                    cancelChip()
                    if (fix.replacement != fix.original || fix.revised != null) {
                        undo = Undo(lang, undoOriginal(fix), fix.replacement, speed, revised = fix.revised,
                            usageId = usageFix(fix, b, lang), confidenceBefore = bilingualSnapshot())
                        recordEdit(fix.original, fix.replacement + " ")
                    } else if (selStart >= 0) {
                        recordTypingInsertion(" ", newGroup = false, cursorBefore = selStart - 1, cursorAfter = selStart)
                    }
                    if (expectedCaret >= 0) recordExpectedCaret(expectedCaret + fix.replacement.length + 1 - fix.original.length)
                    recordPhrase(w, b.dropLast(fix.original.length.coerceAtMost(b.length)), fix.replacement)
                    noteBilingual(w, fix.replacement, BilingualMode.SPACE)
                    teachEnd(b, fix); w.reset()
                    afterSpace(now, advanceBefore(b, fix.original.length, fix.replacement + " "))
                    if (feedback.marksTakeFixSpace) fixedAnchor = spaceAnchor
                    if (feedback.keyboardTools) surface?.toolsChanged()
                    return
                }
            }
        }
        if (w != null && w.token.isNotEmpty() && b.endsWith(w.token)) {
            recordPhrase(w, b.dropLast(w.token.length), w.token)
            noteBilingual(w, w.token, BilingualMode.SPACE)
        }
        val cursorBefore = minOf(selStart, selEnd)
        teachEnd(b); learnKept(b)
        val ok = commitToTarget(" ")
        if (ok && cursorBefore >= 0) recordTypingInsertion(" ", newGroup = false, cursorBefore, cursorBefore + 1)
        resetTyping()
        if (ok) afterSpace(now, advanceBefore(b, 0, " ")) else inputDone()
        if (ok && feedback.keyboardTools) surface?.toolsChanged()
    }
    private fun afterSpace(now: Long, after: String) {
        spaceAnchor = after; spaceAt = now
        showPredictions(after); inputDone()
        if (symbols && pad == null && symbolReturn.onSpace()) returnToLettersFromSymbols()
    }

    /** A quote key's own character (' or ") as it goes in: Labs › Keyboard › Smart quotes makes it
     * ’ or ‘ and “ or ” by the text before the cursor; off, and in a password field or an email or
     * URL field, it is exactly the key's character. The keys' long-press alternates never come here:
     * they type what they show. */
    fun quote(value: Char) {
        if (searched(value.toString())) return
        if (!target.connected) return
        if (value == '"' && wrapSelection(value)) return
        if (value == '"' && closeQuote(value)) return
        val b = before()
        val placed = if (smartQuotesHere()) SmartQuotes.typed(value, b.lastOrNull()) else value
        val w = word
        if (value == '\'' && w != null && w.token.isNotEmpty() && wordBeforeCursorMatches(w, b) &&
            canEndWord() && !w.startsWord(b + placed)) {
            keyIn(); edited(); kept.drop(); undo = null; clearSpaces()
            val str = placed.toString()
            val start = if (expectedCaret >= 0) expectedCaret else minOf(selStart, selEnd)
            recordExpectedCaret(if (start >= 0) start + str.length else -1)
            if (commitToTarget(str)) {
                if (start >= 0) recordTypingInsertion(str, newGroup = false, start, start + str.length)
                w.apostrophe(str)
                teacher?.untapped()
                showSuggestions(w)
            } else resetTyping()
            inputDone()
            return
        }
        type(placed.toString())
    }

    fun type(value: String) {
        if (searched(value)) return
        if (!target.connected) return
        if (value.length == 1 && wrapSelection(value[0])) return
        keyIn()
        settleNext()
        settleSwipe(SwipeOutcome.Kept)
        edited()
        // A mark or digit committed over a physical keyboard's word would replace it, as commitText does.
        endComposing()
        if (value == " ") { space(); return }
        if (value.length == 1 && TypingWord.endsWord(value[0])) countWord()
        if (value == SmartQuotes.CLOSING_DOUBLE.toString() && closeQuote(SmartQuotes.CLOSING_DOUBLE)) return
        val bBeforeDecade = before()
        val b = SmartQuotes.decade(value, bBeforeDecade) { old, new -> smartQuotesHere() && replace(old, new, bBeforeDecade) } // "anni ‘" + "8"
        val openingMark = value.length == 1 && (value[0] == '?' || value[0] == '!')
        val markContext = if (openingMark && feedback.spanishOpeningMarks) {
            val long = beforeOpeningContext()
            if (long.endsWith(b)) long else b
        } else b
        val mark = value.length == 1 && TypingWord.endsWord(value[0])
        // A clause-ending mark takes the space a picked suggestion, an autocorrection or a text replacement typed
        // ("Hello,", or "Hello, " with Space after punctuation); in a URL field, so does any mark that joins a word
        // ("github." and "github/", never "github /").
        val typedSpace = sameAnchor(pickedAnchor, b) || sameAnchor(fixedAnchor, b)
        if (value.length == 1 && SpaceRules.takesPickedSpace(value[0], exactField) && typedSpace && b.endsWith(" ")) {
            clearSpaces()
            // Labs › Keyboard › Space after punctuation: the space goes after the mark instead ("here, "), and a space
            // typed next is swallowed as one after a pick is.
            val moves = feedback.marksKeepSpace && SpaceRules.movesPickedSpace(value[0], exactField)
            if (openingMark && markContext.endsWith(" ") &&
                applySpanishOpeningMark(word, markContext.dropLast(1), value[0], addSpace = moves, consumeTrailingSpace = true)) return
            val inserted = if (moves) "$value " else value
            if (replace(" ", inserted, b)) {
                recordEdit(" ", inserted)
                resetTyping()
                val after = advanceBefore(b, 1, inserted)
                if (moves) pickedAnchor = after
                showPredictions(after); inputDone()
                if (symbols && pad == null && symbolReturn.onTyped(value, autoSpaced = moves, wrapped = false)) returnToLettersFromSymbols()
                return
            }
        }
        // A repeated punctuation mark, ellipsis or closing quote/paren retracts a general auto-space ("hola? " + "!" -> "hola?!").
        if (value.length == 1 && value[0] in SpaceRules.RETRACT_AUTO_SPACE && sameAnchor(autoSpaceAnchor, b) && b.endsWith(" ")) {
            clearSpaces()
            if (replace(" ", value, b)) {
                recordEdit(" ", value)
                resetTyping()
                val after = advanceBefore(b, 1, value)
                showPredictions(after); inputDone()
                if (symbols && pad == null && symbolReturn.onTyped(value, autoSpaced = false, wrapped = false)) returnToLettersFromSymbols()
                return
            }
        }
        // Anything that starts another word puts a held space in first; marks go against the word.
        val afterSwipe = sameAnchor(swipeAnchor, b)
        if (afterSwipe) swipeRepair = null
        val text = if (value.any { it in SpaceRules.JOINERS || it.isWhitespace() }) b else takeHeldSpace(b)
        clearSpaces()
        val w = word
        val addSpace = value.length == 1 && shouldGeneralAutoSpace(value[0], text)
        if (mark && w != null && pad == null && canEndWord() && !afterSwipe && (!exactField || searchLikeField)) {
            if (!exactField) {
                val swap = w.textReplacement(text)
                if (swap != null) {
                    val swapped = smartWord(swap.replacement)
                    if (openingMark && applySpanishOpeningMark(w, markContext, value[0],
                            fix = Correction(swap.original, swapped), addSpace = addSpace)) {
                        teachEnd(text, swap)
                        return
                    }
                    val inserted = swapped + if (addSpace) "$value " else value
                    if (replace(swap.original, inserted, text)) {
                        recordEdit(swap.original, inserted)
                        teachEnd(text, swap); resetTyping()
                        val after = advanceBefore(text, swap.original.length, inserted)
                        if (addSpace) autoSpaceAnchor = after
                        showPredictions(after)
                        if (feedback.keyboardTools) surface?.toolsChanged()
                        inputDone()
                        if (symbols && pad == null && symbolReturn.onTyped(value, autoSpaced = addSpace, wrapped = false)) returnToLettersFromSymbols()
                        return
                    }
                }
            }
            if (feedback.autocorrect && allowsCorrectionNow(text) && w.token.isNotEmpty() && wordBeforeCursorMatches(w, text)) {
                val lang = w.decoder.model.language
                val speed = w.speed
                val fix = w.finish(value[0], commit = ::smartWord,
                    blocked = { orig, repl -> feedback.blocked(lang, orig, repl) },
                    repair = repairPolicy())
                if (fix != null) {
                    if (openingMark && applySpanishOpeningMark(w, markContext, value[0], fix, addSpace)) {
                        if (fix.replacement != fix.original || fix.revised != null) {
                            val id = usageFix(fix, text, lang)
                            if (id > 0) Usage.fixKept(id)
                        }
                        teachEnd(text, fix)
                        noteBilingual(w, fix.replacement, BilingualMode.SPACE)
                        return
                    }
                    val trailing = if (addSpace) "$value " else value
                    if (replace(fix.original, fix.replacement + trailing, text)) {
                        cancelChip()
                        val caretBase = if (expectedCaret >= 0) expectedCaret else selStart
                        teachEnd(text, fix)
                        w.reset()
                        undo = Undo(lang, undoOriginal(fix), fix.replacement, speed, trailing = trailing,
                            revised = fix.revised, usageId = usageFix(fix, text, lang), confidenceBefore = bilingualSnapshot())
                        recordEdit(fix.original, fix.replacement + trailing)
                        noteBilingual(w, fix.replacement, BilingualMode.SPACE)
                        if (caretBase >= 0) recordExpectedCaret(caretBase + fix.replacement.length + trailing.length - fix.original.length)
                        val after = advanceBefore(text, fix.original.length, fix.replacement + trailing)
                        if (addSpace) autoSpaceAnchor = after
                        showPredictions(after)
                        if (feedback.keyboardTools) surface?.toolsChanged()
                        inputDone()
                        if (symbols && pad == null && symbolReturn.onTyped(value, autoSpaced = addSpace, wrapped = false)) returnToLettersFromSymbols()
                        return
                    }
                }
            }
        }
        // A mark, digit or Return ends the word as typed; a letter outside a word, or an emoji, is nothing to follow.
        if (value.length == 1 && !value[0].isLetter()) teachEnd(text) else adaptive?.forget()
        if (mark) learnKept(b)
        if (openingMark && applySpanishOpeningMark(w, markContext, value[0], addSpace = addSpace)) return
        val newGroup = w == null || w.token.isEmpty()
        val selected = if (hasSelection()) target.selected().orEmpty() else ""
        val cursorBefore = minOf(selStart, selEnd)
        if (w != null && w.token.isNotEmpty()) noteBilingual(w, w.token, BilingualMode.SPACE)
        resetTyping()
        val inserted = if (addSpace) "$value " else value
        val ok = commitToTarget(inserted)
        if (ok) {
            if (selected.isNotEmpty()) recordEdit(selected, inserted)
            else if (cursorBefore >= 0) recordTypingInsertion(inserted, newGroup, cursorBefore, cursorBefore + inserted.length)
        }
        val after = if (ok) advanceBefore(text, 0, inserted) else null
        if (addSpace && after != null) autoSpaceAnchor = after
        showPredictions(if (w != null) after else null)
        inputDone()
        if (ok && symbols && pad == null && symbolReturn.onTyped(value, autoSpaced = addSpace, wrapped = false)) returnToLettersFromSymbols()
    }

    private fun wrapSelection(trigger: Char): Boolean {
        if (secure || keyEventEditor || exactField || !target.connected || !hasSelection()) return false
        val selected = target.selected()?.takeIf { it.isNotEmpty() } ?: return false
        val lang = word?.takeIf { !it.standIn }?.decoder?.model?.language ?: layoutLanguage().layoutCode
        val wrapped = SelectionWrap.wrap(
            selected = selected,
            trigger = trigger,
            language = lang,
            smartQuotes = smartQuotesHere(),
            accentSpanish = correctingField && lang == "es",
        ) ?: return false
        val start = if (selStart >= 0 && selEnd >= 0) minOf(selStart, selEnd) else -1
        keyIn(); edited(); clearSpaces(); resetTyping()
        target.beginBatch()
        val committed = try {
            commitToTarget(wrapped)
        } finally {
            target.endBatch()
        }
        if (!committed) return false
        recordEdit(selected, wrapped)
        wrapUndo = WrapUndo(wrapped, selected, start)
        showPredictions(before())
        if (feedback.keyboardTools) surface?.toolsChanged()
        inputDone()
        if (symbols && pad == null && symbolReturn.onTyped(trigger.toString(), autoSpaced = false, wrapped = true)) returnToLettersFromSymbols()
        return true
    }

    private fun applySpanishOpeningMark(w: TypingWord?, textBeforeMark: String, mark: Char, fix: Correction? = null,
                                        addSpace: Boolean = false, consumeTrailingSpace: Boolean = false): Boolean {
        if (!feedback.spanishOpeningMarks || !wordField || secure || exactField || keyEventEditor || hasSelection()) return false
        if (w == null || w.standIn || w.decoder.model.language != "es") return false
        val candidateBefore = if (fix != null && textBeforeMark.endsWith(fix.original)) {
            textBeforeMark.dropLast(fix.original.length) + fix.replacement
        } else textBeforeMark
        val rw = SpanishQuestionMarks.rewrite(candidateBefore, mark) ?: return false
        val coreOriginal = if (fix != null && textBeforeMark.endsWith(fix.original) && rw.original.length >= fix.replacement.length) {
            textBeforeMark.takeLast(rw.original.length - fix.replacement.length + fix.original.length)
        } else rw.original
        val editorOriginal = if (consumeTrailingSpace) "$coreOriginal " else coreOriginal
        val fieldBefore = if (consumeTrailingSpace) "$textBeforeMark " else textBeforeMark
        val committed = if (addSpace) rw.replacement + " " else rw.replacement
        if (!replace(editorOriginal, committed, fieldBefore)) return false
        recordEdit(editorOriginal, committed)
        cancelChip()
        resetTyping()
        openingMarkUndo = committed to (coreOriginal + mark)
        val after = advanceBefore(fieldBefore, editorOriginal.length, committed)
        if (addSpace) autoSpaceAnchor = after
        showPredictions(after)
        if (feedback.keyboardTools) surface?.toolsChanged()
        inputDone()
        if (symbols && pad == null && symbolReturn.onTyped(mark.toString(), autoSpaced = addSpace, wrapped = false)) returnToLettersFromSymbols()
        return true
    }
    fun delete() {
        emojiQuery?.let { it.delete(); return }
        if (!target.connected) return
        if (composeHangul(null)) return
        endComposing()
        keyIn(); kept.drop()
        if (symbols && pad == null) symbolReturn.onDelete()
        // Hex's own Delete is the person removing text, so a field that then empties was cleared by them.
        tracker.keyboardRemoved()
        // A TYPE_NULL field's text can't be read back, and its editor takes no surrounding-text delete: a
        // delete is the key press itself, one per call, and a held key repeats the call as Gboard's does.
        if (keyEventEditor) {
            edited(); clearSpaces(); resetTyping(); adaptive?.forget(); showStrip(emptyList())
            target.sendKey(KeyEvent.KEYCODE_DEL)
            return
        }
        if (deleteSwiped()) return
        edited()
        val b = before()
        // Right after a pick held its space, delete takes that space back and deletes nothing.
        if (sameAnchor(heldAnchor, b)) { clearSpaces(); showStrip(emptyList()); return }
        clearSpaces()
        val markUndo = openingMarkUndo
        openingMarkUndo = null
        val wrapped = wrapUndo
        wrapUndo = null
        val longBefore = if (markUndo != null || wrapped != null) beforeOpeningContext() else null
        if (markUndo != null && longBefore != null && longBefore.endsWith(markUndo.first) &&
            replace(markUndo.first, markUndo.second, longBefore)) {
            editHistory.dropTopUndo()
            if (feedback.keyboardTools) surface?.toolsChanged()
            showStrip(emptyList()); inputDone(); return
        }
        if (wrapped != null && longBefore != null && longBefore.endsWith(wrapped.wrapped) &&
            replace(wrapped.wrapped, wrapped.original, longBefore)) {
            editHistory.dropTopUndo()
            if (wrapped.start >= 0 && target.setSelection(wrapped.start, wrapped.start + wrapped.original.length)) {
                selStart = wrapped.start
                selEnd = wrapped.start + wrapped.original.length
            }
            if (feedback.keyboardTools) surface?.toolsChanged()
            showStrip(emptyList()); inputDone(); return
        }
        val last = undo
        undo = null; openingMarkUndo = null
        if (last != null && revert(last, byDelete = true, knownBefore = b)) {
            editHistory.dropTopUndo()
            if (feedback.keyboardTools) surface?.toolsChanged()
            showStrip(listOf(Suggestion(last.original.substringAfterLast(' '), Suggestion.Kind.Typed))); return
        }
        val w = word
        val hadSelection = hasSelection()
        val track = w != null && w.token.isNotEmpty() && !hadSelection && wordBeforeCursorMatches(w, b)
        if (hadSelection) {
            val selected = target.selected().orEmpty()
            val cursorBefore = maxOf(selStart, selEnd)
            val cursorAfter = minOf(selStart, selEnd)
            adaptive?.forget(); commitToTarget(""); resetTyping()
            if (selected.isNotEmpty()) recordTypingDeletion(selected, cursorBefore, cursorAfter)
        } else {
            // Adaptive touch: a letter erased and retyped at the same place teaches where the first tap meant to go.
            teacher?.willDelete(b)
            // A whole character as people see it: 👍🏽, a flag or a family is one, as on Gboard.
            val cluster = if (track || secure) 1 else DeleteSlide.lastCharacter(b.takeLast(32))
            val removed = b.takeLast(cluster)
            val cursorBefore = if (selStart >= 0) selStart else b.length
            // Drop the letter before the editor does: an editor in Hex's own process reports the new
            // selection during the delete call, and that report must find the word already shorter.
            if (track) { w!!.pop(); if (expectedCaret >= 0) recordExpectedCaret(expectedCaret - 1) }
            val deleted = if (cluster > 1) deleteBeforeTarget(cluster) else deleteBeforeTarget(1, codePoints = true)
            if (deleted) recordTypingDeletion(removed, cursorBefore, cursorBefore - removed.length)
            else target.sendKey(KeyEvent.KEYCODE_DEL)
            if (!track) resetTyping()
        }
        if (w != null && w.token.isNotEmpty()) showSuggestions(w)
        else if (emailField) showEmailSuggestions()
        else if (personNameField) showPredictions(before())
        else showStrip(emptyList())
        // Editing inside a word offers that word again, as tapping it does: the caret moved by this delete,
        // so updateSelection's external-move check never sees it.
        if (!track && !hadSelection && canInspectWordAtCursor()) inspectWordAtCursor()
    }
    /** Text went in through the editor's own paste (the strip's Paste tool): the word in progress is not
     * what is before the cursor any more. */
    fun pasted() { edited(); adaptive?.forget(); resetTyping(); clearSpaces(); showStrip(emptyList()) }

    fun enter() {
        emojiQuery?.let { it.enter(); return }
        settleNext()
        settleSwipe(SwipeOutcome.Kept)
        countWord()
        edited()
        endComposing()
        val rawBefore = if (keyEventEditor) "" else before()
        val b = if (!keyEventEditor && !secure && sameAnchor(autoSpaceAnchor, rawBefore) && rawBefore.endsWith(" ") && replace(" ", "", rawBefore)) {
            rawBefore.dropLast(1)
        } else rawBefore
        // A text replacement that ends the text goes in before the line break or the editor's action;
        // teach adaptive touch before resetting the word in progress.
        val swap = word?.takeIf { !keyEventEditor && canEndWord() }?.textReplacement(b)
        val afterSwap = if (swap != null && replace(swap.original, smartWord(swap.replacement), b)) {
            teachEnd(b, swap)
            advanceBefore(b, swap.original.length, smartWord(swap.replacement))
        } else {
            if (!keyEventEditor) teachEnd(b)
            b
        }
        resetTyping(); clearSpaces(); showStrip(emptyList())
        val info = editor
        // Only a multi-line field takes "\n" as text; a one-line field without an action gets the Enter key (#2864).
        when (EnterPress.run(target, info?.inputType ?: (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE),
            info?.imeOptions ?: 0, info?.actionLabel, info?.actionId ?: 0)) {
            EnterPress.Action -> { flushDictationObserve(); tracker.sent() }
            EnterPress.LineBreak -> {
                if (commitToTarget("\n") && word != null) showPredictions(advanceBefore(afterSwap, 0, "\n"))
                inputDone()
                if (symbols && pad == null && symbolReturn.onLineBreak()) returnToLettersFromSymbols()
            }
            EnterPress.Key -> if (!keyEventEditor) {
                showPredictions(if (word != null) advanceBefore(afterSwap, 0, "\n") else null); inputDone()
            }
        }
    }

    /** A space-bar slide starts moving the cursor (or extending selection when Shift is held/manually tapped):
     * the word in progress stays as typed. A field whose text isn't there to read, a password or a TYPE_NULL
     * editor, steps with arrow keys instead. */
    fun cursorSlide(): CursorSlide {
        val selecting = !symbols && shift.selectsOnCursorSlide
        if (selecting) {
            val was = shift.uppercase
            shift.typed()
            if (!shift.held && was != shift.uppercase) showPlane()
        }
        adaptive?.forget(); resetTyping(); clearSpaces(); showStrip(emptyList())
        return if (selecting) {
            CursorSlide(target, selStart, selEnd, readable = !secure && !keyEventEditor, selecting = true)
        } else {
            CursorSlide(target, minOf(selStart, selEnd), maxOf(selStart, selEnd), readable = !secure && !keyEventEditor)
        }
    }

    /** A slide left from delete: null where it can't run (a password or TYPE_NULL field, a selection, no known
     * cursor). */
    fun deleteSlide(): DeleteSlide? {
        if (emojiQuery != null || secure || keyEventEditor || selStart < 0 || selStart != selEnd || !target.connected) return null
        adaptive?.forget(); resetTyping(); clearSpaces(); showStrip(emptyList())
        return DeleteSlide(target, selStart, target.before(2000).orEmpty())
    }
    /** Labs › Keyboard › Delete words when held: a held Delete takes the word before the cursor (what a delete slide
     * would select first). Returns the UTF-16 length removed, 0 with nothing before the cursor, or -1 where words
     * can't be read (the lab off, a password or TYPE_NULL field, a selection, no known cursor), so the held key
     * repeats letters as before. */
    fun deleteWord(): Int {
        if (emojiQuery != null || !feedback.deleteWords || secure || keyEventEditor || selStart < 0 || selStart != selEnd || !target.connected) return -1
        var before = target.before(128) ?: return -1
        var length = DeleteSlide.lastWordLength(before)
        if (length == before.length && before.length == 128) {
            before = target.before(2000) ?: return -1
            length = DeleteSlide.lastWordLength(before)
        }
        if (length == 0) return 0
        val removed = before.takeLast(length)
        val cursorBefore = selStart
        tracker.keyboardRemoved()
        edited(); adaptive?.forget(); resetTyping(); clearSpaces(); showStrip(emptyList())
        return if (deleteBeforeTarget(length)) {
            if (removed.isNotEmpty()) {
                recordTypingDeletion(removed, cursorBefore, cursorBefore - length)
                if (feedback.keyboardTools) surface?.toolsChanged()
            }
            length
        } else -1
    }
    /** The delete slide lifted with words selected: they go, and the strip offers Undo. */
    @JvmOverloads
    fun deleteSelection(deleted: String = "") {
        if (emojiQuery != null || !target.connected) return
        val removed = deleted.ifEmpty { if (secure) "" else target.selected().orEmpty() }
        val cursorBefore = maxOf(selStart, selEnd)
        val cursorAfter = minOf(selStart, selEnd)
        tracker.keyboardRemoved()
        edited(); adaptive?.forget()
        commitToTarget(""); resetTyping()
        if (!secure && !keyEventEditor && removed.isNotEmpty()) {
            recordTypingDeletion(removed, cursorBefore, cursorAfter)
            deletedUndo = removed
            surface?.undoDelete(removed)
        } else {
            showStrip(emptyList())
        }
        if (feedback.keyboardTools) surface?.toolsChanged()
    }

    /** Restores text removed by the last delete slide if the undo chip is still active. */
    fun undoDelete() {
        val text = deletedUndo ?: return
        deletedUndo = null
        surface?.undoDelete(null)
        if (secure || keyEventEditor || !target.connected || hasSelection()) return
        if (commitToTarget(text)) {
            recordEdit("", text)
            resetTyping()
            showPredictions(before())
            if (feedback.keyboardTools) surface?.toolsChanged()
        }
    }

    /** Dictation starts: the word in progress is left as typed. The signed dictation before still makes this
     * one stand alone, so its continuation is kept. The dictation before is judged now, before this one's text
     * reaches the field. */
    fun clearForDictation() {
        flushDictationObserve()
        tracker.settle(); scheduleDictationCheck()
        previewFailed = false
        offerUndo(null); adaptive?.forget(); resetTyping(); clearSpaces(); showStrip(emptyList())
    }

    /** The editor or the keyboard went away: forget the word, never carry it to the next field. */
    fun leave() {
        finishUsage()
        flushDictationObserve()
        dictationObservePending = false; main?.removeCallbacks(pendingDictationObserve)
        tracker.finish(); main?.removeCallbacks(checkDictation)
        adaptive?.forget(); adaptive?.save()
        phrases?.saveAsync()
        shift.reset()
        symbolReturn.reset()
        editHistory.clear()
        edited(); resetTyping(); clearSpaces(); word = null; showStrip(emptyList())
    }

    /** The keyboard is leaving the field: whatever was pending is kept, not rejected. */
    fun finishUsage() {
        settleFix()
        settleSwipe(SwipeOutcome.Kept)
        nextPending = false
        swipeUsageId = 0
    }

    /** How dictated [text] goes in against the field context [before]/[after] (the separators missing at the
     * cursor, mid-sentence lowercasing, smart quotes): the one shaping both the in-field preview (Fase 2
     * step 3) and the final insertion use, so a preview is exactly a prefix-shaped start of the final text. */
    private fun shapeDictation(text: String, language: String?, before: String?, after: String?,
                               standalone: Boolean, signature: Boolean): String {
        val joinable = !signature && !standalone
        val shaped = if (!joinable) text else {
            // The keyboard's own word list for that language, when loaded, knows far more ordinary words than
            // the speech side's short list: a word it has in lowercase and the books rarely capitalise
            // loses Whisper's capital; a name, or a word with a spelling of its own ("ChatGPT"), keeps it (iOS asks
            // UITextChecker the same).
            val model = models[if (language == "no") "nb" else language]?.model
            if (model == null) SpokenText.continuing(text, before, language)
            else SpokenText.continuing(text, before, language) {
                model.index(it) >= 0 && (model.capitals?.percent(it) ?: -1) < 50 && model.spellings?.of(it) == null
            }
        }
        // Spacing is decided on the straight quotes, as it always was, so a dictation's spacing is
        // unchanged: the same smart quotes as the keys and the strip then go in with their spacing.
        val spaced = dictationInsertion(shaped, before, after?.firstOrNull(), standalone)
        return if (smartQuotesHere()) SmartQuotes.text(spaced, before?.lastOrNull()) else spaced
    }

    /** Whether [actual]'s preview belongs to the dictation [owner] inserting its text. */
    private fun ownsPreview(actual: Long, owner: Long) = owner == 0L || actual == 0L || actual == owner

    /** A preview's trailing full stop is provisional (the style added it to a still-growing text): left in
     * the field it would survive into the final text as "world. again" once the preview is finished as
     * text. The verified final commit puts the real punctuation back either way. */
    private fun provisionalPreview(text: String): String = SpokenText.provisionalPreview(text)

    /** Fase 2 step 3: show the segments decoded so far as the editor's composing text, shaped against the
     * field as it was when the first preview landed. Never clobbers a hardware word being composed, never
     * resumes once our preview was finished as text (that text is in the field now; the final insertion
     * adds only the rest, see [insertDictation]), and gives up for this dictation if the editor refuses
     * composing. The strip preview is unaffected either way. */
    fun dictationPreview(text: String, language: String?, owner: Long = 0L) {
        if (previewFailed || dictationPreviewLost != null || secure || keyEventEditor || !target.connected) return
        if (composing && dictationPreviewText == null) return
        if (dictationPreviewText == null) {
            // Never land on a selection: composing would replace it, and cancelling could not restore it.
            if (selStart >= 0 && selEnd >= 0 && selStart != selEnd) { previewFailed = true; return }
            val before = target.before(maxOf(64, continuation.reach)) ?: return
            val after = target.after(DictationTracker.anchorLength)
            val at = when {
                expectedCaret >= 0 -> expectedCaret
                selStart >= 0 && selEnd >= 0 -> minOf(selStart, selEnd)
                else -> -1
            }
            if (at < 0) { previewFailed = true; return }
            val standalone = continuation.standalone(before)
            val shaped = provisionalPreview(shapeDictation(text, language, before, after, standalone, signature = false))
            if (shaped.isEmpty()) return
            if (!composeToTarget(shaped, at)) { previewFailed = true; return }
            composing = true; composingStart = at
            previewAnchorBefore = before; previewAnchorAfter = after; previewStandalone = standalone
            previewOwner = owner
            dictationPreviewText = shaped
            // The editor echoes our selection back; without this the echo reads as the user moving the
            // caret and finishes our preview as text at once.
            recordExpectedCaret(at + shaped.length)
        } else {
            if (owner != 0L && previewOwner != 0L && owner != previewOwner) return
            val shaped = provisionalPreview(shapeDictation(text, language, previewAnchorBefore, previewAnchorAfter,
                previewStandalone, signature = false))
            if (shaped.isEmpty()) return
            if (!composeToTarget(shaped, composingStart)) {
                previewFailed = true
                endComposing()
                return
            }
            dictationPreviewText = shaped
            recordExpectedCaret(composingStart + shaped.length)
        }
    }

    /** A dictation was discarded: take its preview out of the field again. With an [owner] (its MicCapture
     * job) only that dictation's preview is touched — another dictation's finished preview awaiting its
     * insertion survives cancelling this one. A finished ([dictationPreviewLost]) preview is real text at
     * the cursor in every honest case and is deleted only when it still ends exactly there. */
    fun cancelDictationPreview(owner: Long? = null) {
        val preview = dictationPreviewText
        if (preview != null && (owner == null || previewOwner == owner)) {
            dictationPreviewText = null; previewOwner = 0L
            previewAnchorBefore = null; previewAnchorAfter = null; previewStandalone = false
            if (composing) {
                composing = false; composingStart = -1
                if (target.before(preview.length)?.endsWith(preview) == true) deleteBeforeTarget(preview.length)
                else target.finishComposing()
            }
        }
        val lost = dictationPreviewLost
        if (lost != null && (owner == null || lostOwner == owner)) {
            dictationPreviewLost = null; lostOwner = 0L
            lostAnchorBefore = null; lostAnchorAfter = null; lostStandalone = false
            if (target.before(lost.length)?.endsWith(lost) == true) deleteBeforeTarget(lost.length)
        }
    }

    /** Dictated text with only the separators missing at the cursor; mid-sentence its first word loses
     * the capital Whisper gave it ([SpokenText.continuing], [language] as dictated or "en" translated).
     * [signature] says a signature was appended (Labs › Signature): it joins the text at the cursor as
     * usual, with the signature on a line of its own. The next dictation starts on a new line below that
     * signature while the signed text is still right before the cursor, so it is never lowercased or
     * spaced onto the signature line. */
    /** Whether the text went in. An editor that refuses the commit reports false here so the caller can
     * keep the dictation instead of losing it silently. */
    fun insertDictation(text: String, language: String?, signature: Boolean = false, heard: String? = null,
                        learn: Boolean = false, owner: Long = 0L): Boolean {
        if (!target.connected) return false
        // A dictation inserted earlier takes back a later dictation's temporary preview first: its text
        // goes before the later dictation's final insertion, which will put that text in again after this.
        if (owner != 0L) {
            if (dictationPreviewText != null && !ownsPreview(previewOwner, owner)) cancelDictationPreview(previewOwner)
            if (dictationPreviewLost != null && !ownsPreview(lostOwner, owner)) cancelDictationPreview(lostOwner)
        }
        // Fase 2 step 3: our in-field preview may still be composing at the cursor (verified: the text
        // right before it is exactly it), already finished into real text ([dictationPreviewLost]), or
        // gone with its field. Verified: shape against the anchors the preview used and let the commit
        // replace the region whole. Lost: shape the same way, delete the finished preview whole, and
        // commit the shaped text, so a preview whose prefix changed after formatting (Spanish ¿…?,
        // Notes bullets, lists, cleanup) is never duplicated after itself. Another dictation's preview
        // belongs to its own owner and is not consumed by this insertion.
        val ownsPreviewText = dictationPreviewText != null && ownsPreview(previewOwner, owner)
        val ownsLostText = dictationPreviewLost != null && ownsPreview(lostOwner, owner)
        val preview = if (ownsPreviewText) dictationPreviewText else null
        val lost = if (ownsLostText) dictationPreviewLost else null
        val hasPreview = preview != null || lost != null
        val baseBefore = if (preview != null) previewAnchorBefore else if (lost != null) lostAnchorBefore else null
        val baseAfter = if (preview != null) previewAnchorAfter else if (lost != null) lostAnchorAfter else null
        val baseStandalone = if (preview != null) previewStandalone else if (lost != null) lostStandalone else false
        val previewStart = composingStart
        // Still composing *ours*: engine flag plus the text right before the cursor is exactly the preview.
        // (Android exposes no composing-range API; an editor finishing the region itself is indistinguishable
        // here and degrades to the lost path below whenever the engine hears about it via selection/typing.)
        val verified = preview != null && composing &&
            target.before(preview.length)?.endsWith(preview) == true
        val alreadyText = lost ?: preview
        val lostVerified = !verified && alreadyText != null &&
            target.before(alreadyText.length)?.endsWith(alreadyText) == true
        if (ownsPreviewText) {
            dictationPreviewText = null; previewOwner = 0L
            previewAnchorBefore = null; previewAnchorAfter = null; previewStandalone = false
        }
        if (ownsLostText) {
            dictationPreviewLost = null; lostOwner = 0L
            lostAnchorBefore = null; lostAnchorAfter = null; lostStandalone = false
        }
        if (!verified && (ownsPreviewText || dictationPreviewText == null)) endComposing()
        val before = if (hasPreview && baseBefore != null) baseBefore
            else if (secure) null else target.before(maxOf(64, continuation.reach))
        // The lab's anchors; off, the single character spacing has always read.
        val after = if (hasPreview && baseAfter != null) baseAfter
            else target.after(if (learn || usageAllowed) DictationTracker.anchorLength else 1)
        val standalone = if (hasPreview) baseStandalone else continuation.standalone(before)
        val full = shapeDictation(text, language, before, after, standalone, signature)
        // A finished preview still right before the cursor is taken back out whole before the shaped text
        // goes in: its formatting can change its prefix when more segments join (never assume a prefix diff).
        if (lostVerified) deleteBeforeTarget(alreadyText!!.length)
        val result = full
        val trackedText = result
        // The dictation before is judged against the field as it is now, never the one this call is about to add.
        flushDictationObserve()
        tracker.settle()
        if (verified) { selStart = previewStart; selEnd = previewStart }
        val committed = result.isNotEmpty() && commitToTarget(result)
        if (verified) {
            composing = false; composingStart = -1
            if (!committed) {
                // The replacing commit was refused: take the preview out rather than strand it composing.
                if (target.before(preview.length)?.endsWith(preview) == true) target.deleteBefore(preview.length)
                else target.finishComposing()
            }
        }
        if (committed) {
            if (usageAllowed) Usage.dictationInserted(language)
            adaptive?.forget()
            continuation.record(if (signature) trackedText else null)
            if (!secure) {
                if (!keyEventEditor) recordEdit("", result)
                offerUndo(Dictated(trackedText, target.after(16).orEmpty()))
            }
            if (feedback.keyboardTools) surface?.toolsChanged()
            val words = DictationText.words(trackedText).size
            // A signed dictation carries a line Hex added, not just what was said: it is never tracked.
            // The study follows the same dictations (decoupled, see [tracker]); usageAllowed already implies
            // learning-allowed, non-secure and non-incognito, so it adds no field the learning path would refuse.
            val trackForStudy = usageAllowed && !signature && heard != null && !secure && wordField && !keyEventEditor
            if (((learn && learnsTyping) || trackForStudy) && !signature && heard != null && !secure && wordField &&
                !keyEventEditor && words in 1..DictationEdits.maxWords)
                tracker.inserted(heard, trackedText, before, after, learn = learn && learnsTyping)
            if (hasPreview && selStart >= 0) recordExpectedCaret(selStart)
            scheduleDictationCheck()
        }
        return committed
    }

    /** Keeps the tracker's clock while it follows a dictation or holds one for a redictation. */
    private fun scheduleDictationCheck() {
        main?.removeCallbacks(checkDictation)
        if (tracker.isTracking) main?.postDelayed(checkDictation, DictationTracker.checkInterval)
    }

    /** Whether the strip's Undo tool can revert the last autocorrection: it is still right before the
     * cursor with nothing selected. */
    val canUndoAutocorrection get() = undo?.let {
        !secure && target.connected && !hasSelection() && endsWith(it.committed)
    } == true

    /** Whether the strip's Undo tool can revert an autocorrection or recent edit. */
    val canUndo get() = canUndoAutocorrection ||
        (!secure && !keyEventEditor && target.connected && !hasSelection() &&
            editHistory.peekUndo()?.let(::undoFits) == true)

    /** Whether the strip's Redo tool can reapply an undone edit. */
    val canRedo get() = !secure && !keyEventEditor && target.connected && !hasSelection() &&
        editHistory.peekRedo()?.let(::redoFits) == true

    /** The caret is where an entry left it (or the entry predates caret tracking). */
    private fun atCaret(cursor: Int) = cursor < 0 || (selStart == cursor && selEnd == cursor)

    /** An undo only applies where the edit left the caret, and the text it added is still there. */
    private fun undoFits(entry: EditHistory.Entry) =
        atCaret(entry.cursorAfter) && (entry.after.isEmpty() || endsWith(entry.after))

    /** A redo only applies where the edit started, and the text it replaced is still there. */
    private fun redoFits(entry: EditHistory.Entry) =
        atCaret(entry.cursorBefore) && (entry.before.isEmpty() || endsWith(entry.before))

    /** The strip's Undo tool: the last autocorrection goes back to exactly what was typed, as Delete
     * right after it does, and what was typed shows as the literal chip. */
    fun undoAutocorrection() {
        if (!canUndoAutocorrection) { surface?.toolsChanged(); return }
        edited(); clearSpaces()
        val last = undo ?: return
        undo = null; openingMarkUndo = null; wrapUndo = null
        if (!revert(last, byDelete = false)) { surface?.toolsChanged(); return }
        editHistory.popUndo()
        surface?.toolsChanged()
        showStrip(listOf(Suggestion(last.original.substringAfterLast(' '), Suggestion.Kind.Typed)))
    }

    /** Multi-step Undo from the strip: prefers reverting the latest autocorrection (with learning),
     * otherwise pops from [editHistory]. */
    fun undoLastEdit() {
        if (canUndoAutocorrection) { undoAutocorrection(); return }
        if (secure || keyEventEditor || !target.connected || hasSelection()) { surface?.toolsChanged(); return }
        val entry = editHistory.popUndo() ?: run { surface?.toolsChanged(); return }
        if (undoFits(entry) && replace(entry.after, entry.before)) {
            edited(); resetTyping(); clearSpaces()
            showPredictions(before())
            surface?.toolsChanged()
        } else {
            editHistory.dropTopRedo()
            editHistory.clear()
            surface?.toolsChanged()
        }
    }

    /** Multi-step Redo from the strip. */
    fun redoLastEdit() {
        if (secure || keyEventEditor || !target.connected || hasSelection()) { surface?.toolsChanged(); return }
        val entry = editHistory.popRedo() ?: run { surface?.toolsChanged(); return }
        if (redoFits(entry) && replace(entry.before, entry.after)) {
            edited(); resetTyping(); clearSpaces()
            showPredictions(before())
            surface?.toolsChanged()
        } else {
            editHistory.dropTopUndo()
            editHistory.clear()
            surface?.toolsChanged()
        }
    }
    /** What Backspace restores: a word-before repair puts back only the word before, keeping the next
     * word's own fix (iOS's RetroactiveWordRepair undo), while any other correction restores the span. */
    private fun undoOriginal(fix: Correction): String = fix.revised?.let { (wrong, _) ->
        val next = fix.replacement.substringAfter(' ', "")
        if (next.isEmpty()) fix.original else "$wrong $next"
    } ?: fix.original

    /** Records a correction's words and returns its usage id; 0 when the study is off or nothing changed. */
    private fun usageFix(fix: Correction, beforeFix: String, language: String): Long {
        if (!usageAllowed) return 0
        if (fix.replacement == fix.original && fix.revised == null) return 0
        val previous = TypingWord.previousWord(beforeFix.dropLast(fix.original.length.coerceAtMost(beforeFix.length)))
            .takeIf { it.isNotEmpty() }
        return Usage.fixApplied(fix.original, fix.replacement, previous,
            FixCategory.of(fix.original, fix.replacement), language, usageField)
    }

    /** Puts back what an autocorrection replaced, with its space or mark, if it is still right before the cursor. */
    private fun revert(last: Undo, byDelete: Boolean, knownBefore: String? = null): Boolean {
        val b = knownBefore ?: before()
        if (!endsWith(last.committed, b) || !replace(last.committed, last.original, b)) return false
        restoreBilingual(last.confidenceBefore)
        if (last.usageId > 0) Usage.fixUndone(last.usageId, byDelete)
        last.revised?.let { repair.undone(last.language, it.first, it.second) }
        // The word before's repair is undone on its own; a two-word correction teaches the pair.
        val wrong = last.revised?.first ?: last.original
        val right = last.revised?.second ?: last.replacement
        // A no-learning field still takes the undo; only the rejection is not remembered for next time.
        if (learnsTyping) feedback.undo(last.language, wrong, right)
        // Learn your phrases: an undone correction takes back the one recording the corrected word got
        // when it was committed, so habit is not credited with a word you just rejected.
        if (last.revised == null && ' ' !in right && learnsTyping && !secure && !exactField && !keyEventEditor) {
            val beforeSpan = b.dropLast(last.committed.length.coerceAtMost(b.length))
            val (p2, p1) = TypingWord.previousTwoWords(beforeSpan)
            phrases?.unrecord(last.language, p1, right, p2, sentenceStart = TypingWord.startsSentence(beforeSpan))
        }
        // Adaptive touch: the word kept as typed over the fix teaches where its taps meant to go.
        teacher?.undone(wrong)
        // Looser fast taps: an undone correction of a fast word says its taps were read too loosely.
        tuner?.undone(wrong, right, last.speed)
        val typed = last.original.substringAfterLast(' ')
        noteBilingual(word, typed, BilingualMode.SPACE)
        val after = advanceBefore(b, last.committed.length, last.original)
        prefix = after.dropLast(typed.length).takeLast(40); word?.restored(typed, prefix)
        // Labs › Keyboard › Learn new words: kept only once the word ends unchanged ([learnKept]); one of two words a
        // missed space joined is not a word the person kept, and the word before's repair is left to its own undo.
        if (last.revised == null) kept.undone(last.original, typed, last.language, prefix, after) else kept.drop()
        if (expectedCaret >= 0) recordExpectedCaret(expectedCaret + last.original.length - last.committed.length)
        return true
    }

    /** Undo dictation: the last dictation goes, if it is still right before the cursor with nothing selected. */
    /** Undo the last dictation if it is still undoable; whether anything was undone (voice commands and
     * the chip both read it). */
    fun undoDictation(): Boolean {
        val d = dictated ?: return false
        offerUndo(null)
        if (!undoable(d) || !replace(d.text, "")) return false
        if (usageAllowed) Usage.dictationUndone()
        dictationObservePending = false; main?.removeCallbacks(pendingDictationObserve)
        tracker.undone()
        resetTyping(); clearSpaces(); showPredictions(before())
        return true
    }
    private fun undoable(d: Dictated): Boolean {
        if (secure || !target.connected || hasSelection() || !endsWith(d.text)) return false
        val after = target.after(d.after.length).orEmpty()
        return after.startsWith(d.after) || d.after.startsWith(after)
    }
    private fun offerUndo(next: Dictated?) {
        main?.removeCallbacks(dropDictation)
        val shown = dictated != null
        dictated = next
        if (next != null) main?.postDelayed(dropDictation, UNDO_MS)
        if (shown || next != null) surface?.undoDictation(next != null)
    }
    /** Any edit through the keys ends the Undo dictation offer, a signed dictation's effect on the next, and the
     * last key press's read of the text after the cursor. */
    private fun edited(invalidateAfter: Boolean = true) {
        settleSwipe(SwipeOutcome.Abandoned)
        if (invalidateAfter) afterRead = false
        inspected = null
        if (deletedUndo != null) { deletedUndo = null; surface?.undoDelete(null) }
        edits++
        if (dictated != null) offerUndo(null); continuation.clear(); forgetSwipe(); retries.forget()
    }

    // MARK: Swipe typing (Keyboard › Swipe typing; SwipeTyping.kt and KeyPlaneView)

    /** What a swipe here is read with: the layout's reader and the word before. */
    class SwipeContext(val reader: SwipeReader, val previous: String?, val sentenceContext: List<String> = emptyList())

    /** Whether a letter touch may become a swipe now: the setting on, on the letters page of a word field
     * (not a password, email address or number, where Hex reads no words), with its typing model loaded and not
     * English's list standing in for a language without one. */
    val swipes get() = emojiQuery == null && feedback.swipe && !secure && word?.standIn == false && !symbols && pad == null && target.connected
    /** Where [swipes] would be but English's list only stands in for the dictation language's words, or the layout has
     * no model yet: a swipe types nothing, as before, and the strip says so ([swipeUnavailable]). */
    val swipeUnreadable get() = emojiQuery == null && feedback.swipe && !secure && (word?.standIn == true || (wordField && literalLayout)) &&
        !symbols && pad == null && target.connected
    /** The layout has keys but no typing model yet (Русский): no word is read, so taps type as tapped. */
    private var literalLayout = false

    /** A letter touch became a swipe: its key no longer types. Null when it can't be one here. */
    fun beginSwipe(): SwipeContext? {
        if (!swipes) {
            if (swipeUnreadable && !toldSwipe) { toldSwipe = true; swipeUnavailable() }
            return null
        }
        val w = word ?: return null
        // A word delete took back stays remembered for this swipe; anything else ends the Undo dictation offer.
        if (dictated != null) offerUndo(null)
        swipeRepair = null
        settleSwipe(SwipeOutcome.Kept)
        continuation.clear(); cancelChip(); forgetSwipe(); adaptive?.forget()
        val b = before()
        val swipeText = if (SwipeText.needsSpace(b)) "$b " else b
        val ctxWords = NeuralContext.words(swipeText)
        val swipeSecondary = if (feedback.bilingualEnglish && feedback.bilingualSwipe) w.secondary else null
        val prevWord = TypingWord.previousWord(swipeText).takeIf { it.isNotEmpty() }
        val reader = w.decoder.swipe.also {
            it.prepare(feedback.suggestSwearWords, swipeSecondary, w.neuralLanguage, w.personalLanguage,
                feedback.lenientSwipe, bilingualPenalties = swipeSecondary?.let { w.penaltiesFor(prevWord) }) { candidate ->
                userBlocked(w.decoder.model.language, candidate) ||
                    (feedback.bilingualEnglish && w.decoder.model.language != "en" && userBlocked("en", candidate))
            }
        }
        swiping = true
        swipeUsageId = if (usageAllowed) Usage.swipeStarted() else 0
        showStrip(emptyList())
        return SwipeContext(reader, prevWord, ctxWords)
    }

    /** The swipe under way reads as [readings] so far, best first: the strip shows the first, as it would go in. */
    fun swipePreview(readings: List<String>) {
        if (!swiping) return
        val b = before()
        val first = retries.reordered(readings, b).firstOrNull() ?: return
        showStrip(listOf(Suggestion(smartWord(swipeCased(first, swipeCapital(b, SwipeText.needsSpace(b)))),
            Suggestion.Kind.Word)))
    }

    /** The swipe ended: its best reading goes in (none when [readings] is empty, as for a cancelled swipe), after a
     * space unless the text before ends in one or in opening punctuation, with a capital from shift or the sentence,
     * and the strip offers the next three. The next tapped letter goes in after a space; a closing mark against it. */
    fun endSwipe(readings: List<String>, path: String? = null, ms: Long = 0, points: Int = 0) {
        if (!swiping) return
        swiping = false
        val w = word
        if (!target.connected || w == null || readings.isEmpty()) {
            if (usageAllowed && readings.isEmpty()) {
                val b = before()
                Usage.swipeNoReading(readings, TypingWord.previousWord(b).takeIf { it.isNotEmpty() }, ms,
                    w?.decoder?.model?.language ?: typingLanguage() ?: "es", usageField, path, points)
            }
            swipeUsageId = 0
            showStrip(emptyList()); return
        }
        val b = before()
        val ordered = retries.typing(readings, b)
        val space = SwipeText.needsSpace(b)
        val capital = swipeCapital(b, space)
        val text = smartWord(swipeCased(ordered.first(), capital, b))
        val alternatives = swipeAlternatives(w, ordered, capital, b).map(::smartWord)
        val inserted = if (space) " $text" else text
        clearSpaces(); resetTyping()
        if (!commitToTarget(inserted)) return
        recordEdit("", inserted)
        val confBefore = bilingualSnapshot()
        recordPhrase(w, b, text)
        noteBilingual(w, text, BilingualMode.SWIPE)
        val usageId = swipeUsageId
        if (usageAllowed) Usage.swipeCompleted(usageId, ordered, text, TypingWord.previousWord(b).takeIf { it.isNotEmpty() },
            ms, w.decoder.model.language, usageField, path, points)
        swiped = Swiped(text, alternatives, usageId, confBefore); takenBack = null
        swipeUsageId = 0
        swipeAnchor = advanceBefore(b, 0, inserted)
        val prefix = if (space) "$b " else b
        swipeRepair = RetroactiveRepair.SwipeSnapshot(
            word = text,
            alternatives = alternatives,
            before = prefix,
            previous = TypingWord.previousWord(prefix).takeIf { it.isNotEmpty() },
            after = target.after(1),
            at = clock(),
            field = repair.fieldEpoch,
            language = w.decoder.model.language,
        )
        showStrip(alternatives.map { Suggestion(it, Suggestion.Kind.Word) })
        inputDone()
    }

    /** A swipe that read as nothing, was cancelled, or was a tap that slid: nothing goes in. */
    fun cancelSwipe() {
        if (!swiping) return
        swiping = false
        if (usageAllowed) Usage.swipeCancelled()
        swipeUsageId = 0
        showStrip(emptyList())
    }

    /** Whether a swiped word starts with a capital: shift (one-shot, held, caps lock, or the field's own capital at
     * the cursor), or the capital the space the swipe adds brings to a sentence ("Hi." then a swipe types " There"). */
    private fun swipeCapital(before: String, space: Boolean): Boolean {
        if (shift.uppercase) return true
        if (!space || !feedback.autoCapitalize) return false
        val mask = (editor?.inputType ?: 0) and
            (InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_CAP_WORDS or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        if (mask == 0) return false
        return mask != InputType.TYPE_TEXT_FLAG_CAP_SENTENCES || TypingWord.startsSentence("$before ")
    }

    /** A reading as it goes in: all capitals with caps lock, a capital first letter with [capital] unless it has
     * internal capitals ("iPhone", "ChatGPT"), else as the word list writes it mid-sentence. */
    private fun swipeCased(reading: String, capital: Boolean, beforeText: String = before()): String {
        if (shift.locked) return reading.uppercase(java.util.Locale.ROOT)
        val shown = word?.swiped(reading, TypingWord.previousWord(beforeText).takeIf { it.isNotEmpty() }) ?: reading
        return if (capital && shown.drop(1).none { it.isUpperCase() })
            shown.replaceFirstChar { it.uppercase(java.util.Locale.ROOT) }
        else shown
    }

    /** The strip's other readings after a swipe, cased as its word is; a reading that is one of your shortcuts shows
     * as its phrase (the swiped word's first), which space never puts in. */
    private fun swipeAlternatives(w: TypingWord, readings: List<String>, capital: Boolean, beforeText: String): List<String> {
        val out = ArrayList<String>(3)
        fun phrase(reading: String) = w.decoder.personal?.shortcut(
            if (capital) reading.replaceFirstChar { it.uppercase(java.util.Locale.ROOT) } else reading)
        phrase(readings.first())?.let(out::add)
        for (r in readings.drop(1)) {
            val item = phrase(r) ?: swipeCased(r, capital, beforeText)
            if (out.none { it == item }) out.add(item)
            if (out.size == 3) break
        }
        return out
    }

    /** The strip tapped right after a swipe: another reading takes the swiped word's place, or a word delete took
     * back goes in again. False when [text] isn't one of them. */
    private fun pickSwiped(text: String): Boolean {
        swipeRepair = null
        val back = takenBack
        if (back != null && back.first == text) {
            val b = before()
            if (!sameAnchor(back.second, b) || !commitToTarget(text)) { forgetSwipe(); return false }
            takenBack = null
            noteBilingual(word, text, BilingualMode.PICK)
            swiped = Swiped(text, emptyList()); swipeAnchor = advanceBefore(b, 0, text)
            showStrip(emptyList()); inputDone(); return true
        }
        val s = swiped ?: return false
        if (text !in s.alternatives) return false
        val b = before()
        if (!sameAnchor(swipeAnchor, b) || !replace(s.word, text)) { forgetSwipe(); return false }
        if (usageAllowed && s.usageId > 0) Usage.swipeOutcome(s.usageId, SwipeOutcome.Alternative, s.alternatives.indexOf(text) + 1)
        restoreBilingual(s.confidenceBefore)
        noteBilingual(word, text, BilingualMode.PICK)
        val alternatives = (listOf(s.word) + s.alternatives.filter { it != text }).take(3)
        swiped = Swiped(text, alternatives, confidenceBefore = s.confidenceBefore); swipeAnchor = advanceBefore(b, s.word.length, text)
        showStrip(alternatives.map { Suggestion(it, Suggestion.Kind.Word) })
        return true
    }

    /** Right after a swipe, delete takes back its whole word, as Gboard's does: the space before it stays, the strip
     * offers the word again, and the next swipe there types its next reading. */
    private fun deleteSwiped(): Boolean {
        swipeRepair = null
        val s = swiped ?: return false
        val b = before()
        if (!SwipeText.takesBack(b, swipeAnchor, s.word, feedback.swipeDeleteLetters) || !replace(s.word, "")) return false
        restoreBilingual(s.confidenceBefore)
        if (usageAllowed && s.usageId > 0) Usage.swipeOutcome(s.usageId, SwipeOutcome.Deleted)
        adaptive?.forget()
        if (dictated != null) offerUndo(null)
        continuation.clear(); clearSpaces(); resetTyping()
        val left = advanceBefore(b, s.word.length, "")
        swiped = null
        retries.tookBack(s.word, left)
        takenBack = s.word to left
        showStrip(listOf(Suggestion(s.word, Suggestion.Kind.Word)))
        refreshCaps()
        return true
    }
}
