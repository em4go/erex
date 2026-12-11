package ly.anoma.hex.typing

import java.util.Locale

/** Deterministic grammatical and orthographic rules for Spanish:
 * - Left-context current-word fixes (`fixCurrent`) such as indirect interrogatives, `yo sé`, `me dé`,
 *   `he hecho`, `el porqué`, `para mí.`
 * - Next-word retroactive fixes (`revisePrevious`) such as `no sé qué hacer`, `dime cómo`, `haber` → `a ver`,
 *   `tú`/`él`/`mí`/`aún`/`té`/`sí`, and Spanish euphony (`y` → `e`, `o` → `u`). */
internal object SpanishGrammar {
    private val SE_FIRST_CUES = setOf("yo", "lo")
    private val DE_DATIVE_CLITICS = setOf("me", "te", "le", "nos", "les")
    private val PORQUE_DETERMINERS = setOf("el", "un", "su", "mi")
    private val HECHO_CUES = setOf(
        "he", "has", "ha", "hemos", "habéis", "habeis", "han", "había", "habia", "habían", "habian", "haber", "bien", "mal",
    )
    private val HAY_CUES = setOf("no", "ya", "donde", "dónde", "cuanto", "cuánto", "cuantos", "cuántos", "cuantas", "cuántas")
    private val TE_DRINK_LEFT = setOf("un", "el", "este", "ese", "mi", "tomar", "beber")

    private val INDIRECT_SINGLE_TRIGGERS = setOf(
        "dime", "decime", "dinos", "cuéntame", "cuentame", "pregúntale", "preguntale",
        "preguntó", "pregunto", "pregunté", "explícame", "explicame", "explica", "averigua", "averiguar",
    )
    private val INDIRECT_NO_VERBS = setOf("sé", "se", "sabes", "sabe", "sabemos", "saben", "entiendo", "entiende", "recuerdo")
    private val INDIRECT_POR_QUE_TRIGGERS = setOf(
        "sé", "se", "dime", "decime", "cuéntame", "cuentame", "pregúntale", "preguntale",
        "preguntó", "pregunto", "pregunté", "explícame", "explicame", "explica",
        "averigua", "averiguar", "entiendo", "entiende", "entender", "comprendo", "comprende",
        "recuerdo", "saber", "ver", "idea",
    )
    private val INDIRECT_ACCENT_MAP = mapOf(
        "donde" to "dónde",
        "adonde" to "adónde",
        "cuando" to "cuándo",
        "quien" to "quién",
        "quienes" to "quiénes",
        "cual" to "cuál",
        "cuales" to "cuáles",
        "cuanto" to "cuánto",
        "cuanta" to "cuánta",
        "cuantos" to "cuántos",
        "cuantas" to "cuántas",
    )

    private val MI_PREPOSITIONS = setOf("para", "por", "a", "sin", "contra", "hacia")
    private val EL_PREPOSITIONS = setOf("para", "por", "a", "con", "sin", "contra", "hacia", "de")
    private val TU_PRECEDERS = setOf("y", "o", "como", "que", "ni", "sino")
    private val SI_BELIEF_TRIGGERS = setOf("claro", "creo", "dijo", "digo", "supongo", "seguro", "parece", "supuesto")

