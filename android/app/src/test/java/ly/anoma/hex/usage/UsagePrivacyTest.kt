package ly.anoma.hex.usage

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The usage package has no way out: no network client, and no field bucket for a password or private tab. */
class UsagePrivacyTest {
    @Test fun theUsagePackageMakesNoNetworkCalls() {
        val folder = listOf(File("src/main/java/ly/anoma/hex/usage"),
            File("app/src/main/java/ly/anoma/hex/usage")).firstOrNull { it.isDirectory }
        assertNotNull("usage source folder", folder)
        for (file in folder!!.listFiles().orEmpty().filter { it.extension == "kt" }) {
            val text = file.readText()
            for (forbidden in listOf("java.net", "okhttp", "HttpURLConnection", "Socket(")) {
                assertTrue(file.name + " contains " + forbidden, !text.contains(forbidden))
            }
        }
    }

    @Test fun thereIsNoBucketForPrivateFields() {
        assertTrue(UsageField.entries.none { it.name.contains("Secure", ignoreCase = true) })
        assertTrue(UsageField.entries.none { it.name.contains("Private", ignoreCase = true) })
    }

    /** Android keeps providers by component class, so two FileProvider declarations would make the usage
     * authority resolve to the words provider and break every share target. */
    @Test fun providersUseDistinctComponentClasses() {
        val manifest = listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml"))
            .firstOrNull { it.isFile }
        assertNotNull("AndroidManifest.xml", manifest)
        val names = Regex("""<provider\b[^>]*>""").findAll(manifest!!.readText())
            .mapNotNull { Regex("""android:name="([^"]+)"""").find(it.value)?.groupValues?.get(1) }
            .toList()
        assertEquals("provider component classes must be unique", names.size, names.toSet().size)
    }
}
