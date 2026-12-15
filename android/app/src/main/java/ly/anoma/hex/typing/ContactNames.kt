package ly.anoma.hex.typing

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.Executors

private val SPACES = Regex("""\s+""")
private val MARKS = Regex("""\p{M}+""")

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

/** Your own device profile (Labs › Keyboard › Remember my details): the structured name and email addresses
 * Android keeps for this phone's user, read into memory only when the profile permission is granted, never
 * written to disk or shared. A profile with no name (its display name would be an email) offers none. The name
 * is kept as its parts (given, middle, family; the cleaned display name split when no parts were stored) so a
 * name field can offer it part by part — "Ernesto", then "Martínez", then "Gómez" — as Gboard's contacts and
 * learned-phrase predictions do, and the user can stop at the part the field asks for. */
internal object OwnProfile {
    @Volatile private var profileName: String? = null
    @Volatile private var profileParts: List<String> = emptyList()
    @Volatile private var profileEmails: List<String> = emptyList()
    private val loader = Executors.newSingleThreadExecutor { r -> Thread(r, "Hex own profile") }

    fun name(): String? = profileName
    fun parts(): List<String> = profileParts
    fun emails(): List<String> = profileEmails

    /** [load] on its own thread, for a permission answer that arrives on the main thread. */
    fun loadAsync(context: Context) {
        loader.execute { load(context.applicationContext) }
    }

    /** A profile name worth offering whole: trimmed, one space between words, letters in it, and never an
     * email address standing in for a name. */
    fun cleanName(raw: String?): String? {
        val cleaned = raw?.trim()?.replace(SPACES, " ") ?: return null
        if (cleaned.isEmpty() || cleaned.length > 80 || '@' in cleaned || cleaned.none { it.isLetter() }) return null
        return cleaned
    }

    /** The name's parts in order: the structured given, middle and family names (each split on its spaces, a
     * family name being often two words), or the cleaned whole name split when no parts were stored. */
    fun partsOf(given: String?, middle: String?, family: String?, whole: String?): List<String> {
        val tokens = ArrayList<String>()
        fun add(raw: String?) {
            cleanName(raw)?.split(' ')?.let(tokens::addAll)
        }
        add(given); add(middle); add(family)
        if (tokens.isEmpty()) add(whole)
        return tokens
    }

    /** The next part for the text before the cursor ([before]): [parts] after the parts already typed whole,
     * matched case- and accent-insensitively ("Ernesto Martinez " still counts as the first part typed). Null
     * mid-word (a completion, not a next part, belongs there), once every part is in, or when the typed parts
     * are someone else's name — then the ordinary suggestions stand. */
    fun nextPart(parts: List<String>, before: String): String? {
        if (parts.isEmpty()) return null
        if (before.isNotBlank() && !before.last().isWhitespace()) return null
        val typed = before.trim().split(SPACES).filter { it.isNotEmpty() }
        if (typed.size >= parts.size) return null
        for (i in typed.indices) {
            if (fold(typed[i]) != fold(parts[i])) return null
        }
        return parts[typed.size]
    }

    private fun fold(text: String): String =
        Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(MARKS, "")

    /** Profile addresses worth offering: whole addresses only ([RememberedEmails]), deduplicated, cap 5. */
    fun cleanEmails(raw: Sequence<String?>): List<String> {
        val seen = LinkedHashMap<String, String>()
        for (value in raw) {
            val email = value?.trim().orEmpty()
            if (RememberedEmails.isAddress(email)) seen.putIfAbsent(email.lowercase(Locale.ROOT), email)
            if (seen.size >= 5) break
        }
        return seen.values.toList()
    }

    /** Reads the profile (structured name first, then the display name) and its addresses. Call off the main
     * thread; without the profile permission, or on any provider failure, nothing is offered. */
    fun load(context: Context) {
        if (context.checkSelfPermission("android.permission.READ_PROFILE") != PackageManager.PERMISSION_GRANTED) {
            profileName = null; profileParts = emptyList(); profileEmails = emptyList(); return
        }
        var structured: String? = null
        var given: String? = null
        var middle: String? = null
        var family: String? = null
        val addresses = ArrayList<String?>()
        try {
            val dataUri = Uri.withAppendedPath(
                ContactsContract.Profile.CONTENT_URI, ContactsContract.Contacts.Data.CONTENT_DIRECTORY)
            context.contentResolver.query(dataUri,
                arrayOf(ContactsContract.Data.MIMETYPE, ContactsContract.Data.DATA1,
                    ContactsContract.Data.DATA2, ContactsContract.Data.DATA3, ContactsContract.Data.DATA4,
                    ContactsContract.Data.IS_PRIMARY),
                "${ContactsContract.Data.MIMETYPE} IN (?, ?)",
                arrayOf(ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE,
                    ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE),
                "${ContactsContract.Data.IS_PRIMARY} DESC")?.use { cursor ->
                while (cursor.moveToNext()) {
                    when (cursor.getString(0)) {
                        ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE ->
                            if (structured == null) {
                                structured = cursor.getString(1)
                                given = cursor.getString(2)
                                family = cursor.getString(3)
                                middle = cursor.getString(4)
                            }
                        ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE -> addresses.add(cursor.getString(1))
                    }
                }
            }
        } catch (_: RuntimeException) { /* fall through with what was read */ }
        val display = if (structured == null) {
            try {
                context.contentResolver.query(ContactsContract.Profile.CONTENT_URI,
                    arrayOf(ContactsContract.Profile.DISPLAY_NAME_PRIMARY), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
            } catch (_: RuntimeException) { null }
        } else null
        profileName = cleanName(structured) ?: cleanName(display)
        profileParts = partsOf(given, middle, family, structured ?: display)
        profileEmails = cleanEmails(addresses.asSequence())
    }
}
