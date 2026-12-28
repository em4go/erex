package ly.anoma.hex.typing

import android.content.Context
import android.os.SystemClock

/** Labs › Keyboard › Bilingual English: private on-device storage for [BilingualConfidence]'s snapshot —
 * a clamped margin, a language code and a date; never any word or text the person typed. Kept in private
 * SharedPreferences (Android auto-backup is off; Erex's own manual backup carries it only when exported),
 * mirroring [PersonalLanguageStore]. */
internal object BilingualConfidenceStore {
    private const val FILE = "bilingualConfidence"
    private const val PRIMARY = "primary"
    private const val MARGIN = "margin"
    private const val SAVED_AT = "savedAt"

    private var shared: BilingualConfidence? = null

    @Synchronized fun get(context: Context): BilingualConfidence {
        shared?.let { return it }
        val prefs = prefs(context)
        val confidence = BilingualConfidence(
            monotonicMs = { SystemClock.uptimeMillis() },
            wallMs = { System.currentTimeMillis() },
        )
        val primary = prefs.getString(PRIMARY, null)
        if (primary != null) {
            confidence.persisted = BilingualConfidence.Stored(
                margin = prefs.getFloat(MARGIN, 0f).toDouble(),
                primary = primary,
                savedAtWallMs = prefs.getLong(SAVED_AT, 0L),
            )
        }
        shared = confidence
        return confidence
    }

    @Synchronized fun save(context: Context, stored: BilingualConfidence.Stored?) {
        if (stored == null) return
        prefs(context).edit()
            .putString(PRIMARY, stored.primary)
            .putFloat(MARGIN, stored.margin.toFloat())
            .putLong(SAVED_AT, stored.savedAtWallMs)
            .apply()
    }

    @Synchronized fun clear(context: Context) {
        shared?.restore(0.0)
        shared?.persisted = null
        prefs(context).edit().remove(PRIMARY).remove(MARGIN).remove(SAVED_AT).apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
}
