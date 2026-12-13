package ly.anoma.hex.keyboard

import android.content.ClipData
import android.content.ClipDescription
import android.content.Context
import android.os.PersistableBundle
import android.util.AtomicFile
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject

/** A text or image Labs › Keyboard › Clipboard history keeps: what was copied, when Android says it was, and whether it is pinned. */
internal data class CopiedText(
    val text: String,
    val copiedAt: Long,
    val pinned: Boolean = false,
    val imageFile: String? = null,
    val mimeType: String? = null,
) {
    val isImage: Boolean get() = imageFile != null
}

/** Clipboard history's rules, without Android: what is kept, in which order and for how long. */
internal object ClipboardRules {
    /** Unpinned texts kept by default; extended history keeps [EXTENDED_RECENT]. */
    const val RECENT = 20
    const val EXTENDED_RECENT = 100
    const val PINNED = 20
    /** An unpinned text goes an hour after it was copied, as Android 13's own clipboard and Gboard's history. */
    const val LIFETIME_MS = 60 * 60 * 1000L
    const val MAX_LENGTH = 10_000
    /** ClipDescription.EXTRA_IS_SENSITIVE from Android 13; password managers set the same key below it. */
    const val SENSITIVE = "android.content.extra.IS_SENSITIVE"
    /** On Hex's own copies (Home's Copy, the Quick Settings tile, Diagnostics), so a dictation never joins the history. */
    const val OWN = "ly.anoma.hex.extra.OWN_COPY"

    /** Whether a copy is kept: text only, never one marked sensitive or Hex's own, none copied while a password field
     * or a field that asks not to be learned from is open, and nothing blank or very long. */
    fun keeps(text: String?, isText: Boolean, sensitive: Boolean, own: Boolean, secureField: Boolean, noLearning: Boolean) =
        isText && !sensitive && !own && !secureField && !noLearning &&
            text != null && text.isNotBlank() && text.length <= MAX_LENGTH

    /** A clip's description marks it sensitive: the Android 13 constant and the literal key password managers set below
     * it are the same key. [extra] reads one boolean of the description's extras. */
    fun sensitive(extra: (String) -> Boolean) = extra(SENSITIVE)
    /** A clip is one of Hex's own copies ([hexClip]). */
    fun own(extra: (String) -> Boolean) = extra(OWN)

    /** [text] copied at [at]: a text kept already moves to the top and keeps its pin. */
    fun add(items: List<CopiedText>, text: String, at: Long, limit: Int = RECENT): List<CopiedText> {
        val pinned = items.any { it.text == text && it.pinned }
        return ordered(listOf(CopiedText(text, at, pinned)) + items.filter { it.text != text }, limit)
    }

    /** An image copied at [at]: deduplicated by [key] and keeps its pin if already present. */
    fun addImage(items: List<CopiedText>, key: String, fileName: String, mimeType: String, at: Long,
                 limit: Int = EXTENDED_RECENT): List<CopiedText> {
        val pinned = items.any { it.text == key && it.pinned }
        return ordered(listOf(CopiedText(key, at, pinned, imageFile = fileName, mimeType = mimeType)) +
            items.filter { it.text != key }, limit)
    }

    /** What is still kept at [now]: pinned first, then the newest. When [expire] is true, an unpinned text an hour old
     * goes, and so does one dated after [now] by a clock set back. */
    fun current(items: List<CopiedText>, now: Long, limit: Int = RECENT, expire: Boolean = true): List<CopiedText> =
        ordered(if (expire) items.filter { it.pinned || now - it.copiedAt in 0 until LIFETIME_MS } else items, limit)

    /** When the next unpinned text kept at [now] expires, or null when none will (nothing kept, every text pinned, or
     * expiry disabled). */
    fun nextExpiry(items: List<CopiedText>, now: Long, limit: Int = RECENT, expire: Boolean = true): Long? =
        if (!expire) null else current(items, now, limit, expire = true).filter { !it.pinned }.minOfOrNull { it.copiedAt + LIFETIME_MS }

