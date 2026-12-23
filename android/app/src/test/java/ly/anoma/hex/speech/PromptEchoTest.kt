package ly.anoma.hex.speech

import org.junit.Assert.assertEquals
import org.junit.Test

/** Fase 2 close-out: desktop prompt_echo.rs ported to plain text for the long-form Whisper path (no native
 * retry there) and the Parakeet English vocabulary path. */
class PromptEchoTest {
    @Test fun aWholeTranscriptThatIsThePromptIsDropped() {
        assertEquals("", PromptEcho.drop("GitHub, Claude, Kubernetes", listOf("GitHub", "Claude", "Kubernetes")))
        assertEquals("", PromptEcho.drop("GitHub Claude", listOf("GitHub", "Claude", "Kubernetes")))
    }

    @Test fun aWrappedPromptEchoIsDropped() {
        assertEquals("", PromptEcho.drop("Vocabulary: GitHub, Claude", listOf("GitHub", "Claude")))
        assertEquals("", PromptEcho.drop("hotwords: GitHub", listOf("GitHub")))
    }

    @Test fun aRepeatedSingleTermIsDropped() {
        assertEquals("", PromptEcho.drop("GitHub GitHub GitHub", listOf("GitHub")))
        assertEquals("GitHub works.", PromptEcho.drop("GitHub works.", listOf("GitHub")))
    }

    @Test fun edgeEchoClausesComeOffRealSpeechStays() {
        assertEquals("Hello world today.", PromptEcho.drop(
            "GitHub, Claude. Hello world today.", listOf("GitHub", "Claude", "Kubernetes")))
        assertEquals("Hello world today.", PromptEcho.drop(
            "Hello world today. GitHub, Claude.", listOf("GitHub", "Claude", "Kubernetes")))
    }

    @Test fun genuineSpeechContainingATermIsUntouched() {
        val text = "I pushed to GitHub and Claude reviewed it."
        assertEquals(text, PromptEcho.drop(text, listOf("GitHub", "Claude")))
        assertEquals("Hello world.", PromptEcho.drop("Hello world.", emptyList()))
        assertEquals("Hello world.", PromptEcho.drop("Hello world.", listOf("GitHub")))
    }

    @Test fun aRealSentenceMatchingASingleTermIsNotAnEcho() {
        assertEquals("Claude. ¿Qué opinas?", PromptEcho.drop("Claude. ¿Qué opinas?", listOf("Claude")))
        assertEquals("", PromptEcho.drop("hotwords: Claude", listOf("Claude")))
    }

    @Test fun numberWordsFoldLikeTheScorer() {
        assertEquals("", PromptEcho.drop("one two three", listOf("1", "2", "3")))
    }
}
