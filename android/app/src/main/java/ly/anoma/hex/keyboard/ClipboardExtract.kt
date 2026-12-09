package ly.anoma.hex.keyboard

import java.util.Locale

internal enum class EntityKind { Otp, Email, Url, Phone }

internal data class ExtractedEntity(val kind: EntityKind, val value: String)

/** Extracts clean actionable entities (OTP/2FA codes, emails, URLs, phone numbers) from copied messages
 * such as verification SMS or shared links, in the order they appear, returning none when the copied text
 * is already clean or no confident entity is found. */
internal object ClipboardExtract {
    private const val MAX_INPUT = 2_000

    private data class Hit(val start: Int, val end: Int, val entity: ExtractedEntity)

    private val PURE_SPLIT_OTP = Regex("""^(\d{2,4})[-\s](\d{2,4})$""")
    private val OTP_CUE = Regex(
        """(?i)(?<![\p{L}\p{N}])(c[oó]digo|clave|pin|verificaci[oó]n|confirmaci[oó]n|seguridad|acceso|autenticaci[oó]n|autorizaci[oó]n|validaci[oó]n|otp|2fa|token|passcode|code|verify|verification|security|login|sign[-\s]?in|one[-\s]?time|auth)(?![\p{L}\p{N}])""",
    )
    private val OTP_GENERIC_CUES = setOf("código", "codigo", "clave", "pin", "token", "code")
    private val OTP_EXCLUDED_AFTER = Regex(
        """(?i)^\s+(?:postal|zip|de\s+descuento|de\s+barras|promocional|de\s+seguimiento|de\s+pedido|de\s+producto|de\s+referido|de\s+invitaci[oó]n|de\s+[aá]rea|discount|promo|tracking|order|product|referral|invite)""",
    )
    private val OTP_EXCLUDED_BEFORE = Regex(
        """(?i)(?:postal|zip|promo|discount|tracking|order|product|referral|invite)\s*$""",
    )
    private val OTP_CANDIDATE = Regex("""(?:G-)?(?:\d{4}[-\s]\d{4}|\d{3}[-\s]\d{3}|\d{4,8})""")
    private val UNIT_SUFFIX = Regex(
        """^\s*(?:min(?:s|utos?|utes?)?|seg(?:undos?)?|secs?|seconds?|h(?:oras?|ours?|s)?|d[ií]as?|days?)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val DIRECT_YEAR_CUE = Regex(
        """(?i)(?:c[oó]digo|code|pin|clave|otp|token|passcode)\s*(?:es|is|de|:|-)?\s*$""",
    )

    private val EMAIL_REGEX = Regex(
        """(?<![A-Za-z0-9._%+-])[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}(?![A-Za-z0-9_%+-])""",
    )
    private val URL_REGEX = Regex(
        """(?i)(?:https?://|(?<![A-Za-z0-9@.-])www\.)[^\s<>"']+""",
    )
    private val PHONE_CUE = Regex(
        """(?i)(?<![\p{L}\p{N}])(?:tel[eé]fonos?|tfno|tel|m[oó]viles?|celular(?:es)?|whatsapp|ll[aá]m(?:a|ar|ada|ame|amos|en)|contacto|fijo|oficina|phone|mobile|cell|call)(?![\p{L}\p{N}])""",
    )
    private val INTL_PHONE_REGEX = Regex(
        """(?<![A-Za-z0-9])\+\d{1,3}(?:[\s.-]?\(?\d{1,4}\)?){2,5}(?![A-Za-z0-9]|[/.-][A-Za-z0-9])""",
    )
    private val PREFIXED_PHONE_REGEX = Regex(
        """(?<![A-Za-z0-9])00\d{1,3}(?:[\s.-]?\(?\d{1,4}\)?){2,5}(?![A-Za-z0-9]|[/.-][A-Za-z0-9])""",
    )
    private val LOCAL_PHONE_REGEX = Regex(
        """(?<![A-Za-z0-9+/\-])(?:\(\d{2,4}\)[\s.-]?\d{3,4}[\s.-]?\d{3,4}|\d{3}[\s.-]\d{3}[\s.-]\d{3,4}|\d{3}[\s.-]\d{2}[\s.-]\d{2}[\s.-]\d{2}|\d{2}[\s.-]\d{3}[\s.-]\d{2}[\s.-]\d{2})(?![A-Za-z0-9]|[/.-][A-Za-z0-9])""",
    )
    private val LOCAL_CONTIGUOUS_PHONE_REGEX = Regex(
        """(?<![A-Za-z0-9+/\-])[6789]\d{8}(?![A-Za-z0-9]|[/.-][A-Za-z0-9])""",
    )

    fun extract(raw: String): ExtractedEntity? = extractAll(raw).firstOrNull()

    /** Every confident entity in [raw], in the order it appears. When a URL contains an email or a phone
     * number contains an OTP-shaped group, only the longer, more specific hit is kept. */
    fun extractAll(raw: String): List<ExtractedEntity> {
        val text = raw.trim()
        if (text.isBlank() || text.length > MAX_INPUT) return emptyList()
        val hits = ArrayList<Hit>()
        hits += emailHits(text)
        hits += urlHits(text)
        hits += phoneHits(text)
        hits += otpHits(text)
        return choose(hits, text)
    }

    private fun choose(hits: List<Hit>, text: String): List<ExtractedEntity> {
        val priority = mapOf(
            EntityKind.Url to 0,
            EntityKind.Email to 1,
            EntityKind.Phone to 2,
            EntityKind.Otp to 3,
        )
        val accepted = ArrayList<Hit>()
        for (hit in hits.sortedWith(compareBy({ priority[it.entity.kind] ?: 9 }, { it.start }))) {
            if (accepted.any { it.start < hit.end && hit.start < it.end }) continue
            accepted += hit
        }
        return accepted.sortedBy { it.start }
            .map { it.entity }
            .filter { it.value != text }
            .distinctBy { it.kind to it.value }
    }

    private fun otpHits(text: String): List<Hit> {
        PURE_SPLIT_OTP.matchEntire(text)?.let { m ->
            val normalized = m.groupValues[1] + m.groupValues[2]
            if (normalized.length in 4..8) return listOf(Hit(0, text.length, ExtractedEntity(EntityKind.Otp, normalized)))
        }
        val cues = OTP_CUE.findAll(text).filterNot { excludedCue(text, it) }.toList()
        if (cues.isEmpty()) return emptyList()
        val hits = ArrayList<Hit>()
        for (m in OTP_CANDIDATE.findAll(text)) {
            val start = m.range.first
            val end = m.range.last + 1
            val rawMatch = m.value
            val prev = text.getOrNull(start - 1)
            val prev2 = text.getOrNull(start - 2)
            val next = text.getOrNull(end)
            val next2 = text.getOrNull(end + 1)
            if (prev != null && (
                    prev.isLetterOrDigit() ||
                        prev in "+$€£/" ||
                        (prev in ".:-" && prev2?.isDigit() == true) ||
                        (prev == '-' && prev2?.isLetter() == true)
                    )
            ) {
                continue
            }
            if (next != null && (
                    next.isLetterOrDigit() ||
                        next in "€$£%/" ||
                        (next in ".:-" && next2?.isLetterOrDigit() == true)
                    )
            ) {
                continue
            }

            val after = text.substring(end)
            if (UNIT_SUFFIX.containsMatchIn(after)) continue

            val digits = rawMatch.removePrefix("G-").filter { it.isDigit() }
            if (digits.length !in 4..8) continue

            if (digits.length == 4 && (digits.startsWith("19") || digits.startsWith("20"))) {
                val lookback = text.substring((start - 20).coerceAtLeast(0), start)
                if (!lookback.trimEnd().endsWith(':') && !DIRECT_YEAR_CUE.containsMatchIn(lookback)) continue
            }

            if (digits == text) continue
            hits += Hit(start, end, ExtractedEntity(EntityKind.Otp, digits))
        }
        return hits
    }

    private fun excludedCue(text: String, m: MatchResult): Boolean {
        val cue = m.value.lowercase(Locale.ROOT)
        if (cue !in OTP_GENERIC_CUES) return false
        val before = text.substring(0, m.range.first)
        val after = text.substring(m.range.last + 1)
        return OTP_EXCLUDED_AFTER.containsMatchIn(after) || OTP_EXCLUDED_BEFORE.containsMatchIn(before)
    }

    private fun emailHits(text: String): List<Hit> = EMAIL_REGEX.findAll(text).map { m ->
        val value = m.value.trimEnd('.')
        Hit(m.range.first, m.range.first + value.length, ExtractedEntity(EntityKind.Email, value))
    }.toList()

    private fun urlHits(text: String): List<Hit> = URL_REGEX.findAll(text).mapNotNull { m ->
        var cleaned = m.value.trimEnd('.', ',', ';', ':', '!', '?', ']', '}', '"', '\'', '»', '”', '’')
        while (cleaned.endsWith(')') && cleaned.count { it == ')' } > cleaned.count { it == '(' }) {
            cleaned = cleaned.dropLast(1).trimEnd('.', ',', ';', ':', '!', '?', ']', '}', '"', '\'', '»', '”', '’')
        }
        if (cleaned.length < 8) return@mapNotNull null
        val hostPart = cleaned.lowercase(Locale.ROOT).removePrefix("https://").removePrefix("http://")
        if ('.' !in hostPart) null
        else Hit(m.range.first, m.range.first + cleaned.length, ExtractedEntity(EntityKind.Url, cleaned))
    }.toList()

    private fun phoneHits(text: String): List<Hit> {
        val hits = ArrayList<Hit>()
        for (regex in listOf(INTL_PHONE_REGEX, PREFIXED_PHONE_REGEX, LOCAL_PHONE_REGEX, LOCAL_CONTIGUOUS_PHONE_REGEX)) {
            for (m in regex.findAll(text)) {
                val raw = m.value.trim()
                if (raw.isEmpty() || '/' in raw) continue
                val digits = raw.count { it.isDigit() }
                val international = raw.startsWith('+') || raw.startsWith("00")
                if (international) {
                    if (digits !in 7..15) continue
                } else {
                    if (digits !in 9..12) continue
                    val first = raw.firstOrNull { it.isDigit() } ?: continue
                    if (first !in '6'..'9') continue
                    if (!hasPhoneCue(text, m.range.first, m.range.last + 1)) continue
                }
                hits += Hit(m.range.first, m.range.last + 1, ExtractedEntity(EntityKind.Phone, raw))
            }
        }
        return hits
    }

    private fun hasPhoneCue(text: String, start: Int, end: Int): Boolean {
        val from = (start - 60).coerceAtLeast(0)
        val to = (end + 60).coerceAtMost(text.length)
        return PHONE_CUE.containsMatchIn(text.substring(from, to))
    }
}
