package ly.anoma.hex.updates

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/** The repository whose GitHub Releases are the source of truth for Erex's updates. */
private const val REPO = "em4go/erex"
private const val TAG_PREFIX = "erex-v"
private val VERSION = Regex("^(\\d+)\\.(\\d+)\\.(\\d+)$")
private const val MAX_APK_BYTES = 400_000_000L

/** One published Erex release, as GitHub's releases API describes it (or as saved in preferences). */
internal data class Release(val version: String, val url: String, val size: Long, val date: String, val notes: List<String>) {
    /** The release page, e.g. https://github.com/em4go/erex/releases/tag/erex-v0.5.3. */
    val page get() = pageUrl(version)
    fun json(): String = JSONObject().put("version", version).put("url", url).put("size", size)
        .put("date", date).put("notes", JSONArray(notes)).toString()

    companion object {
        /** Parses the GitHub releases API's latest-release answer. Null unless it names a sane `erex-vX.Y.Z`
         * release with either its own APK asset or, failing that, its release page. */
        fun fromGitHub(text: String): Release? = runCatching {
            val o = JSONObject(text)
            if (o.optBoolean("draft", false) || o.optBoolean("prerelease", false)) return@runCatching null
            val tag = o.optString("tag_name")
            val version = tag.removePrefix(TAG_PREFIX).takeIf { tag == TAG_PREFIX + it && VERSION.matches(it) }
                ?: return@runCatching null
            val assets = o.optJSONArray("assets") ?: JSONArray()
            var url = pageUrl(version)
            var size = 0L
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                val name = asset.optString("name")
                val download = asset.optString("browser_download_url")
                val bytes = asset.optLong("size", 0)
                if (name == "erex-$version.apk" && download == apkUrl(version) && bytes in 1..MAX_APK_BYTES) {
                    url = download; size = bytes; break
                }
            }
            val published = o.optString("published_at").ifEmpty { o.optString("created_at") }.take(10)
            val date = published.takeIf { Regex("\\d{4}-\\d{2}-\\d{2}").matches(it) }.orEmpty()
            Release(version, url, size, date, notes(o.optString("body")))
        }.getOrNull()

        /** Reads back [json], accepting only URLs this app itself would open. */
        fun parseSaved(text: String): Release? = runCatching {
            val o = JSONObject(text)
            val version = o.getString("version")
            val array = o.optJSONArray("notes")
            Release(version, o.getString("url"), o.optLong("size", 0), o.optString("date"),
                List(minOf(array?.length() ?: 0, 8)) { array!!.getString(it).take(200) })
        }.getOrNull()?.takeIf { release ->
            VERSION.matches(release.version) && (release.url == pageUrl(release.version) ||
                release.url == apkUrl(release.version) && release.size in 1..MAX_APK_BYTES)
        }
    }
}

/** What the Erex release build fetches: its repository's latest GitHub Release, over HTTPS only, with a fixed
 * User-Agent and nothing about the person. The browser downloads the APK; Erex installs nothing itself. */
internal object Channel {
    class Failure(val problem: Updates.Problem) : Exception()

    const val LATEST = "https://api.github.com/repos/$REPO/releases/latest"

    fun latest(): Release {
        // Body reading (e.g. a connection dropped after the 200) and openConnection() stay outside open()'s
        // try: their IOException is a failed check too, never an exception that ends the app and keyboard with it.
        val text = try { open(URL(LATEST)).use { http -> http.inputStream.use { it.readLimited(256 * 1024) } } }
            catch (e: IOException) { throw Failure(Updates.Problem.Connection) }
        return Release.fromGitHub(text) ?: throw Failure(Updates.Problem.Server)
    }

    private fun open(start: URL): HttpsURLConnection {
        var target = start
        repeat(6) {
            if (!allowed(target)) throw Failure(Updates.Problem.Server)
            val http = target.openConnection() as HttpsURLConnection
            try {
                http.instanceFollowRedirects = false
                http.connectTimeout = 15_000; http.readTimeout = 45_000
                http.useCaches = false
                // Android's default user agent names the phone and its build.
                http.setRequestProperty("User-Agent", "ErexUpdater/1")
                http.setRequestProperty("Accept", "application/vnd.github+json")
                http.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                http.setRequestProperty("Accept-Encoding", "identity")
                when (http.responseCode) {
                    200 -> return http
                    301, 302, 303, 307, 308 -> target = URL(target, http.getHeaderField("Location") ?: throw Failure(Updates.Problem.Server))
                    else -> throw Failure(Updates.Problem.Server)
                }
            } catch (e: IOException) { http.disconnect(); throw Failure(Updates.Problem.Connection)
            } catch (e: Failure) { http.disconnect(); throw e }
            http.disconnect()
        }
        throw Failure(Updates.Problem.Server)
    }

    private fun InputStream.readLimited(limit: Int): String {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = read(buffer); if (n < 0) break
            out.write(buffer, 0, n); if (out.size() > limit) throw Failure(Updates.Problem.Server)
        }
        return out.toString("UTF-8")
    }
}

private val hosts = setOf("api.github.com")
private fun allowed(url: URL) = url.protocol == "https" && url.userInfo == null && url.port in listOf(-1, 443) &&
    url.host.lowercase() in hosts
private fun tag(version: String) = "$TAG_PREFIX$version"
private fun apkUrl(version: String) = "https://github.com/$REPO/releases/download/${tag(version)}/erex-$version.apk"
private fun pageUrl(version: String) = "https://github.com/$REPO/releases/tag/${tag(version)}"

/** True when [candidate] (X.Y.Z) is a later release than [installed] (X.Y.Z). Anything else (a preview name, a
 * release with another tag) never reads as an update. */
internal fun isNewer(candidate: String, installed: String): Boolean {
    val a = VERSION.matchEntire(candidate)?.groupValues?.drop(1)?.map { it.toIntOrNull() ?: return false } ?: return false
    val b = VERSION.matchEntire(installed)?.groupValues?.drop(1)?.map { it.toIntOrNull() ?: return false } ?: return false
    for (i in 0 until 3) if (a[i] != b[i]) return a[i] > b[i]
    return false
}

private val changesHeading = Regex("^##\\s+Changes\\s*$", RegexOption.IGNORE_CASE)

/** The release body's `## Changes` bullets (or, without that section, its plain lines), at most six short ones. */
private fun notes(body: String): List<String> {
    val lines = body.lines().map { it.trim() }
    val start = lines.indexOfFirst { changesHeading.matches(it) }
    val section = if (start >= 0) lines.drop(start + 1).takeWhile { !it.startsWith("## ") } else lines
    return section.mapNotNull { raw ->
        val line = raw.removePrefix("- ").removePrefix("* ").trim()
        if (line.isEmpty() || line.startsWith("#") || line.startsWith("```")) null else line.take(200)
    }.take(6)
}

private inline fun <T : HttpURLConnection, R> T.use(block: (T) -> R): R = try { block(this) } finally { disconnect() }
