package ly.anoma.hex.speech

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
}
