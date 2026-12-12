package ly.anoma.hex.speech

import org.junit.Assert.assertEquals
import org.junit.Test

/** Fase 2 steps 1-2: segments join their raw words in spoken order for both the live preview and the
 * final insertion, and the language Automatic chose comes from the segments themselves. */
class SegmentAssemblyTest {
    @Test fun joinedSegmentsSkipsBlanksAndFailures() {
        assertEquals("hola mundo otra vez", joinedSegments(listOf(
            Heard("hola mundo"), Heard(null), Heard("  "), Heard("otra vez"))))
        assertEquals("", joinedSegments(listOf(Heard(null), Heard(""))))
        assertEquals("", joinedSegments(emptyList()))
    }

    @Test fun segmentOptionsPreferTheLatestChosenLanguage() {
        val base = SpeechOptions(Style.Polished, DictationLanguage.English, true, false,
            candidates = listOf(DictationLanguage.English, DictationLanguage.Spanish))
        val heard = listOf(Heard("hello", spoken = DictationLanguage.English),
            Heard("hola", spoken = DictationLanguage.Spanish))
        assertEquals(DictationLanguage.Spanish, segmentOptions(base, heard).spoken)
        assertEquals(DictationLanguage.English, segmentOptions(base, heard.reversed()).spoken)
        assertEquals(DictationLanguage.English, segmentOptions(base, listOf(Heard("hello"))).spoken)
    }

    @Test fun editingCommandsMatchOnlyAsTheWholeDictation() {
        assertEquals(DictationCommand.UndoLast, DictationCommands.detect("Borra eso."))
        assertEquals(DictationCommand.UndoLast, DictationCommands.detect("¡Deshaz eso!"))
        assertEquals(DictationCommand.DeleteWord, DictationCommands.detect("borra la última palabra"))
        assertEquals(DictationCommand.DeleteSentence, DictationCommands.detect("Borra la ultima frase."))
        assertEquals(null, DictationCommands.detect("borra eso de la lista y sigue"))
        assertEquals(null, DictationCommands.detect("ayer borre eso sin querer"))
        assertEquals(null, DictationCommands.detect("Hola mundo."))
    }

    @Test fun aSegmentsPreviewFormatsLikeTheFinalText() {
        // The preview is SpokenText.format over joinedSegments: same words, same finishing period.
        val options = SpeechOptions(Style.Polished, DictationLanguage.Spanish, false, false)
        val preview = SpokenText.format(joinedSegments(listOf(Heard("llegue manana"), Heard("punto nos vemos"))), options)
        assertEquals("Llegue manana punto nos vemos.", preview)
    }
}
