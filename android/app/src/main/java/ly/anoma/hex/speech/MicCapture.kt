package ly.anoma.hex.speech

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.sqrt
import kotlinx.coroutines.flow.MutableStateFlow
import ly.anoma.hex.usage.Usage

internal enum class SpeechPhase { Idle, Opening, Listening, Transcribing }

private const val LOG_TAG = "HexSpeech"

/** Audio Whisper hears before the first voiced 40 ms block and after the last. A word's soft edges (an
 * initial "h" or "f", a final "s" or "t", a quiet speaker's last syllable) can sit under the voiced test's
 * −48 dBFS for a few hundred milliseconds. The 40 benchmark clips and 15 long ones kept the same text with
 * 0.3, 0.4 and 0.5 s after the speech; the longer end costs nothing measurable, so it gets 0.5 s. */
internal const val SPEECH_LEAD_MS = 300
internal const val SPEECH_TAIL_MS = 500

/** The part of a recording Whisper transcribes: from [SPEECH_LEAD_MS] before the speech ([first], -1 for none:
 * all of it) to [SPEECH_TAIL_MS] after it ([last], where it ends), within the [count] samples recorded ([SpeechEdges]).
 * Quiet around the speech only slows Whisper (3 s of speech in a 60 s recording took 8.5× as long) and
 * invites stray words ("you", a repeated sentence); pauses between words stay. */
internal fun speechSpan(first: Int, last: Int, count: Int, rate: Int = 16_000): IntRange =
    if (first < 0) 0 until count
    else maxOf(0, first - rate * SPEECH_LEAD_MS / 1000) until minOf(count, last + rate * SPEECH_TAIL_MS / 1000)

/** Voiced 40 ms blocks less than SPEECH_GAP_MS apart form a stretch, which is speech once it holds SPEECH_MIN_MS of
 * voice. A click, a knock or the tap on ✓ (one or two loud blocks) away from the speech never is, so it doesn't stretch
 * what Whisper hears; any word is longer. */
internal const val SPEECH_GAP_MS = 300
internal const val SPEECH_MIN_MS = 120

/** Where speech starts ([first], -1 for none yet) and ends ([last]) in a recording, fed its blocks in order. */
internal class SpeechEdges(private val rate: Int = 16_000) {
    var first = -1
        private set
    var last = 0
        private set
    private var start = -1
    private var end = 0
    private var voice = 0
    fun block(at: Int, n: Int, voiced: Boolean) {
        if (!voiced) return
        if (start < 0 || at - end > rate * SPEECH_GAP_MS / 1000) { start = at; voice = 0 }
        voice += n; end = at + n
        if (voice >= rate * SPEECH_MIN_MS / 1000) { if (first < 0) first = start; last = end }
    }
}

/** Fase 2 step 1 (2026-12 swarm): seal a dictation into segments at real pauses while recording continues, so
 * earlier speech decodes while the person is still talking and no dictation is capped at the old 60 s buffer.
 * Desktop seals pause chunks the same way (src/transcription/engine/pause_segmenter.rs). Pure and block-fed
 * like [SpeechEdges]: [block] returns true once, when the segment ending at this block should be handed to the
 * transcriber; the caller then resets the buffer and this segmenter. Conservative on purpose: a short
 * dictation (or one without a real pause) never seals and takes exactly the old single-decode path.
 * The hard bound is 30 s, within Cohere's single 30-35 s window (longer audio it splits internally without
 * overlap); the recorder cuts continuous speech at its quietest 100 ms window before this bound and carries
 * the suffix into the next segment, so a word is not split at an arbitrary block. */
internal const val SEGMENT_PAUSE_MS = 700
internal const val SEGMENT_MIN_MS = 6_000
/** The first segment may seal after [SEGMENT_FIRST_MIN_MS], so a pause in a short dictation gives an early
 * preview; later segments keep [SEGMENT_MIN_MS] so they decode in comfortable batches. */
internal const val SEGMENT_FIRST_MIN_MS = 3_000
internal const val SEGMENT_HARD_MS = 30_000
/** Past this much sealed-but-undecoded audio, further segments stop being decoded live (their PCM waits
 * as pending chunks and is drained in order once the transcriber catches up, or decoded at the end). */
internal const val SEGMENT_BACKLOG_MS = 20_000
/** Hard memory bound for pending segment PCM (about three minutes of 16 kHz mono): far beyond normal use,
 * it stops a dictation whose decoder has fallen minutes behind rather than letting memory grow without bound. */
internal const val SEGMENT_PENDING_MAX_MS = 180_000

internal class PauseSegmenter(private val rate: Int = 16_000, private val pauseMs: Int = SEGMENT_PAUSE_MS,
                              private val minMs: Int = SEGMENT_MIN_MS, private val hardMs: Int = SEGMENT_HARD_MS,
                              private val firstMinMs: Int = SEGMENT_FIRST_MIN_MS) {
    private var voiced = 0
    private var lastVoicedEnd = 0
    private var sealed = false
    /** Whether the latest seal was the hard duration bound rather than a pause. */
    var lastWasHard = false
        private set

    /** Feed one block starting at segment-local sample [at]; true when the segment should seal at its end. */
    fun block(at: Int, n: Int, isVoiced: Boolean): Boolean {
        lastWasHard = false
        if (isVoiced) {
            voiced += n
            lastVoicedEnd = at + n
        }
        val end = at + n
        // The hard bound only seals speech: an all-silence stretch seals nothing (the recorder discards it
        // at the buffer bound instead of queueing a decode of nothing).
        if (voiced > 0 && end >= rate.toLong() * hardMs / 1000) {
            lastWasHard = true
            sealed = true
            return true
        }
        val paused = voiced > 0 && end - lastVoicedEnd >= rate.toLong() * pauseMs / 1000
        val minimum = if (sealed) minMs else firstMinMs
        return if (paused && end >= rate.toLong() * minimum / 1000) {
            sealed = true
            true
        } else false
    }

    fun reset() {
        voiced = 0
        lastVoicedEnd = 0
        lastWasHard = false
    }
}

/** Fase 2 step 2: the raw words of every segment decoded so far, in spoken order. Blank and failed
 * segments contribute nothing. The seam between two segments is repaired (dangling period, artificial
 * capital) so the preview and the final assembly never disagree. */
