package ly.anoma.hex.typing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BilingualConfidenceTest {
    private var now = 100_000L

    private fun confidence() = BilingualConfidence(
        monotonicMs = { now },
        wallMs = { now },
    ).apply { attach("es") }

    @Test fun coldStartIsTheLegacyPenaltyPair() {
        val c = confidence()
        val other = c.penalties(BilingualPrevClass.OTHER)
        assertEquals(0.0, other.primary, 1e-9)
        assertEquals(1.8, other.secondary, 1e-9)
        val cont = c.penalties(BilingualPrevClass.SECONDARY_ONLY)
        assertEquals(0.0, cont.primary, 1e-9)
        assertEquals(0.4, cont.secondary, 1e-9)
        assertEquals(1.8, c.penalties(BilingualPrevClass.PRIMARY_ONLY).secondary, 1e-9)
    }

    @Test fun secondaryWordsEarnMarginAndSpanishWordsTakeItBack() {
        val c = confidence()
        c.note(0.80, BilingualMode.SPACE)
        assertEquals(0.72, c.effectiveMargin(), 0.01)
        assertEquals(1.37, c.penalties(BilingualPrevClass.OTHER).secondary, 0.01)
        c.note(0.80, BilingualMode.SPACE)
        c.note(0.80, BilingualMode.SPACE)
        assertTrue(c.stronglySecondary())
        assertTrue(c.penalties(BilingualPrevClass.SECONDARY_ONLY).primary > 0.0)
        assertEquals(0.0, c.penalties(BilingualPrevClass.SECONDARY_ONLY).secondary, 0.0)
        c.note(-1.10, BilingualMode.SPACE)
        assertFalse(c.stronglySecondary())
        c.note(-1.10, BilingualMode.SPACE)
        assertFalse(c.stronglySecondary())
    }

    @Test fun sharedAndUnknownWordsOnlyDecay() {
        val c = confidence()
        repeat(3) { c.note(0.80, BilingualMode.SPACE) }
        val before = c.effectiveMargin()
        c.note(0.0, BilingualMode.SPACE)
        assertEquals(before * 0.92, c.effectiveMargin(), 0.01)
    }

    @Test fun marginClampsAndSwipeCountsLess() {
        val c = confidence()
        repeat(10) { c.note(0.80, BilingualMode.PICK) }
        assertEquals(2.5, c.effectiveMargin(), 0.0)
        val swipe = confidence()
        swipe.note(0.80, BilingualMode.SWIPE)
        assertEquals(0.52, swipe.effectiveMargin(), 0.01)
    }

    @Test fun timeDecayErodesWithoutAnyWord() {
        val c = confidence()
        repeat(3) { c.note(0.80, BilingualMode.SPACE) }
        now += 600_000L
        assertEquals(1.99 * Math.exp(-1.0), c.effectiveMargin(), 0.05)
    }

    @Test fun frozenLearningReadsPriorOnlyAndNeverUpdates() {
        val c = confidence()
        repeat(3) { c.note(0.80, BilingualMode.SPACE) }
        c.learningEnabled = false
        assertEquals(0.0, c.effectiveMargin(), 0.0)
        assertEquals(BilingualPenalties(0.0, 1.8), c.penalties(BilingualPrevClass.OTHER))
        c.note(0.80, BilingualMode.PICK)
        c.learningEnabled = true
        assertTrue(c.effectiveMargin() > 1.5)
    }

    @Test fun snapshotRestoreRoundTrips() {
        val c = confidence()
        c.note(0.80, BilingualMode.PICK)
        val snap = c.snapshot()
        c.note(0.80, BilingualMode.PICK)
        c.restore(snap)
        assertEquals(0.80, c.effectiveMargin(), 0.01)
        c.attenuate(0.5)
        assertEquals(0.40, c.effectiveMargin(), 0.01)
    }

    @Test fun persistedSnapshotLoadsClampedAndAged() {
        val nowWall = 50_000_000_000L
        val c = BilingualConfidence(monotonicMs = { now }, wallMs = { nowWall }).apply {
            persisted = BilingualConfidence.Stored(2.5, "es", nowWall - 7L * 24 * 3600 * 1000)
        }
        c.attach("es")
        // Clamped to 1.5 on load, then one week of decay (e^-1).
        assertEquals(1.5 * Math.exp(-1.0), c.effectiveMargin(), 0.01)

        val expired = BilingualConfidence(monotonicMs = { now }, wallMs = { nowWall }).apply {
            persisted = BilingualConfidence.Stored(1.5, "es", nowWall - 31L * 24 * 3600 * 1000)
        }
        expired.attach("es")
        assertEquals(0.0, expired.effectiveMargin(), 0.0)

        val otherPair = BilingualConfidence(monotonicMs = { now }, wallMs = { nowWall }).apply {
            persisted = BilingualConfidence.Stored(1.5, "de", nowWall)
        }
        otherPair.attach("es")
        assertEquals(0.0, otherPair.effectiveMargin(), 0.0)
    }
}
