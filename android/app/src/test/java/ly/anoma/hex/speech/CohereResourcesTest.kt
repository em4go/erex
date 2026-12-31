package ly.anoma.hex.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CohereResourcesTest {
    @Test fun cohereRequiresMoreThanItsPeakMemoryAndHonorsAndroidLowMemory() {
        assertTrue(cohereFitsMemory(COHERE_MIN_AVAIL_MEMORY, lowMemory = false))
        assertFalse(cohereFitsMemory(COHERE_MIN_AVAIL_MEMORY - 1, lowMemory = false))
        assertFalse(cohereFitsMemory(Long.MAX_VALUE / 2, lowMemory = true))
    }

    @Test fun cpuRepackNeedsMoreHeadroomThanLoadingAlone() {
        assertTrue(coherePacksWeights(COHERE_REPACK_MIN_AVAIL_MEMORY, lowMemory = false))
        assertFalse(coherePacksWeights(COHERE_REPACK_MIN_AVAIL_MEMORY - 1, lowMemory = false))
        assertFalse(coherePacksWeights(COHERE_MIN_AVAIL_MEMORY, lowMemory = false))
        assertFalse(coherePacksWeights(Long.MAX_VALUE / 2, lowMemory = true))
    }

    @Test fun cohereThreadCountUsesAllCoresOnBigLittleAndFallbackOtherwise() {
        // Dimensity 7200-Ultra: 6x A510 (236) + 2x A715 (1024)
        assertEquals(8, cohereThreadCount(listOf(236, 236, 236, 236, 236, 236, 1024, 1024), fallback = 2))
        // Homogeneous or unrated devices keep fast-core fallback (capped at 4)
        assertEquals(4, cohereThreadCount(listOf(1024, 1024, 1024, 1024, 1024, 1024, 1024, 1024), fallback = 4))
        assertEquals(4, cohereThreadCount(listOf(null, null, null, null, null, null, null, null), fallback = 4))
        // Mildly asymmetric 4+4 stays on fallback (min*2 >= max)
        assertEquals(4, cohereThreadCount(listOf(600, 600, 600, 600, 1024, 1024, 1024, 1024), fallback = 4))
        // Large big.LITTLE (>8 cores) caps at 8
        assertEquals(8, cohereThreadCount(listOf(200, 200, 200, 200, 200, 200, 800, 800, 1024, 1024), fallback = 4))
    }
}
