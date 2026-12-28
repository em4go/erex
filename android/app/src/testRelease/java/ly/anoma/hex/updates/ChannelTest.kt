package ly.anoma.hex.updates

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the release updater reads from GitHub's latest-release answer, and what it refuses to open. */
class ChannelTest {
    private val apk = "https://github.com/em4go/erex/releases/download/erex-v0.5.3/erex-0.5.3.apk"
    private val page = "https://github.com/em4go/erex/releases/tag/erex-v0.5.3"
    private val body = "# Erex 0.5.3\n\nAPK for Android 12 or later, ARM64.\n\n## Changes\n\n" +
        "- feat: faster dictation\n- fix: crash on start\n\n## Install\n\n1. Download erex-0.5.3.apk\n"

    private fun json(tag: String = "erex-v0.5.3", draft: Boolean = false, prerelease: Boolean = false,
                     assets: JSONArray? = null, releaseBody: String = body): String {
        val list = assets ?: JSONArray().put(JSONObject().put("name", "erex-0.5.3.apk")
            .put("size", 106_966_796L).put("browser_download_url", apk))
        return JSONObject().put("tag_name", tag).put("draft", draft).put("prerelease", prerelease)
            .put("published_at", "2026-12-28T11:11:15Z").put("created_at", "2026-12-28T11:11:04Z")
            .put("body", releaseBody).put("assets", list).toString()
    }

    private fun asset(name: String = "erex-0.5.3.apk", size: Long = 10L, url: String = apk) =
        JSONArray().put(JSONObject().put("name", name).put("size", size).put("browser_download_url", url))

    @Test fun parsesLatestReleaseWithApkAndChanges() {
        val r = Release.fromGitHub(json())
        assertNotNull(r)
        assertEquals("0.5.3", r!!.version)
        assertEquals(apk, r.url)
        assertEquals(page, r.page)
        assertEquals(106_966_796L, r.size)
        assertEquals("2026-12-28", r.date)
        assertEquals(listOf("feat: faster dictation", "fix: crash on start"), r.notes)
    }

    @Test fun fallsBackToReleasePageWhenApkAssetIsMissingOrForeign() {
        for (assets in listOf(
            JSONArray(),
            asset(url = "https://evil.example/erex-0.5.3.apk"),
            asset(url = "https://github.com/other/erex/releases/download/erex-v0.5.3/erex-0.5.3.apk"),
            asset(url = "http://github.com/em4go/erex/releases/download/erex-v0.5.3/erex-0.5.3.apk"),
            asset(name = "other.apk"),
            asset(name = "erex-0.5.2.apk"),
            asset(size = 0L),
            asset(size = 500_000_000L),
        )) {
            val r = Release.fromGitHub(json(assets = assets))!!
            assertEquals(page, r.url)
            assertEquals(0L, r.size)
        }
    }

    @Test fun rejectsDraftPrereleaseAndOtherTags() {
        assertNull(Release.fromGitHub(json(draft = true)))
        assertNull(Release.fromGitHub(json(prerelease = true)))
        assertNull(Release.fromGitHub(json(tag = "v0.5.3")))
        assertNull(Release.fromGitHub(json(tag = "erex-v0.5")))
        assertNull(Release.fromGitHub(json(tag = "erex-v0.5.3.1")))
        assertNull(Release.fromGitHub(json(tag = "android-preview-12")))
        assertNull(Release.fromGitHub("not json"))
        assertNull(Release.fromGitHub("[]"))
    }

    @Test fun savedReleaseRoundTripsAndRejectsTamperedUrls() {
        val r = Release.fromGitHub(json())!!
        assertEquals(r, Release.parseSaved(r.json()))
        assertNull(Release.parseSaved(JSONObject(r.json()).put("url", "https://evil.example/erex-0.5.3.apk").toString()))
        assertNull(Release.parseSaved(JSONObject(r.json())
            .put("url", "https://github.com/em4go/erex/releases/download/erex-v0.5.2/erex-0.5.3.apk").toString()))
        assertNull(Release.parseSaved(JSONObject(r.json()).put("version", "0.5.3;rm").toString()))
        assertEquals(r.copy(url = page, size = 0), Release.parseSaved(r.copy(url = page, size = 0).json()))
    }

    @Test fun notesWithoutChangesSectionSkipHeadingsAndKeepBullets() {
        val r = Release.fromGitHub(json(releaseBody = "# Erex 0.5.3\n\n- one\n- two\n"))!!
        assertEquals(listOf("one", "two"), r.notes)
    }

    @Test fun comparesSemanticVersions() {
        assertTrue(isNewer("0.5.3", "0.5.2"))
        assertTrue(isNewer("0.10.0", "0.9.9"))
        assertTrue(isNewer("1.0.0", "0.99.99"))
        assertFalse(isNewer("0.5.2", "0.5.2"))
        assertFalse(isNewer("0.5.1", "0.5.2"))
        assertFalse(isNewer("0.5.3-preview.4", "0.5.2"))
        assertFalse(isNewer("0.5.3", "0.5.2-preview.5"))
        assertFalse(isNewer("v0.5.3", "0.5.2"))
        assertFalse(isNewer("0.5.3", "unknown"))
    }
}
