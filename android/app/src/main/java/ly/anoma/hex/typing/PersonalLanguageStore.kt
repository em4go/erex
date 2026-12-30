package ly.anoma.hex.typing

import android.content.Context
import android.content.SharedPreferences
import java.io.File
import java.util.concurrent.Executor

/** Labs › Keyboard › Learn your phrases: private on-device storage for [PersonalLanguageModel].
 * Kept in a private, checksummed, atomically replaced snapshot file (with the previous generation as
 * fallback); legacy SharedPreferences v1/v2/v3 data is read and migrated. Android auto-backup is off;
 * Erex's own manual backup carries the snapshot only when the person exports one. */
internal object PersonalLanguageStore {
    const val FILE = "personalLanguage"
    const val SNAPSHOT_FILE = "personal-language.bin"
    private const val DATA = "data"
    @Volatile private var shared: PersonalLanguageModel? = null
    private var loading = false
    private var generation = 0
    private val waiters = ArrayList<() -> Unit>()

    private fun app(context: Context): Context = context.applicationContext ?: context

    private fun snapshot(context: Context): File = File(app(context).filesDir, SNAPSHOT_FILE)

    private fun attach(model: PersonalLanguageModel, context: Context, gen: Int) {
        val appContext = app(context)
        model.onSave = { encoded ->
            val text = encoded
            synchronized(this) {
                if (gen != generation) return@synchronized
                val bytes = PersonalLanguageSnapshot.pack(text)
                PersonalLanguageSnapshot.writeAtomic(snapshot(appContext), bytes)
            }
        }
    }

    private fun loadSync(context: Context, gen: Int): PersonalLanguageModel {
        val file = snapshot(context)
        val current = PersonalLanguageSnapshot.readObject(file) { bytes ->
            val text = PersonalLanguageSnapshot.unpack(bytes) ?: return@readObject false
            text.startsWith("v3\n") || text.startsWith("v2\n") || text.startsWith("v1\n")
        }
        val text = current?.let { PersonalLanguageSnapshot.unpack(it) } ?: prefs(context).getString(DATA, null)
        val model = PersonalLanguageModel.deserialize(text)
        attach(model, context, gen)
        return model
    }

    /** Returns the cached personal language model if already loaded in memory; never triggers disk I/O. */
    fun getIfLoaded(): PersonalLanguageModel? = shared

    @Synchronized fun get(context: Context): PersonalLanguageModel {
        shared?.let { return it }
        val model = loadSync(context, generation)
        shared = model
        return model
    }

    /** Returns the cached personal language model, or loads it on [executor] and invokes [onLoaded].
     * Every caller waiting on the same load is notified when it finishes. */
    fun getOrLoadAsync(
        context: Context,
        executor: Executor,
        onLoaded: () -> Unit,
    ): PersonalLanguageModel? {
        shared?.let { return it }
        val app = app(context)
        val gen: Int
        val startLoad: Boolean
        synchronized(this) {
            shared?.let { return it }
            waiters.add(onLoaded)
            gen = generation
            startLoad = !loading
            if (startLoad) loading = true
        }
        if (startLoad) {
            val task = Runnable {
                var loaded: PersonalLanguageModel? = null
                try {
                    loaded = loadSync(app, gen)
                } catch (_: Exception) {
                    loaded = null
                }
                val callbacks: List<() -> Unit>
                synchronized(this) {
                    loading = false
                    if (generation == gen) {
                        if (shared == null) shared = loaded ?: PersonalLanguageModel()
                        if (loaded == null) attach(shared!!, app, gen)
                    }
                    callbacks = waiters.toList()
                    waiters.clear()
                }
                callbacks.forEach { callback -> runCatching { callback() } }
            }
            try {
                executor.execute(task)
            } catch (_: Exception) {
                synchronized(this) {
                    loading = false
                    waiters.clear()
                }
            }
        }
        return null
    }

    fun stored(context: Context): Boolean =
        snapshot(context).isFile || prefs(context).contains(DATA)

    @Synchronized fun clear(context: Context) {
        generation++
        val appContext = app(context)
        shared?.let { model ->
            // A reset model stays attached to the new generation so later learning saves again.
            attach(model, appContext, generation)
            model.reset()
        }
        val file = snapshot(appContext)
        runCatching { file.delete() }
        runCatching { File(file.parentFile, file.name + ".prev").delete() }
        runCatching { File(file.parentFile, file.name + ".tmp").delete() }
        prefs(appContext).edit().remove(DATA).apply()
    }

    private fun prefs(context: Context): SharedPreferences =
        app(context).getSharedPreferences(FILE, Context.MODE_PRIVATE)
}
