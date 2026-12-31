package ly.anoma.hex.speech

import java.text.Normalizer
import java.util.Locale

/** Closed-class, ~0%-FP Spanish grammatical/homophone repairs applied to non-Verbatim Spanish dictation:
 * - `he/has/ha/hemos/habéis/han/había.../haya.../haber + echo -> hecho`
 * - Clause-start `haber/aver + si/qué/que/cómo/cuándo/dónde -> a ver` (guarding `va/podría/debe/tiene/puede/vamos/quiero + a + haber`)
 * - `sino + finite verb/clitic -> si no` (guarding `sino que` and determiner + `sino`)
 * - `tu + unambiguous 2nd-person finite verb -> tú`
 * - `prep + mi + end/punct/mismo -> mí`
 * Pure string pass, zero model calls, < 0.05 ms. */
internal object SpanishGrammar {
    private val marks = Regex("\\p{Mn}+")
    private val wordRe = Regex("[\\p{L}]+")

    private val haberAux = setOf(
        "he", "has", "ha", "hemos", "habeis", "han",
        "habia", "habias", "habiamos", "habian",
        "haya", "hayas", "hayamos", "hayais", "hayan",
        "hube", "hubo", "habre", "habras", "habra", "habremos", "habran",
        "habria", "habrias", "habriamos", "habrian", "haber",
    )
    private val modalBeforeHaber = setOf(
        "va", "van", "vamos", "voy", "podria", "podrian", "debe", "deben",
        "tiene", "tienen", "puede", "pueden", "quiero", "quiere", "quieren",
        "suelen", "suele", "parece", "empieza", "deja", "acaba", "vuelve",
    )
    private val aVerFollowers = setOf("si", "que", "como", "cuando", "donde", "cual", "quien", "cuanto")
    private val sinoDeterminers = setOf(
        "el", "un", "su", "mi", "tu", "este", "ese", "aquel", "nuestro", "vuestro", "al", "del",
    )
    private val sinoVerbsAndClitics = setOf(
        "no", "lo", "la", "los", "las", "le", "les", "me", "te", "se", "nos", "os",
        "es", "son", "era", "eran", "fue", "fueron", "esta", "estan", "estaba", "estaban",
        "hay", "habia", "tiene", "tienen", "tengo", "tienes", "tenemos",
        "puede", "pueden", "puedo", "puedes", "podemos", "quiere", "quieren", "quiero", "quieres",
        "llueve", "sale", "salimos", "salgo", "sales", "va", "vas", "vamos", "van", "voy",
        "viene", "vienes", "vienen", "vengo", "hace", "haces", "hago", "hacen", "hacemos",
        "llega", "llegas", "llegamos", "llegan", "da", "das", "damos", "dan", "doy",
        "abre", "funciona", "funciono", "termina", "queda", "pasa", "importa", "cambia",
        "sabes", "sabe", "sabemos", "saben", "crees", "cree", "creo", "ves", "ve", "vemos",
        "voy", "estoy", "estas", "estamos", "eres", "somos", "tienes", "tengo", "dices",
    )
    private val secondPersonVerbs = setOf(
        "sabes", "tienes", "quieres", "puedes", "eres", "haces", "vas", "estas",
        "pareces", "crees", "piensas", "ves", "vienes", "dices", "estabas", "fuiste",
        "llevas", "trabajas", "estudias", "necesitas", "buscas", "encuentras", "usas",
        "utilizas", "debes", "sueles", "conoces", "recuerdas", "entiendes", "prefieres",
        "hablas", "escribes", "escuchas", "miras", "pones", "quitas", "cambias", "abres",
        "cierras", "saliste", "llegaste", "hiciste", "dijiste", "pusiste", "viniste",
        "podias", "querias", "tenias", "sabias", "ibas", "hacías", "hacias", "decías", "decias",
        "eras", "estuviste", "tuviste", "pudiste", "quisiste",
    )
    private val miPreps = setOf("a", "de", "para", "por", "sobre", "entre", "hacia", "hasta", "sin")
    private val mismoForms = setOf("mismo", "misma", "mismos", "mismas")

