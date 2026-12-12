package ly.anoma.hex.speech

import java.text.Normalizer
import java.util.Locale

/** Whole-dictation editing commands: the dictation *is* the command ("borra eso", "borra la última
 * palabra"), never a phrase inside a longer dictation — that guard is what keeps ordinary speech
 * that contains these words from being eaten as a command. Accents and a final mark are ignored. */
internal enum class DictationCommand { UndoLast, DeleteWord, DeleteSentence }

internal object DictationCommands {
    fun detect(text: String): DictationCommand? {
        val folded = Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "").replace('’', '\'')
            .trim().trimStart('¿', '¡', '"', '“', '«').trimEnd('.', '!', '?', ' ')
            .split(Regex("\\s+")).joinToString(" ")
        return when (folded) {
            "borra eso", "borra lo ultimo", "deshaz eso", "deshace eso", "deshaz", "deshacer", "quita eso" ->
                DictationCommand.UndoLast
            "borra la ultima palabra", "borra ultima palabra", "borra la palabra anterior" ->
                DictationCommand.DeleteWord
            "borra la ultima frase", "borra ultima frase", "borra la frase anterior" ->
                DictationCommand.DeleteSentence
            else -> null
        }
    }
}
