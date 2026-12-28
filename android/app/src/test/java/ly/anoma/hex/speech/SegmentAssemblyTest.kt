package ly.anoma.hex.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Segments join their raw words in spoken order for the final insertion, and the language
 * Automatic chose comes from the segments themselves. */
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

    @Test fun joinedSegmentsFormatLikeTheFinalText() {
        val options = SpeechOptions(Style.Polished, DictationLanguage.Spanish, false, false)
        val formatted = SpokenText.format(joinedSegments(listOf(Heard("llegue manana"), Heard("punto nos vemos"))), options)
        assertEquals("Llegue manana punto nos vemos.", formatted)
    }

    @Test fun silentFinalSegmentIsSkippedOnlyAfterAVoicedSeal() {
        assertTrue(skipFinalSegment(-1, sealedAny = true))
        assertFalse(skipFinalSegment(-1, sealedAny = false))
        assertFalse(skipFinalSegment(0, sealedAny = true))
    }
}
