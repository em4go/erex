package ly.anoma.hex.typing

import android.content.Context

/** Labs › Keyboard › Remember my details: the addresses a person completes typing (in an email field or any field
 * Hex may learn from, never a password or incognito field) are offered back in email fields, by the typed prefix
 * before the @ and by the domain after it, as Gboard and the AOSP keyboard's email dictionary do. Pure decisions
 * here; [RememberedEmailStore] keeps at most [MAX] addresses on this phone, newest first. */
internal object RememberedEmails {
    const val MAX = 20

    /** Domains offered after a typed @ even before one was completed: the addresses people type most. */
    val COMMON_DOMAINS = listOf("gmail.com", "outlook.com", "hotmail.com", "icloud.com", "yahoo.com")

    private val ADDRESS = Regex("""[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}""")
    private val TOKEN_CHARS = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789._%+-@"

    /** Whether [email] is a whole address worth remembering: one @, a local part that neither starts nor ends
     * with a dot, and a domain of labels ending in at least two letters. */
    fun isAddress(email: String): Boolean {
        if (email.length !in 5..254 || email.count { it == '@' } != 1) return false
        val local = email.substringBefore('@')
        val domain = email.substringAfter('@')
        if (local.isEmpty() || local.startsWith(".") || local.endsWith(".")) return false
        if (domain.isEmpty() || domain.startsWith(".") || domain.endsWith(".") || ".." in domain) return false
        return ADDRESS.matches(email)
    }

    /** Every complete address in [text] (the text before the cursor), in order. */
    fun extract(text: String): List<String> = ADDRESS.findAll(text).map { it.value }.filter(::isAddress).toList()

    /** The email being typed at the end of [before]: the run of address characters right before the cursor,
     * with a sentence's closing dot left behind. Empty when the cursor follows a space or another mark. */
    fun tokenBefore(before: String): String =
        before.takeLastWhile { it in TOKEN_CHARS }.trimEnd('.')

    /** The complete address [before] ends with, once typed token and already-ended address both count: what a
     * finished address leaves behind when it is learned, whether space followed it or it is still at the cursor. */
    fun completeAtEnd(before: String): String? {
        if ('@' !in before) return null
        tokenBefore(before).takeIf(::isAddress)?.let { return it }
        val trimmed = before.trimEnd { it.isWhitespace() || it in ",.;:!?)]}\"'" }
        tokenBefore(trimmed).takeIf(::isAddress)?.let { return it }
        return extract(trimmed).lastOrNull()?.takeIf { trimmed.endsWith(it) }
    }

    /** [stored] with [email] first and alone (case aside), capped at [MAX]: the newest address is the first
     * offered, and an address retyped moves back to the front instead of duplicating. */
    fun remembered(stored: List<String>, email: String): List<String> {
        if (!isAddress(email)) return stored
        return (listOf(email) + stored.filterNot { it.equals(email, ignoreCase = true) }).take(MAX)
    }

    /** What the strip offers for [token] from [stored]: whole addresses sharing the typed prefix before the @;
     * after the @, the same local part finished with a stored or common domain that starts with what was typed
     * ("yo@gm" -> "yo@gmail.com"). The token itself is never offered, and an empty token offers the newest. */
    fun completions(token: String, stored: List<String>, limit: Int = 3): List<String> {
        if (limit <= 0) return emptyList()
        val typed = token.trimEnd('.')
        val out = ArrayList<String>()
        fun offer(value: String) {
            if (out.size < limit && !value.equals(typed, ignoreCase = true) &&
                out.none { it.equals(value, ignoreCase = true) }) out.add(value)
        }
        val at = typed.indexOf('@')
        if (at < 0) {
            for (address in stored) {
                if (typed.isEmpty() || address.startsWith(typed, ignoreCase = true)) offer(address)
            }
            return out
        }
        val local = typed.substring(0, at)
        val domain = typed.substring(at + 1)
        if (local.isEmpty()) return out
        for (address in stored) {
            val parts = address.split('@', limit = 2)
            if (parts.size == 2 && parts[0].equals(local, ignoreCase = true) &&
                parts[1].startsWith(domain, ignoreCase = true)) offer(address)
        }
        val domains = stored.mapNotNull { it.substringAfter('@', "").takeIf(String::isNotEmpty) } + COMMON_DOMAINS
        for (candidate in domains) {
            if (candidate.startsWith(domain, ignoreCase = true)) offer("$local@$candidate")
        }
        return out
    }
}

/** The remembered addresses ([RememberedEmails]) in this app's own preferences, newest first, one per line.
 * Turning the lab off deletes them all, as clipboard history's line does. */
internal object RememberedEmailStore {
    private const val EMAILS = "emails"
    @Volatile private var cached: List<String>? = null

    private fun prefs(context: Context) =
        (context.applicationContext ?: context).getSharedPreferences("remembered_emails", Context.MODE_PRIVATE)

    fun get(context: Context): List<String> {
        cached?.let { return it }
        return synchronized(this) {
            cached ?: (prefs(context).getString(EMAILS, null)?.split('\n')?.filter(RememberedEmails::isAddress)
                ?: emptyList()).also { cached = it }
        }
    }

    @Synchronized fun add(context: Context, email: String) {
        if (!RememberedEmails.isAddress(email)) return
        val updated = RememberedEmails.remembered(get(context), email)
        cached = updated
        prefs(context).edit().putString(EMAILS, updated.joinToString("\n")).apply()
    }

    @Synchronized fun remove(context: Context, email: String) {
        val updated = get(context).filterNot { it.equals(email, ignoreCase = true) }
        cached = updated
        prefs(context).edit().putString(EMAILS, updated.joinToString("\n")).apply()
    }

    @Synchronized fun clear(context: Context) {
        cached = emptyList()
        prefs(context).edit().remove(EMAILS).apply()
    }
}