internal fun joinedSegments(heards: List<Heard>, options: SpeechOptions? = null): String {
    val texts = heards.mapNotNull { it.text }.filter { it.isNotBlank() }
    if (texts.isEmpty()) return ""
    val terms = options?.let { it.vocabulary + it.hints } ?: emptyList()
    val language = options?.let { if (it.translate) "en" else it.spoken.code }
    return SegmentJoiner.joinAll(texts, terms, language)
}

/** Whether a silent final segment can be skipped: only once a voiced segment was sealed before it, so a short
 * dictation with no seal still decodes whatever the edge detector saw. */
internal fun skipFinalSegment(segFirst: Int, sealedAny: Boolean) = segFirst < 0 && sealedAny

/** The options segments' text is formatted and inserted in: the language Automatic listens for the language
 * chose, from the latest segment that chose one (else the first that did, else the dictation's own). */
internal fun segmentOptions(base: SpeechOptions, heards: List<Heard>): SpeechOptions {
    val spoken = heards.lastOrNull { it.spoken != null }?.spoken ?: heards.firstNotNullOfOrNull { it.spoken }
    return spoken?.let(base::writtenIn) ?: base
}

/** Labs › Dictation › Speech recognizer for apps: a recording nobody stops with ✓ ends by itself [quietMs] after
 * the speech ([SpeechEdges]) ends, or [waitMs] in when no speech came by then. */
internal class SpeechEnd(private val quietMs: Int, private val waitMs: Int, private val rate: Int = 16_000) {
    /** Whether a recording [count] samples long, its speech where [edges] puts it, has ended. */
    fun reached(edges: SpeechEdges, count: Int) =
        if (edges.first < 0) count >= rate.toLong() * waitMs / 1000
        else count - edges.last >= rate.toLong() * quietMs / 1000
}

/** A microphone's own noise never reads exactly 0, so this long a run of nothing but zero samples, before any other,
 * means the phone muted the capture (Samsung's Modes and Routines when Hex isn't allowed, Android's microphone access
 * switch): the recorder starts and reports recording, but every buffer is silence. */
internal const val SILENCED_MS = 1000

/** Said instead of "No speech heard" when [Silenced] ends a dictation. */
internal const val MIC_MUTED_NOTE = "The phone muted the microphone"

/** A read error cut the capture short after some audio: what was heard still transcribes, and says so. */
internal const val RECORDING_INTERRUPTED_NOTE = "Recording interrupted"

/** One sealed segment failed to decode while the rest did: the text has a hole there, and says so. */
internal const val SEGMENT_FAILED_NOTE = "A segment couldn't be transcribed"

/** Whether a recording has so far read only exact zeros for [SILENCED_MS], fed its samples in order (leaving out the
 * head Labs › Dictation sounds zeroes itself). Once one sample isn't 0 it never is. */
internal class Silenced(private val rate: Int = 16_000) {
    private var zeros = 0
    private var live = false
    fun block(pcm: ShortArray, from: Int, to: Int): Boolean {
        if (live) return false
        for (i in from until to) if (pcm[i].toInt() != 0) { live = true; return false }
        zeros += to - from
        return zeros >= rate * SILENCED_MS / 1000
    }
}

/** Names a dictation's decode to whisper.cpp, in this process (Home and the keyboard share the model). */
private val jobs = AtomicLong()

/** Where a dictation was made, for Labs › Diagnostics' last dictation. */
internal enum class DictationPlace { Keyboard, Home, QuickSettings, SpeechRequest, Recognizer }

/** The speech model when ✓ was tapped: loaded before the dictation, loaded while the person spoke, still loading
 * (ready [DictationTimes.modelReadyMs] after ✓), loaded by the decode itself after ✓, or not known. */
internal enum class ModelAtTick { Loaded, LoadedWhileSpeaking, Loading, LoadedAfter, Unknown }

/** [ModelAtTick] from the times (System.nanoTime) of ✓ ([tick]) and of the model's load ahead of the dictation
 * ([prepared], 0 when it never finished), whether that load read the model ([prepareLoaded]), and whether the
 * decode had to load it ([decodeLoaded]). */
internal fun modelAtTick(tick: Long, prepared: Long, prepareLoaded: Boolean, decodeLoaded: Boolean) = when {
    decodeLoaded -> ModelAtTick.LoadedAfter
    prepared == 0L -> ModelAtTick.Unknown
    prepareLoaded && tick != 0L && prepared > tick -> ModelAtTick.Loading
    prepareLoaded -> ModelAtTick.LoadedWhileSpeaking
    else -> ModelAtTick.Loaded
}

/** The last dictation that reached a speech model, for Labs › Diagnostics: durations only, never what was said or typed.
 * Times are ms after ✓ (after recording stopped at a surface's duration bound, [tick] false); [insertedMs] is null
 * when no text went in. [timings] are whisper.cpp's (Whisper.timings; null when today's model didn't run, since the
 * faster model gives no split), [cpuMs] the process's processor time during the decode (-1: unreadable), [ran] the
 * model that wrote the text, [threads] the threads it ran on (0: not known) and [choice] the language Labs › Automatic
 * listens for the language chose (null with the lab off). */
internal class DictationTimes(val place: DictationPlace, val recordedMs: Long, val keptMs: Long, val model: ModelAtTick,
                              val modelReadyMs: Long, val tick: Boolean, val stoppedMs: Long, val decodeStartedMs: Long,
                              val decodeEndedMs: Long, val insertedMs: Long?, val cpuMs: Long, val timings: LongArray?,
                              val ran: RanOn = RanOn.Standard, val threads: Int = 0, val choice: LanguageChoice? = null,
                              /** Time spent decoding, summed across live segments; unlike the start/end span it excludes
                               * the time between them spent recording. */
                              val decodeWallMs: Long = decodeEndedMs - decodeStartedMs)

/** Held in memory only, so it goes when Hex's process ends; Home and the keyboard share the process. */
internal val lastDictation = MutableStateFlow<DictationTimes?>(null)

