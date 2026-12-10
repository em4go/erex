package ly.anoma.hex.usage

import org.junit.Assert.assertEquals
import org.junit.Test

class UsageFixCategoryTest {
    @Test fun tellsAccentsFromCase() {
        assertEquals(FixCategory.Accent, FixCategory.of("cafe", "café"))
        assertEquals(FixCategory.Case, FixCategory.of("Hola", "hola"))
    }

    @Test fun tellsApostrophesAndSpaces() {
        assertEquals(FixCategory.Apostrophe, FixCategory.of("dont", "don't"))
        assertEquals(FixCategory.Space, FixCategory.of("hello world", "helloworld"))
    }

    @Test fun tellsTheOneLetterEdits() {
        assertEquals(FixCategory.Transposition, FixCategory.of("teh", "the"))
        assertEquals(FixCategory.ExtraLetter, FixCategory.of("helllo", "hello"))
        assertEquals(FixCategory.MissingLetter, FixCategory.of("helo", "hello"))
        assertEquals(FixCategory.Substitution, FixCategory.of("cat", "cut"))
    }

    @Test fun anythingLongerIsMultipleOrOther() {
        assertEquals(FixCategory.Multiple, FixCategory.of("kitten", "sitting"))
        assertEquals(FixCategory.Other, FixCategory.of("same", "same"))
    }
}
