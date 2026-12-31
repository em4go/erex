package ly.anoma.hex.speech

import java.text.Normalizer
import java.util.Locale

/** Ultra-light (< 0.5 ms) cross-lingual phonetic confusion repair for Spanish dictation.
 *
 * - **Tier 1 (OOV-only cross-lingual canonicalizer, ~0% FP)**: rewrites true OOV tokens (`len >= 4`,
 *   unknown in both ES and EN lexicons) to a strictly unique match in `activeVocab ∪ curatedTech`
 *   using ES-heard phonetic normalization (`hithub -> GitHub`, `vireframe -> wireframe`,
 *   `Photosope -> Photoshop`, `ilustrator -> Illustrator`, `slag -> Slack`, `backen -> backend`).
 * - **Tier 2 (4-gate IV homophone rescue, strictly against `activeVocab`)**: rescues an in-vocabulary
 *   Spanish word (`firma -> Figma`, `noticias -> Notion`, `cubiertas -> Kubernetes`,
 *   `fútbol -> feedback`) ONLY when ALL 4 gates hold simultaneously:
 *   1. Target term is in `activeVocab` (CustomVocab + FieldWords + PersonalHints + SessionWords,
 *      never a global tech list!).
 *   2. Acoustic doubt (`wordMinLogp < -0.55` OR word disagreed across N-best candidates).
 *   3. `es.hextm` bigram surprise (`esCost(w | prev) > threshold`).
 *   4. Weighted ES↔EN phonetic / consonant-skeleton distance within strict length-scaled bounds
 *      (distant pairs like `cubiertas -> Kubernetes`, `noticias -> Notion`, `fútbol -> feedback`
 *      additionally require `domainHits >= 1` in the same utterance AND `wordMinLogp < -0.75`). */
internal object PhoneticRepair {
    private val marks = Regex("\\p{Mn}+")
    private val wordRe = Regex("[\\p{L}\\p{N}]+(?:[’'\\-][\\p{L}\\p{N}]+)*")

    /** Curated canonical spellings for Tier 1 OOV-only cross-lingual repair. Never triggers on IV Spanish words! */
    val curatedTech: List<String> = listOf(
        "GitHub", "GitLab", "TypeScript", "JavaScript", "PostgreSQL", "FastAPI", "Kubernetes",
        "Docker", "Figma", "Notion", "Slack", "Photoshop", "Illustrator", "wireframe", "moodboard",
        "backend", "frontend", "fullstack", "devops", "middleware", "webhook", "protobuf",
        "Cloudflare", "Grafana", "Tailwind", "Redis", "OAuth", "tokenizer", "localhost", "dropdown",
        "tooltip", "standup", "hotfix", "onboarding", "dashboard", "endpoint", "refactor",
        "WhatsApp", "YouTube", "Spotify", "LinkedIn", "OpenAI", "ChatGPT", "Android", "Gradle", "Erex",
    )

    private val commonEsGuard = setOf(
        "el", "la", "los", "las", "un", "una", "unos", "unas", "de", "del", "al", "en", "con", "por",
        "para", "sin", "sobre", "entre", "hasta", "desde", "que", "como", "cuando", "donde", "pero",
        "sino", "porque", "aunque", "mientras", "esta", "este", "esto", "ese", "esa", "eso", "todo",
        "todos", "toda", "todas", "muy", "mas", "más", "bien", "mal", "hoy", "ayer", "mañana", "ahora",
        "aqui", "aquí", "alli", "allí", "casa", "agua", "vida", "tiempo", "dia", "día", "año", "años",
        "persona", "personas", "cosa", "cosas", "parte", "mundo", "trabajo", "tiempo", "noche", "tarde",
    )

    private fun fold(s: String): String =
        Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(marks, "")