    private fun fold(s: String): String =
        Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(marks, "")

    private fun matchCase(original: String, target: String): String {
        if (original.isEmpty() || target.isEmpty()) return target
        if (original.length >= 2 && original.all(Char::isUpperCase)) return target.uppercase(Locale.ROOT)
        if (original[0].isUpperCase()) return target[0].uppercaseChar() + target.substring(1)
        return target
    }

    private fun atClauseStart(text: String, start: Int): Boolean {
        for (i in start - 1 downTo 0) {
            val c = text[i]
            if (c.isWhitespace() || c in "«“\"'‘(¿¡") continue
            return c in ".!?;:,—–\n\r"
        }
        return true
    }

    private fun followedByEndOrPunct(text: String, end: Int): Boolean {
        for (i in end until text.length) {
            val c = text[i]
            if (c.isWhitespace()) continue
            return c in ".!?,;:—–)…\"”'’]\n\r"
        }
        return true
    }

    private class Tok(val start: Int, val end: Int, val raw: String) {
        val lower: String = raw.lowercase(Locale.ROOT)
        val fold: String = fold(raw)
    }

    fun apply(text: String): String {
        if (text.isEmpty()) return text
        val toks = wordRe.findAll(text).map { Tok(it.range.first, it.range.last + 1, it.value) }.toList()
        if (toks.isEmpty()) return text
        val out = StringBuilder(text.length + 8)
        var copied = 0
        var i = 0
        while (i < toks.size) {
            val t = toks[i]
            val prev = toks.getOrNull(i - 1)
            val prevPrev = toks.getOrNull(i - 2)
            val next = toks.getOrNull(i + 1)
            val gapPrev = if (prev != null) text.substring(prev.end, t.start) else ""
            val gapNext = if (next != null) text.substring(t.end, next.start) else ""
            val singlePrev = prev != null && gapPrev.all(Char::isWhitespace)
            val singleNext = next != null && gapNext.all(Char::isWhitespace)

            var repl: String? = null
            when (t.lower) {
                "echo", "ehco" -> {
                    if (singlePrev && prev!!.fold in haberAux &&
                        !(singleNext && next!!.lower == "de" && prev.fold !in haberAux)) {
                        repl = matchCase(t.raw, "hecho")
                    }
                }
                "haber", "aver" -> {
                    if (singleNext && next!!.fold in aVerFollowers && atClauseStart(text, t.start)) {
                        // Guard "va a haber que...", "podría haber..."
                        val guarded = singlePrev && (
                            prev!!.fold in modalBeforeHaber ||
                                (prev.fold == "a" && prevPrev != null && prevPrev.fold in modalBeforeHaber)
                            )
                        if (!guarded) repl = matchCase(t.raw, "a ver")
                    }
                }
                "sino" -> {
                    if (singleNext && next!!.lower != "que" && next.lower in sinoVerbsAndClitics) {
                        val isNoun = singlePrev && prev!!.fold in sinoDeterminers
                        if (!isNoun) repl = matchCase(t.raw, "si no")
                    }
                }
                "tu" -> {
                    if (singleNext && next!!.fold in secondPersonVerbs) {
                        repl = matchCase(t.raw, "tú")
                    }
                }
                "mi" -> {
                    if (singlePrev && prev!!.fold in miPreps) {
                        val isMismo = singleNext && next!!.fold in mismoForms
                        if (isMismo || followedByEndOrPunct(text, t.end)) {
                            repl = matchCase(t.raw, "mí")
                        }
                    }
                }
            }
            if (repl != null) {
                out.append(text, copied, t.start).append(repl)
                copied = t.end
            }
            i++
        }
        return if (copied == 0) text else out.append(text, copied, text.length).toString()
    }
}