    private val SE_LEFT_CUES = setOf("no", "ya", "ni")
    private val SE_VERB_FOLLOWERS = setOf(
        "si", "sí", "qué", "que", "dónde", "donde", "cuándo", "cuando", "cómo", "como",
        "quién", "quien", "quiénes", "quienes", "cuál", "cual", "cuáles", "cuales",
        "cuánto", "cuanto", "cuánta", "cuanta", "cuántos", "cuantos", "cuántas", "cuantas",
        "adónde", "adonde", "nada", "por", "esto", "eso", "todo", "bien", "mal", "tampoco",
        "ayer", "hoy", "ahora", "mañana", "manana",
    )
    // A preposition cannot be followed by a conjugated "está": "en esta bien" is not Spanish, "está bien" is.
    private val ES_PREPOSITIONS = setOf(
        "a", "de", "en", "por", "para", "con", "sin", "sobre", "entre", "hacia", "desde", "hasta", "tras", "ante",
    )
    private val ESTA_ADVERB_NEXT = setOf(
        "bien", "mal", "ahí", "ahi", "aquí", "aqui", "ya", "ahora", "todavía", "todavia", "siempre", "nunca",
        "también", "tambien", "muy", "más", "mas", "hoy", "mañana", "manana", "tarde", "temprano", "pronto",
        "cerca", "lejos", "mejor", "peor",
    )
    // Common present-subjunctive next words: after them a sentence-initial interrogative is a temporal/
    // relative conjunction instead ("Cuando llegue el momento", "Como quieras", "Donde tengas...").
    private val SUBJUNCTIVE_NEXT = setOf(
        "tenga", "tengas", "tengáis", "tengan", "llegue", "llegues", "lleguéis", "lleguen",
        "pueda", "puedas", "podáis", "puedan", "sea", "seas", "seáis", "sean", "esté", "estés", "estéis", "estén",
        "este", "estes", "vaya", "vayas", "vayáis", "vayan", "venga", "vengas", "vengáis", "vengan",
        "haga", "hagas", "hagáis", "hagan", "quiera", "quieras", "quieran", "necesite", "necesites",
        "diga", "digas", "digan", "vea", "veas", "vean", "salga", "salgas", "salgan", "termine", "termines",
        "acabe", "acabes", "acaben", "empiece", "empieces", "empiecen", "vuelva", "vuelvas", "vuelvan",
        "pase", "pases", "pasen", "ocurra", "ocurras", "ocurran", "crea", "creas", "sepa", "sepas",
        "entienda", "entiendas", "tenga", "viva", "vivan", "quede", "queden",
    )
    // No pronouns here: "Que te vaya bien" (a wish) also has "te" next, and only the verb after it tells.
    private val DIRECT_QUE_NEXT = setOf(
        "hora", "día", "dia", "tal", "pasa", "pasó", "paso", "ocurre", "ocurrió", "significa",
        "es", "son", "era", "fue", "será", "sera", "hay", "opinas", "piensas", "prefieres",
        "quieres", "tienes", "haces", "dices",
    )
    private val COMO_DIRECT_NEXT = setOf(
        "estás", "está", "están", "estas", "esta", "estan", "estabas", "estaban", "es", "eres", "son",
        "era", "eras", "fue", "fueron", "estoy", "estamos", "sientes", "siente", "llamas", "llama",
    )
    private val CUANDO_DIRECT_NEXT = setOf(
        "llegas", "llega", "vienes", "viene", "empiezas", "empieza", "vuelves", "vuelve", "sales", "sale",
        "terminas", "termina", "vas", "va", "haces", "hace", "quieres", "quiere", "puedes", "puede",
        "sabes", "sabe", "tienes", "tiene", "es", "son", "era", "está", "estás", "están", "esta", "estas",
        "estan", "entra", "entras", "ocurre", "ocurrió", "pasa", "pasó",
    )
    private val CUANTO_DIRECT_NEXT = setOf(
        "cuesta", "cuestan", "vale", "valen", "es", "son", "hace", "queda", "quedan", "falta", "faltan",
        "tarda", "tardas", "quieres", "necesitas", "cuestas",
    )

    private val QUE_INTERROGATIVE_FOLLOWERS = setOf(
        "hora", "día", "dia", "tal", "pasa", "pasó", "paso", "ocurre", "ocurrió", "significa",
        "es", "son", "era", "fue", "será", "sera", "hay", "opinas", "piensas", "prefieres",
        "quieres", "tienes", "haces", "dices", "te", "le", "me", "nos",
    )
    private val NON_INFINITIVES = setOf(
        "mar", "par", "bar", "lugar", "hogar", "solar", "militar", "popular", "regular", "similar",
        "familiar", "celular", "particular", "escolar", "mujer", "taller", "placer", "poder", "deber",
        "ayer", "cualquier", "primer", "tercer", "super", "líder", "lider", "martir", "mártir", "elixir", "porvenir",
    )
    private val COMO_CONJUNCTION_FOLLOWERS = setOf("si", "un", "una", "el", "la", "yo", "tú", "tu")

    private val HABER_AUXILIARIES = setOf(
        "puede", "pueden", "puedo", "puedes", "podemos", "podía", "podia", "podría", "podria",
        "debe", "deben", "debo", "debes", "debemos", "debería", "deberia",
        "va", "van", "vas", "voy", "vamos", "iba", "iban",
        "sin", "por", "para", "de", "al", "tras", "ha", "has", "he", "hemos", "han",
        "puede", "suele", "suelen", "tiene", "tienen", "parece", "cree", "deja", "dejar",
    )
    private val A_VER_STARTERS = setOf("y", "o", "pero", "pues", "bueno", "oye", "vale", "ahora", "entonces")
    private val INTERROGATIVE_ANY = setOf(
        "qué", "que", "cómo", "como", "cuándo", "cuando", "dónde", "donde",
        "quién", "quien", "cuál", "cual", "cuánto", "cuanto",
    )