    /** Maps an English or Spanish word to a Spanish-heard phonetic key. */
    internal fun esHeardKey(raw: String): String {
        var s = fold(raw).replace(Regex("[^a-z]"), "")
        if (s.isEmpty()) return ""
        // Multi-char English -> Spanish-heard mappings.
        s = s
            .replace("tion", "sion")
            .replace("sion", "sion")
            .replace("ph", "f")
            .replace("ck", "k")
            .replace("kn", "n")
            .replace("wr", "r")
            .replace("gh", "")
            .replace("sh", "s")
            .replace("th", "t")
            .replace("qu", "k")
            .replace("ee", "i")
            .replace("ea", "i")
            .replace("oo", "u")
            .replace("ll", "y")
        // Soft g/c before e/i and w/v/h/j/z normalizations.
        val sb = StringBuilder(s.length + 2)
        for (i in s.indices) {
            val c = s[i]
            val next = s.getOrNull(i + 1)
            when (c) {
                'h' -> if (i == 0 && (next == 'i' || next == 'u' || next == 'o' || next == 'e' || next == 'a')) {
                    // Keep initial 'h' as soft j/g sound only for loanword confusion like hithub -> github
                    // handled via distance 0 on h/g below: drop h for ES parity.
                }
                'c' -> sb.append(if (next == 'e' || next == 'i') 's' else 'k')
                'g' -> sb.append(if (next == 'e' || next == 'i') 'j' else 'g')
                'z' -> sb.append('s')
                'v', 'w' -> sb.append('b')
                'y' -> sb.append(if (i == s.lastIndex) 'i' else 'y')
                else -> sb.append(c)
            }
        }
        // Collapse double letters and drop silent final English 'e' for longer words.
        val dedup = StringBuilder(sb.length)
        for (c in sb) {
            if (dedup.isEmpty() || dedup.last() != c) dedup.append(c)
        }
        var out = dedup.toString()
        if (out.length >= 4 && out.endsWith('e')) out = out.dropLast(1)
        if (out.length >= 4 && out.startsWith("es") && out[2] !in "aeiou") out = out.substring(1)
        return out
    }

    private fun consonantSkeleton(s: String): String =
        esHeardKey(s).filter { it !in "aeiou" }

    private fun charCost(a: Char, b: Char): Double {
        if (a == b) return 0.0
        val pair = if (a < b) "$a$b" else "$b$a"
        return when (pair) {
            "gj", "gk", "bp", "dt", "fv", "cj", "js", "iy", "ae", "eo", "ou" -> 0.35
            "bd", "bg", "cg", "km", "mn", "nr", "lr" -> 0.65
            else -> 1.0
        }
    }

    internal fun weightedDistance(a: String, b: String): Double {
        val m = a.length
        val n = b.length
        if (m == 0) return n.toDouble()
        if (n == 0) return m.toDouble()
        var prev = DoubleArray(n + 1) { it.toDouble() }
        var cur = DoubleArray(n + 1)
        for (i in 1..m) {
            cur[0] = i.toDouble()
            for (j in 1..n) {
                val sub = prev[j - 1] + charCost(a[i - 1], b[j - 1])
                cur[j] = minOf(prev[j] + 1.0, cur[j - 1] + 1.0, sub)
            }
            val tmp = prev; prev = cur; cur = tmp
        }
        return prev[n]
    }