    private fun ordered(items: List<CopiedText>, limit: Int = RECENT): List<CopiedText> {
        val (pinned, recent) = items.partition { it.pinned }
        return pinned.sortedByDescending { it.copiedAt }.take(PINNED) + recent.sortedByDescending { it.copiedAt }.take(limit)
    }

    fun pin(items: List<CopiedText>, text: String, on: Boolean, limit: Int = RECENT) =
        ordered(items.map { if (it.text == text) it.copy(pinned = on) else it }, limit)
    fun delete(items: List<CopiedText>, text: String) = items.filter { it.text != text }
    /** Clear: every unpinned text goes, pinned ones stay. */
    fun clear(items: List<CopiedText>) = items.filter { it.pinned }

    /** How a kept text reads in the panel: its own lines, each trimmed, without the blank ones. */
    fun preview(text: String) = text.lines().map(String::trim).filter(String::isNotEmpty).joinToString("\n")
}

/** Whether Hex listens for copies at all: only while the lab is on. Off, the listener is never added and the
 * clipboard is never read, as before the lab existed; turning it off removes the listener and deletes every text. */
internal class ClipboardKeeper(private val enabled: () -> Boolean, private val listen: (Boolean) -> Unit,
                               private val read: () -> Unit, private val forget: () -> Unit,
                               /** Labs › Keyboard › Incognito: pauses the listener without deleting what was kept. */
                               private val incognito: () -> Boolean = { false }) {
    var listening = false
        private set
    /** The lab's setting as last seen: nil until the first sync, so a keyboard that starts with it off keeps
     * whatever an earlier run left, as before. */
    private var lastOn: Boolean? = null
    /** The lab's setting, as Hex starts or as it changes. */
    fun sync() {
        val on = enabled()
        val shouldListen = on && !incognito()
        if (shouldListen == listening) {
            // The lab turned off while incognito had already paused the listener: delete once it can.
            if (lastOn == true && !on && !incognito()) forget()
            lastOn = on
            return
        }
        listening = shouldListen
        listen(shouldListen)
        if (!on && !incognito()) forget()
        lastOn = on
    }
    /** Android announced a copy, or the keyboard opened on one it may have missed. */
    fun copied() { if (listening && enabled()) read() }
    /** The keyboard is going away: the listener goes, what was kept stays. */
    fun stop() { if (listening) { listening = false; listen(false) } }
}

/** A copy Hex makes itself (a dictation, a diagnostics report), marked so Clipboard history never keeps it. */
internal fun hexClip(label: CharSequence, text: CharSequence): ClipData = ClipData.newPlainText(label, text).apply {
    description.extras = PersistableBundle().apply { putBoolean(ClipboardRules.OWN, true) }
}

/** Coalesces clipboard-history snapshots and full-wipe deletes onto one background thread so
 * `AtomicFile.finishWrite` (`fsync`) never blocks the IME main thread, and `deleteAll` always
 * orders after or supersedes any queued write. */
internal class ClipboardPersistence<T>(
    private val executor: Executor,
    private val write: (File, T) -> Unit,
    private val remove: (File) -> Unit = { AtomicFile(it).delete() },
) {
    private sealed interface Action<out T> {
        val file: File
        data class Write<T>(override val file: File, val snapshot: T) : Action<T>
        data class Delete(override val file: File) : Action<Nothing>
    }

    private val lock = Any()
    private var pending: Action<T>? = null
    private var running = false

    fun save(file: File, snapshot: T) = enqueue(Action.Write(file, snapshot))
    fun delete(file: File) = enqueue(Action.Delete(file))

    private fun enqueue(action: Action<T>) {
        val start: Boolean
        synchronized(lock) {
            pending = action
            start = !running
            if (start) running = true
        }
        if (start) executor.execute(::drain)
    }

    private fun drain() {
        try {
            while (true) {
                val next = synchronized(lock) {
                    val a = pending ?: run { running = false; return }
                    pending = null
                    a
                }
                runCatching {
                    when (next) {
                        is Action.Write -> write(next.file, next.snapshot)
                        is Action.Delete -> remove(next.file)
                    }
                }
            }
        } catch (t: Throwable) {
            synchronized(lock) { running = false }
            throw t
        }
    }
}

