package ly.anoma.hex.typing

/** Words the words around them decide rather than the taps (iOS `AutocorrectEngine.contextChoice`,
 * #2144), scored with the model's word pairs. English: the same letters with and without an
 * apostrophe ("id" or "I'd", "its" or "it's") and words that sound alike ("your", "there", "then");
 * "were" and "we're" aren't here, the pairs can't tell them apart. French and Italian: the same
 * letters with and without an accent, both words ("a" or "à", "ou" or "où", Italian "e" or "è"),
 * which iOS leaves to its dictionary. Portuguese: the same, "e" or "é", "esta" or "está", and a verb
 * beside the noun or adjective its accent makes ("ele duvida" or "uma dúvida", "isso magoa" or "mágoa");
 * the model keeps those verbs although the accented word is far commoner (build-layout-model.py's
 * PT_CONTEXT_WORDS, which lists these same words). */
internal object ContextWords {
    private val groups = mapOf(
        "en" to listOf(
            listOf("id", "I'd"), listOf("ill", "I'll"), listOf("hell", "he'll"), listOf("shell", "she'll"),
            listOf("wed", "we'd"), listOf("lets", "let's"), listOf("well", "we'll"),
            listOf("its", "it's"), listOf("your", "you're"), listOf("there", "their", "they're"), listOf("then", "than"),
        ),
        "fr" to listOf(listOf("a", "à"), listOf("ou", "où"), listOf("la", "là"), listOf("ca", "ça"), listOf("du", "dû"),
            listOf("sur", "sûr")),
        "it" to listOf(listOf("e", "è"), listOf("la", "là"), listOf("li", "lì"), listOf("da", "dà"), listOf("ne", "né"),
            listOf("se", "sé")),
        "pt" to listOf(listOf("e", "é"), listOf("esta", "está"), listOf("estas", "estás"), listOf("nos", "nós"),
            listOf("a", "à"), listOf("as", "às"), listOf("la", "lá"), listOf("da", "dá"), listOf("de", "dê"), listOf("va", "vá"),
            listOf("ai", "aí"), listOf("pais", "país"), listOf("por", "pôr"), listOf("pode", "pôde"), listOf("tem", "têm"),
            listOf("vem", "vêm"), listOf("mas", "más"), listOf("que", "quê"), listOf("sabia", "sábia"),
            listOf("secretaria", "secretária"),
            listOf("duvida", "dúvida"), listOf("duvidas", "dúvidas"), listOf("ira", "irá"), listOf("publica", "pública"),
            listOf("publico", "público"), listOf("pratica", "prática"), listOf("praticas", "práticas"),
            listOf("pratico", "prático"), listOf("critica", "crítica"), listOf("criticas", "críticas"),
            listOf("analise", "análise"), listOf("divida", "dívida"), listOf("calculo", "cálculo"), listOf("media", "média"),
            listOf("formula", "fórmula"), listOf("anuncio", "anúncio"), listOf("noticia", "notícia"),
            listOf("fabrica", "fábrica"), listOf("valida", "válida"), listOf("numero", "número"), listOf("inicio", "início"),
            listOf("estimulo", "estímulo"), listOf("peca", "peça"), listOf("copia", "cópia"), listOf("magoa", "mágoa"),
            listOf("negocio", "negócio")),
        "es" to listOf(
            // Monosyllabic diacritic pairs
            listOf("el", "él"), listOf("tu", "tú"), listOf("mi", "mí"), listOf("si", "sí"),
            listOf("se", "sé"), listOf("te", "té"), listOf("de", "dé"), listOf("mas", "más"), listOf("aun", "aún"),
            // Demonstratives vs estar
            listOf("esta", "está"), listOf("estas", "estás"), listOf("este", "esté"), listOf("estos", "estés"),
            // Interrogatives / exclamatives
            listOf("que", "qué"), listOf("como", "cómo"), listOf("cuando", "cuándo"), listOf("donde", "dónde"),
            listOf("quien", "quién"), listOf("quienes", "quiénes"), listOf("cual", "cuál"), listOf("cuales", "cuáles"),
            listOf("cuanto", "cuánto"), listOf("cuanta", "cuánta"), listOf("cuantos", "cuántos"), listOf("cuantas", "cuántas"),
            // High-frequency present vs preterite / noun / adjective pairs
            listOf("hablo", "habló"), listOf("paso", "pasó"), listOf("llego", "llegó"), listOf("llamo", "llamó"),
            listOf("termino", "término", "terminó"), listOf("cambio", "cambió"), listOf("trabajo", "trabajó"),
            listOf("estudio", "estudió"), listOf("dejo", "dejó"), listOf("tomo", "tomó"), listOf("espero", "esperó"),
            listOf("necesito", "necesitó"), listOf("pienso", "pensó"), listOf("empiezo", "empezó"),
            listOf("pregunto", "preguntó"), listOf("contesto", "contestó"), listOf("miro", "miró"),
            listOf("pago", "pagó"), listOf("mando", "mandó"), listOf("envío", "envió"), listOf("bajo", "bajó"),
            listOf("ayudo", "ayudó"), listOf("gusto", "gustó"), listOf("quedo", "quedó"), listOf("llevo", "llevó"),
            listOf("uso", "usó"), listOf("creo", "creó"), listOf("compro", "compró"), listOf("busco", "buscó"),
            listOf("falto", "faltó"), listOf("olvido", "olvidó"), listOf("gano", "ganó"), listOf("toco", "tocó"),
            listOf("saco", "sacó"), listOf("entro", "entró"), listOf("viajo", "viajó"), listOf("escucho", "escuchó"),
            listOf("funciono", "funcionó"), listOf("amo", "amó"), listOf("salto", "saltó"),
            listOf("acabo", "acabó"), listOf("paro", "paró"), listOf("cerro", "cerró"), listOf("canso", "cansó"),
            listOf("apago", "apagó"), listOf("cargo", "cargó"), listOf("guardo", "guardó"), listOf("quito", "quitó"),
            listOf("echo", "echó"), listOf("tiro", "tiró"), listOf("corto", "cortó"), listOf("monto", "montó"),
            listOf("ceno", "cenó"), listOf("desayuno", "desayunó"), listOf("cocino", "cocinó"), listOf("limpio", "limpió"),
            listOf("canto", "cantó"), listOf("bailo", "bailó"), listOf("lloro", "lloró"), listOf("grito", "gritó"),
            listOf("aviso", "avisó"), listOf("reviso", "revisó"), listOf("regreso", "regresó"), listOf("saludo", "saludó"),
            listOf("acepto", "aceptó"), listOf("intento", "intentó"), listOf("invito", "invitó"), listOf("visito", "visitó"),
            listOf("comento", "comentó"), listOf("presento", "presentó"), listOf("levanto", "levantó"), listOf("siento", "sentó"),
            listOf("explico", "explicó"), listOf("confirmo", "confirmó"), listOf("informo", "informó"), listOf("firmo", "firmó"),
            listOf("arreglo", "arregló"), listOf("bloqueo", "bloqueó"), listOf("fallo", "falló"), listOf("callo", "calló"),
            listOf("aprovecho", "aprovechó"), listOf("logro", "logró"), listOf("duro", "duró"), listOf("mejoro", "mejoró"),
            listOf("gasto", "gastó"), listOf("trato", "trató"), listOf("cuido", "cuidó"), listOf("dudo", "dudó"),
            listOf("noto", "notó"), listOf("asusto", "asustó"), listOf("quejo", "quejó"), listOf("enojo", "enojó"),
            listOf("quemo", "quemó"), listOf("mojo", "mojó"), listOf("lleno", "llenó"), listOf("robo", "robó"),
            listOf("equivoco", "equivocó"), listOf("entero", "enteró"), listOf("retraso", "retrasó"), listOf("escapo", "escapó"),
            listOf("sabia", "sabía"), listOf("hacia", "hacía"), listOf("rio", "río"),
            listOf("papa", "papá"), listOf("mama", "mamá"), listOf("bebe", "bebé"), listOf("ingles", "inglés"),
            listOf("tomas", "tomás"),
            listOf("publico", "público", "publicó"), listOf("numero", "número"), listOf("practica", "práctica"),
            listOf("practico", "práctico"), listOf("ultimo", "último"), listOf("critica", "crítica"),
            listOf("calculo", "cálculo"), listOf("titulo", "título"), listOf("articulo", "artículo"),
            listOf("capitulo", "capítulo"), listOf("fabrica", "fábrica"), listOf("anuncio", "anunció"),
            listOf("modulo", "módulo"), listOf("valido", "válido"), listOf("deposito", "depósito"),
            listOf("transito", "tránsito"), listOf("habito", "hábito"), listOf("limite", "límite"),
            listOf("medico", "médico"), listOf("perdida", "pérdida"), listOf("sabana", "sábana"),
            listOf("sueno", "sueño"), listOf("campana", "campaña"),
            // Homophones the pairs can tell apart; accents of the same letters are also found by
            // RetroactiveRepair's accent candidates.
            listOf("hola", "ola"), listOf("vaya", "valla", "baya"), listOf("haya", "halla"),
            listOf("echo", "echó", "hecho"), listOf("tubo", "tuvo"), listOf("baca", "vaca"),
            listOf("grabar", "gravar"), listOf("raya", "ralla"), listOf("callo", "calló", "cayo", "cayó"),
            listOf("porque", "porqué"), listOf("adonde", "adónde"),
            // First person present vs preterite / noun: context decides, not SpanishFixes.
            listOf("construyo", "construyó"), listOf("incluyo", "incluyó"),
            listOf("autentico", "auténtico"), listOf("autentica", "auténtica"),
            listOf("debito", "débito"), listOf("credito", "crédito"), listOf("creditos", "créditos"),
            listOf("merito", "mérito"), listOf("triangulo", "triángulo"), listOf("angulo", "ángulo"),
            listOf("angulos", "ángulos"), listOf("frio", "frío"), listOf("animo", "ánimo"),
            listOf("tenia", "tenía"), listOf("tenias", "tenías"), listOf("venia", "venía"),
            listOf("musculo", "músculo"), listOf("vehiculo", "vehículo"),
            listOf("cronometro", "cronómetro"), listOf("kilometro", "kilómetro"),
            listOf("ordeno", "ordenó"), listOf("trafico", "tráfico"),
            listOf("soluciono", "solucionó"), listOf("actualizo", "actualizó"),
            listOf("solucioné", "solucione"), listOf("actualicé", "actualice"),
            listOf("programé", "programe"), listOf("aparqué", "aparque"),
            listOf("ordenes", "órdenes")),
    )
    private val groupOf = groups.mapValues { (_, list) -> list.flatMap { group -> group.map { it.lowercase() to group } }.toMap() }
    // The pairs barely spell contractions (the books split "I'd" into "I" and "'d"), so a
    // contraction is scored as the words it stands for.
    private val expansions = mapOf(
        "i'd" to listOf(listOf("i", "would"), listOf("i", "had")), "i'll" to listOf(listOf("i", "will")),
        "he'll" to listOf(listOf("he", "will")), "she'll" to listOf(listOf("she", "will")),
        "we'd" to listOf(listOf("we", "would"), listOf("we", "had")), "let's" to listOf(listOf("let", "us")),
        "we'll" to listOf(listOf("we", "will")), "it's" to listOf(listOf("it", "is"), listOf("it", "has")),
        "you're" to listOf(listOf("you", "are")), "they're" to listOf(listOf("they", "are")),
    )
    // Nats the better word must win by, with the word before only and once the next word is known
    // too; changing only an apostrophe needs less than changing letters.
    private const val PREVIOUS_MARGIN = 3.0
    private const val NEXT_MARGIN = 1.5
    private const val LETTER_PREVIOUS_MARGIN = 6.0
    private const val LETTER_NEXT_MARGIN = 3.0
    private const val UNKNOWN = 15.0
    // Sentences start with "I'd" and "It's" far more often than the word list alone says.
    private const val SENTENCE_START = 3.0
    // "will", "would", "had" and "us" are followed by thousands of words in the pairs: a next word
    // that never follows one is evidence against the contraction ("till hell freezes").
    private const val MISSING_FOLLOWER = 5.0
    private val richFollowers = setOf("will", "would", "had", "us")
    // Spanish grammatical cues for 1st-person present (-o) vs 3rd-person preterite (-ó) and sabía/hacía:
    // compact bigram tables miss many valid Spanish verb+adverb pairs ("ayer llego", "ella llamo", "se termino").
    private const val ES_CUE_BONUS = 3.8
    private val esPastOrThirdCues = setOf(
        "ayer", "anteayer", "anoche", "él", "ella", "usted", "alguien", "nadie", "quién", "quien", "se",
    )
    private val esFirstPersonOrPresentCues = setOf("yo", "ahora", "siempre", "todavía", "todavia")
    private val esNounDeterminers = setOf(
        "el", "un", "este", "ese", "aquel", "mi", "tu", "su", "otro", "buen", "mal", "primer",
        "último", "ultimo", "cada", "algún", "algun", "ningún", "ningun",
    )
    private val esPluralDeterminers = setOf(
        "los", "las", "unos", "unas", "estos", "estas", "esos", "esas", "aquellos", "aquellas",
        "otros", "otras", "muchos", "muchas", "pocos", "pocas", "algunos", "algunas", "ningunos",
        "ningunas", "mis", "tus", "sus",
    )
    // Feminine and number-neutral determiners for the unaccented nouns and "las órdenes"; a
    // masculine plural keeps the verb reading ("los ordenes" is "tú ordenes", "los tenias" is "tú tenías").
    private val esFeminineDeterminers = setOf(
        "la", "una", "esta", "esa", "aquella", "otra", "alguna", "ninguna", "las", "unas", "estas",
        "esas", "aquellas", "otras", "muchas", "pocas", "algunas", "ningunas", "mis", "tus", "sus",
    )
    private val esPluralAccented = setOf("ordenes")
    private val esAlwaysAccented = setOf("frio")
    private val esMasculinePluralDeterminers = setOf(
        "los", "unos", "estos", "esos", "aquellos", "otros", "muchos", "pocos", "algunos", "ningunos",
    )
    private val esVerbOnlyPreteriteCues = setOf("ya")
    // Words in -o/-ó pairs that are also common masculine nouns ("el paso", "un cambio", "mi trabajo", "el pago").
    private val esNounAmbiguousO = setOf(
        "paso", "cambio", "trabajo", "estudio", "pago", "envío", "envio", "gusto", "uso", "olvido", "salto", "paro", "cerro",
        "canto", "desayuno", "aviso", "regreso", "saludo", "intento", "trato", "gasto", "arreglo", "bloqueo", "fallo",
        "callo", "robo", "retraso", "publico", "termino", "anuncio",
    )
    // Unaccented nouns whose accented twin is the verb ("la tenia" the tapeworm, "la venia" leave).
    private val esUnaccentedNouns = setOf("tenia", "tenias", "venia")
    // First-person presents the model would otherwise read as an accented noun or preterite
    // ("yo construyo" -> "construyó", "yo autentico" -> "auténtico").
    private val esPresentKeeps = setOf("construyo", "incluyo", "autentico", "debito", "credito", "merito",
        "triangulo", "angulo", "publico", "calculo", "practico", "animo", "termino", "musculo",
        "vehiculo", "cronometro", "kilometro", "ordeno", "trafico", "soluciono", "actualizo", "numero")
    // "mi amigo tomas" is the name; "tú tomas" is the verb. A name cue resolves the pair.
    private val esNameCues = setOf("mi", "amigo", "amiga", "se", "llama", "llamaba", "don", "doña",
        "san", "santo", "santa", "hermano", "hermana", "hijo", "hija", "primo", "prima",
        "tío", "tía", "profesor", "profesora", "doctor", "doctora", "presidente", "presidenta")
    private val esImperfectVerbCues = setOf("yo", "no", "él", "ella", "usted", "ya", "se", "me", "te", "le", "nos", "qué", "que", "nadie", "alguien", "nunca", "siempre", "todavía", "todavia", "tampoco")
    private val esHaciaPrepositionNext = setOf(
        "el", "la", "los", "las", "un", "una", "arriba", "abajo", "delante", "atrás", "atras", "aquí", "aqui", "allí", "alli", "allá", "alla", "mí", "mi", "ti",
    )
    // After a saber form, "qué" is neutral only where a conjunction cannot stand: before a bare
    // interrogative noun ("sé qué hora es") or a true infinitive ("sé qué hacer"). Before finite
    // verbs and clitics the declarative reading wins ("sé que vienes", "sé que es verdad"); with no
    // next word (swipe reranking) there is no adjustment at all — undecidable must not penalise.
    private val esSaberForms = setOf("sé", "se", "sabe", "sabes", "sabemos", "saben", "sabía", "supongo")
    private val esQueInterrogativeNext = setOf("hora", "día", "dia")
    private val esNonInfinitiveLike = setOf(
        "mar", "par", "bar", "lugar", "hogar", "solar", "militar", "popular", "regular", "similar",
        "familiar", "celular", "particular", "escolar", "mujer", "taller", "placer", "ayer",
        "cualquier", "primer", "tercer", "super", "lider", "líder", "martir", "mártir", "elixir", "porvenir",
    )
    private fun esInfinitiveLike(word: String): Boolean =
        word.length >= 4 && word !in esNonInfinitiveLike &&
            (word.endsWith("ar") || word.endsWith("er") || word.endsWith("ir"))
    private fun fold(s: String): String {
        for (i in 0 until s.length) {
            if (s[i].code >= 128) {
                return java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).filter { it !in '\u0300'..'\u036f' }
            }
        }
        return s
    }

    /** Whether [language] has words its context decides. */
    fun decides(language: String) = language in groups

    /** Whether [word] belongs to any disambiguation group in [language]. */
    fun hasGroup(language: String, word: String): Boolean = groupOf[language]?.containsKey(word.lowercase()) == true

    /** Returns the context-group siblings for [word] in [language] (e.g. `esta` -> `["está"]`, `termino` -> `["término", "terminó"]`). */
    fun siblings(language: String, word: String): List<String> {
        val group = groupOf[language]?.get(word.lowercase(java.util.Locale.ROOT)) ?: return emptyList()
        val lower = word.lowercase(java.util.Locale.ROOT)
        return group.filter { !it.equals(lower, ignoreCase = true) }
    }
    // Portuguese verbs whose accent makes a noun or adjective ("pratica" or "prática"), and the words
    // before that say a verb follows: a subject pronoun, an unstressed object pronoun, "não" and a few
    // adverbs ("ela pratica", "isso me magoa", "não duvida"). The pairs come from the news, where the
    // noun is far commoner and these words rarely precede either, so they alone turned 95 of 124 such
    // verbs in Tatoeba sentences outside the held-out set into the noun. Left out: "ira"/"irá" and
    // "peca"/"peça", whose plain form isn't the verb, and "que", "o", "a" and "nos", which as often
    // come before a noun.
    private val ptVerbs = setOf("duvida", "duvidas", "pratica", "praticas", "pratico", "critica", "criticas", "analise",
        "divida", "calculo", "media", "formula", "anuncio", "noticia", "fabrica", "valida", "numero", "inicio", "estimulo",
        "copia", "magoa", "negocio", "publica", "publico", "sabia")
    private val ptVerbCues = setOf("eu", "tu", "ele", "ela", "você", "voce", "vc", "nós", "eles", "elas", "vocês", "voces",
        "vcs", "gente", "me", "te", "se", "lhe", "lhes", "vos", "não", "nao", "nunca", "jamais", "sempre", "ainda",
        "também", "tambem", "já")

    /** Whether [word], a Portuguese verb its accent would make a noun, stays a verb because the word
     * before it, [previous], says a verb follows ("ela pratica", not "ela prática"). */
    fun keepsVerb(language: String, word: String, previous: String?) = language == "pt" && previous != null &&
        word.lowercase(java.util.Locale.ROOT) in ptVerbs && previous.lowercase(java.util.Locale.ROOT) in ptVerbCues

    /** Whether [typed], a word typed with an accent held for it, stays as typed whatever follows it:
     * in Portuguese, where "é" and "à" are among the commonest words, a held accent is the typist's
     * choice. French and Italian still let the next word revise one ("il à faim" -> "il a faim"). */
    fun keepsTypedAccent(language: String, typed: String) = (language == "pt" || language == "es") && fold(typed) != typed

    private fun baseCost(model: TypingModel, word: String, previous: String?, next: String?, startsSentence: Boolean): Double {
        val expanded = if (model.language == "en") expansions[word.lowercase()] else null
        var best = Double.POSITIVE_INFINITY
        for (words in expanded ?: listOf(listOf(word.lowercase()))) {
            var cost = model.cost(words[0], previous) ?: UNKNOWN
            for (k in 1 until words.size) cost += model.cost(words[k], words[k - 1]) ?: UNKNOWN
            if (next != null) {
                val last = words.last()
                cost += model.cost(next, last) ?: UNKNOWN
                if (last in richFollowers && !model.hasPair(last, next)) cost += MISSING_FOLLOWER
            }
            best = minOf(best, cost)
        }
        return if (expanded != null && startsSentence) best - SENTENCE_START else best
    }

    internal fun spanishPrior(word: String, previous: String?, next: String? = null): Double =
        spanishGrammarAdjustment(word.lowercase(), previous, next)

    /** Grammatical prior (in nats; negative = more likely) for Spanish present (-o) vs preterite (-ó)
     * and imperfect verb forms (`sabía`/`hacía`) based on unambiguous subject/temporal/determiner cues. */
    private fun spanishGrammarAdjustment(lower: String, previous: String?, next: String?): Double {
        if (previous == null) return 0.0
        val prev = previous.lowercase()
        if (prev in esSaberForms && (lower == "qué" || lower == "que")) {
            val nextLower = next?.lowercase() ?: return 0.0
            val interrogative = nextLower in esQueInterrogativeNext || esInfinitiveLike(nextLower)
            return if (interrogative) 0.0 else if (lower == "qué") ES_CUE_BONUS else -ES_CUE_BONUS
        }
        // "sabía" / "hacía" after subject/negation/clitic cues ("no sabia" -> "no sabía", "yo hacia" -> "yo hacía")
        if ((lower == "sabía" || lower == "hacía") && prev in esImperfectVerbCues) return -ES_CUE_BONUS
        if (lower == "hacia" && next != null && next.lowercase() in esHaciaPrepositionNext) return -ES_CUE_BONUS
        val group = groupOf["es"]?.get(lower) ?: return 0.0
        val hasPreterite = group.any { it.endsWith('ó') }
        val hasPresent = group.any { it.endsWith('o') }
        if (!hasPreterite || !hasPresent) return 0.0
        val isPreterite = lower.endsWith('ó')
        val isPresent = lower.endsWith('o')
        val isNoun = lower in esNounAmbiguousO
        return when {
            // Determiner + noun ("el paso", "un cambio", "mi trabajo") must stay unaccented noun, never preterite -ó.
            isPresent && isNoun && prev in esNounDeterminers -> -ES_CUE_BONUS
            isPreterite && (fold(lower) in esNounAmbiguousO) && prev in esNounDeterminers -> ES_CUE_BONUS
            // 1st-person / present cues ("yo paso", "ahora llego", "siempre trabajo") prefer -o.
            isPresent && prev in esFirstPersonOrPresentCues -> -ES_CUE_BONUS
            isPreterite && prev in esFirstPersonOrPresentCues -> ES_CUE_BONUS
            // 3rd-person / past cues ("ayer paso", "anoche llamo", "él llego", "se termino", "nadie contesto") prefer -ó.
            isPreterite && prev in esPastOrThirdCues -> -ES_CUE_BONUS
            isPresent && prev in esPastOrThirdCues -> ES_CUE_BONUS
            // "ya" + non-noun verb ("ya termino", "ya empezo", "ya llego") prefers completed past -ó.
            isPreterite && prev in esVerbOnlyPreteriteCues && next == null && fold(lower) !in esNounAmbiguousO -> -2.0
            else -> 0.0
        }
    }

    /** The word of `word`'s group the words around it make clearly likelier, cased as `word`, or
     * null to keep it. `previous` and `next` are lowercase, null when unknown. */
    @JvmOverloads
    fun choice(
        model: TypingModel,
        word: String,
        previous: String?,
        next: String?,
        startsSentence: Boolean,
        neural: NeuralLanguageModel? = null,
        sentenceContext: List<String> = emptyList(),
        personal: PersonalLanguageModel? = null,
        beforePrevious: String? = null,
    ): String? {
        val lower = word.lowercase()
        val group = groupOf[model.language]?.get(lower) ?: return null
        // Without either neighbouring word there is no evidence to change a valid spelling; keep
        // the word as typed ("construyo", "tenia", "termino"). "frio" has no unaccented spelling.
        if (model.language == "es" && previous == null && next == null && lower !in esAlwaysAccented) return word
        val prev = previous?.lowercase()
        if (model.language == "es" && prev != null) {
            // "mi amigo tomas" is the name; "tú tomas" is the verb.
            if (lower == "tomas" && prev in esNameCues) return "tomás"
            // A correctly typed first-person present stays when the cue says present ("yo construyo",
            // "yo autentico"); the model would otherwise prefer the accented preterite/noun.
            if (lower in esPresentKeeps && prev in esFirstPersonOrPresentCues) return word
            // A determiner and an unaccented noun stay ("la tenia", "las tenias", "la venia").
            if (lower in esUnaccentedNouns && prev in esFeminineDeterminers) return word
            // "orden" is feminine: "las ordenes" is the noun, "los ordenes" the verb (tú ordenes).
            if (prev in esMasculinePluralDeterminers && lower == "ordenes") return word
            // A feminine plural determiner and a plural noun take the accented noun ("las ordenes" -> "las órdenes").
            if (prev in esFeminineDeterminers && lower in esPluralAccented) {
                group.firstOrNull { it.lowercase() != lower && fold(it.lowercase()) == lower && it != fold(it) }
                    ?.let { return it }
            }
        }
        val useNeural = neural != null && neural.language == model.language && next == null
        val neuralScores = if (useNeural) {
            val lps = neural!!.scoreWords(sentenceContext, group.map { it.lowercase() })
            group.indices.associate { group[it].lowercase() to lps[it] }
        } else null
        fun score(candidate: String): Double {
            val candLower = candidate.lowercase()
            val base = baseCost(model, candidate, previous, next, startsSentence)
            val blended = if (neuralScores != null) {
                NeuralContext.blendedCost(base, neuralScores[candLower] ?: Float.NaN, 0.65)
            } else base
            // Your own habit ([PersonalLanguageModel.personalBonus], capped): a form you keep committing
            // in this context settles a close call — never enough alone to cross the margins below.
            val bonus = personal?.personalBonus(model.language, candLower, previous, beforePrevious) ?: 0.0
            return (if (model.language == "es") blended + spanishGrammarAdjustment(candLower, previous, next) else blended) - bonus
        }
        if (keepsVerb(model.language, lower, previous)) return null
        val own = score(word)
        var best: String? = null
        var bestCost = Double.POSITIVE_INFINITY
        for (other in group) {
            if (other.lowercase() == lower) continue
            val c = score(other)
            if (c < bestCost) { best = other; bestCost = c }
        }
        best ?: return null
        val sameLetters = fold(best.replace("'", "").lowercase()) == fold(lower.replace("'", ""))
        val margin = when {
            sameLetters -> if (next == null) PREVIOUS_MARGIN else NEXT_MARGIN
            else -> if (next == null) LETTER_PREVIOUS_MARGIN else LETTER_NEXT_MARGIN
        }
        if (own - bestCost < margin) return null
        // A capital first letter carries over (a sentence's start), except the mid-sentence I of "I'd", which comes off.
        val midSentenceI = !startsSentence && word.startsWith("I'") && word.drop(2).all { it.isLowerCase() }
        return if (word.first().isUpperCase() && !midSentenceI) best.replaceFirstChar { it.uppercase(java.util.Locale.ROOT) } else best
    }
}
