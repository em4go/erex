package ly.anoma.hex.typing

import java.util.Locale

/**
 * Morphological analyzer and accentuator for Spanish verb forms with attached enclitic pronouns
 * (e.g., `hablandole` -> `hablándole`, `cuentamelo` -> `cuéntamelo`, `decirmelo` -> `decírmelo`,
 * `vamonos` -> `vámonos`).
 *
 * Only rewrites unaccented spellings that are NOT already valid dictionary words in [model], and
 * validates the underlying verb stem against [model] before placing the acute accent using Spanish
 * syllabification and stress rules.
 */
internal object SpanishEnclitics {
    private val SINGLE_CLITICS = listOf("nos", "los", "las", "les", "me", "te", "se", "lo", "la", "le", "os")
    private val FIRST_CLITICS = listOf("me", "te", "se", "nos", "os")
    private val DIRECT_CLITICS = listOf("los", "las", "lo", "la")
    private val SE_SECOND_CLITICS = listOf("me", "te", "le", "nos", "os")

    private val NON_IMPERATIVE_STEMS = setOf(
        "esta", "este", "esa", "ese", "aquella", "otra", "toda", "mucha", "poca", "alguna", "ninguna",
        "una", "cada", "nada", "nunca", "fuera", "cerca", "lejos", "contra", "hacia", "hasta",
        "desde", "entre", "sobre", "ante", "donde", "porque", "aunque", "mientras", "siquiera",
        "apenas", "bastante", "demasiado", "algo", "alguien", "nadie", "misma", "sola", "propia",
        "nueva", "vieja", "grande", "pobre", "dulce", "fuerte", "libre", "triste", "verde", "azul",
        "alegre", "cuya", "quien", "cual", "como", "cuando", "cuanta", "tanto", "tanta",
    )

    private val IRREGULAR_IMPERATIVE_STEMS = setOf(
        "da", "di", "ve", "haz", "pon", "ten", "sal", "ven", "se", "oye",
    )

    private val ACUTE_MAP = mapOf(
        'a' to 'á', 'e' to 'é', 'i' to 'í', 'o' to 'ó', 'u' to 'ú',
    )

    private data class Split(val stem: String, val clitic: String, val cliticCount: Int)

    /**
     * Returns the properly accented Spanish verb+enclitic form for [word], or `null` if [word]
     * is already valid in [model], already carries an accent, or is not a recognized verb+clitic.
     */
    fun fix(word: String, model: TypingModel): String? {
        if (word.length < 4 || word.any { !it.isLetter() }) return null
        val lower = word.lowercase(Locale.ROOT)
        // Leave words that already carry an explicit accent or are valid core dictionary words alone.
        if (lower.any { it in "áéíóú" }) return null
        if (model.index(lower) >= 0) return null

        // Special 1st-person plural imperative + nos (-mos + nos -> -monos, e.g. vamonos -> vámonos).
        if (lower.endsWith("monos") && lower.length >= 7) {
            fixMonos(lower, model)?.let { return it }
        }

        for (split in candidateSplits(lower)) {
            fixGerund(split, model)?.let { return it }
            fixInfinitive(split, model)?.let { return it }
            fixImperative(split, model)?.let { return it }
        }
        return null
    }

    private fun candidateSplits(lower: String): List<Split> {
        val out = ArrayList<Split>(4)
        // Try 2-clitic combinations first (longer suffix), then 1-clitic.
        for (c1 in FIRST_CLITICS) {
            for (c2 in DIRECT_CLITICS) {
                val suffix = c1 + c2
                if (lower.length - suffix.length >= 2 && lower.endsWith(suffix)) {
                    out.add(Split(lower.dropLast(suffix.length), suffix, 2))
                }
            }
        }
        for (c2 in SE_SECOND_CLITICS) {
            val suffix = "se$c2"
            if (lower.length - suffix.length >= 2 && lower.endsWith(suffix)) {
                out.add(Split(lower.dropLast(suffix.length), suffix, 2))
            }
        }
        for (c in SINGLE_CLITICS) {
            if (lower.length - c.length >= 2 && lower.endsWith(c)) {
                out.add(Split(lower.dropLast(c.length), c, 1))
            }
        }
        return out
    }

    private fun fixMonos(lower: String, model: TypingModel): String? {
        val base = lower.dropLast(3) // keeps "...mo", drops "nos"
        val verbForm = base + "s"    // "...mos"
        val resolved = resolveInModel(verbForm, model) ?: return null
        // Must come from a -amos / -emos / -imos verb form (not a noun like "ramos").
        if (!verbForm.endsWith("amos") && !verbForm.endsWith("emos") && !verbForm.endsWith("imos")) return null
        val syllables = syllabify(resolved)
        if (syllables.size < 2) return null
        // Stress in -amos/-emos/-imos is on the penultimate syllable of the -mos form (e.g. va-mos, sen-te-mos).
        val stressedSyl = syllables[syllables.size - 2]
        val accentedBase = accentSyllable(resolved, stressedSyl).dropLast(1) // drop 's'
        val result = accentedBase + "nos"
        return result.takeIf { it != lower }
    }

