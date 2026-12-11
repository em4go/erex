package ly.anoma.hex.keyboard

import android.text.InputType
import android.view.inputmethod.EditorInfo

/** What a field lets typing do: [words] fields get the model's suggestions, next words, tap correction and
 * swipes, [corrects] fields also autocorrect on space and punctuation, [secure] fields are never read and type
 * literally, and [learns] fields let Hex remember what is typed there (an undone correction, an emoji pick).
 * A field that asks for no suggestions, completions or filtering still reads words: those flags describe what
 * the app offers, not whether its keyboard may offer suggestions of its own, and only an automatic correction
 * would speak over what the field asked for. A URL or web search field also reads words but never corrects, and
 * is [exact]: an address must keep what was typed, so Hex changes nothing there of its own (no double-space
 * period, no text replacement, no tap correction), and a mark that joins a word ("." or "/") takes the space a
 * picked suggestion added. Swipes and picks space as in any word field. A [keyEvents]
 * field keeps its own text on the other side (Android's TYPE_NULL, a terminal's), so nothing typed can be read back
 * or edited as text and only key presses reach it. An [email] field's strip offers only remembered addresses
 * (Labs › Keyboard › Remember my details), never the model's words; a [personName] field's strip offers your
 * own profile name part by part instead (the same lab).
 * Android's IME_FLAG_NO_PERSONALIZED_LEARNING only asks that nothing typed there be learned (a browser's
 * incognito tab), so such a field types as usual and keeps no such memory. */
internal data class FieldTyping(val secure: Boolean, val words: Boolean, val corrects: Boolean, val learns: Boolean,
                                 val keyEvents: Boolean, val exact: Boolean = false, val searchLike: Boolean = false,
                                 val email: Boolean = false, val personName: Boolean = false) {
    companion object {
        private val URL_DOMAIN_PATTERN = Regex("""[a-z0-9-]+\.[a-z]{2,}""", RegexOption.IGNORE_CASE)

        fun looksLikeUrl(before: String): Boolean {
            val line = before.substringAfterLast('\n')
            if (line.isEmpty()) return false
            return line.contains("://") || line.contains('/') || line.contains('@') ||
                line.contains("www.", ignoreCase = true) || URL_DOMAIN_PATTERN.containsMatchIn(line)
        }

        fun of(inputType: Int, imeOptions: Int, searchAutocorrect: Boolean = false): FieldTyping {
            val kind = inputType and InputType.TYPE_MASK_CLASS
            val variation = inputType and InputType.TYPE_MASK_VARIATION
            val secure = when (kind) {
                InputType.TYPE_CLASS_TEXT -> variation in setOf(InputType.TYPE_TEXT_VARIATION_PASSWORD,
                    InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)
                InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
                else -> false
            }
            val email = kind == InputType.TYPE_CLASS_TEXT &&
                variation in setOf(InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS)
            // An email field gets no words of the model's and no fix; its strip is the remembered addresses'
            // (Labs › Keyboard › Remember my details), which [email] names.
            val words = kind == InputType.TYPE_CLASS_TEXT && !secure && !email
            // A URL or web search field (Chrome's address bar) reads words, as Gboard's swipes and strip do there.
            val uri = words && variation == InputType.TYPE_TEXT_VARIATION_URI
            val exact = uri
            val searchAction = (imeOptions and EditorInfo.IME_MASK_ACTION) == EditorInfo.IME_ACTION_SEARCH
            val searchField = variation == InputType.TYPE_TEXT_VARIATION_FILTER ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT ||
                searchAction ||
                (inputType and (InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE)) != 0
            // A field asking for no suggestions, completions or filtering still reads words; only an automatic
            // correction is off there unless Labs › Keyboard › Autocorrect in search bars is on.
            val corrects = when {
                !words -> false
                uri -> searchAutocorrect
                searchField -> searchAutocorrect
                else -> true
            }
            val personName = kind == InputType.TYPE_CLASS_TEXT &&
                variation == InputType.TYPE_TEXT_VARIATION_PERSON_NAME
            return FieldTyping(secure, words, corrects, imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING == 0,
                keyEvents = kind == InputType.TYPE_NULL, exact = exact, searchLike = uri && searchAutocorrect, email = email,
                personName = personName)
        }
    }
}
