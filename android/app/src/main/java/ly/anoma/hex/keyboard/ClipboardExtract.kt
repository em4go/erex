package ly.anoma.hex.keyboard

import java.time.LocalDate
import java.util.Locale

internal enum class EntityKind { Otp, Email, Url, Phone, Address, Date, Time, Number }

internal data class ExtractedEntity(val kind: EntityKind, val value: String)

/** Extracts clean actionable entities (one-time codes, emails, URLs, phone numbers, common Spanish
 * street addresses, numeric dates, times and numbers) from copied messages, in the order they appear,
 * returning none when the copied text is already clean or no confident entity is found. */
internal object ClipboardExtract {
    private const val MAX_INPUT = 2_000
    private const val MAX_ADDRESS = 100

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
        """(?i)(?<![\p{L}\p{N}])(?:tel[eé]fonos?|tfno|tel|m[oó]viles?|celular(?:es)?|whatsapp|ll[aá]m(?:a|ar|ada|ame|amos|en)|contacto|fijo|oficina|phone|mobile|cell|call|n[uú]mero(?!\s+de\s+(?:pedido|referencia|cuenta|factura|seguimiento|producto|reserva|vuelo|tarjeta|expediente|socio|documento|dni|nie|iva|(?:la\s+)?seguridad\s+social)))(?![\p{L}\p{N}])""",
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

    private val DATE_ISO = Regex("""(?<!\d)(?<!\d[/.-])(\d{4})-(\d{1,2})-(\d{1,2})(?!\d)(?![/.-]\d)""")
    private val DATE_ISO_SLASH = Regex("""(?<!\d)(?<!\d[/.-])(\d{4})/(\d{1,2})/(\d{1,2})(?!\d)(?![/.-]\d)""")
    private val DATE_DAY_FIRST = listOf(
        Regex("""(?<!\d)(?<!\d[/.-])(\d{1,2})/(\d{1,2})/(\d{4})(?!\d)(?![/.-]\d)"""),
        Regex("""(?<!\d)(?<!\d[/.-])(\d{1,2})-(\d{1,2})-(\d{4})(?!\d)(?![/.-]\d)"""),
        Regex("""(?<!\d)(?<!\d[/.-])(\d{1,2})\.(\d{1,2})\.(\d{4})(?!\d)(?![/.-]\d)"""),
        Regex("""(?<!\d)(?<!\d[/.-])(\d{1,2})/(\d{1,2})/(\d{2})(?!\d)(?![/.-]\d)"""),
        Regex("""(?<!\d)(?<!\d[/.-])(\d{1,2})-(\d{1,2})-(\d{2})(?!\d)(?![/.-]\d)"""),
    )
    private val TIME = Regex(
        """(?<![\d:])([01]?\d|2[0-3]):([0-5]\d)(?::([0-5]\d))?(?:[ \t]?[ap]\.?[ \t]?m\.?)?(?![\d:])""",
        RegexOption.IGNORE_CASE,
    )
    private val TIME_DOT = Regex(
        """(?<![\d.])([01]?\d|2[0-3])\.([0-5]\d)(?=[ \t]?(?:h|hs|horas?)\b)""",
        RegexOption.IGNORE_CASE,
    )