/** The kept texts on this phone: one small file in noBackupFilesDir, which no backup and no transfer to a new phone
 * copies, read once per process and written asynchronously on each change. Nothing leaves the phone. */
internal object ClipboardHistory {
    private const val FILE = "clipboard-history.json"
    private const val LIMIT = ClipboardRules.EXTENDED_RECENT
    private const val EXPIRE = false
    private data class Snapshot(val seen: Long, val items: List<CopiedText>, val appContext: Context)

    private var loaded: List<CopiedText>? = null
    /** The newest copy already looked at: reopening the keyboard never brings back a deleted text, and turning the lab
     * on keeps only what is copied after. */
    private var seen = 0L

    private val imageExecutor = Executors.newSingleThreadExecutor { Thread(it, "Hex clipboard images").apply { isDaemon = true } }
    private val persistence = ClipboardPersistence<Snapshot>(
        executor = Executors.newSingleThreadExecutor { Thread(it, "Hex clipboard history").apply { isDaemon = true } },
        write = ::writeSnapshot,
        remove = { target -> AtomicFile(target).delete() },
    )

    /** Told after each change, so the keyboard sets its timer for the next expiry again. */
    @Volatile var changed: (() -> Unit)? = null

    private fun targetFile(context: Context) = File(context.applicationContext.noBackupFilesDir, FILE)
    private fun file(context: Context) = AtomicFile(targetFile(context))

    @Synchronized fun trimMemory() {
        loaded = null
    }

    /** Expired texts leave the file now, not when someone next looks; returns when the next one expires, if any. */
    @Synchronized fun purge(context: Context, now: Long = System.currentTimeMillis()): Long? =
        ClipboardRules.nextExpiry(items(context, now), now, LIMIT, EXPIRE)

    @Synchronized fun items(context: Context, now: Long = System.currentTimeMillis()): List<CopiedText> {
        val all = loaded ?: read(context)
        val current = ClipboardRules.current(all, now, LIMIT, EXPIRE)
        val changed = loaded == null && current != all || loaded != null && current != loaded
        loaded = current
        if (changed) write(context)
        return current
    }

    /** The lab turned on: only copies made from now on are kept. */
    @Synchronized fun begin(context: Context) {
        items(context)
        seen = maxOf(seen, System.currentTimeMillis())
        write(context)
        changed?.invoke()
    }

    /** The primary clip changed, or the keyboard opened on one it may have missed. The clip itself is asked for only
     * once its description allows keeping it. */
    @Synchronized fun copied(context: Context, description: ClipDescription?, clip: () -> ClipData?,
                             secureField: Boolean, noLearning: Boolean) {
        description ?: return
        val at = description.timestamp.takeIf { it > 0 } ?: System.currentTimeMillis()
        val items = items(context)
        if (at <= seen) return
        seen = at
        val extras = description.extras
        val sensitive = ClipboardRules.sensitive { extras?.getBoolean(it) == true }
        val own = ClipboardRules.own { extras?.getBoolean(it) == true }
        if (sensitive || own || secureField || noLearning) { write(context); return }
        val isText = description.hasMimeType("text/*")
        val imageMime = ClipboardImages.mimeType(description)
        val hasUri = description.hasMimeType("text/uri-list") || imageMime != null
        if (!isText && !hasUri) { write(context); return }
        val first = clip()?.takeIf { it.itemCount > 0 }?.getItemAt(0)
        val uri = first?.uri
        if (uri != null && (imageMime != null || first.text == null)) {
            val appCtx = context.applicationContext
            imageExecutor.execute {
                val saved = ClipboardImages.saveFromUri(appCtx, uri, imageMime)
                if (saved != null) recordImage(appCtx, saved, at)
            }
            write(context)
            return
        }
        // The first item's own text only: coerceToText would open a content: address.
        val text = first?.text?.toString()
        if (!ClipboardRules.keeps(text, isText, sensitive, own, secureField, noLearning)) { write(context); return }
        update(context, ClipboardRules.add(items, text!!, at, LIMIT))
    }

