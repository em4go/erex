package ly.anoma.hex.speech

import java.util.Locale

/** Per-dictation stage durations (numbers only, never text or audio), for Labs › Diagnostics and the debug
 * `HexDictationTiming` log. Every value is nanoseconds, -1 when that stage did not run. One instance belongs
 * to one ticket: the transcriber fills the decode side, then the main thread fills insertion and UI work. */
internal class DictationStages {
    /** From recording stopped to the final transcribe task starting on the transcriber thread. */
    var transcriberWaitNs = -1L
    /** Breakdown of recording cleanup: loop exit from ✓, stop(), release(), audio focus. */
    @Volatile var stopLoopNs = -1L
    @Volatile var stopRecordNs = -1L
    @Volatile var stopReleaseNs = -1L
    @Volatile var stopCleanupNs = -1L
    var tailPushNs = -1L
    var finishNs = -1L
    var lookupNs = -1L
    var formatNs = -1L
    /** From formatting finished to the completion being posted to the main thread. */
    var postNs = -1L
    /** From completion being posted to it running on the main thread. */
    var mainWaitNs = -1L
    /** The whole insert callback (keyboard field check, signature, KeyboardEngine.insertDictation). */
    var insertNs = -1L
    /** Sound cue, durations/Diagnostics flow, usage counters and model choice after the insert callback. */
    var afterInsertNs = -1L
    /** Publishing the status/phase after the dictation completed. */
    var publishNs = -1L

    // KeyboardEngine.insertDictation breakdown (names in the log/diagnostics).
    var endComposingNs = -1L
    var readBeforeNs = -1L
    var readAfterNs = -1L
    var shapeNs = -1L
    var flushObserveNs = -1L
    var trackerSettleNs = -1L
    var commitNs = -1L
    var insertPrepNs = -1L
    var trackerInsertNs = -1L
    /** The engine's own total for insertDictation, inside [insertNs]. */
    var engineInsertNs = -1L
    /** Whether a previous dictation was still being followed before this insertion. */
    var previousTracked = false
    /** Whether a delayed cursor-move observation was pending before this insertion. */
    var observePending = false
    /** Absolute System.nanoTime when formatting ended, for the post-to-main duration. */
    var formatEndAt = 0L

    val measured: Boolean
        get() = transcriberWaitNs >= 0 || finishNs >= 0 || formatNs >= 0 || insertNs >= 0 || afterInsertNs >= 0
}

/** Hands a ticket's [DictationStages] to KeyboardEngine.insertDictation on the inserting thread, so its
 * InputConnection/tracker stages land on the same object without changing the public callback. */
internal object DictationTrace {
    private val active = ThreadLocal<DictationStages?>()
    fun begin(stages: DictationStages) { active.set(stages) }
    fun end() { active.remove() }
    val current: DictationStages? get() = active.get()
}

private fun ms(ns: Long): String = if (ns < 0) "-" else String.format(Locale.ROOT, "%.1f", ns / 1_000_000.0)

/** One-line debug log for `adb shell setprop log.tag.HexDictationTiming DEBUG`. */
internal fun DictationStages.logLine(insertedMs: Long?, stoppedMs: Long?, decodeMs: Long = -1L, ran: String = ""): String = buildString {
    append("afterTick=").append(insertedMs?.let { String.format(Locale.ROOT, "%.1f", it.toDouble()) } ?: "-").append("ms")
    append(" stop=").append(stoppedMs?.let { String.format(Locale.ROOT, "%.1f", it.toDouble()) } ?: "-").append("ms")
    append(" stopParts=").append(ms(stopLoopNs)).append("/").append(ms(stopRecordNs)).append("/")
        .append(ms(stopReleaseNs)).append("/").append(ms(stopCleanupNs))
    append(" queue=").append(ms(transcriberWaitNs)).append("ms")
    if (ran.isNotEmpty()) append(" ran=").append(ran)
    if (decodeMs >= 0) append(" decode=").append(decodeMs).append("ms")
    append(" tail=").append(ms(tailPushNs)).append("ms")
    append(" finish=").append(ms(finishNs)).append("ms")
    append(" lookup=").append(ms(lookupNs)).append("ms")
    append(" format=").append(ms(formatNs)).append("ms")
    append(" post=").append(ms(postNs)).append("ms")
    append(" main=").append(ms(mainWaitNs)).append("ms")
    append(" insert=").append(ms(insertNs)).append("ms")
    append(" after=").append(ms(afterInsertNs)).append("ms")
    append(" publish=").append(ms(publishNs)).append("ms")
    if (engineInsertNs >= 0) {
        append(" | engine=").append(ms(engineInsertNs)).append("ms")
        append(" endCompose=").append(ms(endComposingNs))
        append(" readBefore=").append(ms(readBeforeNs))
        append(" readAfter=").append(ms(readAfterNs))
        append(" shape=").append(ms(shapeNs))
        append(" flush=").append(ms(flushObserveNs))
        append(" settle=").append(ms(trackerSettleNs))
        append(" commit=").append(ms(commitNs))
        append(" prep=").append(ms(insertPrepNs))
        append(" track=").append(ms(trackerInsertNs))
        append(" ms")
        append(" prevTracked=").append(previousTracked)
        append(" observePending=").append(observePending)
    }
}

/** Labs › Diagnostics' extra lines for a dictation that carries stage timings. */
internal fun stageLines(s: DictationStages, insertedMs: Long?): String = buildString {
    if (!s.measured) return@buildString
    append("  stages: queue ").append(ms(s.transcriberWaitNs)).append(" ms, tail ").append(ms(s.tailPushNs)).append(" ms")
    append(", finish ").append(ms(s.finishNs)).append(" ms, lookup ").append(ms(s.lookupNs)).append(" ms")
    append(", format ").append(ms(s.formatNs)).append(" ms, post ").append(ms(s.postNs)).append(" ms")
    append(", main wait ").append(ms(s.mainWaitNs)).append(" ms, insert ").append(ms(s.insertNs)).append(" ms")
    if (insertedMs != null && s.afterInsertNs >= 0) append(", after insert ").append(ms(s.afterInsertNs)).append(" ms")
    if (s.publishNs >= 0) append(", publish ").append(ms(s.publishNs)).append(" ms")
    append('\n')
    if (s.engineInsertNs >= 0) {
        append("  insert: read before ").append(ms(s.readBeforeNs)).append(" ms, read after ").append(ms(s.readAfterNs)).append(" ms")
        append(" (includes the undo anchor), shape ").append(ms(s.shapeNs)).append(" ms")
        append(", cursor flush ").append(ms(s.flushObserveNs)).append(" ms, tracker settle ").append(ms(s.trackerSettleNs)).append(" ms")
        append(", commit ").append(ms(s.commitNs)).append(" ms, prep ").append(ms(s.insertPrepNs)).append(" ms")
        append(", tracker insert ").append(ms(s.trackerInsertNs)).append(" ms, engine ").append(ms(s.engineInsertNs)).append(" ms")
        if (s.previousTracked || s.observePending) {
            append(" (").append(if (s.previousTracked) "previous tracked" else "no previous")
            if (s.observePending) append(", cursor move pending")
            append(')')
        }
        append('\n')
    }
}
