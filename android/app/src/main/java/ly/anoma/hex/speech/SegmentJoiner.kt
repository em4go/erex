package ly.anoma.hex.speech

import java.text.Normalizer
import java.util.Locale

/** Repairs the seam between two pause-separated dictation segments, ported from desktop Hex's
 * `transcription/engine/pause_casing.rs`. Each segment is decoded as its own clip, so the offline decoder
 * often ends it with a period the speaker never said and capitalizes the next clip's first word. The repair
 * only touches the seam, never the inside of a segment, and keeps names, acronyms, camelCase, "I", and active
 * vocabulary terms. */
internal object SegmentJoiner {
    data class Joined(val previous: String, val next: String)

    /** Joins [previous] and [next], repairing a dangling period and an artificial capital at the seam. */
    fun join(previous: String, next: String, terms: List<String> = emptyList(), language: String? = null): Joined {
        val code = language?.substringBefore('-')?.substringBefore('_')?.lowercase(Locale.ROOT) ?: "en"
        val lang = if (code == "es") "es" else "en"
        val stripped = stripDanglingPeriod(previous, next, lang)
        return Joined(stripped, lowerStart(stripped, next, terms, lang))
    }

    /** Joins non-blank transcript pieces in spoken order with the same repair at every seam. */
    fun joinAll(pieces: List<String>, terms: List<String> = emptyList(), language: String? = null): String {
        var out = ""
        for (raw in pieces) {
            val next = raw.trim()
            if (next.isEmpty()) continue
            if (out.isEmpty()) { out = next; continue }
            val joined = join(out, next, terms, language)
            out = joined.previous + " " + joined.next
        }
        return out
    }

    /** A chunk ending in a question mark (after closing quotes/brackets) is likely only a clause cut at a
     * pause: the final assembly decodes that seam again as one clip instead of trusting the mark. */
    fun asksAtSeam(piece: String): Boolean {
        val trimmed = piece.trimEnd().trimEnd(*CLOSERS)
        return trimmed.endsWith('?') || trimmed.endsWith('\uFF1F')
    }

    /** A chunk ending in an ellipsis (`...` or `…`, after closing quotes/brackets) was likely cut mid-thought
     * at a pause rather than finishing a sentence. */
    fun trailsAtSeam(piece: String): Boolean {
        val trimmed = piece.trimEnd().trimEnd(*CLOSERS)
        return trimmed.endsWith("...") || trimmed.endsWith('\u2026')
    }

    /** Whether a non-final segment's ending warrants re-decoding it together with the next segment. */
    fun needsJointRedecode(piece: String): Boolean = asksAtSeam(piece) || trailsAtSeam(piece)

    private val CLOSERS = charArrayOf('\'', '"', '\u201D', '\u2019', ')', ']', '}', '\uFF09', '\u3011', '\u300D',
        '\u300F', '\u300B', '\u2014', '\u00BB')

    private val TERM_SPLIT = Regex("[^\\p{L}\\p{N}]+")
    private fun words(text: String) = text.trim().split(Regex("\\s+")).map(::fold).toSet()
    private fun fold(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}+"), "").lowercase(Locale.ROOT).replace('\u2019', '\'')

    private fun stripDanglingPeriod(previous: String, next: String, lang: String): String {
        val trimmed = previous.trimEnd()
        if (!trimmed.endsWith('.') || trimmed.endsWith("..")) return previous
        val word = fold(trailingWord(trimmed.substring(0, trimmed.length - 1)))
        if (opensSentence(next, lang)) return previous
        if (!dangles(word, lang) && !continuesClause(firstWord(next), lang)) return previous
        return trimmed.dropLast(1).trimEnd()
    }

    private fun lowerStart(previous: String, next: String, terms: List<String>, lang: String): String {
        if (endsSentence(previous)) return next
        val index = next.indexOfFirst { it.isLetter() }
        if (index < 0) return next
        val first = next[index]
        if (!first.isUpperCase()) return next
        val word = leadingWord(next.substring(index))
        if (keepsCapital(word, next.substring(index), terms, lang)) return next
        val locale = LetterCase.locale(lang)
        return next.substring(0, index) + first.lowercase(locale) + next.substring(index + 1)
    }