    private fun editDistance(a: String, b: String): Int {
        val m = a.length
        val n = b.length
        if (m == 0) return n
        if (n == 0) return m
        var prev = IntArray(n + 1) { it }
        var cur = IntArray(n + 1)
        for (i in 1..m) {
            cur[0] = i
            for (j in 1..n) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            }
            val tmp = prev; prev = cur; cur = tmp
        }
        return prev[n]
    }

    private class Entry(val term: String, val lower: String, val key: String, val skel: String)

    /** Applies Tier 1 (OOV-only) and optional Tier 2 (4-gate IV rescue against [activeVocab] only). */
    fun repair(
        text: String,
        activeVocab: Collection<String>,
        isKnownWord: (String) -> Boolean,
        esBigramCost: ((String?, String) -> Double?)? = null,
        wordMinLogp: ((Int) -> Double?)? = null,
        disagreedWords: Set<Int> = emptySet(),
        enableTier2: Boolean = true,
    ): String {
        if (text.isEmpty()) return text
        val matches = wordRe.findAll(text).toList()
        if (matches.isEmpty()) return text

        val activeList = activeVocab.map(String::trim).filter { it.length >= 4 && ' ' !in it }
        val activeEntries = LinkedHashMap<String, Entry>()
        for (t in activeList) {
            val l = t.lowercase(Locale.ROOT)
            if (l !in activeEntries) activeEntries[l] = Entry(t, l, esHeardKey(t), consonantSkeleton(t))
        }
        val tier1Entries = LinkedHashMap<String, Entry>(activeEntries)
        for (t in curatedTech) {
            val l = t.lowercase(Locale.ROOT)
            if (l !in tier1Entries) tier1Entries[l] = Entry(t, l, esHeardKey(t), consonantSkeleton(t))
        }
        val tier1All = tier1Entries.values.toList()
        val activeAll = activeEntries.values.toList()
        val curatedLowers = tier1Entries.keys

        // Count other domain-relevant tokens in the same utterance (needed for distant Tier 2 pairs).
        var domainHits = 0
        for (m in matches) {
            val l = m.value.lowercase(Locale.ROOT)
            if (l in curatedLowers && !commonEsGuard.contains(l)) domainHits++
        }

        val out = StringBuilder(text.length + 8)
        var copied = 0
        for ((idx, m) in matches.withIndex()) {
            val word = m.value
            val start = m.range.first
            val end = m.range.last + 1
            // Never rewrite inside URLs, emails, paths, or identifiers.
            val prevCh = if (start > 0) text[start - 1] else '\u0000'
            val nextCh = if (end < text.length) text[end] else '\u0000'
            if (prevCh == '@' || prevCh == '/' || prevCh == '_' || nextCh == '@' || nextCh == '/' || nextCh == '_' ||
                (prevCh == '.' && start >= 2 && text[start - 2].isLetterOrDigit()) ||
                (nextCh == '.' && end + 1 < text.length && text[end + 1].isLetterOrDigit())) continue

            if (word.length < 4 || word.any(Char::isDigit)) continue
            val lower = word.lowercase(Locale.ROOT)
            if (lower in commonEsGuard) continue
            val known = isKnownWord(lower)
            val wKey = esHeardKey(word)
            if (wKey.length < 3) continue

            var replacement: String? = null
            if (!known) {
                // Tier 1: OOV-only cross-lingual canonicalizer (strictly unique best match).
                var best: Entry? = null
                var bestD = Double.POSITIVE_INFINITY
                var tie = false
                for (e in tier1All) {
                    if (e.lower == lower) { best = e; bestD = 0.0; tie = false; break }
                    val d = if (e.key == wKey) 0.0 else weightedDistance(wKey, e.key)
                    val maxD = if (e.term.length <= 5) 0.65 else 1.0
                    if (d <= maxD && kotlin.math.abs(e.key.length - wKey.length) <= 2) {
                        if (d < bestD - 1e-6) { bestD = d; best = e; tie = false }
                        else if (kotlin.math.abs(d - bestD) <= 1e-6) { tie = true }
                    }
                }
                if (best != null && !tie) {
                    val hasBrandCase = best.term.drop(1).any(Char::isUpperCase) ||
                        (best.term.length >= 2 && best.term.all(Char::isUpperCase)) ||
                        (best.term[0].isUpperCase() && !best.term.all(Char::isLowerCase))
                    replacement = when {
                        best.lower == lower && !hasBrandCase -> null
                        word[0].isUpperCase() && best.term.all(Char::isLowerCase) ->
                            best.term.replaceFirstChar { it.uppercase(Locale.ROOT) }
                        else -> best.term.takeIf { it != word }
                    }
                }
            } else if (enableTier2 && activeAll.isNotEmpty() && esBigramCost != null) {
                // Tier 2: 4-gate IV homophone rescue strictly against activeVocab.
                val minLp = wordMinLogp?.invoke(idx)
                val hasDisagree = idx in disagreedWords
                val hasDoubt = (minLp != null && minLp < -0.55) || hasDisagree
                if (!hasDoubt) continue
                val prevWord = if (idx > 0) matches[idx - 1].value.lowercase(Locale.ROOT) else null
                val surp = esBigramCost(prevWord, lower) ?: 14.0
                if (surp < 8.5) continue
                val wSkel = consonantSkeleton(word)
                val otherDomainHits = if (lower in curatedLowers) (domainHits - 1).coerceAtLeast(0) else domainHits

                var best: Entry? = null
                var bestD = Double.POSITIVE_INFINITY
                var tie = false
                for (e in activeAll) {
                    if (e.lower == lower) continue
                    val d = weightedDistance(wKey, e.key)
                    val ed = editDistance(wSkel, e.skel)
                    val closeOk = (e.term.length <= 5 && d <= 1.0) || (e.term.length >= 7 && d <= 1.5)
                    val distantOk = otherDomainHits >= 1 && (minLp != null && minLp < -0.75) && surp >= 9.5 &&
                        ed <= 2 && wSkel.length >= 3 && e.skel.length >= 3 &&
                        e.key.firstOrNull() == wKey.firstOrNull()
                    if (closeOk || distantOk) {
                        if (d < bestD - 1e-6) { bestD = d; best = e; tie = false }
                        else if (kotlin.math.abs(d - bestD) <= 1e-6) { tie = true }
                    }
                }
                if (best != null && !tie) {
                    replacement = best.term
                }
            }

            if (replacement != null && replacement != word) {
                out.append(text, copied, start).append(replacement)
                copied = end
            }
        }
        return if (copied == 0) text else out.append(text, copied, text.length).toString()
    }
}
