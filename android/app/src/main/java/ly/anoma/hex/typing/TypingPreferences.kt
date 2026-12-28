package ly.anoma.hex.typing

import android.content.Context
import android.content.SharedPreferences
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.pow
import ly.anoma.hex.keyboard.CursorSpeed
import ly.anoma.hex.keyboard.CustomHeight
import ly.anoma.hex.keyboard.HardwareShortcut
import ly.anoma.hex.keyboard.HeldDeleteWords
import ly.anoma.hex.keyboard.HoldDelay
import ly.anoma.hex.keyboard.KeyClick
import ly.anoma.hex.keyboard.KeyVibration
import ly.anoma.hex.keyboard.KeyboardHeight
import ly.anoma.hex.keyboard.KeyColor
import ly.anoma.hex.keyboard.HoldSpace
import ly.anoma.hex.speech.Spoken

internal class TypingPreferences(private val prefs: SharedPreferences, private val clock: () -> Long = System::currentTimeMillis) {
    constructor(context: Context) : this(context.getSharedPreferences("typing", Context.MODE_PRIVATE))
    var layout: Spoken?
        get() = Spoken.matching(prefs.getString("layout", null))
        set(value) { prefs.edit().putString("layout", value?.layoutCode).apply() }
    /** Settings › Keyboard › Auto-capitalisation: shift comes on where the field asks for a capital. On by default. */
    var autoCapitalize: Boolean
        get() = prefs.getBoolean("autoCapitalize", true)
        set(value) { prefs.edit().putBoolean("autoCapitalize", value).apply() }
    var autocorrect: Boolean
        get() = prefs.getBoolean("autocorrect", true)
        set(value) { prefs.edit().putBoolean("autocorrect", value).apply() }
    var suggestSwearWords: Boolean
        get() = prefs.getBoolean(SUGGEST_SWEAR_WORDS, false)
        set(value) { prefs.edit().putBoolean(SUGGEST_SWEAR_WORDS, value).apply() }
    var spatial: Boolean
        get() = prefs.getBoolean("spatial", true)
        set(value) { prefs.edit().putBoolean("spatial", value).apply() }
    /** Keyboard › Swipe typing: slide through a word's letters to type it. On by default, as on iPhone and Gboard. */
    var swipe: Boolean
        get() = prefs.getBoolean("swipe", true)
        set(value) { prefs.edit().putBoolean("swipe", value).apply() }
    var popups: Boolean
        get() = prefs.getBoolean("popups", true)
        set(value) { prefs.edit().putBoolean("popups", value).apply() }
    var haptics: Boolean
        get() = prefs.getBoolean("haptics", true)
        set(value) { prefs.edit().putBoolean("haptics", value).apply() }
    /** Labs › Keyboard › Symbols on letter keys: a held second or third row key offers its symbol first. */
    var letterSymbols: Boolean
        get() = prefs.getBoolean("letterSymbols", false)
        set(value) { prefs.edit().putBoolean("letterSymbols", value).apply() }
    /** Labs › Keyboard › Number row: the digits above the letters. Off by default. */
    var numberRow: Boolean
        get() = prefs.getBoolean(NUMBER_ROW, false)
        set(value) { prefs.edit().putBoolean(NUMBER_ROW, value).apply() }
    /** Labs › Keyboard › Local currency: the phone's own currency on the ?123 page and d's held symbol
     * instead of $. Off by default. */
    var localCurrency: Boolean
        get() = prefs.getBoolean(LOCAL_CURRENCY, false)
        set(value) { prefs.edit().putBoolean(LOCAL_CURRENCY, value).apply() }
    /** Labs › Keyboard › Emoji suggestions: the word being typed's emoji in the strip, off by default. */
    var emojiSuggestions: Boolean
        get() = prefs.getBoolean(EMOJI_SUGGESTIONS, false)
        set(value) { prefs.edit().putBoolean(EMOJI_SUGGESTIONS, value).apply() }
    /** Labs › Keyboard › Emoji search: a search bar atop the emoji panel, the keys typing into it. Off by default. */
    var emojiSearch: Boolean
        get() = prefs.getBoolean(EMOJI_SEARCH, false)
        set(value) { prefs.edit().putBoolean(EMOJI_SEARCH, value).apply() }
    /** Labs › Keyboard › Emoji Kitchen: combines emojis into stickers sent via commitContent in supported apps. Off by default. */
    var emojiKitchen: Boolean
        get() = prefs.getBoolean(EMOJI_KITCHEN, false)
        set(value) { prefs.edit().putBoolean(EMOJI_KITCHEN, value).apply() }
    /** Labs › Keyboard › Emoji favourites: a row above the picker's grid with the emoji you pin, then the ones you use
     * most. Off by default. */
    var emojiFavourites: Boolean
        get() = prefs.getBoolean(EMOJI_FAVOURITES, false)
        set(value) { prefs.edit().putBoolean(EMOJI_FAVOURITES, value).apply() }
    /** Labs › Keyboard › Emoji favourites' pins, in the order they were pinned ([EmojiFavourites]); kept while the lab
     * is off, and only emoji, never what you wrote. */
    var pinnedEmoji: List<String>
        get() = prefs.getString(PINNED_EMOJI, null)?.split(",")?.filter { it.isNotEmpty() }.orEmpty()
        set(value) { prefs.edit().putString(PINNED_EMOJI, value.joinToString(",")).apply() }
    /** Labs › Keyboard › Keyboard tools: emoji, paste, settings and undo in the strip, off by default. */
    var keyboardTools: Boolean
        get() = prefs.getBoolean(KEYBOARD_TOOLS, false)
        set(value) { prefs.edit().putBoolean(KEYBOARD_TOOLS, value).apply() }
    /** Labs › Keyboard › Keyboard tools between words: with Keyboard tools on, the tools take the strip's line after a
     * sentence ends, and a key at the strip's start swaps next words for them ([ly.anoma.hex.keyboard.KeyboardTools],
     * #3235). Off by default. */
    var toolsBetweenWords: Boolean
        get() = prefs.getBoolean(TOOLS_BETWEEN_WORDS, false)
        set(value) { prefs.edit().putBoolean(TOOLS_BETWEEN_WORDS, value).apply() }
    /** Labs › Keyboard › Smart quotes: typographic ’ ‘ “ ” for the quote keys, suggestions and
     * dictation, off by default. */
    var smartQuotes: Boolean
        get() = prefs.getBoolean(SMART_QUOTES, false)
        set(value) { prefs.edit().putBoolean(SMART_QUOTES, value).apply() }
    /** Labs › Keyboard › Delete swiped words letter by letter: delete right after a swipe removes one letter
     * instead of taking the word back, as iPhone Hex's experiment (#2323). Off by default. */
    var swipeDeleteLetters: Boolean
        get() = prefs.getBoolean(SWIPE_DELETE_LETTERS, false)
        set(value) { prefs.edit().putBoolean(SWIPE_DELETE_LETTERS, value).apply() }
    /** Labs › Keyboard › Tolerant swipes: wider start, end and shape margins, a longer shortlist and a stronger
     * word model, for fast or imprecise traces. Off by default. */
    var lenientSwipe: Boolean
        get() = prefs.getBoolean(LENIENT_SWIPE, false)
        set(value) { prefs.edit().putBoolean(LENIENT_SWIPE, value).apply() }
    /** Labs › Keyboard › Delete words when held: a held Delete removes whole words, slowly at first and faster the
     * longer it is held ([ly.anoma.hex.keyboard.HeldDeleteWords]), as SwiftKey's does (#3007). Off by default. */
    var deleteWords: Boolean
        get() = prefs.getBoolean(DELETE_WORDS, false)
        set(value) { prefs.edit().putBoolean(DELETE_WORDS, value).apply() }
    /** Labs › Keyboard › Delete words when held › Initial delay: the gap after the first word, in ms (#3032). Kept
     * while the lab is off. */
    var deleteWordsDelay: Int
        get() = HeldDeleteWords.clampDelay(prefs.getInt(DELETE_WORDS_DELAY, HeldDeleteWords.FIRST_GAP))
        set(value) { prefs.edit().putInt(DELETE_WORDS_DELAY, HeldDeleteWords.clampDelay(value)).apply() }
    /** Labs › Keyboard › Delete words when held › Acceleration: how much shorter each next gap is, in % (#3032). Kept
     * while the lab is off. */
    var deleteWordsSpeedup: Int
        get() = HeldDeleteWords.clampSpeedup(prefs.getInt(DELETE_WORDS_SPEEDUP, HeldDeleteWords.SPEEDUP))
        set(value) { prefs.edit().putInt(DELETE_WORDS_SPEEDUP, HeldDeleteWords.clampSpeedup(value)).apply() }
    /** Labs › Keyboard › Hold space to move the cursor (#2963), read as [holdSpace]'s choice while none was made, so
     * someone who turned it on keeps the trackpad. The choice below has its row now. */
    private val legacyHoldSpaceCursor: Boolean
        get() = prefs.getBoolean(SPACE_HOLD_CURSOR, false)
    /** Labs › Keyboard › Cursor speed: how far a finger slides on the space bar for each character and line the
     * cursor moves ([ly.anoma.hex.keyboard.CursorSpeed]). Normal, today's gesture, until another step is chosen. */
    var cursorSpeed: CursorSpeed
        get() = CursorSpeed.of(prefs.getString(CURSOR_SPEED, null))
        set(value) { prefs.edit().putString(CURSOR_SPEED, value.key).apply() }
    /** Labs › Keyboard › Incognito: while it is on, nothing typed is learned or kept (learned words, the personal
     * phrase model, Adaptive touch, emoji and kaomoji recents, clipboard history). Off by default. */
    var incognito: Boolean
        get() = prefs.getBoolean(INCOGNITO, false)
        set(value) { prefs.edit().putBoolean(INCOGNITO, value).apply() }
    /** Labs › Local usage: local, text-free counts. Off by default; turning it off keeps what is stored. */
    var usageStudy: Boolean
        get() = prefs.getBoolean(USAGE_STUDY, false)
        set(value) { prefs.edit().putBoolean(USAGE_STUDY, value).apply() }
    /** Labs › Local usage › Save examples: the words of decisions, written on this phone and shared only on request. */
    var usageExamples: Boolean
        get() = prefs.getBoolean(USAGE_EXAMPLES, false)
        set(value) { prefs.edit().putBoolean(USAGE_EXAMPLES, value).apply() }
    /** Labs › Local usage › Save failed swipe paths: the finger path of swipes that ended wrong. */
    var usageSwipePaths: Boolean
        get() = prefs.getBoolean(USAGE_SWIPE_PATHS, false)
        set(value) { prefs.edit().putBoolean(USAGE_SWIPE_PATHS, value).apply() }
    /** Labs › Keyboard › Arabic layout: العربية's keys join Keyboard › Keyboard layout (Arabic types as tapped, with
     * no typing model, as Русский does). Off by default; the chosen layout is kept while it is off. */
    var arabicLayout: Boolean
        get() = prefs.getBoolean(ARABIC_LAYOUT, false)
        set(value) { prefs.edit().putBoolean(ARABIC_LAYOUT, value).apply() }
    /** Labs › Keyboard › Korean layout: 한국어's 두벌식 keys join Keyboard › Keyboard layout, their jamo composed into
     * syllables as typed, with no typing model. Off by default; the chosen layout is kept while it is off. */
    var koreanLayout: Boolean
        get() = prefs.getBoolean(KOREAN_LAYOUT, false)
        set(value) { prefs.edit().putBoolean(KOREAN_LAYOUT, value).apply() }
    /** The layout pinned in Keyboard › Keyboard layout, unless it is a Labs one whose switch is off: it stays saved,
     * so turning the lab back on restores it. */
    val pinnedLayout: Spoken?
        get() = layout?.takeIf { it in Spoken.available(arabicLayout, koreanLayout) }
    /** Labs › Keyboard › SwiftKey words: the words imported from another keyboard's export ([ImportedWords])
     * join your own words in suggestions. Off by default; the imported list stays on the phone while off. */
    var importedWords: Boolean
        get() = prefs.getBoolean(USE_IMPORTED_WORDS, false)
        set(value) { prefs.edit().putBoolean(USE_IMPORTED_WORDS, value).apply() }
    /** Labs › Keyboard › Contact names: reads contact display names locally into memory when enabled and permission
     * is granted so names and surnames are suggested, accented and capitalized properly. Off by default. */
    var contactNames: Boolean
        get() = prefs.getBoolean(CONTACT_NAMES, false)
        set(value) { prefs.edit().putBoolean(CONTACT_NAMES, value).apply() }
    /** Labs › Keyboard › Punctuation after autocorrect: a clause mark typed right after an autocorrection or a text
     * replacement on space takes the space it typed, as one does after a pick (#2813). Off by default. */
    var marksTakeFixSpace: Boolean
        get() = prefs.getBoolean(MARKS_TAKE_FIX_SPACE, false)
        set(value) { prefs.edit().putBoolean(MARKS_TAKE_FIX_SPACE, value).apply() }
    /** Labs › Keyboard › Space after punctuation: inserts a space automatically after , . ? ! ; : when typing
     * (also when a clause mark takes a pick's/fix's space), respecting decimals, times, URLs, emails, abbreviations
     * and ellipses, and swallowing a space typed straight after (#3000). Off by default. */
    var marksKeepSpace: Boolean
        get() = prefs.getBoolean(MARKS_KEEP_SPACE, false)
        set(value) { prefs.edit().putBoolean(MARKS_KEEP_SPACE, value).apply() }
    /** Labs › Keyboard › Click when a hold opens: with Haptics on, a held key plays a key press's click the moment its
     * symbols or accents open (#3006). Off by default. */
    var holdClick: Boolean
        get() = prefs.getBoolean(HOLD_CLICK, false)
        set(value) { prefs.edit().putBoolean(HOLD_CLICK, value).apply() }
    /** Labs › Keyboard › Tick while sliding: with Haptics on, a space bar slide (or the Hold space trackpad) ticks for
     * each character the cursor moves, and a Delete slide for each word its selection gains or loses (#3453). Off by default. */
    var slideTicks: Boolean
        get() = prefs.getBoolean(SLIDE_TICKS, false)
        set(value) { prefs.edit().putBoolean(SLIDE_TICKS, value).apply() }
    /** Labs › Keyboard › Closing quotes take the space: a " or ” typed while a quote is open in the paragraph takes
     * the space before it, however it got there (#3001). Off by default. */
    var closingQuoteTakesSpace: Boolean
        get() = prefs.getBoolean(CLOSING_QUOTE_TAKES_SPACE, false)
        set(value) { prefs.edit().putBoolean(CLOSING_QUOTE_TAKES_SPACE, value).apply() }
    /** Labs › Keyboard › SwiftKey layout: Microsoft SwiftKey's held letter symbols, bottom row (emoji before the
     * comma), one-row held period with flicks, a held comma that dictates, and its 123 and {&= pages (#3021). Off by
     * default. */
    var swiftKeyLayout: Boolean
        get() = prefs.getBoolean(SWIFTKEY_LAYOUT, false)
        set(value) { prefs.edit().putBoolean(SWIFTKEY_LAYOUT, value).apply() }
    /** Labs › Keyboard › Compact German layout: German QWERTZ without the ü, ö and ä keys, which a, o and u hold
     * first instead (#3039). Off by default. */
    var compactGerman: Boolean
        get() = prefs.getBoolean(COMPACT_GERMAN, false)
        set(value) { prefs.edit().putBoolean(COMPACT_GERMAN, value).apply() }
    /** Labs › Keyboard › Hungarian QWERTY layout: Magyar's letters on QWERTY (iPhone Hex's "QWERTY – Magyar") instead of
     * the standard Hungarian QWERTZ, with the same held accents. Off by default. */
    var hungarianQwerty: Boolean
        get() = prefs.getBoolean(HUNGARIAN_QWERTY, false)
        set(value) { prefs.edit().putBoolean(HUNGARIAN_QWERTY, value).apply() }
    /** Labs › Keyboard › Learn new words: a spelling no dictionary knows that you keep as typed (its chip tapped over a
     * correction, or the correction undone) joins Android's personal dictionary ([LearnedWords], #3020). Off by default. */
    var learnWords: Boolean
        get() = prefs.getBoolean(LEARN_WORDS, false)
        set(value) { prefs.edit().putBoolean(LEARN_WORDS, value).apply() }
    /** Labs › Keyboard › Learn your phrases: remembers your own frequent words and word pairs locally on this phone
     * ([PersonalLanguageModel]) to improve next-word predictions, completions and close autocorrect calls.
     * On by default in Erex (upstream ships it off): local, bounded, never from secure/incognito fields,
     * and erasable from the same Labs page; an explicit off choice is kept. */
    var learnPhrases: Boolean
        get() = prefs.getBoolean(LEARN_PHRASES, true)
        set(value) { prefs.edit().putBoolean(LEARN_PHRASES, value).apply() }
    /** Labs › Keyboard › Bilingual English: recognizes English words alongside a non-English layout so English words
     * stay uncorrected and get English completions/fixes without switching keyboards. Off by default. */
    var bilingualEnglish: Boolean
        get() = prefs.getBoolean(BILINGUAL_ENGLISH, false)
        set(value) { prefs.edit().putBoolean(BILINGUAL_ENGLISH, value).apply() }
    /** Labs › Keyboard › Bilingual English › Bilingual swipe: with Bilingual English on, swipe typing also scores
     * English candidates alongside the active layout. Off by default because bilingual swipe can confuse short/similar
     * Spanish traces. */
    var bilingualSwipe: Boolean
        get() = prefs.getBoolean(BILINGUAL_SWIPE, false)
        set(value) { prefs.edit().putBoolean(BILINGUAL_SWIPE, value).apply() }
    /** Labs › Keyboard › Automatic ¿ and ¡: typing ? or ! in Spanish inserts the opening ¿/¡ at the start of the
     * clause and accents interrogative words (que → qué, como → cómo, etc.) retroactively. Off by default. */
    var spanishOpeningMarks: Boolean
        get() = prefs.getBoolean(SPANISH_OPENING_MARKS, false)
        set(value) { prefs.edit().putBoolean(SPANISH_OPENING_MARKS, value).apply() }
    /** Labs › Keyboard › Fix the word before you: once the next word is typed, the word before is reread with its
     * own taps, the words around it, and the neural model when the language has one (iOS RetroactiveWordRepair).
     * On by default; turning the Labs switch off keeps it off. */
    var retroactiveRepair: Boolean
        get() = prefs.getBoolean(RETROACTIVE_REPAIR, true)
        set(value) { prefs.edit().putBoolean(RETROACTIVE_REPAIR, value).apply() }
    /** Labs › Keyboard › Smart Spanish predictions: offline neural next-word LSTM model (`es.nwp.bin`) reading
     * the whole sentence to improve Spanish next-word predictions, accents, and swipe re-ranking. Off by default. */
    var spanishNeuralLm: Boolean
        get() = prefs.getBoolean(SPANISH_NEURAL_LM, false)
        set(value) { prefs.edit().putBoolean(SPANISH_NEURAL_LM, value).apply() }
    /** Labs › Keyboard › Adaptive touch: the decoder reads taps with your own key centres once it has learned them
     * ([AdaptiveTouch], kept by [AdaptiveTouchStore]). Off by default. */
    var adaptiveTouch: Boolean
        get() = prefs.getBoolean(ADAPTIVE_TOUCH, false)
        set(value) { prefs.edit().putBoolean(ADAPTIVE_TOUCH, value).apply() }
    /** Labs › Keyboard › Looser fast taps: a tap that comes quickly after the last key is read with a wider spread
     * ([FastTaps], #3232). Off by default. */
    var fastTaps: Boolean
        get() = prefs.getBoolean(FAST_TAPS, false)
        set(value) { prefs.edit().putBoolean(FAST_TAPS, value).apply() }
    /** How much wider Looser fast taps reads the fastest taps, as it tuned itself on this phone (0…0.8). */
    var fastTapsGain: Double
        get() = prefs.getFloat(FAST_TAPS_GAIN, FastTaps.START_GAIN.toFloat()).toDouble()
        set(value) { prefs.edit().putFloat(FAST_TAPS_GAIN, value.toFloat()).apply() }
    /** Forgets what Looser fast taps tuned: the gain starts again at [FastTaps.START_GAIN], and nothing is kept. */
    fun forgetFastTapsGain() { prefs.edit().remove(FAST_TAPS_GAIN).apply() }
    /** Labs › Keyboard › Letters over the space bar as spaces: several taps on the bottom row's lower half over the space
     * bar in one word, and one ending it, read as the spaces the thumb missed ([SpatialDecoder.decide], #3233). Off by
     * default. */
    var letterSpaces: Boolean
        get() = prefs.getBoolean(LETTER_SPACES, false)
        set(value) { prefs.edit().putBoolean(LETTER_SPACES, value).apply() }
    /** Labs › Keyboard › Whole word one key off: a spelling no dictionary knows is also read with all its taps moved by
     * one key ([ShiftedHand], #3378). Off by default. */
    var shiftedWords: Boolean
        get() = prefs.getBoolean(SHIFTED_WORDS, false)
        set(value) { prefs.edit().putBoolean(SHIFTED_WORDS, value).apply() }
    /** Labs › Keyboard › Clipboard history: the last texts copied, kept on this phone and offered in the Hex menu
     * ([ly.anoma.hex.keyboard.ClipboardHistory]). Off by default; off, the clipboard is never read for it. */
    var clipboardHistory: Boolean
        get() = prefs.getBoolean(CLIPBOARD_HISTORY, false)
        set(value) { prefs.edit().putBoolean(CLIPBOARD_HISTORY, value).apply() }
    /** Labs › Keyboard › Offer what I just copied: with Clipboard history and Keyboard tools on, the text copied in the
     * last 2 minutes shows once as chips in the tools' place, its snippets and the whole text
     * ([ly.anoma.hex.keyboard.JustCopied], #3188). Off by default. */
    var offerCopied: Boolean
        get() = prefs.getBoolean(OFFER_COPIED, false)
        set(value) { prefs.edit().putBoolean(OFFER_COPIED, value).apply() }
    /** Labs › Keyboard › Remember my details: a complete address typed in a field Hex may learn from is
     * remembered on this phone and offered in email fields ([RememberedEmails]), and your own profile name is
     * offered part by part in name fields ([OwnProfile]). On by default since Erex; turning it off deletes
     * what was remembered. */
    var rememberEmails: Boolean
        get() = prefs.getBoolean(REMEMBER_EMAILS, true)
        set(value) { prefs.edit().putBoolean(REMEMBER_EMAILS, value).apply() }
    /** Labs › Keyboard › Clipboard keys: Copy, Paste and Clipboard icons beside the Hex key while the strip is idle
     * ([ly.anoma.hex.keyboard.ClipboardKeys], #4353). Off by default. */
    var clipboardKeys: Boolean
        get() = prefs.getBoolean(CLIPBOARD_KEYS, false)
        set(value) { prefs.edit().putBoolean(CLIPBOARD_KEYS, value).apply() }
    /** Labs › Keyboard › Password manager suggestions: Android's inline autofill suggestions in the
     * strip, on by default since Erex: the service's own chips (a login, a code, and the profile name,
     * email, address and phone a form asks for) belong to the autofill service, and Hex never reads them. */
    var passwordManagerSuggestions: Boolean
        get() = prefs.getBoolean(PASSWORD_MANAGER_SUGGESTIONS, true)
        set(value) { prefs.edit().putBoolean(PASSWORD_MANAGER_SUGGESTIONS, value).apply() }
    /** Labs › Keyboard › Hex key on the left: the strip's Hex key, ✕ and the recording bar at its left end instead
     * of its right, for the other hand (#2800). Off by default. */
    var hexKeyLeft: Boolean
        get() = prefs.getBoolean(HEX_KEY_LEFT, false)
        set(value) { prefs.edit().putBoolean(HEX_KEY_LEFT, value).apply() }
    /** Labs › Keyboard › Split keyboard when unfolded: on an unfolded foldable or a tablet the keys split into two
     * halves at the sides ([ly.anoma.hex.keyboard.SplitKeys], #4636). Off by default. */
    var splitUnfolded: Boolean
        get() = prefs.getBoolean(SPLIT_UNFOLDED, false)
        set(value) { prefs.edit().putBoolean(SPLIT_UNFOLDED, value).apply() }
    /** Labs › Keyboard › Hold space: what a still hold of the space bar does ([HoldSpace]). Its slide to move the
     * cursor, and a press that types its space, are unchanged. Change language until another is chosen, which is the
     * lab off; the older Hold space to move the cursor switch (on: Move the cursor) stands while none was. */
    var holdSpace: HoldSpace
        get() = HoldSpace.of(prefs.getString(HOLD_SPACE, null), legacyHoldSpaceCursor)
        set(value) { prefs.edit().putString(HOLD_SPACE, value.key).apply() }
    /** Labs › Keyboard › Volume in the Hex menu: a Volume row that opens Android's own volume panel (#2868).
     * Off by default. */
    var volumeInMenu: Boolean
        get() = prefs.getBoolean(VOLUME_IN_MENU, false)
        set(value) { prefs.edit().putBoolean(VOLUME_IN_MENU, value).apply() }
    /** Labs › Keyboard › Recent languages first: the Hex menu's Language page lists the languages last picked there
     * first, after Automatic (#3603). Off by default. */
    var recentLanguagesFirst: Boolean
        get() = prefs.getBoolean(RECENT_LANGUAGES_FIRST, false)
        set(value) { prefs.edit().putBoolean(RECENT_LANGUAGES_FIRST, value).apply() }
    /** Labs › Keyboard › Key click volume: the key click at [keyClickPercent] instead of the phone's own level (#3005).
     * Off by default. */
    var keyClickVolume: Boolean
        get() = prefs.getBoolean(KEY_CLICK_VOLUME, false)
        set(value) { prefs.edit().putBoolean(KEY_CLICK_VOLUME, value).apply() }
    /** Labs › Keyboard › Key click volume's slider, [KeyClick.MIN]–[KeyClick.MAX]%; kept while the lab is off. */
    var keyClickPercent: Int
        get() = KeyClick.clamp(prefs.getInt(KEY_CLICK_PERCENT, KeyClick.DEFAULT))
        set(value) { prefs.edit().putInt(KEY_CLICK_PERCENT, KeyClick.clamp(value)).apply() }
    /** Labs › Keyboard › Silent keys: the keys play no click at all, while haptics and dictation sounds stay (#4357).
     * Off by default. */
    var silentKeys: Boolean
        get() = prefs.getBoolean(SILENT_KEYS, false)
        set(value) { prefs.edit().putBoolean(SILENT_KEYS, value).apply() }
    /** The percent the keys click at, [KeyClick.SILENT] for none (Silent keys), or null for the phone's own level. */
    val clickPercent: Int? get() = when {
        silentKeys -> KeyClick.SILENT
        keyClickVolume -> keyClickPercent
        else -> null
    }
    /** Labs › Keyboard › Keypress vibration strength: typing taps at [keyVibrationPercent] of the vibrator's range
     * instead of its default tap, on phones with amplitude control (#3319). Off by default. */
    var keyVibration: Boolean
        get() = prefs.getBoolean(KEY_VIBRATION, false)
        set(value) { prefs.edit().putBoolean(KEY_VIBRATION, value).apply() }
    /** Labs › Keyboard › Keypress vibration strength's slider, [KeyVibration.MIN]–[KeyVibration.MAX]%; kept while
     * the lab is off. */
    var keyVibrationPercent: Int
        get() = KeyVibration.clamp(prefs.getInt(KEY_VIBRATION_PERCENT, KeyVibration.DEFAULT))
        set(value) { prefs.edit().putInt(KEY_VIBRATION_PERCENT, KeyVibration.clamp(value)).apply() }
    /** The percent typing taps play at, or null for the usual tap (the lab off). */
    val vibrationPercent: Int? get() = if (keyVibration) keyVibrationPercent else null
    /** Labs › Keyboard › Voice-only mode: a "voice" subtype other keyboards switch to for dictation
     * alone, off by default. */
    var voiceOnly: Boolean
        get() = prefs.getBoolean(VOICE_ONLY, false)
        set(value) { prefs.edit().putBoolean(VOICE_ONLY, value).apply() }
    /** Labs › Keyboard › Voice bar from the Hex menu: the Hex menu's Voice only collapses the keys into a dictation
     * bar in the same field, and its Show keyboard brings them back (#2869). Off by default. */
    var voiceBarFromMenu: Boolean
        get() = prefs.getBoolean(VOICE_BAR_FROM_MENU, false)
        set(value) { prefs.edit().putBoolean(VOICE_BAR_FROM_MENU, value).apply() }
    /** Labs › Keyboard › Open as the voice bar: with Voice bar from the Hex menu on, each showing of the keyboard starts
     * as the dictation bar, and Show keyboard brings the keys back until it closes (#3578). Off by default. */
    var voiceBarFirst: Boolean
        get() = prefs.getBoolean(VOICE_BAR_FIRST, false)
        set(value) { prefs.edit().putBoolean(VOICE_BAR_FIRST, value).apply() }
    /** Labs › Keyboard › Autocorrect in search bars: gentle autocorrection and accents in search fields
     * (and omnibox queries until the text looks like a URL). Off by default. */
    var searchAutocorrect: Boolean
        get() = prefs.getBoolean(SEARCH_AUTOCORRECT, false)
        set(value) { prefs.edit().putBoolean(SEARCH_AUTOCORRECT, value).apply() }
    /** Settings › Keyboard › Height: Normal until another step is chosen. */
    var height: KeyboardHeight
        get() = KeyboardHeight.of(prefs.getString(HEIGHT, null))
        set(value) { prefs.edit().putString(HEIGHT, value.key).apply() }
    /** Labs › Keyboard › Custom height: the rows at [customHeightPercent] of Normal's step instead of [height]'s (#4077).
     * Off by default. */
    var customHeight: Boolean
        get() = prefs.getBoolean(CUSTOM_HEIGHT, false)
        set(value) { prefs.edit().putBoolean(CUSTOM_HEIGHT, value).apply() }
    /** Labs › Keyboard › Custom height's slider, [CustomHeight.MIN]–[CustomHeight.MAX]%: the chosen [height]'s until it
     * is moved, and kept while the lab is off. */
    var customHeightPercent: Int
        get() = CustomHeight.clamp(prefs.getInt(CUSTOM_HEIGHT_PERCENT, height.percent))
        set(value) { prefs.edit().putInt(CUSTOM_HEIGHT_PERCENT, CustomHeight.clamp(value)).apply() }
    /** The rows' step as a share of Normal's: [height]'s, or the slider's with the lab on. */
    val heightShare: Float get() = if (customHeight) customHeightPercent / 100f else height.share
    /** Labs › Keyboard › Hold delay: Default (today's timing) until another step is chosen. */
    var holdDelay: HoldDelay
        get() = HoldDelay.of(prefs.getString(HOLD_DELAY, null))
        set(value) { prefs.edit().putString(HOLD_DELAY, value.key).apply() }
    /** Labs › Keyboard › Hold delay › Custom's slider, [HoldDelay.CUSTOM_MIN]–[HoldDelay.CUSTOM_MAX] ms (#4070); kept
     * while another step is chosen. */
    var holdDelayCustom: Int
        get() = HoldDelay.clampCustom(prefs.getInt(HOLD_DELAY_CUSTOM, HoldDelay.Custom.millis.toInt()))
        set(value) { prefs.edit().putInt(HOLD_DELAY_CUSTOM, HoldDelay.clampCustom(value)).apply() }
    /** How long a key is held before its accents or symbols show, at the chosen [holdDelay]. */
    val holdKeysMillis: Long get() = holdDelay.keys(holdDelayCustom)
    /** How long the space bar is held before its hold acts, from Android's [system] touch-and-hold delay. */
    fun holdSpaceMillis(system: Long): Long = holdDelay.space(system, holdDelayCustom)
    /** Labs › Keyboard › Key colors: the keys in [keyColor]'s colours, off by default. */
    var keyColors: Boolean
        get() = prefs.getBoolean(KEY_COLORS, false)
        set(value) { prefs.edit().putBoolean(KEY_COLORS, value).apply() }
    /** Labs › Keyboard › Key colors › Color: Automatic until a theme is chosen; kept while the lab is off. */
    var keyColor: KeyColor
        get() = KeyColor.of(prefs.getString(KEY_COLOR, null))
        set(value) { prefs.edit().putString(KEY_COLOR, value.key).apply() }
    /** The colours the keys are drawn in: [keyColor] while the lab is on, else Automatic. */
    val drawnKeyColor get() = if (keyColors) keyColor else KeyColor.Automatic
    /** Labs › Keyboard › Hardware keyboard: with a Bluetooth or USB keyboard attached, Hex keeps a strip with the mic
     * and the suggestions instead of letting Android hide the whole input view, and reads the physical keys' typing
     * through its own autocorrect ([ly.anoma.hex.keyboard.HardwareKeyboard]). Off by default; off, no physical key is
     * read and the input view is Android's to hide. */
    var hardwareKeyboard: Boolean
        get() = prefs.getBoolean(HARDWARE_KEYBOARD, false)
        set(value) { prefs.edit().putBoolean(HARDWARE_KEYBOARD, value).apply() }
    /** Labs › Keyboard › Hardware keyboard › Dictation shortcut (#4262): the physical keyboard's chord that starts and
     * stops a dictation, Ctrl+Space until another is picked; kept while the lab is off. */
    var hardwareShortcut: HardwareShortcut
        get() = HardwareShortcut.of(prefs.getString(HARDWARE_SHORTCUT, null))
        set(value) { prefs.edit().putString(HARDWARE_SHORTCUT, value.key).apply() }
    /** Labs › Keyboard › Hardware keyboard › Hold the shortcut to talk (#4262): a dictation the shortcut started while
     * held past the hold delay finishes when it is let go; a tap still leaves it hands-free. Off by default. */
    var hardwareShortcutHold: Boolean
        get() = prefs.getBoolean(HARDWARE_SHORTCUT_HOLD, false)
        set(value) { prefs.edit().putBoolean(HARDWARE_SHORTCUT_HOLD, value).apply() }
    /** Labs › Keyboard › Test keyboard on Home: the practice field moves from Keyboard to Home (#2801). Off by default. */
    var testKeyboardOnHome: Boolean
        get() = prefs.getBoolean(TEST_KEYBOARD_ON_HOME, false)
        set(value) { prefs.edit().putBoolean(TEST_KEYBOARD_ON_HOME, value).apply() }