    @Synchronized private fun recordImage(context: Context, saved: ClipboardImages.Saved, at: Long) {
        if (loaded == null) return
        update(context, ClipboardRules.addImage(items(context), saved.key, saved.fileName, saved.mimeType, at, LIMIT))
    }

    /** Labs › Keyboard › Offer what I just copied: the newest copy already tapped, dismissed or typed past, in memory
     * only (a copy is offered for 2 minutes, so a restarted process at most offers it once more). */
    private var offered = 0L
    /** The copy the strip may offer now ([JustCopied.fresh]). */
    @Synchronized fun fresh(context: Context, now: Long = System.currentTimeMillis()): CopiedText? =
        JustCopied.fresh(items(context, now), now, offered)
    /** The copy made at [copiedAt] was tapped, dismissed or typed past: it is never offered again. */
    @Synchronized fun offered(copiedAt: Long) { offered = maxOf(offered, copiedAt) }

    @Synchronized fun pin(context: Context, text: String, on: Boolean) =
        update(context, ClipboardRules.pin(items(context), text, on, LIMIT))
    @Synchronized fun delete(context: Context, text: String) = update(context, ClipboardRules.delete(items(context), text))
    @Synchronized fun clearUnpinned(context: Context) = update(context, ClipboardRules.clear(items(context)))
    /** The lab turned off: every text and cached image goes, from memory and from the phone. */
    @Synchronized fun deleteAll(context: Context) {
        loaded = emptyList(); seen = 0L; offered = 0L
        persistence.delete(targetFile(context))
        val appCtx = context.applicationContext
        imageExecutor.execute { ClipboardImages.deleteAll(appCtx) }
        changed?.invoke()
    }

    private fun update(context: Context, items: List<CopiedText>) {
        loaded = ClipboardRules.current(items, System.currentTimeMillis(), LIMIT, EXPIRE)
        write(context)
        changed?.invoke()
    }

    private fun read(context: Context): List<CopiedText> = runCatching {
        val json = JSONObject(String(file(context).readFully()))
        seen = json.optLong("seen")
        val list = json.getJSONArray("items")
        List(list.length()) { i ->
            list.getJSONObject(i).let {
                CopiedText(
                    text = it.getString("text"),
                    copiedAt = it.getLong("at"),
                    pinned = it.optBoolean("pinned"),
                    imageFile = it.optString("image", "").ifEmpty { null },
                    mimeType = it.optString("mime", "").ifEmpty { null },
                )
            }
        }
    }.getOrDefault(emptyList())

    private fun write(context: Context) {
        persistence.save(targetFile(context), Snapshot(seen, loaded.orEmpty().toList(), context.applicationContext))
    }

    private fun writeSnapshot(target: File, snapshot: Snapshot) {
        val json = JSONObject().put("seen", snapshot.seen).put("items", JSONArray().apply {
            snapshot.items.forEach {
                val obj = JSONObject().put("text", it.text).put("at", it.copiedAt).put("pinned", it.pinned)
                if (it.imageFile != null) obj.put("image", it.imageFile)
                if (it.mimeType != null) obj.put("mime", it.mimeType)
                put(obj)
            }
        })
        val bytes = json.toString().toByteArray()
        val f = AtomicFile(target)
        runCatching {
            val out = f.startWrite()
            try {
                out.write(bytes)
                f.finishWrite(out)
            } catch (t: Throwable) {
                f.failWrite(out)
                throw t
            }
        }
        val keep = snapshot.items.mapNotNullTo(HashSet()) { it.imageFile }
        ClipboardImages.prune(snapshot.appContext, keep)
    }
}