    private fun trailingWord(text: String): String {
        var start = text.length
        while (start > 0 && text[start - 1].isLetter()) start--
        return text.substring(start)
    }

    private fun firstWord(text: String): String {
        val index = text.indexOfFirst { it.isLetter() }
        return if (index < 0) "" else leadingWord(text.substring(index))
    }

    private fun leadingWord(text: String): String {
        val end = text.indexOfFirst { !(it.isLetter() || it == '\'' || it == '\u2019') }
        return if (end < 0) text else text.substring(0, end)
    }

    private fun dangles(word: String, lang: String): Boolean =
        word in (if (lang == "es") DANGLING_ES else DANGLING_EN)

    /** Spanish clause continuations that should almost never start a new sentence after a real full stop,
     * even when the previous word is a content verb ("quiero que sepas. que todavía te quiero"). */
    private fun continuesClause(word: String, lang: String): Boolean =
        lang == "es" && fold(word) in CONTINUES_ES

    private fun opensSentence(next: String, lang: String): Boolean =
        fold(firstWord(next)) in (if (lang == "es") OPENERS_ES else OPENERS_EN)

    private fun endsSentence(prefix: String): Boolean {
        val trimmed = prefix.trimEnd()
        if (trimmed.endsWith('\n') || trimmed.endsWith('\r')) return true
        val last = trimmed.trimEnd(*CLOSERS).lastOrNull() ?: return false
        return last in SPECIAL_ENDINGS
    }

    private fun keepsCapital(word: String, nextText: String, terms: List<String>, lang: String): Boolean {
        if (lang == "en" && (word == "I" || word.startsWith("I'") || word.startsWith("I\u2019"))) return true
        if (word.count { it.isUpperCase() } >= 2) return true
        val key = fold(word)
        if (namesTerm(key, nextText, terms)) return true
        return key in (if (lang == "es") PROPER_ES else PROPER_EN)
    }

    /** Matches single-word terms directly; multi-word terms ("El Corte Inglés") only protect the seam when
     * the full term begins [nextText], preventing common articles ("el", "la") from staying capitalized alone. */
    private fun namesTerm(word: String, nextText: String, terms: List<String>): Boolean {
        var nextWords: List<String>? = null
        return terms.any { term ->
            val parts = term.split(TERM_SPLIT).filter { it.isNotEmpty() }.map(::fold)
            when (parts.size) {
                0 -> false
                1 -> parts[0] == word
                else -> {
                    if (parts[0] != word) false
                    else {
                        val nw = nextWords ?: nextText.split(TERM_SPLIT).filter { it.isNotEmpty() }.take(parts.size).map(::fold)
                            .also { nextWords = it }
                        nw.size >= parts.size && parts.indices.all { nw[it] == parts[it] }
                    }
                }
            }
        }
    }

    private val SPECIAL_ENDINGS = charArrayOf('.', '?', '!', '\u3002', '\uFF1F', '\uFF01', '\u2026', ':', ';',
        '\uFF1A', '\uFF1B')

    private val DANGLING_EN = words(
        "a about actually against almost although among an and any anyway are at automatically basically be " +
            "because been being between but by can certainly cleanly clearly completely could definitely did " +
            "directly do does during easily especially every exactly for from fully generally get got had has " +
            "have her his however if in into is its keep let literally make may might mostly must my nearly need " +
            "nor obviously of on onto or our particularly partly probably properly put quickly rarely really " +
            "shall should simply since some store surely than the their though through to toward towards truly " +
            "try unless until use usually want was were whether which while will with without would")