    private fun fixGerund(split: Split, model: TypingModel): String? {
        val stem = split.stem
        if (!stem.endsWith("ando") && !stem.endsWith("iendo") && !stem.endsWith("yendo")) return null
        if (!inDictionary(stem, model)) return null
        // Gerunds always stress the vowel at stem.length - 4 ('a' in -ando, 'e' in -iendo/-yendo),
        // which with 1+ clitics is always at least 3 syllables from the end.
        val stressIdx = stem.length - 4
        val accented = accentAt(stem, stressIdx) ?: return null
        return accented + split.clitic
    }

    private fun fixInfinitive(split: Split, model: TypingModel): String? {
        val stem = split.stem
        if (stem.length < 2) return null
        if (!stem.endsWith("ar") && !stem.endsWith("er") && !stem.endsWith("ir")) return null

        // Hiatus infinitives (-aír, -eír, -oír) carry an accent even with 1 clitic (oírme, reírse).
        val hiatus = stem.endsWith("ir") && stem.length >= 3 && stem[stem.length - 3] in "aeo"
        val accentedStem = if (hiatus) accentAt(stem, stem.length - 2) ?: return null else stem
        if (!inDictionary(accentedStem, model)) return null

        return when {
            hiatus -> accentedStem + split.clitic
            split.cliticCount == 2 -> {
                val accented = accentAt(stem, stem.length - 2) ?: return null
                accented + split.clitic
            }
            else -> null
        }
    }

    private fun fixImperative(split: Split, model: TypingModel): String? {
        val stem = split.stem
        if (stem in NON_IMPERATIVE_STEMS) return null
        if (!isLikelyImperativeStem(stem, model)) return null

        val modelStem = resolveInModel(stem, model) ?: return null
        val syllables = syllabify(modelStem)
        if (syllables.isEmpty()) return null

        // Find stressed syllable index in `modelStem` (0-based).
        val explicitAccentSyl = syllables.indexOfFirst { syl ->
            (syl.start until syl.end).any { modelStem[it] in "áéíóú" }
        }
        val stressedIdx = when {
            explicitAccentSyl >= 0 -> explicitAccentSyl
            syllables.size == 1 -> 0
            modelStem.last() in "aeiouns" -> syllables.size - 2 // llana
            else -> syllables.size - 1 // aguda
        }

        val syllablesFromEndOfWord = (syllables.size - stressedIdx) + split.cliticCount
        // Only esdrújula/sobresdrújula (3+) or hiatus-accented stems need an accent mark.
        if (explicitAccentSyl < 0 && syllablesFromEndOfWord < 3) return null

        val accentedStem = if (explicitAccentSyl >= 0) modelStem else accentSyllable(modelStem, syllables[stressedIdx])
        val result = accentedStem + split.clitic
        return result.takeIf { it != lowerCase(split) }
    }

    private fun lowerCase(split: Split) = split.stem + split.clitic

    private fun isLikelyImperativeStem(stem: String, model: TypingModel): Boolean {
        if (stem in IRREGULAR_IMPERATIVE_STEMS) return true
        val last = stem.last()
        // Spanish imperatives end in -a, -e (tú/usted), -an, -en (ustedes), or -d (vosotros),
        // or irregular monosyllables handled above; never -o, -u, -as, -es, -os.
        if (last !in "aedn") return false
        if ((last == 'n') && !stem.endsWith("an") && !stem.endsWith("en")) return false
        if (last == 'd' && !stem.endsWith("ad") && !stem.endsWith("ed") && !stem.endsWith("id")) return false

        // Verify verb evidence in the dictionary so non-verb nouns/adjectives aren't rewritten.
        return when {
            stem.endsWith("a") || stem.endsWith("e") -> {
                val base = stem.dropLast(1)
                inDictionary(stem + "n", model) ||
                    inDictionary(base + "ar", model) ||
                    inDictionary(base + "er", model) ||
                    inDictionary(base + "ir", model) ||
                    inDictionary(base + "ando", model) ||
                    inDictionary(base + "iendo", model)
            }
            stem.endsWith("an") || stem.endsWith("en") -> {
                val sg = stem.dropLast(1)
                val base = stem.dropLast(2)
                inDictionary(sg, model) && (
                    inDictionary(base + "ar", model) ||
                        inDictionary(base + "er", model) ||
                        inDictionary(base + "ir", model)
                    )
            }
            stem.endsWith("ad") || stem.endsWith("ed") || stem.endsWith("id") -> {
                inDictionary(stem.dropLast(1) + "r", model)
            }
            else -> false
        }
    }