    private val PARA_MI_NEXT = setOf("es", "era", "fue", "no", "sí", "si", "también", "tambien", "tampoco")
    private val TU_SUBJECT_VERBS = setOf(
        "eres", "estás", "estas", "tienes", "puedes", "quieres", "sabes", "dices", "haces",
        "vas", "vienes", "ves", "me", "te", "le", "nos", "no", "ya", "también", "tambien", "tampoco",
    )
    private val EL_SUBJECT_VERBS = setOf(
        "es", "era", "fue", "está", "esta", "estaba", "tiene", "tenía", "tenia", "dijo", "hizo",
        "puede", "quiere", "sabe", "viene", "me", "te", "le", "se", "nos", "no", "ya", "también", "tambien", "tampoco",
        // Common 3rd-person preterites and presents that are not also nouns ("el llegó" is "él", never "el" + noun).
        "llegó", "vino", "salió", "empezó", "terminó", "pasó", "entró", "volvió", "habló", "llamó", "pensó",
        "respondió", "contestó", "miró", "vio", "oyó", "creyó", "decidió", "siguió", "llega", "sale", "entra",
        "vuelve", "habla", "piensa", "cree", "espera", "mira", "escucha", "responde", "juega", "duerme",
        "trabaja", "estudia", "vive", "come", "bebe", "trae", "sigue", "empieza", "abre", "cierra",
    )
    private val AUN_ADVERB_FOLLOWERS = setOf(
        "no", "así", "asi", "está", "esta", "estoy", "están", "estan", "tengo", "queda", "quedan",
        "falta", "faltan", "sigue", "siguen", "hay", "puedes", "podemos", "más", "mas", "mejor", "peor",
    )
    private val TE_MODIFIERS = setOf("verde", "negro", "rojo", "blanco", "frío", "frio", "caliente", "helado")
    private val SI_REFLEXIVE_PREPS = setOf("a", "en", "por")
    private val SI_REFLEXIVE_NEXT = setOf("mismo", "misma", "mismos", "mismas", "solo", "sola", "solos", "solas")
    private val SI_AFFIRMATIVE_NEXT = setOf(
        "claro", "gracias", "vale", "bueno", "exacto", "totalmente", "efectivamente",
        "ayer", "hoy", "mañana", "manana", "ahora", "también", "tambien", "bien", "mucho", "siempre", "ya",
    )

    private fun isIndirectTrigger(p1: String?, p2: String?): Boolean {
        if (p1 == null) return false
        return p1 in INDIRECT_SINGLE_TRIGGERS ||
            (p1 in INDIRECT_NO_VERBS && p2 == "no") ||
            (p1 == "ver" && p2 == "a") ||
            (p1 == "saber" && p2 == "sin") ||
            (p1 == "idea" && p2 == "ni")
    }

    private fun isSpanishInfinitive(word: String, model: TypingModel): Boolean =
        word.length >= 4 &&
            (word.endsWith("ar") || word.endsWith("er") || word.endsWith("ir")) &&
            word !in NON_INFINITIVES &&
            model.index(word) >= 0

    private fun matchCase(source: String, target: String): String = when {
        source.length >= 2 && source.all { !it.isLetter() || it.isUpperCase() } -> target.uppercase(Locale.ROOT)
        source.firstOrNull()?.isUpperCase() == true && target.drop(1).none { it.isUpperCase() } ->
            target.replaceFirstChar { it.uppercase(Locale.ROOT) }
        else -> target
    }

