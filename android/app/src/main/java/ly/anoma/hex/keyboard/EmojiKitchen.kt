package ly.anoma.hex.keyboard

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.LruCache
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.zip.GZIPInputStream
import ly.anoma.hex.R

/** One Emoji Kitchen sticker combination hosted on Google's gstatic CDN. */
internal data class KitchenCombo(
    val leftCp: String,
    val rightCp: String,
    val date: String,
) {
    val id: String get() = "${date}_${leftCp}_${rightCp}"
    val url: String get() {
        val lu = toU(leftCp)
        val ru = toU(rightCp)
        return "https://www.gstatic.com/android/keyboard/emojikitchen/$date/$lu/${lu}_${ru}.png"
    }

    private companion object {
        fun toU(cp: String) = cp.split('-').joinToString("-") { "u$it" }
    }
}

/** Target sticker format chosen from the app's advertised `EditorInfo.contentMimeTypes`. */
internal enum class StickerFormat(val mime: String, val ext: String) {
    /** WhatsApp native sticker MIME type (512x512 transparent WebP). */
    WHATSAPP_STICKER("image/webp.wasticker", "webp"),
    /** Telegram, Discord, Signal, Google Messages native sticker / WebP image. */
    WEBP("image/webp", "webp"),
    /** Fallback for apps accepting PNG / generic images. */
    PNG("image/png", "png"),
}