// The IME calls start/finish/cancel on the main thread. One worker records, another transcribes,
// so a dictation can start while the one before is still transcribing (as desktop Hex queues
// them); results are inserted in the order they were spoken. Every posted result belongs to its
// original ticket, including failures.
internal class MicCapture(
    /** Reads Labs › Dictation sounds at each start. */
    private val context: Context,
    private val recognizer: Recognizer,
    private val place: DictationPlace,
    private val update: (SpeechPhase, String?) -> Unit,
    private val meter: (Float) -> Unit,
    /** The text, what was heard, the options it was written with, the field number [start] was given and
     * this dictation's job (its identity for previews and completions). */
    private val insert: (String, String, SpeechOptions, Int, Long) -> Unit,
    /** Speech began in a recording started with a [SpeechEnd] (Labs › Dictation › Speech recognizer for apps). */
    private val speaking: () -> Unit = {},
    /** Fase 2 steps 2-3: a preview of the segments decoded so far (formatted joined raw text), the field
     * number [start] was given, the language it was written in ("en" when translated) and the job, while
     * recording continues. The surface shows it in its strip and, when its field still matches, as composing text. */
    private val partial: (String, Int, String?, Long) -> Unit = { _, _, _, _ -> },
    /** A dictation drained from the queue: its job and whether text went in. Failures and discards report
     * false, so a surface can take its preview back out of the field (Fase 2 step 3 cleanup). */
    private val completed: (Long, Boolean) -> Unit = { _, _ -> },
    /** Whether this dictation's decode time may be counted for the usage study (the keyboard surface gates
     * it on its field/incognito state; other places never count). */
    private val decodeGate: () -> Boolean = { true },
    /** Total recording bound in ms for surfaces with no [SpeechEnd] of their own (0: unbounded, the keyboard). */
    private val maxDurationMs: Long = 0,
) {
    private class Ticket(val options: SpeechOptions, val field: Int, val end: SpeechEnd?, val audio: Context?) {
        val job = jobs.incrementAndGet()
        @Volatile var finish = false
        @Volatile var cancelled = false
        /** The keyboard's field went away: its notes aren't shown in the next one. */
        var left = false
        var done = false
        var note: String? = null
        var text: String? = null
        /** What the model heard, before formatting: Labs › Learn from my fixes follows the raw words. */
        var heard: String? = null
        /** [options] in the language Labs › Automatic listens for the language chose for it, once decoded. */
        var written: SpeechOptions? = null
        // Labs › Diagnostics' last dictation: System.nanoTime of each step (0: not reached) and sample counts.
        @Volatile var tickAt = 0L
        var preparedAt = 0L
        var prepareLoaded = false
        var stoppedAt = 0L
        var recorded = 0
        var kept = 0
        var spent: SpeechModel.Spent? = null
        // Labs › Dictation sounds, as it was when the dictation started: whether it plays them, the start sound's length
        // plus START_GUARD_EXTRA_MS, whether the start sound is still to play or be dropped, when the zeroed head of the
        // recording ends (uptime ms: when the start sound played plus that guard; 0: nothing to zero), whether the start
        // sound played, when the stop sound played (uptime ms, 0: not) and whether the dictation failed (the error sound).
        var sounds = false
        var guardMs = 0L
        @Volatile var startPending = false
        @Volatile var muteEndsAt = 0L
        @Volatile var startSounded = false
        var stopSoundAt = 0L
        var failed = false
        /** Fase 2: raw results of segments sealed mid-recording, in spoken order (guarded by itself). The
         * final segment joins them at ✓; short dictations seal none and this stays empty. */
        val segmentHeards = mutableListOf<Heard>()
        /** PCM of each sealed segment, aligned with [segmentHeards], so doubtful seams can be decoded again
         * together at the end; released with the ticket after its text went in. */
        val segmentAudio = mutableListOf<ShortArray?>()
        /** Kept samples across sealed segments, so Diagnostics' kept time spans the whole dictation. */
        @Volatile var segmentKept = 0
        /** At least one voiced segment was sealed, queued or held for the end; a silent final segment isn't decoded. */
        var sealedAny = false
        /** Segment PCM waiting behind the backlog bound, drained in order once the transcriber catches up. */
        val pendingChunks = mutableListOf<ShortArray>()
        /** Whether a transcriber task is already draining [pendingChunks] for this dictation. */
        var drainScheduled = false
        /** Samples sealed but not yet decoded (queued jobs' PCM plus [pendingChunks]). */
        var backlogSamples = 0
        /** Decode times accumulated over sealed segments, so Diagnostics/Usage/ModelChoice see the whole
         * dictation's decode, not only its last segment's. */
        var segDecodeFirstAt = 0L
        var segDecodeMs = 0L
        var segCpuMs = -1L
        var segLoaded = false
    }
    private val main = Handler(Looper.getMainLooper())
    // The recorder runs at urgent-audio priority: since Fase 2 segments decode while recording, its
    // 40 ms reads must win over the decode workers or audio is lost silently. The transcriber stays at
    // default priority on purpose: the ggml pool it spawns inherits its creator's priority, and decode
    // speed matters more than preempting a recorder that mostly blocks on read anyway.
    private val recorder = Executors.newSingleThreadExecutor { runnable ->
        object : Thread(runnable, "Hex dictation") {
            override fun run() {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO)
                super.run()
            }
        }
    }
    private val transcriber = Executors.newSingleThreadExecutor { Thread(it, "Hex transcription") }
    /** The dictation holding the microphone. */
    private var active: Ticket? = null
    /** Dictations that stopped recording, oldest first, until their text is inserted. */
    private val queue = ArrayDeque<Ticket>()
    /** The dictation Whisper is decoding, so discarding it stops the decode. */
    @Volatile private var decoding: Ticket? = null
    @Volatile var phase = SpeechPhase.Idle
        private set
    /** Whether a new dictation can start: nothing holds the microphone. */
    val canStart get() = active == null

    /** [field]: the keyboard's number for the field it is spoken in, handed back with the text. [end]: the recording
     * also stops by itself once the speech ends (null: only ✓ or [maxDurationMs] ends it). [audio]: the context the
     * microphone is opened with, so Android counts it for the app that asked (null: Hex's own). */
    fun start(options: SpeechOptions, field: Int = 0, end: SpeechEnd? = null, audio: Context? = null) {
        if (active != null) return
        val ticket = Ticket(options, field, end, audio)
        DictationSounds.prepare(context)?.let { ticket.sounds = true; ticket.guardMs = it; ticket.startPending = true }
        active = ticket
        publish(SpeechPhase.Opening)
        // The model loads while the person speaks, not after they let go.
        transcriber.execute {
            try {
                if (!ticket.cancelled) { ticket.prepareLoaded = recognizer.prepare(ticket.options); ticket.preparedAt = System.nanoTime() }
            } catch (_: Throwable) {}
        }
        recorder.execute {
            try {
                record(ticket)
            } catch (_: SecurityException) {
                complete(ticket, "Allow the microphone in Erex", failed = true)
            } catch (_: Exception) {
                complete(ticket, "Microphone unavailable. Try again.", failed = true)
            }
        }
    }

    /** ✓, a hold's release, or the keyboard hiding with its field still there: the microphone stops now and what
     * was heard is transcribed. */
    fun finish() {
        val ticket = active ?: return
        if (ticket.tickAt == 0L) ticket.tickAt = System.nanoTime()
        ticket.finish = true
        publish(SpeechPhase.Transcribing)
    }

    /** The ✕: discards the dictation recording now, else the ones still transcribing. Earlier
     * dictations still arrive when a later one is discarded while it records. */
    fun cancelLatest() {
        val ticket = active
        if (ticket != null) {
            // Like the stop sound, only once the start sound has played.
            if (ticket.sounds && ticket.startSounded) DictationSounds.play(SoundCue.Cancel)
            ticket.cancelled = true
            active = null
            if (decoding === ticket) recognizer.abort(ticket.job)
            notifyCompleted(ticket, inserted = false)
            publish(current())
        } else cancel(sound = true)
    }

    /** The keyboard's field went away: a recording stops as with ✓ and is still transcribed, and nothing of it is shown
     * in the next field; [insert] gets each text with its old field number, so the keyboard keeps it rather than type it. */
    fun leave() {
        queue.forEach { it.left = true }
        active?.let { it.left = true; finish() }
    }

    /** Nothing recording or transcribing goes in: Next keyboard, Home or the Quick Settings sheet closing. A decode in progress stops too, or the next dictation's load and decode would wait for it. */
    fun cancel(sound: Boolean = false) {
        // Labs › Dictation sounds: the cancel sound only when the person discards a dictation (✕, Cancel, Home's pages)
        // and something was discarded; Hex closing, the screen going off or a field going away discard silently.
        // A recording counts once its start sound played, like the stop sound; a transcribing one already sounded both.
        val discarded = active?.takeIf { it.startSounded } ?: queue.firstOrNull()
        if (sound && discarded?.sounds == true) DictationSounds.play(SoundCue.Cancel)
        val gone = listOfNotNull(active) + queue.toList()
        active?.cancelled = true
        active = null
        queue.forEach { it.cancelled = true }
        queue.clear()
        decoding?.takeIf { it.cancelled }?.let { recognizer.abort(it.job) }
        gone.forEach { notifyCompleted(it, inserted = false) }
        publish(SpeechPhase.Idle)
    }

    /** Tells the surface a dictation ended without (or with) text going in, so it can take back any
     * in-field preview of a dictation that will never be inserted. */
    private fun notifyCompleted(ticket: Ticket, inserted: Boolean) {
        try { completed(ticket.job, inserted) } catch (_: Exception) {}
    }

    /** Folds one segment decode's times into the ticket's totals (see [Ticket.segDecodeFirstAt]). */
    private fun accumulateSpent(ticket: Ticket, spent: SpeechModel.Spent?) {
        if (spent == null) return
        synchronized(ticket) {
            if (ticket.segDecodeFirstAt == 0L || spent.startedAt < ticket.segDecodeFirstAt)
                ticket.segDecodeFirstAt = spent.startedAt
            ticket.segDecodeMs += spent.decodeMs
            ticket.segCpuMs = if (ticket.segCpuMs < 0 || spent.cpuMs < 0) -1L else ticket.segCpuMs + spent.cpuMs
            ticket.segLoaded = ticket.segLoaded || spent.loaded
        }
    }

    fun close() { cancel(); recorder.shutdownNow(); transcriber.shutdownNow() }

    private fun current() = when {
        active != null -> phase.takeIf { it == SpeechPhase.Opening || it == SpeechPhase.Listening } ?: SpeechPhase.Listening
        queue.isNotEmpty() -> SpeechPhase.Transcribing
        else -> SpeechPhase.Idle
    }

    private fun publish(value: SpeechPhase, note: String? = null) {
        phase = value
        update(value, note)
    }

    /** A dictation ends: recording stopped with nothing to transcribe, or its text is ready. */
    private fun complete(ticket: Ticket, note: String? = null, text: String? = null, heard: String? = null,
                         written: SpeechOptions? = null, failed: Boolean = false) = main.post {
        if (active === ticket) active = null
        if (ticket.cancelled) { publish(current()); return@post }
        ticket.done = true; ticket.note = note; ticket.text = text; ticket.heard = heard; ticket.written = written
        ticket.failed = failed
        if (ticket !in queue) queue.addLast(ticket)
        var shown: String? = null
        while (queue.firstOrNull()?.done == true) {
            val next = queue.removeFirst()
            if (!next.left) shown = next.note ?: shown
            next.text?.let { insert(it, next.heard ?: it, next.written ?: next.options, next.field, next.job) }
            notifyCompleted(next, inserted = next.text != null)
            sound(next)
            next.spent?.let {
                val times = durations(next, it, if (next.text != null) System.nanoTime() else 0L)
                lastDictation.value = times
                // The usage study's decode timing: durations only, only where the surface gates it in
                // (the keyboard's field/incognito state) and only for the keyboard's own dictations.
                if (place == DictationPlace.Keyboard && decodeGate())
                    try { Usage.dictationDecode(times.decodeWallMs) } catch (_: Exception) {}
                // Labs › Pick the English model for this phone: numbers only, and never at a dictation's cost.
                try { recognizer.timed(times, next.options) } catch (_: Exception) {}
            }
        }
        publish(current(), shown)
    }

    /** Labs › Dictation sounds once [ticket]'s outcome is shown: the error sound for a failure, and done for text that
     * went in [DONE_AFTER_STOP_MS] or more after the stop sound. Neither plays while another dictation records, which
     * would hear it. */
    private fun sound(ticket: Ticket) {
        if (!ticket.sounds || active != null) return
        when {
            ticket.failed -> DictationSounds.play(SoundCue.Error)
            ticket.text != null && ticket.stopSoundAt != 0L &&
                SystemClock.uptimeMillis() - ticket.stopSoundAt >= DONE_AFTER_STOP_MS -> DictationSounds.play(SoundCue.Done)
        }
    }

    /** The start sound played at [at] (uptime ms), or never (null): the recorder zeroes up to its end and the guard, and
     * stops zeroing everything it reads. */
    private fun startPlayed(ticket: Ticket, at: Long?) {
        if (at != null) { ticket.muteEndsAt = at + ticket.guardMs; ticket.startSounded = true }
        ticket.startPending = false
    }

    /** [ticket]'s durations once its text went in at [inserted] (0: no text). Arithmetic only. */
    private fun durations(ticket: Ticket, spent: SpeechModel.Spent, inserted: Long): DictationTimes {
        val base = if (ticket.tickAt != 0L) ticket.tickAt else ticket.stoppedAt
        fun ms(at: Long) = (at - base) / 1_000_000
        return DictationTimes(place, ticket.recorded * 1000L / 16_000, ticket.kept * 1000L / 16_000,
            modelAtTick(ticket.tickAt, ticket.preparedAt, ticket.prepareLoaded, spent.loaded),
            if (ticket.preparedAt != 0L) ms(ticket.preparedAt) else 0,
            ticket.tickAt != 0L, ms(ticket.stoppedAt), ms(spent.startedAt), ms(spent.endedAt),
            if (inserted != 0L) ms(inserted) else null, spent.cpuMs, spent.timings, spent.ran, spent.threads, spent.choice,
            spent.decodeMs)
    }

    /** Re-decodes pause seams that are likely artifacts of decoding segments in isolation: a sealed chunk
     * ending in `?` (it may only have sounded complete before the words after it), and a failed/empty
     * segment with neighbours. Each window is decoded as one clip; if it still ends in `?` and more pieces
     * follow, it grows through the next piece. Never loses cached words: a failed or empty re-decode keeps
     * the pieces it had, after one last-resort attempt on all kept audio (desktop's full-clip fallback). */
    private fun redecodeSeams(ticket: Ticket, pieces: List<SegmentPiece>): List<Heard> {
        if (pieces.isEmpty()) return emptyList()
        val resolved = pieces.map { it.heard }.toMutableList()
        val texts = pieces.map { it.heard.text.orEmpty() }.toMutableList()
        val gaps = pieces.indices.filter { texts[it].isBlank() && pieces[it].pcm != null }
        val initial = SegmentSeams.windows(texts, gaps)
        if (initial.isEmpty()) return resolved
        val queued = ArrayDeque(initial)
        var fullTried = false
        while (queued.isNotEmpty()) {
            if (ticket.cancelled) return resolved
            var window = queued.removeFirst()
            var attempts = 0
            var text: String? = null
            while (attempts <= pieces.size) {
                val audio = SegmentSeams.audio(pieces, window) ?: break
                val heard = try {
                    recognizer.decode(audio, audio.size, ticket.options, ticket.job)
                } catch (_: Throwable) { null }
                accumulateSpent(ticket, recognizer.spent(ticket.job))
                if (ticket.cancelled) return resolved
                val candidate = heard?.text?.trim()
                if (candidate.isNullOrEmpty()) break
                if (window.end < pieces.size && SegmentSeams.asksAtSeam(candidate)) {
                    val grown = SegmentSeams.grow(window, queued)
                    if (grown.end <= window.end) break
                    window = grown
                    attempts++
                    continue
                }
                text = candidate
                break
            }
            if (text != null) {
                val original = resolved[window.start]
                resolved[window.start] = Heard(text, null, original.spoken)
                for (i in window.start + 1 until window.end) resolved[i] = Heard("", null, null)
                continue
            }
            if (!fullTried) {
                fullTried = true
                val full = SegmentSeams.allAudio(pieces)
                if (full != null) {
                    val heard = try {
                        recognizer.decode(full, full.size, ticket.options, ticket.job)
                    } catch (_: Throwable) { null }
                    accumulateSpent(ticket, recognizer.spent(ticket.job))
                    val fullText = heard?.text?.trim()
                    if (!ticket.cancelled && !fullText.isNullOrEmpty()) {
                        val spoken = pieces.lastOrNull { it.heard.spoken != null }?.heard?.spoken
                        return listOf(Heard(fullText, null, spoken))
                    }
                }
            }
        }
        return resolved
    }

    /** The final decode failed: whatever segments already decoded still go in (with the failure as their
     * note) instead of taking the whole dictation down with the last segment. */
    private fun completeWithPriorOrFail(ticket: Ticket, failedNote: String) {
        val prior = synchronized(ticket.segmentHeards) { ticket.segmentHeards.toList() }
        val options = segmentOptions(ticket.options, prior)
        val joined = joinedSegments(prior, options)
        if (joined.isBlank()) {
            complete(ticket, failedNote, failed = true)
            return
        }
        val text = SpokenText.format(joined, options)
        if (text.isEmpty()) complete(ticket, "No speech heard")
        else complete(ticket, dictationNote(SEGMENT_FAILED_NOTE, prior.firstNotNullOfOrNull { it.note }),
            text, joined, options)
    }

    /** Appends a decoded segment's result and PCM in spoken order. */
    private fun storeSegment(ticket: Ticket, segmentPcm: ShortArray, decoded: Heard) {
        val heard = if (decoded.text == null)
            Heard(null, decoded.note ?: SEGMENT_FAILED_NOTE, decoded.spoken) else decoded
        synchronized(ticket.segmentHeards) {
            ticket.segmentHeards += heard
            ticket.segmentAudio += segmentPcm
        }
    }

    private fun storeFailedSegment(ticket: Ticket, segmentPcm: ShortArray) {
        synchronized(ticket.segmentHeards) {
            ticket.segmentHeards += Heard(null, SEGMENT_FAILED_NOTE)
            ticket.segmentAudio += segmentPcm
        }
    }

    /** Publishes the formatted text decoded so far while recording continues; the surface decides whether
     * its field is still the one spoken in. */
    private fun publishPreview(ticket: Ticket) {
        if (ticket.cancelled || ticket.finish) return
        val soFar = synchronized(ticket.segmentHeards) { ticket.segmentHeards.toList() }
        val opts = segmentOptions(ticket.options, soFar)
        val joined = joinedSegments(soFar, opts)
        if (joined.isBlank()) return
        val formatted = SpokenText.format(joined, opts)
        // The style's trailing full stop is provisional (the text is still growing): every surface shows
        // the same unfinished text without it.
        val preview = SpokenText.provisionalPreview(formatted)
        val language = if (opts.translate) "en" else opts.spoken.code
        if (preview.isNotBlank()) main.post {
            if (active === ticket && !ticket.cancelled && !ticket.finish)
                partial(preview, ticket.field, language, ticket.job)
        }
    }

    /** Decodes one sealed segment on the transcriber thread, then resumes draining any pending chunks. */
    private fun decodeLiveSegment(ticket: Ticket, segmentPcm: ShortArray, paddedSeg: Int) {
        decoding = ticket
        try {
            if (ticket.cancelled) return
            val decodedSeg = recognizer.decode(segmentPcm, paddedSeg, ticket.options, ticket.job)
            accumulateSpent(ticket, recognizer.spent(ticket.job))
            storeSegment(ticket, segmentPcm, decodedSeg)
            publishPreview(ticket)
        } catch (_: Throwable) {
            storeFailedSegment(ticket, segmentPcm)
        } finally {
            synchronized(ticket) { ticket.backlogSamples -= paddedSeg }
            decoding = null
            if (!ticket.cancelled && !ticket.finish) schedulePendingDrain(ticket)
        }
    }

    /** Schedules the single transcriber task that drains [Ticket.pendingChunks] in spoken order. */
    private fun schedulePendingDrain(ticket: Ticket) {
        val should = synchronized(ticket) {
            if (ticket.drainScheduled || ticket.cancelled || ticket.finish || ticket.pendingChunks.isEmpty()) false
            else { ticket.drainScheduled = true; true }
        }
        if (!should) return
        transcriber.execute {
            try {
                drainPending(ticket)
            } finally {
                synchronized(ticket) { ticket.drainScheduled = false }
                // A chunk sealed in the moment the loop found the queue empty still gets its drain.
                schedulePendingDrain(ticket)
            }
        }
    }

    /** Decodes pending chunks in order while recording continues, publishing a preview after each so
     * previews resume once the decoder catches up instead of freezing until ✓. */
    private fun drainPending(ticket: Ticket) {
        decoding = ticket
        try {
            while (!ticket.cancelled && !ticket.finish) {
                val chunk = synchronized(ticket) {
                    if (ticket.pendingChunks.isEmpty()) null else ticket.pendingChunks.removeAt(0)
                } ?: break
                try {
                    val decoded = recognizer.decode(chunk, chunk.size, ticket.options, ticket.job)
                    accumulateSpent(ticket, recognizer.spent(ticket.job))
                    storeSegment(ticket, chunk, decoded)
                    publishPreview(ticket)
                } catch (_: Throwable) {
                    storeFailedSegment(ticket, chunk)
                } finally {
                    synchronized(ticket) { ticket.backlogSamples -= chunk.size }
                }
            }
        } finally {
            decoding = null
        }
    }

    /** Recording stopped with audio to transcribe: queue it behind earlier dictations. [note] goes with its text.
     * [skipFinal]: the final segment held no voiced block (the dictation ended right after a seal), so there
     * is nothing in it to decode — decoding silence only risks a hallucinated word joining the text. */
    private fun transcribe(ticket: Ticket, pcm: ShortArray, count: Int, note: String?, skipFinal: Boolean = false) = main.post {
        if (active === ticket) active = null
        if (ticket.cancelled) { publish(current()); return@post }
        queue.addLast(ticket)
        publish(current())
        transcriber.execute {
            // Set before the check: cancel() either sees it and stops the decode, or this sees the ticket cancelled.
            decoding = ticket
            try {
                if (ticket.cancelled) return@execute
                // Segments held back by the backlog bound decode now, in order, ahead of the final segment:
                // still FIFO on this single thread, so their results land after the live ones in spoken order.
                val pending = synchronized(ticket) { ticket.pendingChunks.toList().also { ticket.pendingChunks.clear() } }
                for (chunk in pending) {
                    if (ticket.cancelled) return@execute
                    val decodedChunk = recognizer.decode(chunk, chunk.size, ticket.options, ticket.job)
                    accumulateSpent(ticket, recognizer.spent(ticket.job))
                    val heardChunk = if (decodedChunk.text == null)
                        Heard(null, decodedChunk.note ?: SEGMENT_FAILED_NOTE, decodedChunk.spoken) else decodedChunk
                    synchronized(ticket.segmentHeards) {
                        ticket.segmentHeards += heardChunk
                        ticket.segmentAudio += chunk
                    }
                    synchronized(ticket) { ticket.backlogSamples -= chunk.size }
                }
                val heard = if (skipFinal) Heard("") else recognizer.decode(pcm, count, ticket.options, ticket.job)
                ticket.spent = recognizer.spent(ticket.job)?.let { final ->
                    // The whole dictation's decode span, summed decode time and processor time, not only this last segment's.
                    var firstAt = 0L
                    var segMs = 0L
                    var cpuTotal = -1L
                    var loadedAny = false
                    synchronized(ticket) {
                        firstAt = ticket.segDecodeFirstAt
                        segMs = ticket.segDecodeMs
                        cpuTotal = ticket.segCpuMs
                        loadedAny = ticket.segLoaded
                    }
                    val finalCpu = if (skipFinal) 0L else final.cpuMs
                    SpeechModel.Spent(ticket.job, if (firstAt != 0L) firstAt else final.startedAt, final.endedAt,
                        if (cpuTotal < 0 || finalCpu < 0) -1L else cpuTotal + finalCpu,
                        final.timings, final.loaded || loadedAny, final.ran, final.threads, final.choice,
                        segMs + if (skipFinal) 0L else final.decodeMs)
                }
                if (ticket.cancelled) return@execute
                // Fase 2: segments sealed while recording decoded ahead of this final one (same single
                // transcriber thread, FIFO, so their results are all here). Doubtful pause seams (a chunk
                // ending in `?`, a failed/empty chunk with neighbours) are decoded again as one clip first,
                // so a clause cut at a pause is not left punctuated as a question or with a hole.
                val pieces = synchronized(ticket.segmentHeards) {
                    ticket.segmentHeards.mapIndexed { i, h -> SegmentPiece(h, ticket.segmentAudio.getOrNull(i)) }
                } + SegmentPiece(heard, if (skipFinal) null else pcm)
                val resolved = redecodeSeams(ticket, pieces)
                if (ticket.cancelled) return@execute
                // Join the raw words with seam casing repair and format once, exactly as a one-segment
                // dictation always has. Formatting in the language/labels the segments chose.
                val options = segmentOptions(ticket.options, resolved)
                val joined = joinedSegments(resolved, options)
                if (joined.isEmpty()) {
                    if (heard.text == null && resolved.all { it.text == null }) {
                        val reason = dictationNote(note, heard.note ?: resolved.firstNotNullOfOrNull { it.note })
                        complete(ticket, reason ?: "Couldn’t transcribe. Try again.", failed = true)
                    } else complete(ticket, "No speech heard")
                    return@execute
                }
                val text = SpokenText.format(joined, options)
                if (text.isEmpty()) complete(ticket, "No speech heard")
                else complete(ticket, dictationNote(note, heard.note ?: resolved.firstNotNullOfOrNull { it.note }),
                    text, joined, options)
            } catch (_: UnsatisfiedLinkError) {
                completeWithPriorOrFail(ticket, "Speech model unavailable")
            } catch (_: Exception) {
                completeWithPriorOrFail(ticket, "Couldn’t transcribe. Try again.")
            } finally {
                decoding = null
            }
        }
    }

    // Transient exclusive audio focus pauses/ducks media while listening, VOICE_RECOGNITION selects Android's
    // speech input path, and API 31 setCommunicationDevice routes connected Bluetooth HFP/BLE headsets.
    // Capture dies before inference starts. No audio or transcript is written to storage.
    @SuppressLint("MissingPermission")
    private fun record(ticket: Ticket) {
        if (ticket.cancelled) return
        val rate = 16_000
        val block = rate / 25
        val minBuffer = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(minBuffer > 0)
        val pcm = ShortArray(rate * 60)
        val audioManager = context.getSystemService(AudioManager::class.java)
        val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build())
            .setOnAudioFocusChangeListener {}
            .build()
        var hasFocus = false
        var routedBt = false
        val record = AudioRecord.Builder()
            .apply { ticket.audio?.let { setContext(it) } }
            .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            // Four seconds, so the reader can fall behind while an earlier dictation (or a sealed
            // segment) transcribes on the fast cores.
            .setBufferSizeInBytes(maxOf(minBuffer, rate * 4 * 2)).build()
        // Fase 2: the buffer holds one segment at a time (sealed at a pause, below), so its 60 s is a
        // per-segment bound, not a dictation cap. [edges]/count-for-end stay over the whole dictation;
        // segEdges/segCount reset per segment.
        var segCount = 0
        var totalCount = 0
        var voiced = 0
        val edges = SpeechEdges(rate)
        var segEdges = SpeechEdges(rate)
        val segmenter = PauseSegmenter(rate)
        var lastUpdate = 0L
        var recordingStarted = 0L
        val silence = Silenced(rate)
        var silenced = false
        var interrupted = false
        var spoke = false
        try {
            check(record.state == AudioRecord.STATE_INITIALIZED)
            if (!ticket.cancelled && !ticket.finish) {
                hasFocus = runCatching {
                    audioManager?.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                }.getOrDefault(false)
                val btComm = runCatching {
                    audioManager?.availableCommunicationDevices?.firstOrNull {
                        it.type == AudioDeviceInfo.TYPE_BLE_HEADSET || it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                    }
                }.getOrNull()
                if (btComm != null) {
                    routedBt = runCatching { audioManager?.setCommunicationDevice(btComm) == true }.getOrDefault(false)
                    runCatching {
                        audioManager?.getDevices(AudioManager.GET_DEVICES_INPUTS)?.firstOrNull {
                            it.type == AudioDeviceInfo.TYPE_BLE_HEADSET || it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                        }?.let(record::setPreferredDevice)
                    }
                }
                record.startRecording()
                recordingStarted = SystemClock.uptimeMillis()
                check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                main.post {
                    if (active === ticket && !ticket.finish) {
                        publish(SpeechPhase.Listening)
                        // Labs › Dictation sounds: the microphone is open. What it hears of this is zeroed below.
                        // A start sound still waiting for its set is dropped once the dictation stopped or was discarded,
                        // so it never plays after the microphone closed.
                        if (ticket.sounds) DictationSounds.play(SoundCue.Start,
                            wanted = { active === ticket && !ticket.finish && !ticket.cancelled }) { at -> startPlayed(ticket, at) }
                    } else ticket.startPending = false
                }
            }
            var emptyReads = 0
            while (!ticket.finish && !ticket.cancelled && !silenced) {
                val n = record.read(pcm, segCount, minOf(block, pcm.size - segCount), AudioRecord.READ_BLOCKING)
                if (n == 0) {
                    if (++emptyReads <= 10) continue
                    if (totalCount > 0) { interrupted = true; break }
                    error("AudioRecord returned 0")
                }
                if (n < 0) {
                    if (totalCount > 0) { interrupted = true; break }
                    error("AudioRecord read error: $n")
                }
                emptyReads = 0
                // The start sound and START_GUARD_EXTRA_MS after it are silence to Whisper (0 with the lab off).
                // [muted] counts samples from recording start (global); the buffer is segment-local, so the
                // still-muted part of this block is what remains of it against [totalCount] — never reapplied
                // to later segments, whose first samples are real speech.
                val muted = startMuteSamples(ticket.startPending, ticket.muteEndsAt, recordingStarted, rate)
                val mutedLeft = (muted - totalCount).coerceIn(0, n)
                if (mutedLeft > 0) pcm.fill(0, segCount, segCount + mutedLeft)
                val heardFrom = segCount + mutedLeft
                if (heardFrom < segCount + n && silence.block(pcm, heardFrom, segCount + n)) silenced = true
                var energy = 0.0
                for (i in segCount until segCount + n) energy += pcm[i].toDouble() * pcm[i]
                val rms = sqrt(energy / n) / 32768.0
                val isVoiced = rms > .004
                if (isVoiced) voiced += n
                edges.block(totalCount, n, isVoiced)
                segEdges.block(segCount, n, isVoiced)
                val seal = segmenter.block(segCount, n, isVoiced)
                segCount += n
                totalCount += n
                // Seal at a real pause (or the hard bound): decode this segment on the transcriber while
                // recording continues into the reused buffer. The copy is trimmed exactly as the final
                // segment always was, margins included.
                if (seal && !ticket.finish && !ticket.cancelled && !silenced) {
                    // A segment SpeechEdges never saw speech in is discarded, not decoded: silence in,
                    // hallucination risk out (a sealed pause segment always has edges; a hard-bound
                    // all-quiet stretch may not). A hard-bound cut falls in the quietest 100 ms window
                    // before the bound; the suffix after it starts the next segment, so no audio is lost.
                    val hard = segmenter.lastWasHard
                    val cut = if (hard && segEdges.first >= 0)
                        quietestCut(pcm, segCount, rate, minStart = segEdges.first) else segCount
                    val tail = if (cut in 0 until segCount) pcm.copyOfRange(cut, segCount) else ShortArray(0)
                    if (segEdges.first >= 0) {
                        val segEnd = cut
                        val span = speechSpan(segEdges.first, minOf(segEdges.last, segEnd), segEnd, rate)
                        val keptSeg = span.last + 1 - span.first
                        ticket.segmentKept += keptSeg
                        val paddedSeg = maxOf(keptSeg, rate + rate / 10)
                        val segmentPcm = ShortArray(paddedSeg)
                        pcm.copyInto(segmentPcm, 0, span.first, span.last + 1)
                        if (Log.isLoggable(LOG_TAG, Log.DEBUG))
                            Log.d(LOG_TAG, "sealed segment $keptSeg samples at $totalCount, dictation continues")
                        val (hold, overflow) = synchronized(ticket) {
                            ticket.sealedAny = true
                            val behind = ticket.backlogSamples
                            val holdPending = ticket.pendingChunks.isNotEmpty() ||
                                behind > rate.toLong() * SEGMENT_BACKLOG_MS / 1000
                            if (holdPending) {
                                val pendingSamples = ticket.pendingChunks.sumOf { it.size.toLong() }
                                val over = pendingSamples + paddedSeg > rate.toLong() * SEGMENT_PENDING_MAX_MS / 1000
                                ticket.pendingChunks += segmentPcm
                                ticket.backlogSamples += paddedSeg
                                holdPending to over
                            } else {
                                ticket.backlogSamples += paddedSeg
                                false to false
                            }
                        }
                        when {
                            overflow -> {
                                // The decoder has fallen minutes behind: stop recording rather than let pending
                                // PCM grow without bound. Everything heard is still decoded and inserted.
                                interrupted = true
                                ticket.finish = true
                                if (ticket.tickAt == 0L) ticket.tickAt = System.nanoTime()
                            }
                            hold -> schedulePendingDrain(ticket)
                            else -> transcriber.execute { decodeLiveSegment(ticket, segmentPcm, paddedSeg) }
                        }
                    }
                    segCount = 0
                    segEdges = SpeechEdges(rate)
                    segmenter.reset()
                    if (tail.isNotEmpty()) {
                        if (Log.isLoggable(LOG_TAG, Log.DEBUG))
                            Log.d(LOG_TAG, "carrying ${tail.size} samples into the next segment")
                        tail.copyInto(pcm, 0)
                        segCount = tail.size
                        val carried = SpeechEdges(rate)
                        var at = 0
                        while (at < tail.size) {
                            val n = minOf(block, tail.size - at)
                            var energy = 0.0
                            for (i in at until at + n) energy += tail[i].toDouble() * tail[i]
                            val isVoiced = sqrt(energy / n) / 32768.0 > .004
                            carried.block(at, n, isVoiced)
                            segmenter.block(at, n, isVoiced)
                            at += n
                        }
                        segEdges = carried
                    }
                }
                // A stretch the segmenter never seals (no voice at all) fills the buffer: discard it and
                // keep listening rather than stalling on a zero-length read.
                if (segCount >= pcm.size) {
                    segCount = 0
                    segEdges = SpeechEdges(rate)
                    segmenter.reset()
                }
                if (maxDurationMs > 0 && totalCount >= rate.toLong() * maxDurationMs / 1000) {
                    if (ticket.tickAt == 0L) ticket.tickAt = System.nanoTime()
                    break
                }
                val end = ticket.end
                if (end != null) {
                    if (!spoke && edges.first >= 0) {
                        spoke = true
                        main.post { if (active === ticket && !ticket.cancelled) speaking() }
                    }
                    // The speech ended: stopped as with ✓, which Diagnostics' last dictation counts it as.
                    if (end.reached(edges, totalCount)) { if (ticket.tickAt == 0L) ticket.tickAt = System.nanoTime(); break }
                }
                val now = SystemClock.elapsedRealtime()
                if (now - lastUpdate >= 75) {
                    lastUpdate = now
                    main.post { if (active === ticket && phase == SpeechPhase.Listening) meter(rms.toFloat()) }
                }
            }
        } finally {
            try {
                if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) record.stop()
            } finally {
                try { record.release() } finally {
                    if (routedBt) runCatching { audioManager?.clearCommunicationDevice() }
                    if (hasFocus) runCatching { audioManager?.abandonAudioFocusRequest(focusRequest) }
                }
            }
        }
        ticket.stoppedAt = System.nanoTime()
        // Labs › Dictation sounds: the stop sound once the microphone is closed, so the recording never holds it; a
        // dictation whose start sound never played (stopped before the microphone opened) stays silent.
        if (ticket.sounds && !ticket.cancelled) main.post {
            if (ticket.startSounded && !ticket.cancelled) { ticket.stopSoundAt = SystemClock.uptimeMillis(); DictationSounds.play(SoundCue.Stop) }
        }
        ticket.recorded = totalCount
        // The final (possibly only) segment is whatever followed the last sealed pause, in the reused buffer.
        val span = speechSpan(segEdges.first, segEdges.last, segCount, rate)
        // Only with "setprop log.tag.HexSpeech DEBUG": how much audio arrived, never the audio or its words.
        if (Log.isLoggable(LOG_TAG, Log.DEBUG)) Log.d(LOG_TAG, "captured $totalCount samples, $voiced voiced, final kept ${span.first}..${span.last + 1}")
        if (ticket.cancelled) return
        // A muted capture stops at once with its own note, rather than listening on and reading as a quiet room.
        if (silenced) {
            complete(ticket, MIC_MUTED_NOTE, failed = true)
            return
        }
        if (voiced < rate / 10 || totalCount < rate / 4) {
            complete(ticket, "No speech heard")
            return
        }
        // Whisper hears the speech and its margins, at least 1.1 s (zeros after it, as before). Sealed
        // segments already decoded ahead of this one join its text in transcribe(); there is no longer
        // a 1-minute stop: the buffer bound is per segment, and the segmenter seals long before it.
        // A final segment with no voiced block at all (the dictation ended right after a seal, the
        // SpeechEnd routine case) is not decoded: the sealed segments already say everything.
        // Sealed segments may still be decoding on the transcriber when the final silent segment is judged, so
        // check the synchronous seal flag rather than what has finished landing in segmentHeards.
        val skipFinal = skipFinalSegment(segEdges.first, synchronized(ticket) { ticket.sealedAny })
        val kept = span.last + 1 - span.first
        ticket.kept = ticket.segmentKept + kept
        val padded = maxOf(kept, rate + rate / 10)
        val trimmed = ShortArray(padded)
        pcm.copyInto(trimmed, 0, span.first, span.last + 1)
        transcribe(ticket, trimmed, padded, if (interrupted) RECORDING_INTERRUPTED_NOTE else null, skipFinal)
    }
}
