package ly.anoma.hex.typing

import java.util.Locale

/**
 * Soft local gender/number agreement bias for Spanish determiners (`el/la/los/las`, `un/una/unos/unas`,
 * `ese/esa/esos/esas`, etc.).
 *
 * Used by [SwipeDecoder] and [SpatialDecoder] when disambiguating close inflectional candidates
 * (`-o / -a / -os / -as`, e.g., `una nueva` vs `una nuevo`, `los buenos` vs `los buenas`) that lack
 * a direct bigram entry in the typing model.
 */
internal object SpanishAgreement {
    enum class Gender { M, F }
    enum class Number { S, P }
    data class Features(val gender: Gender, val number: Number)

    const val MATCH_BONUS = -1.2
    const val MISMATCH_PENALTY = 1.5

    // Note: "esta"/"estas"/"este" are intentionally excluded because unaccented "esta" ("está") and
    // "estas" ("estás") are frequently typed before masculine adjectives ("esta bueno").
    private val DETERMINERS: Map<String, Features> = mapOf(
        "el" to Features(Gender.M, Number.S),
        "un" to Features(Gender.M, Number.S),
        "ese" to Features(Gender.M, Number.S),
        "aquel" to Features(Gender.M, Number.S),
        "otro" to Features(Gender.M, Number.S),
        "mucho" to Features(Gender.M, Number.S),
        "poco" to Features(Gender.M, Number.S),
        "todo" to Features(Gender.M, Number.S),
        "nuestro" to Features(Gender.M, Number.S),
        "vuestro" to Features(Gender.M, Number.S),
        "buen" to Features(Gender.M, Number.S),
        "mal" to Features(Gender.M, Number.S),
        "algún" to Features(Gender.M, Number.S),
        "algun" to Features(Gender.M, Number.S),
        "ningún" to Features(Gender.M, Number.S),
        "ningun" to Features(Gender.M, Number.S),

        "la" to Features(Gender.F, Number.S),
        "una" to Features(Gender.F, Number.S),
        "esa" to Features(Gender.F, Number.S),
        "aquella" to Features(Gender.F, Number.S),
        "otra" to Features(Gender.F, Number.S),
        "mucha" to Features(Gender.F, Number.S),
        "poca" to Features(Gender.F, Number.S),
        "toda" to Features(Gender.F, Number.S),
        "nuestra" to Features(Gender.F, Number.S),
        "vuestra" to Features(Gender.F, Number.S),
        "buena" to Features(Gender.F, Number.S),
        "mala" to Features(Gender.F, Number.S),
        "alguna" to Features(Gender.F, Number.S),
        "ninguna" to Features(Gender.F, Number.S),

        "los" to Features(Gender.M, Number.P),
        "unos" to Features(Gender.M, Number.P),
        "estos" to Features(Gender.M, Number.P),
        "esos" to Features(Gender.M, Number.P),
        "aquellos" to Features(Gender.M, Number.P),
        "otros" to Features(Gender.M, Number.P),
        "muchos" to Features(Gender.M, Number.P),
        "pocos" to Features(Gender.M, Number.P),
        "todos" to Features(Gender.M, Number.P),
        "nuestros" to Features(Gender.M, Number.P),
        "vuestros" to Features(Gender.M, Number.P),
        "buenos" to Features(Gender.M, Number.P),
        "malos" to Features(Gender.M, Number.P),
        "algunos" to Features(Gender.M, Number.P),

        "las" to Features(Gender.F, Number.P),
        "unas" to Features(Gender.F, Number.P),
        "esas" to Features(Gender.F, Number.P),
        "aquellas" to Features(Gender.F, Number.P),
        "otras" to Features(Gender.F, Number.P),
        "muchas" to Features(Gender.F, Number.P),
        "pocas" to Features(Gender.F, Number.P),
        "todas" to Features(Gender.F, Number.P),
        "nuestras" to Features(Gender.F, Number.P),
        "vuestras" to Features(Gender.F, Number.P),
        "buenas" to Features(Gender.F, Number.P),
        "malas" to Features(Gender.F, Number.P),
        "algunas" to Features(Gender.F, Number.P),
    )

    // Nouns with irregular article/ending gender ("el agua", "la mano", "el día", "el problema").
    private val EXCEPTIONS = setOf(
        "agua", "aguas", "alma", "almas", "arma", "armas", "águila", "águilas", "área", "áreas",
        "hacha", "hachas", "hambre", "aula", "aulas", "ala", "alas", "hada", "hadas", "habla",
        "mano", "manos", "foto", "fotos", "moto", "motos", "radio", "radios",
        "día", "días", "mapa", "mapas", "tema", "temas", "problema", "problemas",
        "sistema", "sistemas", "programa", "programas", "clima", "climas", "idioma", "idiomas",
        "planeta", "planetas", "poema", "poemas", "sofá", "sofás", "cura", "curas",
        "guía", "guías", "policía", "policías", "artista", "artistas", "modelo", "modelos",
    )

    fun determinerFeatures(word: String?): Features? =
        word?.lowercase(Locale.ROOT)?.let { DETERMINERS[it] }

    /**
     * Infers the morphological features of an inflecting `-o/-a/-os/-as` [word] if its opposite-gender
     * sibling also exists in [model].
     */
    fun inflectingFeatures(word: String, model: TypingModel): Features? {
        if (word.length < 4) return null
        val lower = word.lowercase(Locale.ROOT)
        if (lower in EXCEPTIONS) return null
        val (stem, features, opposite) = when {
            lower.endsWith("os") -> Triple(lower.dropLast(2), Features(Gender.M, Number.P), lower.dropLast(2) + "as")
            lower.endsWith("as") -> Triple(lower.dropLast(2), Features(Gender.F, Number.P), lower.dropLast(2) + "os")
            lower.endsWith("o") -> Triple(lower.dropLast(1), Features(Gender.M, Number.S), lower.dropLast(1) + "a")
            lower.endsWith("a") -> Triple(lower.dropLast(1), Features(Gender.F, Number.S), lower.dropLast(1) + "o")
            else -> return null
        }
        if (stem.length < 2) return null
        if (model.index(opposite) < 0) return null
        return features
    }

    /**
     * Returns a cost adjustment (in nats, negative = bonus, positive = penalty) for [candidate]
     * following [previous] in Spanish.
     */
    fun costDelta(previous: String?, candidate: String, model: TypingModel): Double {
        val prevLower = previous?.lowercase(Locale.ROOT) ?: return 0.0
        val det = DETERMINERS[prevLower] ?: return 0.0
        return costDelta(prevLower, det, candidate, model)
    }

    internal fun costDelta(prevLower: String, det: Features, candidate: String, model: TypingModel): Double {
        val cand = inflectingFeatures(candidate, model) ?: return 0.0
        // Avoid penalizing a 3rd-person -ar verb ("habla", "llega") when the user typed "el" for "él".
        if (prevLower == "el" && cand.gender == Gender.F && cand.number == Number.S) {
            val stem = candidate.lowercase(Locale.ROOT).dropLast(1)
            if (model.index(stem + "ar") >= 0) return 0.0
        }
        return if (det == cand) MATCH_BONUS else MISMATCH_PENALTY
    }
}