    private val DANGLING_ES = words(
        "a al algo algun alguna algunas algunos ante aunque bajo bien cada casi claro como con contra cual " +
            "cuales cuando cuanto da dan damos de debe deben deber debo debemos decir decimos del desde dice " +
            "dicen digo dio dieron donde doy durante e el ella ellas ellos en entre era eran eres es esa esas " +
            "ese eso esos esta estaba estaban estamos estan estas este esto estos estoy estuvo estuvieron fue " +
            "fueron fui fuimos ha habia habian haber habra hace hacen hacemos hacer haciendo hacia hago haga " +
            "han hasta hay he hemos hizo hicieron hubo iba iban ir la las le les lo los mas me menos mi mientras " +
            "mis mucho muy nada ni no nos nosotros nuestra nuestro o os otra otras otro otros para pero poco " +
            "podemos poder podia podian pone ponen pongo ponemos pueda puedan puede pueden puedo pues puso " +
            "pusieron que queda quedan quedo queremos querer quiere quieren quiero quien quienes sale salen salgo " +
            "se sabe saben saber sepas segun ser sera seran seria serian si siento sientes siente sienten sin " +
            "sino sobre solamente solo son su sus tal tambien tan tampoco tanto te tenemos tener tengo tenia " +
            "tenian tiene tienen todavia todo todos toma toman tomo tras tu tus un una unas uno unos va vamos " +
            "van varios ve ven vemos vengo veo ver viene vienen vio vieron voy y ya yo " +
            "parece parecen piensa piensan pienso entiendo entiende entienden conozco conoce conocen recuerdo " +
            "recuerda recuerdan espero espera esperan necesito necesita necesitan llega llegan lleva llevan " +
            "llevo pasa pasan")

    private val CONTINUES_ES = words("que porque y o ni sino donde sin para aunque mientras incluso con")

    private val OPENERS_EN = words(
        "actually again alright also and anyway but finally first he here hey hi how however i if in it just " +
            "lastly let's maybe meanwhile next no now oh ok okay or otherwise so somehow still suddenly then " +
            "there therefore these they this those thus today tomorrow wait we well what when where whether " +
            "which why yeah yes yesterday yet you")

    private val OPENERS_ES = words(
        "ahora ademas ayer bueno claro entonces finalmente gracias hoy luego manana mira nosotros nosotras " +
            "nunca pero primero pues quizas siempre tambien tampoco usted ustedes vale vamos yo")

    private val PROPER_EN = words(
        "amazon android anthropic apple april arabic august british chinese cloudflare css december dutch elixir " +
            "english february figma french friday german github gitlab greek haskell hebrew hex hindi html india " +
            "iphone italian italy january japanese java javascript july june korean kotlin latin linux london " +
            "macos march may microsoft monday november october openai paris php polish portuguese python ruby " +
            "russian rust saturday scala september slack spanish sql sunday swedish swift thai thursday tokyo " +
            "tuesday turkish typescript vercel vietnamese vue wednesday")

    // Single-word proper nouns only: `words()` splits on whitespace, so multi-word names like
    // "El Salvador" or "Semana Santa" would poison common words ("el", "semana").
    private val PROPER_ES = words(
        "madrid barcelona valencia sevilla malaga bilbao zaragoza murcia espana mexico argentina colombia " +
            "peru chile bolivia ecuador uruguay paraguay venezuela cuba guatemala honduras panama nicaragua " +
            "salvador dominicana brasil portugal francia alemania italia europa asia africa america navidad " +
            "whatsapp google apple microsoft amazon openai github gitlab iphone android windows linux macos ipad " +
            "docker kubernetes typescript javascript python kotlin rust swift figma slack discord notion chatgpt " +
            "claude gemini youtube instagram telegram tiktok spotify netflix chrome gmail outlook vercel cloudflare " +
            "firebase supabase react gradle xcode ios hex " +
            "juan juana maria carlos ana luis luisa laura pablo marta diego javier carmen pedro sofia " +
            "miguel lucia andres raul fernando cristina elena alberto beatriz alvaro sergio patricia roberto " +
            "isabel francisco antonio manuel jose")
}