    private val ADDRESS_TYPE = Regex(
        """(?i)(?<![\p{L}\p{N}])(?:callej[oó]n|calleja|calle|costanilla|corredera|plazuela|plaza|plza\.?|pza\.?|pl\.?|avenida|avda\.?|av\.?|paseo|pso\.?|camino|cno\.?|carretera|ctra\.?|ronda|traves[ií]a|trav\.?|glorieta|gta\.?|pasadizo|pasaje|pje\.?|bajada|subida|alameda|rambla|rbla\.?|bulevar|boulevard|autov[ií]a|senda|vereda|urbanizaci[oó]n|urb\.?|pol[ií]gono|parque|jardines|passeig|carrer|rua|praza|v[ií]a|c/|c\.|cl)(?![\p{L}\p{N}])""",
    )
    private val ADDRESS_STOPWORDS = setOf(
        "a", "al", "en", "con", "sin", "por", "para", "desde", "hasta", "sobre", "entre",
        "cuando", "donde", "que", "o", "si", "no", "es", "son", "esta", "está", "estan", "están",
        "era", "fue", "vive", "viven", "vivo", "queda", "quedamos", "ir", "voy", "vamos",
        "llama", "llamar", "llamada", "telefono", "teléfono", "movil", "móvil", "email",
        "correo", "web", "https", "http", "www", "precio", "cuesta", "cuestan", "compra", "pedido",
        "reserva", "personas", "minutos", "horas", "dias", "días",
        "tiene", "tienen", "hay", "mide", "miden", "hace", "hacen", "van", "viene", "sale",
        "llega", "pasa", "cruza", "une", "empieza", "termina", "acaba", "ocupa", "paga",
        "pagas", "recibe", "entrega", "envía", "envia", "tarda", "abre", "cierra", "conecta",
        "discurre", "bordea",
    )
    private val ADDRESS_WEAK_TYPES = setOf("parque", "jardines", "vía", "via", "camino")
    private val ADDRESS_CONNECTORS = setOf(
        "de", "del", "la", "las", "los", "el", "y", "nº", "n.º", "n°", "num", "num.", "núm",
        "núm.", "número", "numero", "nro", "nro.",
    )
    private val ADDRESS_NUMBER_CONNECTORS = setOf(
        "nº", "n.º", "n°", "num", "num.", "núm", "núm.", "número", "numero", "nro", "nro.",
    )
    private val ADDRESS_FLOOR = Regex(
        """^[ \t]*,[ \t]*(?:\d{1,2}\.?[ \t]*[ºª][ \t]*[A-Za-z]?|\d{1,2}[ \t]*[A-Za-z](?![\p{L}\p{N}])|bajo|entresuelo|principal|[áa]tico|s[oó]tano)(?![\p{L}\p{N}])""",
        RegexOption.IGNORE_CASE,
    )
    private val ADDRESS_POSTAL = Regex(
        """^[ \t]*,[ \t]*(?:(?i:cp|c\.p\.)[ \t]*)?\d{5}(?:[ \t]+\p{Lu}[\p{L}'’\-]*(?:[ \t]+\p{Lu}[\p{L}'’\-]*){0,3})?""",
    )
    private val ADDRESS_POSTAL_PERIOD = Regex(
        """^[ \t]*\.[ \t]*(?:(?i:cp|c\.p\.)[ \t]*)?\d{5}[ \t]+\p{Lu}[\p{L}'’\-]*(?:[ \t]+\p{Lu}[\p{L}'’\-]*){0,3}""",
    )
    private val ADDRESS_NUMERIC_NAME = Regex("""^[ \t]+(?:de|del|la|las|los|el|y)[ \t]+\p{L}""", RegexOption.IGNORE_CASE)
    private val ADDRESS_BIS = Regex("""^[ \t]+(?:bis|duplicado)(?![\p{L}\p{N}])""", RegexOption.IGNORE_CASE)
    private val ADDRESS_LETTER = Regex("""^[ \t]+[A-Z](?![\p{L}\p{N}])""")

    private val NUMBER_GROUP = Regex("""(?<![\d])\d{2,4}(?:[ \t]\d{2,4}){2,4}(?![\d])""")
    private val NUMBER = Regex(
        """(?<![\p{L}\p{N}])(?:\d{1,3}(?:\.\d{3})+(?:,\d+)?|\d{1,3}(?:,\d{3})+(?:\.\d+)?|\d+(?:[.,]\d+)?)(?![\p{L}\p{N}])(?![ \t]*[ºª])""",
    )

    fun extract(raw: String): ExtractedEntity? = extractAll(raw).firstOrNull()

    /** Every confident entity in [raw], in the order it appears. When a URL contains an email or a
     * phone number contains an OTP-shaped group, only the longer, more specific hit is kept. */
    fun extractAll(raw: String): List<ExtractedEntity> {
        val text = raw.trim()
        if (text.isBlank() || text.length > MAX_INPUT) return emptyList()
        val hits = ArrayList<Hit>()
        hits += emailHits(text)
        hits += urlHits(text)
        hits += addressHits(text)
        hits += dateHits(text)
        hits += timeHits(text)
        hits += phoneHits(text)
        hits += otpHits(text)
        if (!looksLikePhone(text)) hits += numberHits(text)
        return choose(hits, text)
    }

