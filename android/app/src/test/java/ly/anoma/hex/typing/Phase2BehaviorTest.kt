package ly.anoma.hex.typing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase2BehaviorTest {
    private val day = 86_400_000L

    @Test fun languagesListsEveryBucketAndSingleWordForgetKeepsOthers() {
        val model = PersonalLanguageModel { 100L * day }
        repeat(3) {
            model.record("es", "hola", "mundo")
            model.record("en", "hello", "mundo")
        }
        repeat(3) { model.record("es", "buenas", "tardes") }
        assertEquals(listOf("en", "es"), model.languages())
        assertTrue("mundo" in model.learnedWords("es"))
        assertTrue("mundo" in model.learnedWords("en"))

        model.forget("es", "mundo")
        assertFalse("mundo" in model.learnedWords("es"))
        assertTrue("mundo" in model.learnedWords("en"))
        assertTrue("tardes" in model.learnedWords("es"))
        // A word forgotten from one bucket still predicts in the other.
        assertEquals(0.0, model.personalBonus("es", "mundo", "hola"), 0.0)
        assertTrue(model.personalBonus("en", "mundo", "hello") > 0.0)
    }

    @Test fun lexiconGroupsAllSourcesAndFiltersCaseAndAccentInsensitively() {
        val learned = listOf(LexiconWord("mañana", WordSource.Learned, "es"))
        val dictionary = listOf(
            LexiconWord("GitHub", WordSource.Dictionary, "en", shortcut = "gh", id = 1),
            LexiconWord("porque", WordSource.Dictionary, "es", shortcut = "xq", id = 2),
        )
        val imported = listOf(LexiconWord("Krintel", WordSource.Imported))
        val blocked = listOf(LexiconWord("tonto", WordSource.Blocked, "es"))
        val groups = PersonalLexicon.groups(learned, dictionary, imported, blocked)
        assertEquals(WordSource.entries.toList(), groups.map { it.source })
        assertEquals(listOf("mañana"), PersonalLexicon.filter(learned, "MANANA").map { it.word })
        assertEquals(listOf("GitHub"), PersonalLexicon.filter(dictionary, "gith").map { it.word })
        assertEquals(listOf("porque"), PersonalLexicon.filter(dictionary, "XQ").map { it.word })
        assertEquals(listOf("Krintel"), PersonalLexicon.filter(imported, "krin").map { it.word })
        assertEquals(listOf("tonto"), PersonalLexicon.filter(blocked, "ES").map { it.word })
        assertEquals(learned, PersonalLexicon.filter(learned, "   "))
        assertTrue(PersonalLexicon.filter(learned, "zorbex").isEmpty())
        val old = setOf("hola", "que")
        assertTrue(PersonalLexicon.isNewWord("Zorbex") { it in old })
        assertFalse(PersonalLexicon.isNewWord("Hola") { it in old })
    }

    @Test fun dictionaryProblemValidatesWordsShortcutsAndPhrases() {
        assertNull(PersonalLexicon.dictionaryProblem("Zorbex", ""))
        assertNull(PersonalLexicon.dictionaryProblem("  Zorbex  ", "   "))
        assertNull(PersonalLexicon.dictionaryProblem("porque", "xq"))
        assertNull(PersonalLexicon.dictionaryProblem("por favor", "pf"))
        assertNull(PersonalLexicon.dictionaryProblem("don't", "dnt"))
        assertEquals(PersonalLexicon.Problem.Empty, PersonalLexicon.dictionaryProblem("  ", ""))
        assertEquals(PersonalLexicon.Problem.TooLong, PersonalLexicon.dictionaryProblem("a".repeat(PersonalLexicon.ENTRY_MAX + 1), ""))
        assertEquals(PersonalLexicon.Problem.NotAWord, PersonalLexicon.dictionaryProblem("z0rbex!", ""))
        assertEquals(PersonalLexicon.Problem.NotAWord, PersonalLexicon.dictionaryProblem("por favor", ""))
        assertEquals(PersonalLexicon.Problem.NotAWord, PersonalLexicon.dictionaryProblem("dos\npalabras", "dp"))
        assertEquals(PersonalLexicon.Problem.TooLong, PersonalLexicon.dictionaryProblem("porque", "x".repeat(PersonalLexicon.SHORTCUT_MAX + 1)))
        assertEquals(PersonalLexicon.Problem.BadShortcut, PersonalLexicon.dictionaryProblem("porque", "x q"))
        assertEquals(PersonalLexicon.Problem.BadShortcut, PersonalLexicon.dictionaryProblem("porque", "!!!"))
        assertEquals(PersonalLexicon.Problem.ShortcutSameAsWord, PersonalLexicon.dictionaryProblem("porque", "Porque"))
    }

    @Test fun importedWordsRemoveOneWithoutTouchingTheRest() {
        val words = listOf("Zorbex", "Krintel", "Vantor", "Plomex")
        assertEquals(listOf("Zorbex", "Vantor", "Plomex"), ImportedWords.without(words, "Krintel"))
        assertEquals(listOf("Zorbex", "Krintel", "Vantor", "Plomex"), ImportedWords.without(words, "oculto"))
        assertEquals(listOf("Krintel", "Vantor", "Plomex"), ImportedWords.without(words, "zorbex"))
    }
}
