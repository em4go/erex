package ly.anoma.hex.keyboard

import java.util.Locale

internal enum class EntityKind { Otp, Email, Url, Phone }

internal data class ExtractedEntity(val kind: EntityKind, val value: String)

/** Extracts clean actionable entities (OTP/2FA codes, emails, URLs, phone numbers) from copied messages
 * such as verification SMS or shared links, returning null when the copied text is already clean or no
 * confident entity is found. */
internal object ClipboardExtract {
    private const val MAX_INPUT = 2_000

    private val PURE_SPLIT_OTP = Regex("""^(\d{2,4})[-\s](\d{2,4})$""")
    private val OTP_CUE = Regex(
        """(?i)(?:^|[^\p{L}\p{N}])(c[oó]digo|clave|pin|verificaci[oó]n|confirmaci[oó]n|seguridad|acceso|autenticaci[oó]n|autorizaci[oó]n|validaci[oó]n|otp|2fa|token|passcode|code|verify|verification|security|login|sign[-\s]?in|one[-\s]?time|auth)(?=$|[^\p{L}\p{N}])""",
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
        """(?<![A-Za-z0-9._%+-])[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}(?![A-Za-z0-9._%+-])""",
    )
    private val URL_REGEX = Regex(
        """(?i)(?:https?://|(?<![A-Za-z0-9@.-])www\.)[^\s<>"']+""",
    )
    private val INTL_PHONE_REGEX = Regex(
        """(?<![A-Za-z0-9])\+\d{1,3}(?:[\s.-]?\(?\d{1,4}\)?){2,5}(?![A-Za-z0-9]|[/.-][A-Za-z0-9])""",
    )
    private val LOCAL_PHONE_REGEX = Regex(
        """(?<![A-Za-z0-9+/\-])(?:\(\d{2,4}\)[\s.-]?\d{3,4}[\s.-]?\d{3,4}|\d{3}[\s.-]\d{3}[\s.-]\d{3,4}|\d{3}[\s.-]\d{2}[\s.-]\d{2}[\s.-]\d{2})(?![A-Za-z0-9]|[/.-][A-Za-z0-9])""",
    )

    fun extract(raw: String): ExtractedEntity? {
        val trimmed = raw.trim()
        if (trimmed.isBlank() || trimmed.length > MAX_INPUT) return null
        return extractOtp(trimmed)
            ?: extractEmail(trimmed)
            ?: extractUrl(trimmed)
            ?: extractPhone(trimmed)
    }

    private fun extractOtp(trimmed: String): ExtractedEntity? {
        PURE_SPLIT_OTP.matchEntire(trimmed)?.let { m ->
            val normalized = m.groupValues[1] + m.groupValues[2]
            if (normalized.length in 4..8) return ExtractedEntity(EntityKind.Otp, normalized)
        }
        val cueMatch = OTP_CUE.find(trimmed) ?: return null
        val cueEnd = cueMatch.range.last + 1

        val valid = ArrayList<Pair<Int, String>>()
        for (m in OTP_CANDIDATE.findAll(trimmed)) {
            val start = m.range.first
            val end = m.range.last + 1
            val rawMatch = m.value
            val prev = trimmed.getOrNull(start - 1)
            val prev2 = trimmed.getOrNull(start - 2)
            val next = trimmed.getOrNull(end)
            val next2 = trimmed.getOrNull(end + 1)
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

            val after = trimmed.substring(end)
            if (UNIT_SUFFIX.containsMatchIn(after)) continue

            val digits = rawMatch.removePrefix("G-").filter { it.isDigit() }
            if (digits.length !in 4..8) continue

            if (digits.length == 4 && (digits.startsWith("19") || digits.startsWith("20"))) {
                val lookback = trimmed.substring((start - 20).coerceAtLeast(0), start)
                if (!lookback.trimEnd().endsWith(':') && !DIRECT_YEAR_CUE.containsMatchIn(lookback)) continue
            }

            if (digits != trimmed) valid += start to digits
        }
        if (valid.isEmpty()) return null
        val chosen = valid.firstOrNull { it.first >= cueEnd }
            ?: valid.firstOrNull { it.second.length == 6 }
            ?: valid.first()
        return ExtractedEntity(EntityKind.Otp, chosen.second)
    }

    private fun extractEmail(trimmed: String): ExtractedEntity? {
        val m = EMAIL_REGEX.find(trimmed) ?: return null
        val cleaned = m.value.trimEnd('.')
        return cleaned.takeIf { it.isNotEmpty() && it != trimmed }?.let { ExtractedEntity(EntityKind.Email, it) }
    }

    private fun extractUrl(trimmed: String): ExtractedEntity? {
        val m = URL_REGEX.find(trimmed) ?: return null
        var cleaned = m.value.trimEnd('.', ',', ';', ':', '!', '?', ']', '}', '"', '\'', '»', '”', '’')
        while (cleaned.endsWith(')') && cleaned.count { it == ')' } > cleaned.count { it == '(' }) {
            cleaned = cleaned.dropLast(1).trimEnd('.', ',', ';', ':', '!', '?', ']', '}', '"', '\'', '»', '”', '’')
        }
        if (cleaned.length < 8 || cleaned == trimmed) return null
        val hostPart = cleaned.lowercase(Locale.ROOT).removePrefix("https://").removePrefix("http://")
        if ('.' !in hostPart) return null
        return ExtractedEntity(EntityKind.Url, cleaned)
    }

    private fun extractPhone(trimmed: String): ExtractedEntity? {
        if (INTL_PHONE_REGEX.matchEntire(trimmed) != null || LOCAL_PHONE_REGEX.matchEntire(trimmed) != null) {
            return null
        }
        for (regex in listOf(INTL_PHONE_REGEX, LOCAL_PHONE_REGEX)) {
            for (m in regex.findAll(trimmed)) {
                val rawPhone = m.value.trim()
                if ('/' in rawPhone) continue
                val digits = rawPhone.count { it.isDigit() }
                val validLength = if (rawPhone.startsWith('+')) digits in 7..15 else digits in 9..12
                if (!validLength || rawPhone == trimmed) continue
                return ExtractedEntity(EntityKind.Phone, rawPhone)
            }
        }
        return null
    }
}
