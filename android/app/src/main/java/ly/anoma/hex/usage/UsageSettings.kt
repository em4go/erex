package ly.anoma.hex.usage

import ly.anoma.hex.keyboard.HoldSpace
import ly.anoma.hex.typing.TypingPreferences

/** The keyboard settings and labs that colour a day's numbers, packed into one long. A bit is appended, never
 * reordered: a stored day still names the same switches after an update. The report shows only the names. */
internal object UsageSettings {
    private val entries: List<Pair<String, (TypingPreferences) -> Boolean>> = listOf(
        "autocorrect" to { p -> p.autocorrect },
        "spatial" to { p -> p.spatial },
        "swipe" to { p -> p.swipe },
        "suggest swear words" to { p -> p.suggestSwearWords },
        "number row" to { p -> p.numberRow },
        "emoji suggestions" to { p -> p.emojiSuggestions },
        "emoji search" to { p -> p.emojiSearch },
        "emoji kitchen" to { p -> p.emojiKitchen },
        "keyboard tools" to { p -> p.keyboardTools },
        "tools between words" to { p -> p.toolsBetweenWords },
        "smart quotes" to { p -> p.smartQuotes },
        "delete swiped words letter by letter" to { p -> p.swipeDeleteLetters },
        "tolerant swipes" to { p -> p.lenientSwipe },
        "delete words when held" to { p -> p.deleteWords },
        "hold space to move the cursor" to { p -> p.holdSpace == HoldSpace.Cursor },
        "punctuation after autocorrect" to { p -> p.marksTakeFixSpace },
        "space after punctuation" to { p -> p.marksKeepSpace },
        "closing quotes take the space" to { p -> p.closingQuoteTakesSpace },
        "SwiftKey layout" to { p -> p.swiftKeyLayout },
        "compact German" to { p -> p.compactGerman },
        "learn new words" to { p -> p.learnWords },
        "learn your phrases" to { p -> p.learnPhrases },
        "bilingual English" to { p -> p.bilingualEnglish },
        "bilingual swipe" to { p -> p.bilingualSwipe },
        "Spanish opening marks" to { p -> p.spanishOpeningMarks },
        "retroactive repair" to { p -> p.retroactiveRepair },
        "Spanish neural model" to { p -> p.spanishNeuralLm },
        "adaptive touch" to { p -> p.adaptiveTouch },
        "looser fast taps" to { p -> p.fastTaps },
        "letters over the space bar as spaces" to { p -> p.letterSpaces },
        "whole word one key off" to { p -> p.shiftedWords },
        "clipboard history" to { p -> p.clipboardHistory },
        "password manager suggestions" to { p -> p.passwordManagerSuggestions },
        "autocorrect in search bars" to { p -> p.searchAutocorrect },
        "key click volume" to { p -> p.keyClickVolume },
        "keypress vibration strength" to { p -> p.keyVibration },
        "voice only" to { p -> p.voiceOnly },
        "voice bar from the Hex menu" to { p -> p.voiceBarFromMenu },
        "emoji favourites" to { p -> p.emojiFavourites },
        "hungarian qwerty" to { p -> p.hungarianQwerty },
        "arabic layout" to { p -> p.arabicLayout },
        "hardware keyboard" to { p -> p.hardwareKeyboard },
        "hold space to dictate" to { p -> p.holdSpace == HoldSpace.Dictation },
        "remember my details" to { p -> p.rememberEmails },
        "custom height" to { p -> p.customHeight },
        "korean layout" to { p -> p.koreanLayout },
        "hardware shortcut hold" to { p -> p.hardwareShortcutHold },
        "custom hardware shortcut" to { p -> p.hardwareShortcut != ly.anoma.hex.keyboard.HardwareShortcut.CtrlSpace },
        "clipboard keys" to { p -> p.clipboardKeys },
        "silent keys" to { p -> p.silentKeys },
        "split keyboard when unfolded" to { p -> p.splitUnfolded },
    )

    fun mask(preferences: TypingPreferences): Long {
        var mask = 0L
        entries.forEachIndexed { index, entry -> if (entry.second(preferences)) mask = mask or (1L shl index) }
        return mask
    }

    fun names(mask: Long): List<String> = entries.filterIndexed { index, _ -> mask and (1L shl index) != 0L }.map { it.first }
}