    @Volatile private var blockedKeys: MutableSet<String>? = null
    private val blockedKeysLock = Any()

    private fun loadedBlockedKeys(): MutableSet<String> {
        blockedKeys?.let { return it }
        synchronized(blockedKeysLock) {
            blockedKeys?.let { return it }
            val keys = ConcurrentHashMap.newKeySet<String>()
            for ((k, v) in prefs.all) {
                if (k.length == 44 && k.endsWith('=') && v is Int && v >= 2) keys.add(k)
            }
            blockedKeys = keys
            return keys
        }
    }

    // Remember only explicit rejection of this exact pair in this language; never save typed text.
    private fun pair(language: String, original: String, replacement: String): String {
        // A smart apostrophe counts as the straight one it replaces, so rejecting a fix twice still
        // blocks it when the keyboard inserts the fix's curly spelling.
        val bytes = (language + "\u0000" + original.lowercase(Locale.ROOT).replace('\u2019', '\'') + "\u0000" +
            replacement.lowercase(Locale.ROOT).replace('\u2019', '\'')).toByteArray()
        return Base64.getEncoder().encodeToString(sha256.get()!!.digest(bytes))
    }
    fun blocked(language: String, original: String, replacement: String): Boolean {
        val keys = loadedBlockedKeys()
        if (keys.isEmpty()) return false
        return pair(language, original, replacement) in keys
    }
    fun undo(language: String, original: String, replacement: String) {
        val key = pair(language, original, replacement)
        val next = (prefs.getInt(key, 0) + 1).coerceAtMost(2)
        prefs.edit().putInt(key, next).apply()
        if (next >= 2) loadedBlockedKeys().add(key)
    }

