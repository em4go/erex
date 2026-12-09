package ly.anoma.hex.typing

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import java.util.Locale

/** Labs › Keyboard › Contact names: reads contact display names locally into memory only when enabled
 * and READ_CONTACTS permission is granted. Never written to disk, logs, or shared anywhere. */
internal object ContactNames {
    const val LIMIT = 2_000

    private val SPLIT_PATTERN = Regex("""[\s,/()•|·\-]+""")
    private val NOISE = setOf(
        "ice", "vip", "llc", "inc", "ltd", "corp", "sl", "sa", "sr", "sra", "dr", "dra", "ing", "lic", "prof",
    )

    fun extractWords(displayNames: Sequence<String>, limit: Int = LIMIT): List<String> {
        if (limit <= 0) return emptyList()
        val chosen = LinkedHashMap<String, String>()
        for (displayName in displayNames) {
            for (rawPart in displayName.split(SPLIT_PATTERN)) {
                val cleaned = normalizeToken(rawPart) ?: continue
                val lower = cleaned.lowercase(Locale.ROOT)
                if (lower in NOISE) continue
                chosen.putIfAbsent(lower, cleaned)
                if (chosen.size >= limit) return chosen.values.toList()
            }
        }
        return chosen.values.toList()
    }

    private fun normalizeToken(raw: String): String? {
        val straight = raw.replace('\u2019', '\'')
        val start = straight.indexOfFirst { it.isLetter() }
        if (start < 0) return null
        val end = straight.indexOfLast { it.isLetter() }
        val token = straight.substring(start, end + 1)
        if (token.length !in 2..TypingWord.MAX_LENGTH) return null
        if (token.any { !it.isLetter() && it != '\'' }) return null
        if (token.count(Char::isLetter) < 2) return null

        val letters = token.filter(Char::isLetter)
        val hasUpper = letters.any(Char::isUpperCase)
        if (!hasUpper) return null // Skip all-lowercase notes/tags (e.g. "fontanero", "casa").
        val allUpper = letters.all(Char::isUpperCase)
        return if (allUpper) {
            val lower = token.lowercase(Locale.ROOT)
            lower.replaceFirstChar { it.uppercase(Locale.ROOT) }
        } else {
            token
        }
    }

    /** Filters out common dictionary words so ordinary lowercase words ("casa", "trabajo", "banco") never get
     * capitalized just because they appear in a contact entry, while keeping true names/surnames. */
    fun filterForModel(model: TypingModel, names: List<String>): List<String> = names.filter { name ->
        val lower = name.lowercase(Locale.ROOT)
        val idx = model.index(lower)
        idx < 0 || (model.capitals?.percent(lower) ?: 0) >= 50 || model.frequencyCost(idx) > 82
    }

    fun read(context: Context): List<String> {
        if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return emptyList()
        }
        val names = ArrayList<String>()
        try {
            val projection = arrayOf(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY)
            val selection = "${ContactsContract.Contacts.DISPLAY_NAME_PRIMARY} IS NOT NULL"
            context.contentResolver.query(
                ContactsContract.Contacts.CONTENT_URI,
                projection,
                selection,
                null,
                null,
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val name = cursor.getString(0)?.trim().orEmpty()
                    if (name.isNotEmpty()) names.add(name)
                }
            }
        } catch (_: RuntimeException) {
            return emptyList()
        }
        return extractWords(names.asSequence())
    }
}
