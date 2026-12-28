package ly.anoma.hex.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The backup's pure core: preferences survive the encode/decode round trip (tabs, newlines and
 * accents included, since values are base64), and import may only ever write allowlisted entries. */
class BackupDataTest {
    @Test fun prefsRoundTripEveryType() {
        val original: Map<String, Any?> = mapOf(
            "word" to "subagentes",
            "withTabs\nandNewlines" to "línea\trota\n¿qué tal?",
            "empty" to "",
            "count" to 42,
            "negative" to -7,
            "big" to 9_876_543_210L,
            "ratio" to 0.1f,
            "on" to true,
            "off" to false,
            "words" to setOf("hola", "¿qué?", ""),
            "emptySet" to emptySet<String>(),
        )
        assertEquals(original, ErexBackup.decodePrefs(ErexBackup.encodePrefs(original)))
    }

    @Test fun prefsRoundTripEmpty() {
        assertEquals(emptyMap<String, Any>(), ErexBackup.decodePrefs(ErexBackup.encodePrefs(emptyMap())))
        assertEquals(emptyMap<String, Any>(), ErexBackup.decodePrefs(ByteArray(0)))
    }

    @Test fun decodeSkipsGarbageLines() {
        val decoded = ErexBackup.decodePrefs("not a line\n\n%%%%\tX\t1".toByteArray(Charsets.UTF_8))
        assertEquals(emptyMap<String, Any>(), decoded)
    }

    @Test fun onlyAllowlistedEntriesMayBeWritten() {
        assertTrue(ErexBackup.allowedEntry("manifest.txt"))
        assertTrue(ErexBackup.allowedEntry("prefs/typing.txt"))
        assertTrue(ErexBackup.allowedEntry("prefs/personalLanguage.txt"))
        assertTrue(ErexBackup.allowedEntry("files/imported-words.txt"))
        assertTrue(ErexBackup.allowedEntry("files/usage/summary.bin"))
        assertTrue(ErexBackup.allowedEntry("files/personal-language.bin"))
        assertTrue(ErexBackup.allowedEntry("files/usage/examples/2026-12-11.ndjson"))

        assertFalse(ErexBackup.allowedEntry("prefs/evil.txt"))
        assertFalse(ErexBackup.allowedEntry("prefs/../typing.txt"))
        assertFalse(ErexBackup.allowedEntry("prefs/typing"))
        assertFalse(ErexBackup.allowedEntry("files/clipboard-history.json"))
        assertFalse(ErexBackup.allowedEntry("files/usage/examples/../evil"))
        assertFalse(ErexBackup.allowedEntry("files/usage/examples/sub/dir.ndjson"))
        assertFalse(ErexBackup.allowedEntry("/etc/passwd"))
        assertFalse(ErexBackup.allowedEntry("manifest.txt.bak"))
    }
}