/** Pure-Kotlin index of Google's Emoji Kitchen combinations, loaded from `res/raw/emoji_kitchen.bin`. */
internal class EmojiKitchenIndex(
    private val emojis: Array<String>,
    private val dates: Array<String>,
    private val lefts: ShortArray,
    private val rights: ShortArray,
    private val dateIds: ByteArray,
) {
    private val lookup: Map<String, Int> = HashMap<String, Int>(emojis.size * 2).apply {
        for (i in emojis.indices) {
            val cp = emojis[i]
            put(cp, i)
            val stripped = stripFe0f(cp)
            if (stripped != cp) putIfAbsent(stripped, i)
        }
    }

    val emojiCount: Int get() = emojis.size
    val pairCount: Int get() = lefts.size

    fun indexOf(emoji: String): Int {
        val key = toCodepointKey(emoji)
        return lookup[key] ?: lookup[stripFe0f(key)] ?: -1
    }

    fun combine(firstEmoji: String, secondEmoji: String): KitchenCombo? {
        val a = indexOf(firstEmoji)
        val b = indexOf(secondEmoji)
        if (a < 0 || b < 0) return null
        return findPair(a, b) ?: findPair(b, a)
    }

    fun suggestions(firstEmoji: String, secondEmoji: String? = null, limit: Int = 24): List<KitchenCombo> {
        val out = ArrayList<KitchenCombo>(limit)
        val seen = HashSet<String>(limit * 2)
        fun add(c: KitchenCombo?) {
            if (c != null && out.size < limit && seen.add(c.id)) out.add(c)
        }
        val primary = if (secondEmoji != null) {
            add(combine(firstEmoji, secondEmoji))
            indexOf(secondEmoji).takeIf { it >= 0 } ?: indexOf(firstEmoji)
        } else {
            indexOf(firstEmoji)
        }
        if (primary < 0) return out
        // Collect all valid partners for [primary], ordered by partner's Gboard popularity index.
        val partners = ArrayList<Pair<Int, Int>>()
        var i = lowerBoundLeft(primary)
        while (i < lefts.size && (lefts[i].toInt() and 0xFFFF) == primary) {
            val r = rights[i].toInt() and 0xFFFF
            partners.add(r to i)
            i++
        }
        for (idx in rights.indices) {
            if ((rights[idx].toInt() and 0xFFFF) == primary) {
                val l = lefts[idx].toInt() and 0xFFFF
                if (l != primary) partners.add(l to idx)
            }
        }
        partners.sortBy { it.first }
        for ((_, pairIdx) in partners) {
            if (out.size >= limit) break
            add(comboAt(pairIdx))
        }
        return out
    }

    fun popular(limit: Int = 18): List<KitchenCombo> {
        val out = ArrayList<KitchenCombo>(limit)
        for ((a, b) in FEATURED_PAIRS) {
            if (out.size >= limit) break
            val c = combine(a, b)
            if (c != null) out.add(c)
        }
        return out
    }

    private fun findPair(l: Int, r: Int): KitchenCombo? {
        var lo = 0
        var hi = lefts.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val ml = lefts[mid].toInt() and 0xFFFF
            val cmp = if (ml != l) ml - l else (rights[mid].toInt() and 0xFFFF) - r
            when {
                cmp < 0 -> lo = mid + 1
                cmp > 0 -> hi = mid - 1
                else -> return comboAt(mid)
            }
        }
        return null
    }

    private fun lowerBoundLeft(l: Int): Int {
        var lo = 0
        var hi = lefts.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if ((lefts[mid].toInt() and 0xFFFF) < l) lo = mid + 1 else hi = mid
        }
        return lo
    }

    private fun comboAt(idx: Int): KitchenCombo = KitchenCombo(
        leftCp = emojis[lefts[idx].toInt() and 0xFFFF],
        rightCp = emojis[rights[idx].toInt() and 0xFFFF],
        date = dates[dateIds[idx].toInt() and 0xFF],
    )

    companion object {
        private val FEATURED_PAIRS = listOf(
            "😂" to "🔥", "😍" to "👻", "🥺" to "❤️", "😎" to "🐱",
            "🤯" to "💩", "🥳" to "🐶", "😭" to "💀", "🥰" to "✨",
            "😡" to "🌶️", "🤔" to "🧠", "😴" to "🌙", "🤩" to "🚀",
            "😈" to "👑", "🤣" to "🤡", "🥶" to "⛄", "🫠" to "☕",
            "👻" to "🎃", "❤️" to "🔥",
        )

        fun toCodepointKey(emoji: String): String {
            val parts = ArrayList<String>(4)
            var i = 0
            while (i < emoji.length) {
                val cp = emoji.codePointAt(i)
                parts.add(Integer.toHexString(cp))
                i += Character.charCount(cp)
            }
            return parts.joinToString("-")
        }

        private fun stripFe0f(cp: String): String =
            cp.split('-').filter { it != "fe0f" }.joinToString("-")

        fun parse(raw: InputStream): EmojiKitchenIndex {
            DataInputStream(BufferedInputStream(GZIPInputStream(raw))).use { dis ->
                val magic = ByteArray(4)
                dis.readFully(magic)
                require(String(magic, Charsets.US_ASCII) == "EK01") { "Bad Emoji Kitchen header" }
                val numEmojis = dis.readUnsignedShort()
                val numDates = dis.readUnsignedShort()
                val numPairs = dis.readInt()
                val emojis = Array(numEmojis) {
                    val len = dis.readUnsignedByte()
                    val b = ByteArray(len)
                    dis.readFully(b)
                    String(b, Charsets.US_ASCII)
                }
                val dates = Array(numDates) {
                    val b = ByteArray(8)
                    dis.readFully(b)
                    String(b, Charsets.US_ASCII)
                }
                val lefts = ShortArray(numPairs)
                val rights = ShortArray(numPairs)
                val dateIds = ByteArray(numPairs)
                for (i in 0 until numPairs) {
                    lefts[i] = dis.readUnsignedShort().toShort()
                    rights[i] = dis.readUnsignedShort().toShort()
                    dateIds[i] = dis.readByte()
                }
                return EmojiKitchenIndex(emojis, dates, lefts, rights, dateIds)
            }
        }
    }
}

/** Manages the Emoji Kitchen index, on-demand CDN downloads, WebP/PNG sticker conversion, and disk LRU cache. */
internal object EmojiKitchen {
    private const val CACHE_DIR = "emoji-kitchen"
    private const val MAX_CACHE_BYTES = 20L * 1024 * 1024 // 20 MiB
    private const val MAX_DOWNLOAD_BYTES = 2 * 1024 * 1024 // 2 MiB
    private const val STICKER_PX = 512

