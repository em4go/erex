package ly.anoma.hex.typing

import android.content.Context
import android.content.SharedPreferences

/** Labs › Keyboard › Learn your phrases: private on-device storage for [PersonalLanguageModel].
 * Kept in private SharedPreferences (never backed up, never leaves the phone). */
internal object PersonalLanguageStore {
    const val FILE = "personalLanguage"
    private const val DATA = "data"
    private var shared: PersonalLanguageModel? = null

    @Synchronized fun get(context: Context): PersonalLanguageModel {
        shared?.let { return it }
        val prefs = prefs(context)
        val model = PersonalLanguageModel.deserialize(prefs.getString(DATA, null))
        model.onSave = { encoded -> prefs.edit().putString(DATA, encoded).apply() }
        shared = model
        return model
    }

    fun stored(context: Context): Boolean = prefs(context).contains(DATA)

    @Synchronized fun clear(context: Context) {
        shared?.reset()
        prefs(context).edit().remove(DATA).apply()
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
}
