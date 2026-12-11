package ly.anoma.hex.typing

import kotlin.math.exp
import kotlin.math.max

/** How a committed word counts as language evidence (the mode scales its weight). */
internal enum class BilingualMode(val scale: Double) {
    PICK(1.0), SPACE(0.9), SWIPE(0.65)
}

/** What the word before says about the language in use, by broad dictionary knowledge. */
internal enum class BilingualPrevClass { PRIMARY_ONLY, SECONDARY_ONLY, OTHER }

/** The switch penalties a primary and a secondary candidate carry, in nats. */
internal data class BilingualPenalties(val primary: Double, val secondary: Double)

/** Labs › Keyboard › Bilingual English: how strongly recent committed words point at the secondary language,
 * as one signed margin in [-2.5, 2.5] (positive: secondary evidence beyond the prior; 0: the layout's usual
 * bias toward the primary). Words known only in the secondary language add +0.80, words known only in the
 * primary subtract 1.10 (returning home is easier than leaving), shared or unknown words add nothing; every
 * update first decays the margin by 0.92, and reads decay it with a 10-minute half-life-ish time constant
 * without mutating, so a loanword or an idle pause cannot flip the keyboard by itself. Three English-only
 * words in a row reach the strong threshold (1.5) where primary-language grammar stops firing. Pure and
 * Android-free; all methods are synchronized because swipe decoding reads it off its worker thread. */
internal class BilingualConfidence(
    private val monotonicMs: () -> Long,
    private val wallMs: () -> Long,
) {
    /** A persisted snapshot: a clamped margin, the primary it was earned in, and when — never any word. */
    data class Stored(val margin: Double, val primary: String, val savedAtWallMs: Long)

    var primaryLanguage: String? = null
        private set
    /** Set by the engine per field: frozen (no updates, prior-only reads) in no-learning fields. */
    @Volatile var learningEnabled: Boolean = true
    /** The snapshot [attach] loads once, set by [BilingualConfidenceStore]. */
    var persisted: Stored? = null

    private var margin = 0.0
    private var lastMonoMs = 0L
    private var attached = false

    /** Attaches to [primary] (the secondary is always English): loads the persisted snapshot for this pair,
     * time-decayed over 7 days and clamped to ±1.5, or expires it after 30 days. A pair change never carries
     * a margin earned in another primary. */
    @Synchronized fun attach(primary: String) {
        if (attached && primaryLanguage == primary) return
        attached = true
        primaryLanguage = primary
        val saved = persisted
        val age = if (saved != null) wallMs() - saved.savedAtWallMs else -1L
        margin = if (saved != null && saved.primary == primary && age in 0..MAX_AGE_MS) {
            saved.margin.coerceIn(-LOAD_CLAMP, LOAD_CLAMP) * exp(-age.toDouble() / WEEK_MS)
        } else 0.0
        lastMonoMs = monotonicMs()
    }

    private fun decayed(): Double {
        val dt = (monotonicMs() - lastMonoMs).coerceAtLeast(0L)
        return (margin * exp(-dt.toDouble() / TIME_TAU_MS)).coerceIn(-MAX_MARGIN, MAX_MARGIN)
    }

    /** The margin as reads see it: 0 (the prior) while learning is frozen for this field. */
    @Synchronized fun effectiveMargin(): Double = if (learningEnabled) decayed() else 0.0

    /** Whether recent words are strongly secondary (the grammar-suppression threshold). */
    @Synchronized fun stronglySecondary(): Boolean = learningEnabled && decayed() >= STRONG

    /** One committed word's evidence: [delta] is +0.80 (secondary-only), -1.10 (primary-only) or 0. */
    @Synchronized fun note(delta: Double, mode: BilingualMode) {
        if (!learningEnabled) return
        margin = (decayed() * WORD_DECAY + delta * mode.scale).coerceIn(-MAX_MARGIN, MAX_MARGIN)
        lastMonoMs = monotonicMs()
    }

    /** The margin as a snapshot/restore pair for undoing a swipe or a correction's evidence. */
    @Synchronized fun snapshot(): Double = decayed()

    @Synchronized fun restore(value: Double) {
        margin = value.coerceIn(-MAX_MARGIN, MAX_MARGIN)
        lastMonoMs = monotonicMs()
    }

    /** Halves the margin (after decay): used when the field changes, so one app's streak leaks less into another. */
    @Synchronized fun attenuate(factor: Double) {
        margin = decayed() * factor
        lastMonoMs = monotonicMs()
    }

    /** The penalties for [prevClass]: cold (margin 0, no secondary-only previous word) this is exactly the
     * legacy (0, 1.8); a secondary-only previous word lowers the secondary penalty 1.4 nats (to 0.4 cold);
     * earned margin shifts the bias further in either direction, split so no candidate is ever discounted
     * below its model cost. */
    @Synchronized fun penalties(prevClass: BilingualPrevClass): BilingualPenalties {
        val m = if (learningEnabled) decayed() else 0.0
        val boost = if (prevClass == BilingualPrevClass.SECONDARY_ONLY)
            SwipeReader.BILINGUAL_PENALTY - SwipeReader.BILINGUAL_CONTINUATION_PENALTY else 0.0
        val bias = (SwipeReader.BILINGUAL_PENALTY - MARGIN_WEIGHT * m - boost).coerceIn(-1.2, 3.0)
        return BilingualPenalties(primary = max(0.0, -bias), secondary = max(0.0, bias))
    }

    /** What [BilingualConfidenceStore.save] persists: margin clamped to ±1.5, or null without a pair. */
    @Synchronized fun persistSnapshot(): Stored? =
        primaryLanguage?.let { Stored(decayed().coerceIn(-LOAD_CLAMP, LOAD_CLAMP), it, wallMs()) }

    companion object {
        const val MAX_MARGIN = 2.5
        /** At or past this margin, primary-language grammar fixes stop firing. */
        const val STRONG = 1.5
        private const val LOAD_CLAMP = 1.5
        private const val WORD_DECAY = 0.92
        private const val MARGIN_WEIGHT = 0.6
        private const val TIME_TAU_MS = 600_000.0
        private const val WEEK_MS = 604_800_000.0
        private const val MAX_AGE_MS = 2_592_000_000L
    }
}