    @Volatile private var cachedIndex: EmojiKitchenIndex? = null
    private val loadLock = Any()
    private val thumbs = object : LruCache<String, Bitmap>(4 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount.coerceAtLeast(1)
    }

    /** Releases decoded thumbnail bitmaps and, under heavier pressure, the parsed binary index (reloaded lazily). */
    fun trimMemory(clearIndex: Boolean = false) {
        thumbs.evictAll()
        if (clearIndex) synchronized(loadLock) { cachedIndex = null }
    }
    private val pool = Executors.newFixedThreadPool(3) { r ->
        Thread(r, "Hex emoji kitchen").apply { isDaemon = true }
    }

    /** Picks the best sticker format accepted by the active app, or null if the field does not accept images. */
    fun chooseStickerFormat(accepted: Array<out String>?): StickerFormat? {
        if (accepted.isNullOrEmpty()) return null
        val lower = accepted.map { it.trim().lowercase() }
        if ("image/webp.wasticker" in lower) return StickerFormat.WHATSAPP_STICKER
        if (ClipboardImages.accepts(accepted, "image/webp")) return StickerFormat.WEBP
        if (ClipboardImages.accepts(accepted, "image/png")) return StickerFormat.PNG
        return null
    }

    fun cacheDir(context: Context): File = File(context.applicationContext.cacheDir, CACHE_DIR)

    fun index(context: Context): EmojiKitchenIndex? {
        cachedIndex?.let { return it }
        synchronized(loadLock) {
            cachedIndex?.let { return it }
            return runCatching {
                context.applicationContext.resources.openRawResource(R.raw.emoji_kitchen).use {
                    EmojiKitchenIndex.parse(it)
                }
            }.getOrNull()?.also { cachedIndex = it }
        }
    }

    fun loadIndexAsync(context: Context, onReady: (EmojiKitchenIndex) -> Unit) {
        cachedIndex?.let { onReady(it); return }
        val appCtx = context.applicationContext
        pool.execute { index(appCtx)?.let(onReady) }
    }

    fun cachedThumb(combo: KitchenCombo): Bitmap? = thumbs.get(combo.id)

    /** Fetches a preview thumbnail asynchronously (disk-cached PNG) and invokes [onBitmap] on a worker thread. */
    fun fetchThumb(context: Context, combo: KitchenCombo, sizePx: Int, onBitmap: (Bitmap?) -> Unit) {
        thumbs.get(combo.id)?.let { onBitmap(it); return }
        val appCtx = context.applicationContext
        pool.execute {
            val png = ensurePng(appCtx, combo)
            val bmp = png?.let { ClipboardImages.decodeThumbnail(it, sizePx, sizePx) }
            if (bmp != null) thumbs.put(combo.id, bmp)
            onBitmap(bmp)
        }
    }

    /** Prepares the local sticker file in [format] (converting to 512x512 transparent WebP for WhatsApp/Telegram)
     * and invokes [onFile] on a worker thread. */
    fun prepareStickerFile(context: Context, combo: KitchenCombo, format: StickerFormat, onFile: (File?) -> Unit) {
        val appCtx = context.applicationContext
        pool.execute {
            val png = ensurePng(appCtx, combo) ?: run { onFile(null); return@execute }
            if (format == StickerFormat.PNG) {
                onFile(png)
                return@execute
            }
            val webp = File(cacheDir(appCtx), "${combo.id}.webp")
            if (webp.isFile && webp.length() > 0) {
                webp.setLastModified(System.currentTimeMillis())
                onFile(webp)
                return@execute
            }
            val ok = convertToStickerWebp(png, webp)
            if (ok) pruneCache(appCtx)
            onFile(if (ok) webp else null)
        }
    }

    private fun ensurePng(context: Context, combo: KitchenCombo): File? {
        val dir = cacheDir(context).apply { mkdirs() }
        val target = File(dir, "${combo.id}.png")
        if (target.isFile && target.length() > 0) {
            target.setLastModified(System.currentTimeMillis())
            return target
        }
        val bytes = download(combo.url) ?: return null
        val tmp = File(dir, "${combo.id}.png.tmp")
        val ok = runCatching {
            FileOutputStream(tmp).use { it.write(bytes) }
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            true
        }.getOrDefault(false)
        if (!ok) {
            runCatching { tmp.delete() }
            return null
        }
        pruneCache(context)
        return target
    }

