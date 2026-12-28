package ly.anoma.hex.typing

import java.util.Locale
import kotlin.math.exp

/** Combines ranked candidates from several experts (personal n-grams, neural LM, static HXTM pairs,
 * common-word fallbacks) as a probability mixture instead of concatenating lists. Within a source,
 * finite [RankedSource.scores] are softmaxed (e.g. log-probabilities or raw scores); otherwise the
 * source's own order gets linearly decaying weights. Missing sources simply contribute no mass. */
internal object PredictionRanker {
    data class RankedSource(
        val candidates: List<String>,
        val weight: Double,
        /** Per-candidate log-scores or positive scores; null uses the list order as the ranking. */
        val scores: List<Double>? = null,
    )

    private class Mass(val text: String, var weight: Double, val order: Int)

    fun mix(sources: List<RankedSource>, limit: Int): List<String> {
        if (limit <= 0) return emptyList()
        val mass = LinkedHashMap<String, Mass>()
        var order = 0
        for (source in sources) {
            if (source.weight <= 0.0 || source.candidates.isEmpty()) continue
            val n = source.candidates.size
            val probabilities = DoubleArray(n)
            val scores = source.scores
            if (scores != null && scores.size == n && scores.all { it.isFinite() }) {
                val max = scores.maxOrNull()!!
                var total = 0.0
                for (i in 0 until n) {
                    probabilities[i] = exp(scores[i] - max)
                    total += probabilities[i]
                }
                if (total > 0.0) for (i in 0 until n) probabilities[i] /= total
                else for (i in 0 until n) probabilities[i] = (n - i).toDouble() / (n * (n + 1) / 2.0)
            } else {
                val total = n * (n + 1) / 2.0
                for (i in 0 until n) probabilities[i] = (n - i) / total
            }
            for (i in 0 until n) {
                val candidate = source.candidates[i]
                if (candidate.isEmpty()) continue
                val key = candidate.lowercase(Locale.ROOT)
                val add = source.weight * probabilities[i]
                val found = mass[key]
                if (found == null) {
                    mass[key] = Mass(candidate, add, order++)
                } else {
                    found.weight += add
                }
            }
        }
        return mass.values
            .sortedWith(compareByDescending<Mass> { it.weight }.thenBy { it.order })
            .take(limit)
            .map { it.text }
    }
}
