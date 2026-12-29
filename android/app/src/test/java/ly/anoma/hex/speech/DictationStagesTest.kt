package ly.anoma.hex.speech

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DictationStagesTest {
    @Test fun stageLinesReportNumbersOnly() {
        val s = DictationStages().apply {
            transcriberWaitNs = 6_000_000
            finishNs = 120_000_000
            formatNs = 5_000_000
            mainWaitNs = 200_000
            insertNs = 9_000_000
            afterInsertNs = 1_000_000
            publishNs = 2_000_000
            engineInsertNs = 8_000_000
            readBeforeNs = 2_500_000
            readAfterNs = 2_000_000
            commitNs = 400_000
        }
        val text = stageLines(s, insertedMs = 140)
        assertTrue(text.contains("queue 6.0 ms"))
        assertTrue(text.contains("finish 120.0 ms"))
        assertTrue(text.contains("format 5.0 ms"))
        assertTrue(text.contains("insert 9.0 ms"))
        assertTrue(text.contains("after insert 1.0 ms"))
        assertTrue(text.contains("publish 2.0 ms"))
        assertTrue(text.contains("read before 2.5 ms, read after 2.0 ms"))
        assertTrue(text.contains("commit 0.4 ms"))
        assertFalse(text.contains("undo read"))
    }

    @Test fun logLineCarriesTheStageDurations() {
        val s = DictationStages().apply {
            transcriberWaitNs = 3_000_000
            finishNs = 110_000_000
            formatNs = 4_500_000
            insertNs = 8_000_000
            engineInsertNs = 7_000_000
            readBeforeNs = 2_000_000
            readAfterNs = 1_500_000
        }
        val line = s.logLine(insertedMs = 130, stoppedMs = 40, decodeMs = 120, ran = "TinyAsr")
        assertTrue(line.contains("afterTick=130.0ms"))
        assertTrue(line.contains("stop=40.0ms"))
        assertTrue(line.contains("queue=3.0ms"))
        assertTrue(line.contains("finish=110.0ms"))
        assertTrue(line.contains("format=4.5ms"))
        assertTrue(line.contains("ran=TinyAsr"))
        assertTrue(line.contains("decode=120ms"))
        assertTrue(line.contains("readBefore=2.0"))
        assertTrue(line.contains("readAfter=1.5"))
        assertFalse(line.contains("undoRead"))
    }
}