    private fun convertToStickerWebp(pngFile: File, webpFile: File): Boolean = runCatching {
        val src = BitmapFactory.decodeFile(pngFile.absolutePath) ?: return false
        val scaled = if (src.width != STICKER_PX || src.height != STICKER_PX) {
            Bitmap.createScaledBitmap(src, STICKER_PX, STICKER_PX, true).also { src.recycle() }
        } else src
        val tmp = File(webpFile.parentFile, "${webpFile.name}.tmp")
        try {
            val compressFormat = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSLESS
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }
            FileOutputStream(tmp).use { out ->
                if (!scaled.compress(compressFormat, 90, out)) return false
            }
            if (!tmp.renameTo(webpFile)) {
                tmp.copyTo(webpFile, overwrite = true)
                tmp.delete()
            }
            true
        } finally {
            scaled.recycle()
            if (tmp.exists()) runCatching { tmp.delete() }
        }
    }.getOrDefault(false)

    private fun download(url: String): ByteArray? = runCatching {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 5_000
            readTimeout = 5_000
            instanceFollowRedirects = true
        }
        try {
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return null
            conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8 * 1024)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > MAX_DOWNLOAD_BYTES) return null
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    private fun pruneCache(context: Context) {
        val files = cacheDir(context).listFiles()?.filter { it.isFile && !it.name.endsWith(".tmp") } ?: return
        var total = files.sumOf { it.length() }
        if (total <= MAX_CACHE_BYTES) return
        for (f in files.sortedBy { it.lastModified() }) {
            if (total <= MAX_CACHE_BYTES * 3 / 4) break
            val len = f.length()
            if (f.delete()) total -= len
        }
    }
}

/** Persistent MRU store of recently sent Emoji Kitchen combinations (up to [MAX_RECENT]). */
internal object EmojiKitchenRecents {
    const val MAX_RECENT = 12
    private const val PREFS = "emoji_kitchen_recent"
    private const val KEY = "items"
    private const val ENTRY_SEP = "\u001F"
    private const val FIELD_SEP = "|"

    fun decode(raw: String?): List<KitchenCombo> {
        if (raw.isNullOrEmpty()) return emptyList()
        val out = ArrayList<KitchenCombo>(MAX_RECENT)
        val seen = HashSet<String>(MAX_RECENT * 2)
        for (entry in raw.split(ENTRY_SEP)) {
            if (entry.isBlank()) continue
            val parts = entry.split(FIELD_SEP)
            if (parts.size != 3 || parts.any { it.isBlank() }) continue
            val combo = KitchenCombo(leftCp = parts[1], rightCp = parts[2], date = parts[0])
            if (seen.add(combo.id)) {
                out.add(combo)
                if (out.size >= MAX_RECENT) break
            }
        }
        return out
    }

    fun encode(combos: List<KitchenCombo>): String =
        combos.take(MAX_RECENT).joinToString(ENTRY_SEP) { "${it.date}$FIELD_SEP${it.leftCp}$FIELD_SEP${it.rightCp}" }

    fun prepend(current: List<KitchenCombo>, combo: KitchenCombo, limit: Int = MAX_RECENT): List<KitchenCombo> =
        (listOf(combo) + current.filter { it.id != combo.id }).take(limit)

    fun defaultFeed(
        recents: List<KitchenCombo>,
        popular: List<KitchenCombo>,
    ): Pair<List<KitchenCombo>, List<KitchenCombo>> {
        if (recents.isEmpty()) return emptyList<KitchenCombo>() to popular
        val recentIds = recents.mapTo(HashSet(recents.size * 2)) { it.id }
        return recents to popular.filter { it.id !in recentIds }
    }

    fun recent(context: Context): List<KitchenCombo> =
        decode(context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null))

    fun record(context: Context, combo: KitchenCombo) {
        val next = prepend(recent(context), combo)
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, encode(next)).apply()
    }

    fun clear(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(KEY).apply()
    }
}