    private fun inDictionary(word: String, model: TypingModel): Boolean =
        model.index(word) >= 0 || model.known(word)

    /** Resolves [unaccented] in [model], including single-accent variants such as `envía` for `envia`. */
    private fun resolveInModel(unaccented: String, model: TypingModel): String? {
        if (inDictionary(unaccented, model)) return unaccented
        for (i in unaccented.indices) {
            val accentedChar = ACUTE_MAP[unaccented[i]] ?: continue
            val candidate = unaccented.substring(0, i) + accentedChar + unaccented.substring(i + 1)
            if (inDictionary(candidate, model)) return candidate
        }
        return null
    }

    internal data class Syllable(val start: Int, val end: Int)

    /** Splits a lowercase Spanish word into syllables (vowel-nucleus indices). */
    internal fun syllabify(word: String): List<Syllable> {
        val nuclei = ArrayList<Pair<Int, Int>>()
        var i = 0
        while (i < word.length) {
            if (isVowel(word[i])) {
                val start = i
                i++
                while (i < word.length && isVowel(word[i]) && mergesIntoNucleus(word, i - 1, i)) {
                    i++
                }
                nuclei.add(start to i)
            } else {
                i++
            }
        }
        if (nuclei.isEmpty()) return emptyList()
        val out = ArrayList<Syllable>(nuclei.size)
        var sylStart = 0
        for (n in 0 until nuclei.size - 1) {
            val endV = nuclei[n].second
            val nextV = nuclei[n + 1].first
            val consCount = nextV - endV
            val splitAt = when (consCount) {
                0 -> endV
                1 -> endV
                2 -> {
                    val c1 = word[endV]
                    val c2 = word[endV + 1]
                    if (isOnsetCluster(c1, c2)) endV else endV + 1
                }
                else -> {
                    val cLast2 = word[nextV - 2]
                    val cLast1 = word[nextV - 1]
                    if (isOnsetCluster(cLast2, cLast1)) nextV - 2 else nextV - 1
                }
            }
            out.add(Syllable(sylStart, splitAt))
            sylStart = splitAt
        }
        out.add(Syllable(sylStart, word.length))
        return out
    }

    private fun isVowel(c: Char) = c in "aeiouáéíóúü"
    private fun isWeak(c: Char) = c in "iuü"
    private fun isAccentedWeak(c: Char) = c in "íú"
    private fun isStrong(c: Char) = c in "aeoáéó"

    private fun mergesIntoNucleus(word: String, prevIdx: Int, curIdx: Int): Boolean {
        val a = word[prevIdx]
        val b = word[curIdx]
        // Silent 'u' in qu/gu before e/i is part of the consonant onset, not a hiatus,
        // and merges with the following vowel.
        if (a == 'u' && prevIdx > 0 && (word[prevIdx - 1] == 'q' || word[prevIdx - 1] == 'g') && b in "eiéí") {
            return true
        }
        if (isAccentedWeak(a) || isAccentedWeak(b)) return false
        if (isStrong(a) && isStrong(b)) return false
        return isWeak(a) || isWeak(b)
    }

    private fun isOnsetCluster(c1: Char, c2: Char): Boolean {
        if (c1 == 'l' && c2 == 'l') return true
        if (c1 == 'r' && c2 == 'r') return true
        if (c1 == 'c' && c2 == 'h') return true
        if (c2 == 'l' && c1 in "bcdfgpt") return true
        if (c2 == 'r' && c1 in "bcdfgpt") return true
        return false
    }

    private fun accentSyllable(word: String, syl: Syllable): String {
        var target = -1
        // Skip silent 'u' after q/g before e/i.
        fun isSilentU(idx: Int) = word[idx] == 'u' && idx > 0 &&
            (word[idx - 1] == 'q' || word[idx - 1] == 'g') &&
            idx + 1 < word.length && word[idx + 1] in "eiéí"

        val vowels = (syl.start until syl.end).filter { isVowel(word[it]) && !isSilentU(it) }
        if (vowels.isEmpty()) return word
        // Strong vowel in diphthong/triphthong takes the accent; if two weak vowels (ui, iu), the second takes it.
        target = vowels.firstOrNull { isStrong(word[it]) } ?: vowels.last()
        return accentAt(word, target) ?: word
    }

    private fun accentAt(word: String, idx: Int): String? {
        if (idx !in word.indices) return null
        val accented = ACUTE_MAP[word[idx]] ?: return null
        return word.substring(0, idx) + accented + word.substring(idx + 1)
    }
}