    /** Returns an unambiguous Spanish grammatical fix for [token] given [before] and the terminating [ending], or null. */
    fun fixCurrent(token: String, before: String, ending: Char, model: TypingModel): String? {
        if (model.language != "es" || token.isEmpty()) return null
        if (token.length >= 2 && token.all { !it.isLetter() || it.isUpperCase() }) return null
        if (ContextWords.keepsTypedAccent("es", token)) return null

        val lower = token.lowercase(Locale.ROOT)
        val clause = before.substringAfterLast('\n')
            .substringAfterLast('.')
            .substringAfterLast('!')
            .substringAfterLast('?')
            .substringAfterLast(';')
            .substringAfterLast(':')
        val (prev2, prev1) = TypingWord.previousTwoWords(clause)

        val fixed: String? = when {
            // "yo sé"/"lo sé" on the space itself; after no/ya/ni only once the clause closes, when
            // "no se." can no longer be the reflexive of a verb still to come ("no sé.", never "no sé").
            lower == "se" && (prev1 in SE_FIRST_CUES ||
                (ending in ".!?;:,)\"”" && prev1 in SE_LEFT_CUES)) -> "sé"
            lower == "de" && prev1 in DE_DATIVE_CLITICS -> "dé"
            lower == "porque" && prev1 in PORQUE_DETERMINERS -> "porqué"
            lower == "echo" && prev1 in HECHO_CUES -> "hecho"
            lower == "ay" && prev1 in HAY_CUES -> "hay"
            // "¿Cómo estás?" closing: at the closing mark the sentence-initial "como" is the question
            // word, so its "estas/esta" is the verb, not the demonstrative.
            lower in setOf("esta", "estas", "estan") && prev1 in setOf("como", "cómo") && prev2 == null &&
                ending in ".!?;:" -> when (lower) {
                "esta" -> "está"; "estas" -> "estás"; else -> "están"
            }
            lower == "te" && (
                prev1 in TE_DRINK_LEFT ||
                    (prev1 in setOf("o", "y") && prev2 in setOf("café", "cafe")) ||
                    (prev1 == "de" && prev2 == "taza")
                ) -> "té"
            // "no sé qué." closed by a mark: a conjunction "que" needs its clause after it, a closing
            // mark here can only close the interrogative fragment.
            lower == "que" && prev1 in setOf("sé", "se", "sabe", "sabes", "sabemos", "saben") &&
                ending in ".!?;:," -> "qué"
            lower == "que" && prev1 == "por" -> {
                val trimmed = clause.trimEnd()
                val beforePor = if (trimmed.lowercase(Locale.ROOT).endsWith("por")) {
                    trimmed.dropLast(3).trimEnd()
                } else ""
                val (bp2, bp1) = TypingWord.previousTwoWords(beforePor)
                if (bp1 in INDIRECT_POR_QUE_TRIGGERS || isIndirectTrigger(bp1, bp2)) "qué" else null
            }
            lower in INDIRECT_ACCENT_MAP && isIndirectTrigger(prev1, prev2) -> INDIRECT_ACCENT_MAP[lower]
            ending in ",.!?;:" -> when {
                lower == "mi" && prev1 in MI_PREPOSITIONS -> "mí"
                lower == "el" && prev1 in EL_PREPOSITIONS -> "él"
                lower == "tu" && prev1 in TU_PRECEDERS -> "tú"
                lower == "si" && prev1 == "que" && prev2 in SI_BELIEF_TRIGGERS -> "sí"
                lower == "aun" && ending in ".?!" -> "aún"
                else -> null
            }
            else -> null
        }
        return fixed?.takeIf { it != lower }?.let { matchCase(token, it) }
    }

    /** True when [word] equals what [fixCurrent] would produce from its unaccented form in [before],
     * preventing bigram/statistical revision from stripping an accent placed by Spanish grammar. */
    fun protects(word: String, before: String, model: TypingModel): Boolean {
        if (model.language != "es" || word.none { it in "áéíóúÁÉÍÓÚ" }) return false
        val folded = buildString(word.length) {
            for (c in word) append(
                when (c) {
                    'á' -> 'a'; 'é' -> 'e'; 'í' -> 'i'; 'ó' -> 'o'; 'ú' -> 'u'
                    'Á' -> 'A'; 'É' -> 'E'; 'Í' -> 'I'; 'Ó' -> 'O'; 'Ú' -> 'U'
                    else -> c
                },
            )
        }
        return fixCurrent(folded, before, ' ', model)?.equals(word, ignoreCase = true) == true
    }