    private fun choose(hits: List<Hit>, text: String): List<ExtractedEntity> {
        val priority = mapOf(
            EntityKind.Url to 0,
            EntityKind.Email to 1,
            EntityKind.Address to 2,
            EntityKind.Date to 3,
            EntityKind.Time to 4,
            EntityKind.Phone to 5,
            EntityKind.Otp to 6,
            EntityKind.Number to 7,
        )
        val accepted = ArrayList<Hit>()
        for (hit in hits.sortedWith(compareBy(
            { priority[it.entity.kind] ?: 9 },
            { it.start },
            { -(it.end - it.start) },
        ))) {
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

    private fun dateHits(text: String): List<Hit> {
        val hits = ArrayList<Hit>()
        fun add(m: MatchResult, iso: Boolean) {
            val a = m.groupValues[1].toIntOrNull() ?: return
            val b = m.groupValues[2].toIntOrNull() ?: return
            val c = m.groupValues[3].toIntOrNull() ?: return
            val day = if (iso) c else a
            val month = b
            val year = if (iso) a else c
            val yearText = m.groupValues[if (iso) 1 else 3]
            if (month !in 1..12 || day !in 1..31) return
            if (yearText.length == 4) {
                if (year !in 1900..2100) return
                if (runCatching { LocalDate.of(year, month, day) }.isFailure) return
            } else if (yearText.length != 2) return
            hits += Hit(m.range.first, m.range.last + 1, ExtractedEntity(EntityKind.Date, m.value))
        }
        DATE_ISO.findAll(text).forEach { add(it, iso = true) }
        DATE_ISO_SLASH.findAll(text).forEach { add(it, iso = true) }
        for (regex in DATE_DAY_FIRST) regex.findAll(text).forEach { add(it, iso = false) }
        return hits
    }

    private fun timeHits(text: String): List<Hit> {
        val hits = ArrayList<Hit>()
        for (m in TIME.findAll(text)) {
            val hour = m.groupValues[1].toIntOrNull() ?: continue
            if (m.value.any { it.isLetter() } && hour !in 1..12) continue
            hits += Hit(m.range.first, m.range.last + 1,
                ExtractedEntity(EntityKind.Time, m.value.trim().trimEnd('.')))
        }
        for (m in TIME_DOT.findAll(text)) {
            hits += Hit(m.range.first, m.range.last + 1,
                ExtractedEntity(EntityKind.Time, m.value.trim().trimEnd('.')))
        }
        return hits
    }

    private fun addressHits(text: String): List<Hit> {
        val hits = ArrayList<Hit>()
        for (type in ADDRESS_TYPE.findAll(text)) {
            var i = type.range.last + 1
            var substantive = 0
            var firstUpper = false
            var lastConnector: String? = null
            var tokens = 0
            var numberStart = -1
            var numberEnd = -1
            while (i < text.length && tokens < 10) {
                while (i < text.length && (text[i] == ' ' || text[i] == '\t')) i++
                if (i >= text.length) break
                val c = text[i]
                if (c == ',') {
                    var j = i + 1
                    while (j < text.length && (text[j] == ' ' || text[j] == '\t')) j++
                    if (j < text.length && text[j].isDigit() && numberStart < 0) { i = j; continue }
                    break
                }
                if (c == '\n' || c in ";:()[]{}") break
                val tokenStart = i
                while (i < text.length && !text[i].isWhitespace() && text[i] !in ",;:()[]{}") i++
                val token = text.substring(tokenStart, i)
                val clean = token.trim('.', ',', ';', ':')
                if (clean.isEmpty()) continue
                if (clean.equals("s/n", ignoreCase = true)) {
                    if (substantive == 0) break
                    numberStart = tokenStart
                    numberEnd = tokenStart + clean.length
                    break
                }
                if (':' in clean || '/' in clean) break
                val digits = clean.takeWhile { it.isDigit() }
                if (digits.isNotEmpty()) {
                    if (digits.length !in 1..4) break
                    if (substantive == 0) {
                        val next = text.substring(i)
                        if (ADDRESS_NUMERIC_NAME.containsMatchIn(next)) {
                            substantive++; firstUpper = true; lastConnector = null; tokens++; continue
                        }
                        break
                    }
                    if (lastConnector != null && lastConnector !in ADDRESS_NUMBER_CONNECTORS) break
                    numberStart = tokenStart
                    numberEnd = tokenStart + digits.length
                    val suffix = clean.substring(digits.length)
                    if (suffix.equals("bis", ignoreCase = true) ||
                        (suffix.length == 1 && suffix[0].isLetter()) ||
                        suffix.startsWith('º') || suffix.startsWith('ª')
                    ) {
                        numberEnd = tokenStart + clean.length
                    }
                    val suffixAfter = text.substring(numberEnd)
                    val bis = ADDRESS_BIS.find(suffixAfter)
                    val letter = ADDRESS_LETTER.find(suffixAfter)
                    if (bis != null) numberEnd += bis.range.last + 1
                    else if (letter != null) numberEnd += letter.range.last + 1
                    break
                }
                val word = clean.lowercase(Locale.ROOT)
                if (word in ADDRESS_STOPWORDS) break
                if (word in ADDRESS_CONNECTORS) { lastConnector = word; tokens++; continue }
                if (clean.any { it.isLetter() }) {
                    if (substantive == 0) firstUpper = clean.first().isUpperCase()
                    substantive++; lastConnector = null; tokens++; continue
                }
                break
            }
            if (numberStart < 0 || substantive == 0) continue
            val typeWord = type.value.lowercase(Locale.ROOT).trimEnd('.')
            if (typeWord in ADDRESS_WEAK_TYPES && !firstUpper) continue
            var end = addressTailEnd(text, numberEnd)
            val value = text.substring(type.range.first, end).trimEnd(' ', ',', '.', ';', ':')
            if (value.length in 6..MAX_ADDRESS) {
                hits += Hit(type.range.first, type.range.first + value.length, ExtractedEntity(EntityKind.Address, value))
            }
        }
        return hits
    }

    private fun addressTailEnd(text: String, baseEnd: Int): Int {
        var end = baseEnd
        repeat(3) {
            val rest = text.substring(end)
            val floor = ADDRESS_FLOOR.find(rest)
            val postal = ADDRESS_POSTAL.find(rest)
            val postalPeriod = ADDRESS_POSTAL_PERIOD.find(rest)
            val match = listOfNotNull(floor, postal, postalPeriod).minByOrNull { it.range.first } ?: return end
            if (match.range.first != 0) return end
            end += match.range.last + 1
        }
        return end
    }

    private fun phoneHits(text: String): List<Hit> {
        val hits = ArrayList<Hit>()
        val clean = looksLikePhone(text)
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
                    if (!clean && !hasPhoneCue(text, m.range.first, m.range.last + 1)) continue
                }
                hits += Hit(m.range.first, m.range.last + 1, ExtractedEntity(EntityKind.Phone, raw))
            }
        }
        return hits
    }

    private fun looksLikePhone(text: String): Boolean {
        val core = text.trim().trimEnd('.', ',', ';', ':', '!', '?')
        return INTL_PHONE_REGEX.matchEntire(core) != null ||
            PREFIXED_PHONE_REGEX.matchEntire(core) != null ||
            LOCAL_PHONE_REGEX.matchEntire(core) != null ||
            LOCAL_CONTIGUOUS_PHONE_REGEX.matchEntire(core) != null
    }

    private fun hasPhoneCue(text: String, start: Int, end: Int): Boolean {
        val from = (start - 60).coerceAtLeast(0)
        val to = (end + 60).coerceAtMost(text.length)
        return PHONE_CUE.containsMatchIn(text.substring(from, to))
    }

    private fun numberHits(text: String): List<Hit> {
        val hits = ArrayList<Hit>()
        for (m in NUMBER_GROUP.findAll(text)) {
            if (structuredNeighbor(text, m.range.first, m.range.last + 1)) continue
            if (UNIT_SUFFIX.containsMatchIn(text.substring(m.range.last + 1))) continue
            hits += Hit(m.range.first, m.range.last + 1, ExtractedEntity(EntityKind.Number, m.value))
        }
        for (m in NUMBER.findAll(text)) {
            if (structuredNeighbor(text, m.range.first, m.range.last + 1)) continue
            if (UNIT_SUFFIX.containsMatchIn(text.substring(m.range.last + 1))) continue
            hits += Hit(m.range.first, m.range.last + 1, ExtractedEntity(EntityKind.Number, m.value))
        }
        return hits
    }

    private fun structuredNeighbor(text: String, start: Int, end: Int): Boolean {
        fun structured(neighbor: Char?, far: Char?): Boolean =
            neighbor != null && far != null && far.isDigit() && neighbor in "/:-.,"
        return structured(text.getOrNull(start - 1), text.getOrNull(start - 2)) ||
            structured(text.getOrNull(end), text.getOrNull(end + 1))
    }
}
