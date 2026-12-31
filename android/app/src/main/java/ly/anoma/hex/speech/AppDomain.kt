package ly.anoma.hex.speech

/** Ephemeral, in-memory-only app category derived from `EditorInfo.packageName` for single-line
 * trailing-period defaults and Dev-only bilingual loanword hints. Never persisted, never logged,
 * never queries PackageManager. */
internal enum class AppDomain(val wantsEndPeriod: Boolean) {
    General(true),
    Email(true),
    Dev(false),
    Chat(false),
    Notes(false),
    Search(false);

    val hints: List<String>
        get() = if (this == Dev) DEV_HINTS else emptyList()

    companion object {
        private val DEV_HINTS = listOf(
            "commit", "push", "pull request", "merge", "branch",
            "deploy", "build", "issue", "GitHub", "repo",
        )
        private val CHAT = hashSetOf(
            "com.whatsapp", "com.whatsapp.w4b", "org.telegram.messenger",
            "com.google.android.apps.messaging", "com.samsung.android.messaging",
            "com.facebook.orca", "com.instagram.android", "com.discord",
            "com.slack", "com.microsoft.teams", "org.thoughtcrime.securesms",
        )
        private val NOTES = hashSetOf(
            "com.google.android.keep", "com.samsung.android.app.notes",
            "com.microsoft.office.onenote", "com.notion.id", "com.evernote",
            "com.google.android.apps.docs.editors.docs", "com.google.android.apps.docs",
        )
        private val DEV = hashSetOf(
            "com.github.android", "com.termux", "com.google.android.apps.code",
        )
        private val EMAIL = hashSetOf(
            "com.google.android.gm", "com.microsoft.office.outlook",
            "com.samsung.android.email.provider", "org.k9.mail", "ch.protonmail.android",
        )
        private val SEARCH = hashSetOf(
            "com.android.chrome", "org.mozilla.firefox", "com.brave.browser",
            "com.duckduckgo.mobile.android", "com.google.android.googlequicksearchbox",
        )

        fun of(packageName: String?): AppDomain = when {
            packageName.isNullOrBlank() -> General
            packageName in CHAT -> Chat
            packageName in NOTES -> Notes
            packageName in EMAIL -> Email
            packageName in SEARCH -> Search
            packageName in DEV || packageName.startsWith("com.termux.") ||
                packageName.startsWith("com.jetbrains.") -> Dev
            else -> General
        }
    }
}
