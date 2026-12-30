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
        "recuerdo", "saber", "sabes", "sabe", "sabemos", "saben", "sabía", "sabia", "ver", "idea",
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
    )
    // Sentence-initial "qué" only before a bare interrogative noun or an infinitive: a conjunction
    // "que" cannot take either ("Qué hora es", "Qué hacer"), while before a finite verb the fronted
    // clause reading survives ("Que tienes razón lo sabe..."). "tal" stays out: "tal vez".
    private val DIRECT_QUE_NEXT = setOf("hora", "día", "dia")
    // Nouns shaped like gerunds, so "que este comando..." (a commando on exercise) is not "esté".
    private val GERUND_SHAPED_NOUNS = setOf("comando", "comandos", "mando", "mandos", "contrabando", "bando")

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
    private val TU_EXTRA_VERBS = setOf(
        "has", "habías", "habias", "habrás", "habras", "harás", "haras", "eras", "fuiste", "serás", "seras",
        "estabas", "estuviste", "estarás", "estaras", "tenías", "tenias", "tendrás", "tendras", "podrías", "podrias",
        "deberías", "deberias", "querías", "querias", "sabías", "sabias", "decías", "decias", "dirás", "diras",
        "hacías", "hacias", "ibas", "irás", "iras", "venías", "venias", "vendrás", "vendras", "veías", "veias",
        "verás", "veras", "diste", "darás", "daras", "pusiste", "pondrás", "pondras", "saliste", "saldrás", "saldras",
        "escribías", "escribias", "y", "o",
    )
    private val EL_SUBJECT_VERBS = setOf(
        "es", "era", "fue", "está", "esta", "estaba", "tiene", "tenía", "tenia", "dijo", "hizo",
        "puede", "quiere", "sabe", "viene", "me", "te", "le", "se", "nos", "no", "ya", "también", "tambien", "tampoco",
        // Common 3rd-person preterites and presents that are not also nouns ("el llegó" is "él", never "el" + noun).
        "llegó", "vino", "salió", "empezó", "terminó", "pasó", "entró", "volvió", "habló", "llamó", "pensó",
        "respondió", "contestó", "miró", "vio", "oyó", "creyó", "decidió", "siguió", "llega", "sale", "entra",
        "vuelve", "habla", "piensa", "cree", "espera", "mira", "escucha", "responde", "juega", "duerme",
        "trabaja", "estudia", "vive", "come", "trae", "sigue", "empieza", "abre", "cierra",
    )
    private val EL_CLITICS = setOf("lo", "la", "los", "las")
    // Adverbs that cannot be governed by the demonstrative article "el" (not "hoy"/"recién": "el recién nacido").
    private val EL_ADVERBS = setOf("siempre", "nunca", "jamás", "jamas", "posiblemente", "probablemente", "seguramente")
    private val EL_EXTRA_VERBS = setOf(
        "va", "ha", "parece", "tendrá", "vendrá", "tendría", "solía", "tiende", "sepa", "esté", "vuelva", "vende",
        "condujo", "había", "habia", "habían", "habian", "hubo", "habrá", "habra", "será", "sera", "estará", "estara",
    )
    // Nouns that legitimately end in -ó after the article: "el dominó", "el buró".
    private val EL_O_NOUNS = setOf("dominó", "buró", "bongó", "rondó", "caló")
    private val ESTA_ADVERBS = setOf(
        "muy", "aquí", "aqui", "allí", "alli", "ahí", "ahi", "bien", "mal", "mejor", "peor", "solo", "sola",
        "tan", "más", "mas", "menos", "casi", "siempre", "nunca", "jamás", "todavía", "todavia",
    )
    private val ESTA_PREPS = setOf("en", "de", "con", "por", "para", "sin", "entre", "sobre", "bajo", "hasta", "desde", "tras", "hacia")
    private val REVISE_DE_CLITICS = setOf("me", "te", "le", "nos", "les")
    private val AUN_ADVERB_FOLLOWERS = setOf(
        "no", "está", "esta", "estoy", "están", "estan", "tengo", "queda", "quedan",
        "falta", "faltan", "sigue", "siguen", "hay", "puedes", "podemos", "más", "mas", "mejor", "peor",
    )
    private val TE_MODIFIERS = setOf("verde", "negro", "rojo", "blanco", "frío", "frio", "caliente", "helado")
    private val SI_REFLEXIVE_PREPS = setOf("a", "en", "por", "de", "para", "sobre", "hacia", "sin", "entre", "tras")
    private val SI_REFLEXIVE_NEXT = setOf("mismo", "misma", "mismos", "mismas", "solo", "sola", "solos", "solas")
    private val SI_AFFIRMATIVE_NEXT = setOf(
        "claro", "gracias", "vale", "bueno", "exacto", "totalmente", "efectivamente", "que",
    )
    // At revision time "vale" is a finite verb ("creo que si vale la pena..."), so the after-belief
    // rule excludes it; adverbs that can open a conditional verb phrase ("si mañana llueve") stay out.
    private val SI_BELIEF_NEXT = SI_AFFIRMATIVE_NEXT - "vale"
    private val ESTA_FORMS = setOf("esta", "estas", "estan")
    private val COMO_FORMS = setOf("como", "cómo")
    private val CONJ_O_Y = setOf("o", "y")
    private val CAFE_FORMS = setOf("café", "cafe")
    private val SABER_QUE_FORMS = setOf("sé", "se", "sabe", "sabes", "sabemos", "saben")
    private val ESTA_SING_PLUR = setOf("esta", "estas")
    private val ESTE_SING_PLUR = setOf("este", "estos")
    private val FIX_CURRENT_TARGETS =
        setOf("se", "de", "porque", "echo", "ay", "esta", "estas", "estan", "te", "que", "mi", "el", "tu", "si", "aun") +
            INDIRECT_ACCENT_MAP.keys
    private val REVISE_PREVIOUS_TARGETS =
        setOf("y", "o", "se", "que", "esta", "estas", "este", "estos", "como", "haber", "mi", "tu", "el", "aun", "te", "si", "de", "pero")

    private fun currentClause(before: String): String {
        for (i in before.lastIndex downTo 0) {
            when (before[i]) {
                '\n', '.', '!', '?', ';', ':' -> return before.substring(i + 1)
            }
        }
        return before
    }

    private fun isIndirectTrigger(p1: String?, p2: String?): Boolean {
        if (p1 == null) return false
        return p1 in INDIRECT_SINGLE_TRIGGERS ||
            (p1 in INDIRECT_NO_VERBS && p2 == "no") ||
            (p1 == "ver" && p2 == "a") ||
            (p1 == "saber" && p2 == "sin") ||
            (p1 == "idea" && p2 == "ni")
    }

    private val INFINITIVE_CLITICS = listOf("me", "te", "se", "lo", "la", "le", "les", "nos", "los", "las")

    private fun infinitiveRoot(word: String, model: TypingModel): Boolean =
        word.length >= 2 && (word.endsWith("ar") || word.endsWith("er") || word.endsWith("ir")) &&
            word !in NON_INFINITIVES && model.index(word) >= 0

    private fun isSpanishInfinitive(word: String, model: TypingModel): Boolean {
        if (word.length >= 4 && infinitiveRoot(word, model)) return true
        if (word.length < 4) return false
        // One or two enclitics ("darle", "decírmelo"): check the base after removing them.
        for (a in INFINITIVE_CLITICS) {
            if (!word.endsWith(a)) continue
            val one = word.dropLast(a.length)
            if (infinitiveRoot(one, model)) return true
            for (b in INFINITIVE_CLITICS) {
                if (one.endsWith(b) && infinitiveRoot(one.dropLast(b.length), model)) return true
            }
        }
        return false
    }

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
        val lower = token.lowercase(Locale.ROOT)
        if (lower !in FIX_CURRENT_TARGETS) return null
        if (ContextWords.keepsTypedAccent("es", token)) return null

        val clause = currentClause(before)
        val (prev2, prev1) = TypingWord.previousTwoWords(clause)

        val fixed: String? = when {
            // "yo sé"/"lo sé" on the space itself; after no/ya/ni only once the clause closes, when
            // "no se." can no longer be the reflexive of a verb still to come ("no sé.", never "no sé").
            lower == "se" && (prev1 in SE_FIRST_CUES ||
                (ending in ".!?" && prev1 in SE_LEFT_CUES)) -> "sé"
            lower == "de" && prev1 in DE_DATIVE_CLITICS -> "dé"
            lower == "porque" && prev1 in PORQUE_DETERMINERS -> "porqué"
            lower == "echo" && prev1 in HECHO_CUES -> "hecho"
            lower == "ay" && prev1 in HAY_CUES -> "hay"
            // "¿Cómo estás?" closing: at the closing mark the sentence-initial "como" is the question
            // word, so its "estas/esta" is the verb, not the demonstrative.
            lower in ESTA_FORMS && prev1 in COMO_FORMS && prev2 == null &&
                ending in ".!?" -> when (lower) {
                "esta" -> "está"; "estas" -> "estás"; else -> "están"
            }
            lower == "te" && (
                prev1 in TE_DRINK_LEFT ||
                    (prev1 in CONJ_O_Y && prev2 in CAFE_FORMS) ||
                    (prev1 == "de" && prev2 == "taza")
                ) -> "té"
            // "no sé qué." closed by a mark: a conjunction "que" needs its clause after it, a closing
            // mark here can only close the interrogative fragment.
            lower == "que" && prev1 in SABER_QUE_FORMS &&
                ending in ".!?" -> "qué"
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
        val lower = text.lowercase(Locale.ROOT)
        if (lower !in REVISE_PREVIOUS_TARGETS) return null
        if (ContextWords.keepsTypedAccent("es", text)) return null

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
            lower == "se" && (p in SE_LEFT_CUES || (p == null && startsSentence)) &&
                (nextLower in SE_VERB_FOLLOWERS || nextLower in setOf("mucho", "poco", "bastante", "demasiado", "mejor", "peor", "verdad", "mentira") ||
                    isSpanishInfinitive(nextLower, model)) -> "sé"
            // Sentence-initial "qué" only where the conjunction reading is ungrammatical: before a
            // bare interrogative noun or an infinitive. Before a finite verb it stays unaccented —
            // "Que tienes razón lo sabe..." and "¿Qué tienes?" cannot be told apart with one word
            // of lookahead, so the ¿ Lab / closing "?" context decides instead.
            lower == "que" && startsSentence &&
                (nextLower in DIRECT_QUE_NEXT || isSpanishInfinitive(nextLower, model)) -> "qué"
            // A demonstrative cannot be followed by a gerund without its auxiliary.
            lower in ESTA_SING_PLUR &&
                (((nextLower.endsWith("ando") || nextLower.endsWith("iendo")) && model.index(nextLower) >= 0) ||
                    nextLower in ESTA_ADVERBS || nextLower in ESTA_PREPS) ->
                if (lower == "esta") "está" else "estás"
            lower in ESTE_SING_PLUR && p == "que" && nextLower !in GERUND_SHAPED_NOUNS &&
                ((nextLower.endsWith("ando") || nextLower.endsWith("iendo")) && model.index(nextLower) >= 0) ->
                if (lower == "este") "esté" else "estés"
            lower == "que" && isIndirectTrigger(p, p2) &&
                (nextLower in QUE_INTERROGATIVE_FOLLOWERS || isSpanishInfinitive(nextLower, model)) -> "qué"
            lower == "como" && isIndirectTrigger(p, p2) && nextLower !in COMO_CONJUNCTION_FOLLOWERS -> "cómo"
            lower == "haber" && p !in HABER_AUXILIARIES && (
                nextLower == "si" || ((startsSentence || p in A_VER_STARTERS) && nextLower in INTERROGATIVE_ANY)
                ) -> "a ver"
            lower == "mi" && ((p == "a" && nextLower == "me") || (p == "para" && nextLower in PARA_MI_NEXT)) -> "mí"
            lower == "tu" && (nextLower in TU_SUBJECT_VERBS || nextLower in TU_EXTRA_VERBS) -> "tú"
            lower == "el" && (nextLower in EL_SUBJECT_VERBS || nextLower in EL_EXTRA_VERBS || nextLower in EL_CLITICS ||
                nextLower in EL_ADVERBS ||
                (nextLower.length >= 4 && nextLower.endsWith('ó') && nextLower !in EL_O_NOUNS)) -> "él"
            lower == "de" && p in REVISE_DE_CLITICS -> "dé"
            lower == "te" && p in TE_DRINK_LEFT -> "té"
            lower == "pero" && p in setOf("el", "al", "del", "de") -> "perro"
            lower == "aun" && nextLower in AUN_ADVERB_FOLLOWERS -> "aún"
            lower == "te" && nextLower in TE_MODIFIERS -> "té"
            lower == "si" && (
                (p in SI_REFLEXIVE_PREPS && nextLower in SI_REFLEXIVE_NEXT) ||
                    (startsSentence && nextLower in SI_AFFIRMATIVE_NEXT) ||
                    // After a belief verb + "que", only the original affirmative starters count
                    // ("dijo que sí claro"): adverbs that can open a conditional verb phrase
                    // ("creo que si mañana llueve") must never accent the "si".
                    (p == "que" && p2 in SI_BELIEF_TRIGGERS && nextLower in SI_BELIEF_NEXT)
                ) -> "sí"
            else -> null
        }
        return fixed?.takeIf { it != lower }?.let { matchCase(text, it) }
    }
}
