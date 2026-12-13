package ly.anoma.hex.keyboard

import android.content.Context
import android.graphics.Paint
import androidx.emoji2.text.DefaultEmojiCompatConfig
import androidx.emoji2.text.EmojiCompat
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** Initializes AndroidX [EmojiCompat] with the device's downloadable emoji font provider (Google Play Services'
 * "Noto Color Emoji Compat", the same updated Emoji font Gboard uses) so newer Unicode emojis such as Emoji 17.0
 * render and pass glyph checks even when the OEM system font has not been updated yet. */
internal object EmojiSupport {
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    @Volatile private var initAttempted = false
    @Volatile private var initSettled = false

    fun ensureInit(context: Context) {
        if (initAttempted) return
        synchronized(this) {
            if (initAttempted) return
            initAttempted = true
            try {
                // Invalidate stale emoji2-emojipicker device-protected cache once when categories were updated.
                val deCache = context.applicationContext.createDeviceProtectedStorageContext().cacheDir
                val marker = File(deCache, "hex_emoji17_v3")
                if (!marker.exists()) {
                    File(deCache, "emoji_picker").deleteRecursively()
                    marker.writeText("1")
                }
                val config = DefaultEmojiCompatConfig.create(context.applicationContext)
                if (config != null) {
                    // AndroidX emoji2 1.7.0 bypasses EmojiCompat on Android 15+ by default, assuming the OEM
                    // updatable system font is always newest; on HyperOS Play Services' NotoColorEmojiCompat
                    // can be newer (e.g. Emoji 17.0) than the system font.
                    config.setReplaceAll(false)
                    config.setUseAfterUpdatableSystemFonts(true)
                    config.setMetadataLoadStrategy(EmojiCompat.LOAD_STRATEGY_MANUAL)
                    EmojiCompat.reset(config)
                }
                if (EmojiCompat.isConfigured()) {
                    val compat = EmojiCompat.get()
                    if (compat.loadState == EmojiCompat.LOAD_STATE_DEFAULT) {
                        compat.load()
                    }
                    when (compat.loadState) {
                        EmojiCompat.LOAD_STATE_SUCCEEDED -> notifyReady()
                        EmojiCompat.LOAD_STATE_FAILED -> settleFailed()
                        else -> compat.registerInitCallback(object : EmojiCompat.InitCallback() {
                            override fun onInitialized() = notifyReady()
                            override fun onFailed(throwable: Throwable?) = settleFailed()
                        })
                    }
                } else {
                    settleFailed()
                }
            } catch (_: Throwable) {
                // Fall back silently to system Paint.hasGlyph if Play Services / EmojiCompat is unavailable.
                settleFailed()
            }
        }
    }

    fun onReady(listener: () -> Unit) {
        if (isReady()) { listener(); return }
        if (initSettled) return
        listeners.add(listener)
        if (isReady()) notifyReady()
        else if (initSettled) listeners.clear()
    }

    fun isReady(): Boolean = try {
        EmojiCompat.isConfigured() && EmojiCompat.get().loadState == EmojiCompat.LOAD_STATE_SUCCEEDED
    } catch (_: Throwable) {
        false
    }

    /** True if either the system font or EmojiCompat's downloadable font can render [emoji]. */
    fun canRender(paint: Paint, emoji: String): Boolean {
        if (paint.hasGlyph(emoji)) return true
        return try {
            isReady() && EmojiCompat.get().getEmojiMatch(emoji, Int.MAX_VALUE) == EmojiCompat.EMOJI_SUPPORTED
        } catch (_: Throwable) {
            false
        }
    }

    /** Processes [emoji] through [EmojiCompat] when ready so TextViews render downloadable-font glyphs too. */
    fun render(emoji: String): CharSequence = try {
        if (isReady()) EmojiCompat.get().process(emoji) ?: emoji else emoji
    } catch (_: Throwable) {
        emoji
    }

    private fun notifyReady() {
        initSettled = true
        val pending = listeners.toList()
        listeners.clear()
        for (l in pending) l()
    }

    private fun settleFailed() {
        initSettled = true
        listeners.clear()
    }
}
