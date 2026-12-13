package ly.anoma.hex.typing

import android.content.Context
import java.util.concurrent.ConcurrentHashMap

/** Pure in-memory set of words the user explicitly chose "Stop suggesting" on (by long-pressing a strip chip). */
internal class BlockedWordSet {
    private val perLanguage = ConcurrentHashMap<String, MutableSet<String>>()

    fun isBlocked(language: String, word: String): Boolean {
        val set = perLanguage[language] ?: return false
        if (set.isEmpty()) return false
        val clean = normalize(word) ?: return false
        return clean in set
    }

    fun block(language: String, word: String): Boolean {
        val clean = normalize(word) ?: return false
        val set = perLanguage.getOrPut(language) { ConcurrentHashMap.newKeySet() }
        return set.add(clean)
    }

    fun snapshot(language: String): Set<String> = perLanguage[language]?.toSet() ?: emptySet()

    fun replaceAll(entries: Map<String, Set<String>>) {
        perLanguage.clear()
        for ((lang, words) in entries) {
            val set = ConcurrentHashMap.newKeySet<String>()
            for (w in words) normalize(w)?.let(set::add)
            if (set.isNotEmpty()) perLanguage[lang] = set
        }
    }

    fun clear() {
        perLanguage.clear()
    }

    companion object {
        fun normalize(word: String): String? {
            val clean = word.trim().lowercase().replace('\u2019', '\'')
            return clean.takeIf { it.isNotEmpty() }
        }
    }
}

/** On-device store for words the user long-pressed in the suggestion strip to never suggest again. */
internal object UserBlockedWords {
    private const val PREFS = "blockedSuggestions"
    private const val KEY_PREFIX = "lang:"
    private val set = BlockedWordSet()
    @Volatile private var loaded = false

    fun load(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val entries = HashMap<String, Set<String>>()
            for ((k, v) in prefs.all) {
                if (k.startsWith(KEY_PREFIX) && v is Set<*>) {
                    val lang = k.removePrefix(KEY_PREFIX)
                    val words = v.filterIsInstance<String>().toSet()
                    if (words.isNotEmpty()) entries[lang] = words
                }
            }
            set.replaceAll(entries)
            loaded = true
        }
    }

    fun isBlocked(language: String, word: String): Boolean = set.isBlocked(language, word)

    fun block(context: Context, language: String, word: String) {
        load(context)
        if (!set.block(language, word)) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().putStringSet("$KEY_PREFIX$language", set.snapshot(language)).apply()
    }

    fun clear(context: Context) {
        set.clear()
        loaded = true
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }
}
