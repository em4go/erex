package ly.anoma.hex.typing

import android.content.Context
import android.content.SharedPreferences
import java.util.concurrent.Executor

/** Labs › Keyboard › Learn your phrases: private on-device storage for [PersonalLanguageModel].
 * Kept in private SharedPreferences (never backed up, never leaves the phone). */
internal object PersonalLanguageStore {
    const val FILE = "personalLanguage"
    private const val DATA = "data"
    @Volatile private var shared: PersonalLanguageModel? = null
    private var loading = false
    private var generation = 0

    @Synchronized fun get(context: Context): PersonalLanguageModel {
        shared?.let { return it }
        val prefs = prefs(context)
        val model = PersonalLanguageModel.deserialize(prefs.getString(DATA, null))
        model.onSave = { encoded -> prefs.edit().putString(DATA, encoded).apply() }
        shared = model
        return model
    }

    /** Returns the cached personal language model, or loads it on [executor] and invokes [onLoaded]. */
    fun getOrLoadAsync(
        context: Context,
        executor: Executor,
        onLoaded: () -> Unit,
    ): PersonalLanguageModel? {
        shared?.let { return it }
        val app = context.applicationContext ?: context
        val gen: Int
        val startLoad: Boolean
        synchronized(this) {
            shared?.let { return it }
            gen = generation
            startLoad = !loading
            if (startLoad) loading = true
        }
        if (startLoad) {
            executor.execute {
                val prefs = prefs(app)
                val model = PersonalLanguageModel.deserialize(prefs.getString(DATA, null))
                model.onSave = { encoded -> prefs.edit().putString(DATA, encoded).apply() }
                var notify = false
                synchronized(this) {
                    loading = false
                    if (generation == gen && shared == null) {
                        shared = model
                        notify = true
                    }
                }
                if (notify) onLoaded()
            }
        }
        return null
    }

    fun stored(context: Context): Boolean = prefs(context).contains(DATA)

    @Synchronized fun clear(context: Context) {
        generation++
        shared?.reset()
        prefs(context).edit().remove(DATA).apply()
    }

    private fun prefs(context: Context): SharedPreferences =
        (context.applicationContext ?: context).getSharedPreferences(FILE, Context.MODE_PRIVATE)
}