    /** Retroactively fixes [text] once the following word [next] arrives, returning the cased replacement or null. */
    fun revisePrevious(
        text: String,
        prev: String?,
        prev2: String?,
        next: String,
        startsSentence: Boolean,
        model: TypingModel,
    ): String? {
        if (model.language != "es" || text.isEmpty() || next.isEmpty()) return null
        if (text.length >= 2 && text.all { !it.isLetter() || it.isUpperCase() }) return null
        if (ContextWords.keepsTypedAccent("es", text)) return null

        val lower = text.lowercase(Locale.ROOT)
        val nextLower = next.lowercase(Locale.ROOT)
        val p = prev?.lowercase(Locale.ROOT)
        val p2 = prev2?.lowercase(Locale.ROOT)

        val fixed: String? = when {
            // Euphony ("y" -> "e", "o" -> "u") only mid-sentence before lowercase dictionary words.
            lower == "y" && !startsSentence && p != null && next.first().isLowerCase() && model.index(nextLower) >= 0 -> {
                if ((nextLower.startsWith("i") || nextLower.startsWith("í") ||
                        nextLower.startsWith("hi") || nextLower.startsWith("hí")) &&
                    !nextLower.startsWith("hie") && !nextLower.startsWith("hia") &&
                    !nextLower.startsWith("hiu") && !nextLower.startsWith("io")
                ) "e" else null
            }
            lower == "o" && !startsSentence && p != null && next.first().isLowerCase() && model.index(nextLower) >= 0 -> {
                if (nextLower.startsWith("o") || nextLower.startsWith("ó") ||
                    nextLower.startsWith("ho") || nextLower.startsWith("hó")
                ) "u" else null
            }
            // "no se" is "sé" before an interrogative/complement, and before an infinitive ("no sé nadar":
            // a reflexive "se" cannot precede an infinitive either).
            lower == "se" && p in SE_LEFT_CUES &&
                (nextLower in SE_VERB_FOLLOWERS || isSpanishInfinitive(nextLower, model)) -> "sé"
            // Sentence-initial direct questions, accent asked by the next word (the ¿ Lab owns this only
            // at "?"; typed with a plain space it still needs its tilde). Subjunctive next words keep the
            // temporal/relative conjunction reading ("Cuando llegue...", "Como quieras").
            lower in setOf("quien", "quienes", "cual", "cuales") && startsSentence && nextLower !in SUBJUNCTIVE_NEXT -> when (lower) {
                "quien" -> "quién"; "quienes" -> "quiénes"; "cual" -> "cuál"; else -> "cuáles"
            }
            lower in setOf("donde", "adonde") && startsSentence && nextLower !in SUBJUNCTIVE_NEXT ->
                if (lower == "donde") "dónde" else "adónde"
            lower == "que" && startsSentence &&
                (nextLower in DIRECT_QUE_NEXT || isSpanishInfinitive(nextLower, model)) -> "qué"
            lower == "como" && startsSentence && nextLower in COMO_DIRECT_NEXT -> "cómo"
            lower == "cuando" && startsSentence && nextLower in CUANDO_DIRECT_NEXT -> "cuándo"
            lower == "cuanto" && startsSentence && nextLower in CUANTO_DIRECT_NEXT -> "cuánto"
            // A preposition cannot be followed by conjugated "está(s)", and a demonstrative cannot be
            // followed by a gerund: "en esta bien"/"esta lloviendo" can only be "está".
            lower in setOf("esta", "estas") && p in ES_PREPOSITIONS && nextLower in ESTA_ADVERB_NEXT ->
                if (lower == "esta") "está" else "estás"
            lower in setOf("esta", "estas") &&
                ((nextLower.endsWith("ando") || nextLower.endsWith("iendo")) && model.index(nextLower) >= 0) ->
                if (lower == "esta") "está" else "estás"
            lower in setOf("este", "estos") && p == "que" &&
                ((nextLower.endsWith("ando") || nextLower.endsWith("iendo")) && model.index(nextLower) >= 0) ->
                if (lower == "este") "esté" else "estés"
            lower == "que" && isIndirectTrigger(p, p2) &&
                (nextLower in QUE_INTERROGATIVE_FOLLOWERS || isSpanishInfinitive(nextLower, model)) -> "qué"
            lower == "como" && isIndirectTrigger(p, p2) && nextLower !in COMO_CONJUNCTION_FOLLOWERS -> "cómo"
            lower == "haber" && p !in HABER_AUXILIARIES && (
                nextLower == "si" || ((startsSentence || p in A_VER_STARTERS) && nextLower in INTERROGATIVE_ANY)
                ) -> "a ver"
            lower == "mi" && ((p == "a" && nextLower == "me") || (p == "para" && nextLower in PARA_MI_NEXT)) -> "mí"
            lower == "tu" && nextLower in TU_SUBJECT_VERBS -> "tú"
            lower == "el" && nextLower in EL_SUBJECT_VERBS -> "él"
            lower == "aun" && nextLower in AUN_ADVERB_FOLLOWERS -> "aún"
            lower == "te" && nextLower in TE_MODIFIERS -> "té"
            lower == "si" && (
                (p in SI_REFLEXIVE_PREPS && nextLower in SI_REFLEXIVE_NEXT) ||
                    (startsSentence && nextLower in SI_AFFIRMATIVE_NEXT) ||
                    // "dijo que sí ayer": after a belief verb + "que", an adverbial next word is the
                    // affirmative, not the conditional (which takes a finite verb next).
                    (p == "que" && p2 in SI_BELIEF_TRIGGERS && nextLower in SI_AFFIRMATIVE_NEXT)
                ) -> "sí"
            else -> null
        }
        return fixed?.takeIf { it != lower }?.let { matchCase(text, it) }
    }
}
