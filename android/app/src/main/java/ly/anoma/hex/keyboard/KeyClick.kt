package ly.anoma.hex.keyboard

import android.content.Context
import android.database.ContentObserver
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.pow

/** The key click each key plays as it goes down. With Labs › Keyboard › Key click volume off ([percent] null) it is
 * Android's own level-less click, which itself follows Touch sounds. On, it is played at [scalar]'s level; Android's
 * volume overload doesn't check Touch sounds, so Hex checks it here first. The system volume still scales both.
 * Labs › Keyboard › Silent keys ([SILENT]) plays nothing at all (#4357). */
internal object KeyClick {
    /** The percent that stands for Labs › Keyboard › Silent keys: no click, whatever Touch sounds or the volume say. */
    const val SILENT = 0
    const val MIN = 5
    const val MAX = 100
    const val STEP = 5
    const val DEFAULT = 50
    /** Each 10% below 100 is this many dB quieter, so 50% is -15 dB and 5% is -28.5 dB. */
    private const val DB_PER_TEN = 3f

    fun clamp(percent: Int) = percent.coerceIn(MIN, MAX)

    /** The system has one audio service; looking it up on every key press is pure overhead. */
    @Volatile private var audioService: AudioManager? = null
    @Volatile private var touchSoundsCache: Boolean? = null
    @Volatile private var touchSoundsObserved = false
    private val touchSoundsInit = AtomicBoolean(false)
    private val scalars = ConcurrentHashMap<Int, Float>()

    /** The raw amplitude scalar [AudioManager.playSoundEffect] takes for [percent]: 1 at 100%, 3 dB less per 10%. */
    fun scalar(percent: Int): Float {
        val clamped = clamp(percent)
        return scalars.getOrPut(clamped) { 10f.pow((clamped - MAX) / 10f * DB_PER_TEN / 20f) }
    }

    /** Whether a key plays any click at [percent]: everything but [SILENT]. */
    fun audible(percent: Int?) = percent != SILENT

    fun play(context: Context, sound: Int, percent: Int?) {
        if (!audible(percent)) return
        val app = context.applicationContext ?: context
        val audio = audioService ?: app.getSystemService(AudioManager::class.java)?.also { audioService = it } ?: return
        if (percent == null) { audio.playSoundEffect(sound); return }
        if (touchSounds(app)) audio.playSoundEffect(sound, scalar(percent))
    }

    /** Labs › Key click volume's slider: one standard click at the level shown, through the same gate as the keys, so
     * it sounds exactly as they will (nothing with Touch sounds off). */
    fun preview(context: Context, percent: Int) = play(context, AudioManager.FX_KEYPRESS_STANDARD, percent)

    /** Android's Touch sounds (Sound & vibration › Touch sounds), cached and invalidated by [ContentObserver]. */
    private fun touchSounds(context: Context): Boolean {
        if (touchSoundsInit.compareAndSet(false, true)) {
            runCatching {
                val uri = Settings.System.getUriFor(Settings.System.SOUND_EFFECTS_ENABLED)
                val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                    override fun onChange(selfChange: Boolean) {
                        touchSoundsCache = null
                    }
                }
                context.contentResolver.registerContentObserver(uri, false, observer)
                touchSoundsObserved = true
            }
        }
        if (touchSoundsObserved) touchSoundsCache?.let { return it }
        val enabled = Settings.System.getInt(context.contentResolver, Settings.System.SOUND_EFFECTS_ENABLED, 1) != 0
        if (touchSoundsObserved) touchSoundsCache = enabled
        return enabled
    }
}