    // A decayed, context-sensitive rejection ledger. Values are hashed (never plain text), stored as
    // "count;day" strings so they do not collide with the older hashed-pair Int counts above.
    private fun rejectionKey(language: String, previous: String?, original: String, replacement: String): String {
        val bytes = (language + "\u0000" + previous.orEmpty().lowercase(Locale.ROOT) + "\u0000" +
            original.lowercase(Locale.ROOT).replace('\u2019', '\'') + "\u0000" +
            replacement.lowercase(Locale.ROOT).replace('\u2019', '\'')).toByteArray()
        return REJECTION_PREFIX + Base64.getEncoder().encodeToString(sha256.get()!!.digest(bytes))
    }
    fun noteRejection(language: String, previous: String?, original: String, replacement: String) {
        val key = rejectionKey(language, previous, original, replacement)
        val nowDay = (clock() / 86_400_000L).coerceAtLeast(0L).toInt()
        val raw = prefs.getString(key, null)
        var count = 0.0
        if (raw != null) {
            val parts = raw.split(';')
            val storedCount = parts.getOrNull(0)?.toDoubleOrNull() ?: 0.0
            val storedDay = parts.getOrNull(1)?.toIntOrNull() ?: nowDay
            val age = (nowDay - storedDay).coerceAtLeast(0)
            count = storedCount * 0.5.pow(age / REJECTION_HALF_LIFE_DAYS)
        }
        count = (count + 1.0).coerceAtMost(8.0)
        prefs.edit().putString(key, "$count;$nowDay").apply()
    }
    fun rejectionPenalty(language: String, previous: String?, original: String, replacement: String): Double {
        val raw = prefs.getString(rejectionKey(language, previous, original, replacement), null) ?: return 0.0
        val parts = raw.split(';')
        val storedCount = parts.getOrNull(0)?.toDoubleOrNull() ?: return 0.0
        val storedDay = parts.getOrNull(1)?.toIntOrNull() ?: return 0.0
        val nowDay = (clock() / 86_400_000L).coerceAtLeast(0L).toInt()
        val age = (nowDay - storedDay).coerceAtLeast(0)
        val decayed = storedCount * 0.5.pow(age / REJECTION_HALF_LIFE_DAYS)
        if (decayed <= 0.01) return 0.0
        return minOf(2.0, 0.8 * kotlin.math.ln(1.0 + decayed))
    }
    companion object {
        private const val REJECTION_PREFIX = "rej:"
        private const val REJECTION_HALF_LIFE_DAYS = 30.0
        private val sha256 = ThreadLocal.withInitial { MessageDigest.getInstance("SHA-256") }
        const val SUGGEST_SWEAR_WORDS = "suggestSwearWords"
        const val NUMBER_ROW = "numberRow"
        const val LOCAL_CURRENCY = "localCurrency"
        const val EMOJI_SUGGESTIONS = "emojiSuggestions"
        const val EMOJI_SEARCH = "emojiSearch"
        const val EMOJI_KITCHEN = "emojiKitchen"
        const val EMOJI_FAVOURITES = "emojiFavourites"
        const val PINNED_EMOJI = "pinnedEmoji"
        const val KEYBOARD_TOOLS = "keyboardTools"
        const val TOOLS_BETWEEN_WORDS = "toolsBetweenWords"
        const val SMART_QUOTES = "smartQuotes"
        const val SWIPE_DELETE_LETTERS = "swipeDeleteLetters"
        const val LENIENT_SWIPE = "lenientSwipe"
        const val DELETE_WORDS = "deleteWords"
        const val DELETE_WORDS_DELAY = "deleteWordsDelay"
        const val DELETE_WORDS_SPEEDUP = "deleteWordsSpeedup"
        const val SPACE_HOLD_CURSOR = "spaceHoldCursor"
        const val CURSOR_SPEED = "cursorSpeed"
        const val INCOGNITO = "incognito"
        const val USAGE_STUDY = "usageStudy"
        const val USAGE_EXAMPLES = "usageExamples"
        const val USAGE_SWIPE_PATHS = "usageSwipePaths"
        const val MARKS_TAKE_FIX_SPACE = "marksTakeFixSpace"
        const val MARKS_KEEP_SPACE = "marksKeepSpace"
        const val HOLD_CLICK = "holdClick"
        const val SLIDE_TICKS = "slideTicks"
        const val CLOSING_QUOTE_TAKES_SPACE = "closingQuoteTakesSpace"
        const val SWIFTKEY_LAYOUT = "swiftKeyLayout"
        const val COMPACT_GERMAN = "compactGerman"
        const val HUNGARIAN_QWERTY = "hungarianQwerty"
        const val ARABIC_LAYOUT = "arabicLayout"
        const val KOREAN_LAYOUT = "koreanLayout"
        const val LEARN_WORDS = "learnWords"
        const val LEARN_PHRASES = "learnPhrases"
        const val BILINGUAL_ENGLISH = "bilingualEnglish"
        const val BILINGUAL_SWIPE = "bilingualSwipe"
        const val SPANISH_OPENING_MARKS = "spanishOpeningMarks"
        const val SPANISH_NEURAL_LM = "spanishNeuralLm"
        const val RETROACTIVE_REPAIR = "retroactiveRepair"
        const val ADAPTIVE_TOUCH = "adaptiveTouch"
        const val FAST_TAPS = "fastTaps"
        const val FAST_TAPS_GAIN = "fastTapsGain"
        const val LETTER_SPACES = "letterSpaces"
        const val SHIFTED_WORDS = "shiftedWords"
        const val USE_IMPORTED_WORDS = "importedWords"
        const val CONTACT_NAMES = "contactNames"
        /** A counter [ImportedWords] bumps whenever the imported list changes, so the keyboard reads it again. */
        const val IMPORTED_WORDS = "importedWordsRevision"
        /** How many imported words are kept, saved with them. */
        const val IMPORTED_WORDS_COUNT = "importedWordsCount"
        const val PASSWORD_MANAGER_SUGGESTIONS = "passwordManagerSuggestions"
        const val REMEMBER_EMAILS = "rememberEmails"
        const val CLIPBOARD_HISTORY = "clipboardHistory"
        const val OFFER_COPIED = "offerCopied"
        const val CLIPBOARD_KEYS = "clipboardKeys"
        const val VOICE_ONLY = "voiceOnly"
        const val VOICE_BAR_FROM_MENU = "voiceBarFromMenu"
        const val VOICE_BAR_FIRST = "voiceBarFirst"
        const val SEARCH_AUTOCORRECT = "searchAutocorrect"
        const val HEIGHT = "keyboardHeight"
        const val CUSTOM_HEIGHT = "customKeyboardHeight"
        const val CUSTOM_HEIGHT_PERCENT = "customKeyboardHeightPercent"
        const val HOLD_DELAY = "holdDelay"
        const val HOLD_DELAY_CUSTOM = "holdDelayCustom"
        const val HEX_KEY_LEFT = "hexKeyLeft"
        const val SPLIT_UNFOLDED = "splitUnfolded"
        const val HOLD_SPACE = "holdSpace"
        const val VOLUME_IN_MENU = "volumeInMenu"
        const val RECENT_LANGUAGES_FIRST = "recentLanguagesFirst"
        const val KEY_CLICK_VOLUME = "keyClickVolume"
        const val KEY_CLICK_PERCENT = "keyClickPercent"
        const val SILENT_KEYS = "silentKeys"
        const val KEY_VIBRATION = "keyVibration"
        const val KEY_VIBRATION_PERCENT = "keyVibrationPercent"
        const val KEY_COLORS = "keyColors"
        const val KEY_COLOR = "keyColor"
        const val HARDWARE_KEYBOARD = "hardwareKeyboard"
        const val HARDWARE_SHORTCUT = "hardwareShortcut"
        const val HARDWARE_SHORTCUT_HOLD = "hardwareShortcutHold"
        const val TEST_KEYBOARD_ON_HOME = "testKeyboardOnHome"
    }
}
