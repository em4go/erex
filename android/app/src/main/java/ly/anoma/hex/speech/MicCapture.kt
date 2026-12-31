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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.sqrt
import kotlinx.coroutines.flow.MutableStateFlow
import ly.anoma.hex.BuildConfig
import ly.anoma.hex.typing.TypingModel
import ly.anoma.hex.usage.Usage

internal enum class SpeechPhase { Idle, Opening, Listening, Transcribing }

private const val LOG_TAG = "HexSpeech"
private const val PROFILE_TAG = "HexDictationTiming"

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

/** Seals a dictation into segments at real pauses while recording continues, so earlier speech decodes
 * while the person is still talking and no dictation is capped at the old 60 s buffer. Desktop seals pause
 * chunks the same way (`src/transcription/pause_segmenter.rs`). Pure and block-fed like [SpeechEdges]:
 * [block] returns true once, when the segment should be handed to the transcriber; [cutAt] gives the
 * segment-local midpoint of the pause (or the hard bound). Conservative on purpose: short dictations
 * (or ones with no real pause) never seal and take the single-decode path with full context.
 * After [SEGMENT_LONG_MS], the pause threshold relaxes to [SEGMENT_LONG_PAUSE_MS] so continuous speech
 * cuts at a natural breath before the 30 s hard bound (inside Cohere's 30–35 s single window). */
internal const val SEGMENT_PAUSE_MS = 650
internal const val SEGMENT_MIN_MS = 5_000
internal const val SEGMENT_LONG_MS = 18_000
internal const val SEGMENT_LONG_PAUSE_MS = 480
internal const val SEGMENT_HARD_MS = 30_000
internal const val SEGMENT_SPEECH_MIN_MS = 120
/** Past this much sealed-but-undecoded audio, further segments stop being decoded live (their PCM waits
 * as pending chunks and is drained in order once the transcriber catches up, or decoded at the end). */
internal const val SEGMENT_BACKLOG_MS = 20_000
/** Hard memory bound for pending segment PCM (about three minutes of 16 kHz mono): far beyond normal use,
 * it stops a dictation whose decoder has fallen minutes behind rather than letting memory grow without bound. */
internal const val SEGMENT_PENDING_MAX_MS = 180_000
/** Maximum combined raw audio duration for joint seam re-decoding on mobile CPU (stays comfortably inside
 * Cohere's 30–35 s single window and avoids multi-second stalls after ✓). */
internal const val SEAM_REDECODE_MAX_MS = 24_000
/** Said when a surface with a duration cap (`maxDurationMs`) ends a recording. */
internal const val STOPPED_AT_LIMIT_NOTE = "Stopped at 1 minute"

internal enum class SpeculativeEouAction { None, Start, Abort }

/** Pure state machine for abortable end-of-utterance speculative decode (Cohere Nano only).
 * Starts once after at least [minSpeechMs] of speech followed by [pauseMs] of trailing silence
 * (within [maxSegMs]). Immediately emits [SpeculativeEouAction.Abort] if voice resumes so there
 * are zero mid-sentence cuts or spurious periods, and re-arms for the next pause. */
internal class SpeculativeEouTracker(
    private val rate: Int = 16_000,
    private val minSpeechMs: Int = 800,
    private val pauseMs: Int = 380,
    private val maxSegMs: Int = 20_000,
) {
    private var armed = false

    fun block(firstSample: Int, lastSample: Int, segCount: Int, isVoiced: Boolean): SpeculativeEouAction {
        if (armed) {
            if (isVoiced) {
                armed = false
                return SpeculativeEouAction.Abort
            }
            return SpeculativeEouAction.None
        }
        if (firstSample < 0) return SpeculativeEouAction.None
        val speechSamples = lastSample - firstSample
        val silenceSamples = segCount - lastSample
        if (speechSamples >= rate.toLong() * minSpeechMs / 1000 &&
            silenceSamples >= rate.toLong() * pauseMs / 1000 &&
            segCount <= rate.toLong() * maxSegMs / 1000) {
            armed = true
            return SpeculativeEouAction.Start
        }
        return SpeculativeEouAction.None
    }

    fun reset() {
        armed = false
    }
}

/** Whether a previous segment ending in `?`, an ellipsis (`...`/`…`), or a blank/failed gap should be
 * decoded together with the next segment within [SEAM_REDECODE_MAX_MS]. */
internal fun canMergeSeam(prevText: String, prevSamples: Int, nextSamples: Int,
                          rate: Int = 16_000, maxMs: Int = SEAM_REDECODE_MAX_MS): Boolean {
    if (prevSamples <= 0 || nextSamples <= 0) return false
    if (prevSamples.toLong() + nextSamples > rate.toLong() * maxMs / 1000) return false
    val trimmed = prevText.trim()
    return trimmed.isEmpty() || SegmentJoiner.needsJointRedecode(trimmed)
}

internal class PauseSegmenter(private val rate: Int = 16_000, private val pauseMs: Int = SEGMENT_PAUSE_MS,
                              private val minMs: Int = SEGMENT_MIN_MS, private val hardMs: Int = SEGMENT_HARD_MS,
                              private val longMs: Int = SEGMENT_LONG_MS,
                              private val longPauseMs: Int = SEGMENT_LONG_PAUSE_MS,
                              private val minVoicedMs: Int = SEGMENT_SPEECH_MIN_MS) {
    private var voiced = 0
    private var lastVoicedEnd = 0
    /** Whether the latest seal was the hard duration bound rather than a pause. */
    var lastWasHard = false
        private set
    /** Segment-local sample offset where the latest seal should cut (pause midpoint or hard bound). */
    var cutAt = 0
        private set

    /** Feed one block starting at segment-local sample [at]; true when the segment should seal. */
    fun block(at: Int, n: Int, isVoiced: Boolean): Boolean {
        lastWasHard = false
        if (isVoiced) {
            voiced += n
            lastVoicedEnd = at + n
        }
        val end = at + n
        val hasSpeech = voiced >= rate.toLong() * minVoicedMs / 1000
        // Only real speech seals (a single 40 ms click or pure silence never queues a decode).
        if (hasSpeech && end >= rate.toLong() * hardMs / 1000) {
            lastWasHard = true
            cutAt = end
            return true
        }
        if (!hasSpeech || end < rate.toLong() * minMs / 1000) return false
        val requiredPauseMs = if (end >= rate.toLong() * longMs / 1000) longPauseMs else pauseMs
        val pauseSamples = end - lastVoicedEnd
        return if (pauseSamples >= rate.toLong() * requiredPauseMs / 1000) {
            cutAt = lastVoicedEnd + pauseSamples / 2
            true
        } else false
    }

    fun reset() {
        voiced = 0
        lastVoicedEnd = 0
        lastWasHard = false
        cutAt = 0
    }
}

/** Trims raw concatenated PCM once with [SpeechFrames] + [SpeechEdges] + [speechSpan] and pads to at least
 * 1.1 s, avoiding the double-silence / zero-padding gaps caused by concatenating already-padded segments. */
internal fun trimAndPadForDecode(raw: ShortArray, rate: Int = 16_000): ShortArray {
    if (raw.isEmpty()) return ShortArray(rate + rate / 10)
    val frames = SpeechFrames()
    val edges = SpeechEdges(rate)
    val block = rate / 25
    var pos = 0
    while (pos < raw.size) {
        val n = minOf(block, raw.size - pos)
        val voiced = frames.classifyBlock(raw, pos, n)
        edges.block(pos, n, voiced)
        pos += n
    }
    val span = speechSpan(edges.first, edges.last, raw.size, rate)
    val kept = span.last + 1 - span.first
    val padded = maxOf(kept, rate + rate / 10)
    val out = ShortArray(padded)
    raw.copyInto(out, 0, span.first, span.last + 1)
    return out
}

/** Retains every streamed PCM chunk up to [maxSamples] so a mid-flight `push()` or `finish()`
 * failure on a native stream can fall back to `decode()` without losing the start of the dictation. */
internal class StreamFallbackBuffer(private val maxSamples: Long) {
    private val chunks = mutableListOf<ShortArray>()
    var samples: Long = 0L
        private set

    @Synchronized fun append(chunk: ShortArray) {
        if (chunk.isEmpty()) return
        if (samples + chunk.size <= maxSamples) {
            chunks += chunk
            samples += chunk.size
        }
    }

    @Synchronized fun drainWithTail(tail: ShortArray?): ShortArray {
        val out = concatShorts(chunks, tail)
        chunks.clear()
        samples = 0L
        return out
    }

    @Synchronized fun clear() {
        chunks.clear()
        samples = 0L
    }
}

/** Concatenates PCM chunks in order into a single ShortArray. */
private fun concatShorts(chunks: List<ShortArray>, tail: ShortArray? = null): ShortArray {
    var total = tail?.size ?: 0
    for (c in chunks) total += c.size
    val out = ShortArray(total)
    var at = 0
    for (c in chunks) { c.copyInto(out, at); at += c.size }
    tail?.copyInto(out, at)
    return out
}

/** Fase 2 step 2: the raw words of every segment decoded so far, in spoken order. Blank and failed
 * segments contribute nothing. The seam between two segments is repaired (dangling period, artificial
 * capital) so the preview and the final assembly never disagree. */
internal fun joinedSegments(heards: List<Heard>, options: SpeechOptions? = null): String {
    val texts = heards.mapNotNull { it.text }.filter { it.isNotBlank() }
    if (texts.isEmpty()) return ""
    val terms = options?.recognitionHints ?: emptyList()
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
/** SpokenText's first format pays regex/JIT warm-up (~25–60 ms on device); do it during the first prepare while
 * the person is still speaking instead of after ✓. */
private val formatWarmed = AtomicBoolean(false)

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
                              val decodeWallMs: Long = decodeEndedMs - decodeStartedMs,
                              /** Per-stage timings for Diagnostics and the debug timing log; null in older callers/tests. */
                              val stages: DictationStages? = null)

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
    /** The text, what was heard, the options it was written with, and the field number [start] was given. */
    private val insert: (String, String, SpeechOptions, Int) -> Unit,
    /** Speech began in a recording started with a [SpeechEnd] (Labs › Dictation › Speech recognizer for apps). */
    private val speaking: () -> Unit = {},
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
        /** Incremental native stream state (TinyASR only), owned exclusively by the transcriber thread. */
        var stream: SpeechStream? = null
        var streamAttempted = false
        @Volatile var streamFailed = false
        /** Retained PCM for native-stream fallback, keeping chunks pushed before a mid-flight or finish failure. */
        val streamFallback = StreamFallbackBuffer(16_000L * SEGMENT_PENDING_MAX_MS / 1000)
        /** Index of a previous segment whose joint merge with the next segment already failed (skip retry in redecodeSeams). */
        @Volatile var failedMergeStart = -1
        /** Abortable speculative EOU decode state for Engine.Ultra (Cohere Nano). */
        class SpeculativeResult(val job: Long, val speechLast: Int, val heard: Heard, val spent: SpeechModel.Spent?)
        @Volatile var specActiveJob = 0L
        @Volatile var specResult: SpeculativeResult? = null
        /** Per-stage timings (numbers only) for Diagnostics and the debug timing log. */
        val stages = DictationStages()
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
    private val transcriber = Executors.newSingleThreadExecutor { runnable ->
        object : Thread(runnable, "Hex transcription") {
            override fun run() {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY)
                super.run()
            }
        }
    }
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
                if (!ticket.cancelled) {
                    ticket.prepareLoaded = recognizer.prepare(ticket.options, ticket.job)
                    ticket.preparedAt = System.nanoTime()
                    if (formatWarmed.compareAndSet(false, true)) {
                        try {
                            val lex = spanishLexicon(ticket.options)
                            SpokenText.format("Prueba de formato.", ticket.options, lex.isKnownWord, lex.spellings)
                        } catch (_: Throwable) {}
                    }
                }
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
            val specJob = ticket.specActiveJob
            ticket.specActiveJob = 0L
            ticket.specResult = null
            if (specJob != 0L) recognizer.abort(specJob)
            recognizer.abort(ticket.job)
            closeStreamSoon(ticket)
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
        val pending = queue.filter { !it.done && it.text == null }
        val discarded = active?.takeIf { it.startSounded } ?: pending.firstOrNull()
        if (sound && discarded?.sounds == true) DictationSounds.play(SoundCue.Cancel)
        val gone = listOfNotNull(active) + pending
        active?.cancelled = true
        active = null
        pending.forEach { it.cancelled = true }
        queue.removeAll(pending.toSet())
        gone.forEach { t ->
            val specJob = t.specActiveJob
            t.specActiveJob = 0L
            t.specResult = null
            if (specJob != 0L) recognizer.abort(specJob)
            recognizer.abort(t.job)
        }
        gone.forEach(::closeStreamSoon)
        if (queue.isEmpty()) publish(SpeechPhase.Idle)
    }

    /** Releases a ticket's native stream handle on the transcriber thread, which owns it. */
    private fun closeStreamSoon(ticket: Ticket) {
        transcriber.execute {
            try { ticket.stream?.close() } catch (_: Throwable) {}
            ticket.stream = null
            ticket.streamFallback.clear()
        }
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

    fun close() { cancel(); recorder.shutdown(); transcriber.shutdownNow() }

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
                         written: SpeechOptions? = null, failed: Boolean = false) {
        val stages = ticket.stages
        val postedAt = System.nanoTime()
        if (stages.formatEndAt != 0L && stages.postNs < 0)
            stages.postNs = (postedAt - stages.formatEndAt).coerceAtLeast(0L)
        main.post {
            val mainAt = System.nanoTime()
            if (stages.mainWaitNs < 0) stages.mainWaitNs = (mainAt - postedAt).coerceAtLeast(0L)
            if (active === ticket) active = null
            if (ticket.cancelled) { publish(current()); return@post }
            ticket.done = true; ticket.note = note; ticket.text = text; ticket.heard = heard; ticket.written = written
            ticket.failed = failed
            if (ticket !in queue) queue.addLast(ticket)
            var shown: String? = null
            var logged: Pair<Ticket, DictationTimes>? = null
            while (queue.firstOrNull()?.done == true) {
                val next = queue.removeFirst()
                if (!next.left) shown = next.note ?: shown
                val nextText = next.text
                var insertEnd = 0L
                if (nextText != null) {
                    val start = System.nanoTime()
                    DictationTrace.begin(next.stages)
                    try {
                        insert(nextText, next.heard ?: nextText, next.written ?: next.options, next.field)
                    } finally {
                        DictationTrace.end()
                        insertEnd = System.nanoTime()
                        next.stages.insertNs = insertEnd - start
                    }
                }
                sound(next)
                var times: DictationTimes? = null
                next.spent?.let {
                    val timing = durations(next, it, insertEnd)
                    times = timing
                    lastDictation.value = timing
                    // The usage study's decode timing: durations only, only where the surface gates it in
                    // (the keyboard's field/incognito state) and only for the keyboard's own dictations.
                    if (place == DictationPlace.Keyboard && decodeGate())
                        try { Usage.dictationDecode(timing.decodeWallMs) } catch (_: Exception) {}
                    // Labs › Pick the English model for this phone: numbers only, and never at a dictation's cost.
                    try { recognizer.timed(timing, next.options) } catch (_: Exception) {}
                }
                if (nextText != null) {
                    val postInsertEnd = System.nanoTime()
                    next.stages.afterInsertNs = if (insertEnd != 0L) (postInsertEnd - insertEnd).coerceAtLeast(0L) else -1L
                    times?.let { logged = next to it }
                }
            }
            val publishStart = System.nanoTime()
            publish(current(), shown)
            val publishNs = System.nanoTime() - publishStart
            logged?.let { (done, timing) ->
                done.stages.publishNs = publishNs
                if (BuildConfig.DEBUG && Log.isLoggable(PROFILE_TAG, Log.DEBUG))
                    Log.d(PROFILE_TAG, done.stages.logLine(timing.insertedMs, timing.stoppedMs, timing.decodeWallMs, timing.ran.name))
            }
        }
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
            spent.decodeMs, ticket.stages)
    }

    /** Re-decodes pause seams that are likely artifacts of decoding segments in isolation: a sealed chunk
     * ending in `?` or an ellipsis (`...`/`…`), and a failed/empty segment with neighbours. Each window is
     * concatenated from uncut raw audio, trimmed once, and decoded as one clip; if it still ends in `?` or
     * an ellipsis and more pieces follow, it grows through the next piece. Never loses cached words: a failed
     * or empty re-decode keeps the pieces it had, after one last-resort attempt on all kept audio. */
    private fun redecodeSeams(ticket: Ticket, pieces: List<SegmentPiece>): List<Heard> {
        if (pieces.isEmpty()) return emptyList()
        val resolved = pieces.map { it.heard }.toMutableList()
        val texts = pieces.map { it.heard.text.orEmpty() }.toMutableList()
        val gaps = pieces.indices.filter { texts[it].isBlank() && pieces[it].pcm != null }
        val initial = SegmentSeams.windows(texts, gaps)
        if (initial.isEmpty()) return resolved
        val queued = ArrayDeque(initial)
        val maxSamples = 16_000L * SEAM_REDECODE_MAX_MS / 1000
        var fullTried = false
        while (queued.isNotEmpty()) {
            if (ticket.cancelled) return resolved
            var window = queued.removeFirst()
            var attempts = 0
            var text: String? = null
            var skippedForSize = false
            while (attempts <= pieces.size) {
                if (window.start == ticket.failedMergeStart && window.end == window.start + 2) break
                val rawAudio = SegmentSeams.audio(pieces, window) ?: break
                if (rawAudio.size > maxSamples) { skippedForSize = true; break }
                val audio = trimAndPadForDecode(rawAudio)
                val heard = try {
                    recognizer.decode(audio, audio.size, ticket.options, ticket.job)
                } catch (_: Throwable) { null }
                accumulateSpent(ticket, recognizer.spent(ticket.job))
                if (ticket.cancelled) return resolved
                val candidate = heard?.text?.trim()
                if (candidate.isNullOrEmpty()) break
                if (window.end < pieces.size && SegmentJoiner.needsJointRedecode(candidate)) {
                    val grown = SegmentSeams.grow(window, queued)
                    if (grown.end <= window.end) break
                    window = grown
                    attempts++
                    continue
                }
                text = candidate
                break
            }
            if (skippedForSize) continue
            if (text != null) {
                val original = resolved[window.start]
                resolved[window.start] = Heard(text, null, original.spoken)
                for (i in window.start + 1 until window.end) resolved[i] = Heard("", null, null)
                continue
            }
            if (!fullTried) {
                fullTried = true
                val fullRaw = SegmentSeams.allAudio(pieces)
                if (fullRaw != null && fullRaw.size <= maxSamples) {
                    val full = trimAndPadForDecode(fullRaw)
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

    /** Lexicon lookup guarding Spanish phonetic fuzzy rescue so real Spanish and English code-switched words
     * (es.hextm/es.valid/es.capitals and en.hextm/en.valid/en.capitals) are never falsely rewritten, plus curated
     * es.spellings canonical casing (GitHub, WhatsApp, TypeScript, API, etc.). */
    private data class SpanishLexicon(val isKnownWord: ((String) -> Boolean)?, val spellings: ((String) -> String?)?)

    private fun spanishLexicon(options: SpeechOptions): SpanishLexicon {
        if (options.translate || options.spoken.code != "es") return SpanishLexicon(null, null)
        val esModel = runCatching { TypingModel.sharedAsset(context.assets, "es") }.getOrNull()
        val spellings: ((String) -> String?)? = esModel?.spellings?.let { table -> { word -> table.of(word) } }
        val isKnown: ((String) -> Boolean)? = if (options.vocabulary.isEmpty() || esModel == null) null else {
            val enModel = runCatching { TypingModel.sharedAsset(context.assets, "en") }.getOrNull()
            val lookup: (String) -> Boolean = { word ->
                esModel.index(word) >= 0 || esModel.known(word) ||
                    (enModel != null && (enModel.index(word) >= 0 || enModel.known(word)))
            }
            lookup
        }
        return SpanishLexicon(isKnown, spellings)
    }

    /** Resolves the formatting lexicon and runs [SpokenText.format] once, timing both stages on [ticket]. */
    private fun formatTimed(ticket: Ticket, text: String, options: SpeechOptions): String {
        val stages = ticket.stages
        val lookupStart = System.nanoTime()
        val lexicon = spanishLexicon(options)
        val lookupEnd = System.nanoTime()
        stages.lookupNs = (lookupEnd - lookupStart).coerceAtLeast(0L)
        val formatStart = lookupEnd
        val out = SpokenText.format(text, options, lexicon.isKnownWord, lexicon.spellings)
        val formatEnd = System.nanoTime()
        stages.formatNs = (formatEnd - formatStart).coerceAtLeast(0L)
        stages.formatEndAt = formatEnd
        return out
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
        val text = formatTimed(ticket, joined, options)
        if (text.isEmpty()) complete(ticket, "No speech heard")
        else complete(ticket, dictationNote(SEGMENT_FAILED_NOTE, prior.firstNotNullOfOrNull { it.note }),
            text, joined, options)
    }

    /** Appends a decoded segment's result and raw uncut PCM in spoken order. */
    private fun storeSegment(ticket: Ticket, rawPcm: ShortArray, decoded: Heard) {
        val heard = if (decoded.text == null)
            Heard(null, decoded.note ?: SEGMENT_FAILED_NOTE, decoded.spoken) else decoded
        synchronized(ticket.segmentHeards) {
            ticket.segmentHeards += heard
            ticket.segmentAudio += rawPcm
        }
    }

    private fun storeFailedSegment(ticket: Ticket, rawPcm: ShortArray) {
        synchronized(ticket.segmentHeards) {
            ticket.segmentHeards += Heard(null, SEGMENT_FAILED_NOTE)
            ticket.segmentAudio += rawPcm
        }
    }

    /** Decodes [rawSeg] on the single transcriber thread. If the immediately preceding segment ended in
     * `?`, an ellipsis (`...`/`…`), or a blank/failed gap and both fit within [SEAM_REDECODE_MAX_MS], decodes
     * them together in one pass right now (in the background while recording, or once at ✓ for the final tail)
     * instead of decoding separately and re-decoding after ✓. */
    private fun decodeOrMergeSegment(ticket: Ticket, rawSeg: ShortArray, pretrimmed: ShortArray? = null) {
        val (lastIdx, prevHeard, prevRaw) = synchronized(ticket.segmentHeards) {
            val idx = ticket.segmentHeards.lastIndex
            if (idx >= 0) Triple(idx, ticket.segmentHeards[idx], ticket.segmentAudio.getOrNull(idx))
            else Triple(-1, null, null)
        }
        if (lastIdx >= 0 && prevHeard != null && prevRaw != null &&
            canMergeSeam(prevHeard.text.orEmpty(), prevRaw.size, rawSeg.size)) {
            val mergedRaw = concatShorts(listOf(prevRaw), rawSeg)
            val mergedAudio = trimAndPadForDecode(mergedRaw)
            val decodedMerged = try {
                recognizer.decode(mergedAudio, mergedAudio.size, ticket.options, ticket.job)
            } catch (_: Throwable) { null }
            accumulateSpent(ticket, recognizer.spent(ticket.job))
            if (ticket.cancelled) return
            val mergedText = decodedMerged?.text?.trim()
            if (!mergedText.isNullOrEmpty()) {
                synchronized(ticket.segmentHeards) {
                    ticket.segmentHeards[lastIdx] = Heard(mergedText, null, decodedMerged.spoken ?: prevHeard.spoken)
                    ticket.segmentAudio[lastIdx] = mergedRaw
                }
                return
            }
            ticket.failedMergeStart = lastIdx
        }
        val audio = pretrimmed ?: trimAndPadForDecode(rawSeg)
        val decoded = recognizer.decode(audio, audio.size, ticket.options, ticket.job)
        accumulateSpent(ticket, recognizer.spent(ticket.job))
        storeSegment(ticket, rawSeg, decoded)
    }

    /** Decodes one sealed segment on the transcriber thread, then resumes draining any pending chunks. */
    private fun decodeLiveSegment(ticket: Ticket, segmentPcm: ShortArray, rawSeg: ShortArray) {
        decoding = ticket
        try {
            if (ticket.cancelled) return
            decodeOrMergeSegment(ticket, rawSeg, pretrimmed = segmentPcm)
        } catch (_: Throwable) {
            storeFailedSegment(ticket, rawSeg)
        } finally {
            synchronized(ticket) { ticket.backlogSamples -= rawSeg.size }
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

    /** Decodes pending chunks in order while recording continues. */
    private fun drainPending(ticket: Ticket) {
        decoding = ticket
        try {
            while (!ticket.cancelled && !ticket.finish) {
                val rawChunk = synchronized(ticket) {
                    if (ticket.pendingChunks.isEmpty()) null else ticket.pendingChunks.removeAt(0)
                } ?: break
                try {
                    decodeOrMergeSegment(ticket, rawChunk)
                } catch (_: Throwable) {
                    storeFailedSegment(ticket, rawChunk)
                } finally {
                    synchronized(ticket) { ticket.backlogSamples -= rawChunk.size }
                }
            }
        } finally {
            decoding = null
        }
    }

    /** Recording stopped with an incremental native stream (TinyASR): launch the final push/finish directly on
     * [transcriber] without waiting for the main thread's Looper queue, while updating UI state on [main].
     * [complete] adds [ticket] to [queue] if needed and posts FIFO after this [main.post], keeping ordering intact. */
    private fun transcribeStream(ticket: Ticket, tail: ShortArray?, note: String?) {
        main.post {
            if (active === ticket) active = null
            if (ticket.cancelled) { closeStreamSoon(ticket); publish(current()); return@post }
            if (ticket !in queue && !ticket.done) queue.addLast(ticket)
            publish(current())
        }
        if (ticket.cancelled) { closeStreamSoon(ticket); return }
        transcriber.execute {
            val taskAt = System.nanoTime()
            val stages = ticket.stages
            if (ticket.stoppedAt != 0L) stages.transcriberWaitNs = (taskAt - ticket.stoppedAt).coerceAtLeast(0L)
            decoding = ticket
            try {
                if (ticket.cancelled) return@execute
                if (!ticket.streamAttempted) {
                    ticket.streamAttempted = true
                    ticket.stream = recognizer.openStream(ticket.options, ticket.job)
                }
                val activeStream = ticket.stream
                if (activeStream != null && !ticket.streamFailed) {
                    val pushAt = System.nanoTime()
                    val pushed = if (tail != null && tail.isNotEmpty()) activeStream.push(tail, tail.size) else true
                    stages.tailPushNs = if (tail != null && tail.isNotEmpty()) (System.nanoTime() - pushAt).coerceAtLeast(0L) else 0L
                    val finishStart = System.nanoTime()
                    val heard = if (pushed && !ticket.cancelled) activeStream.finish() else Heard(null)
                    if (pushed && !ticket.cancelled) stages.finishNs = (System.nanoTime() - finishStart).coerceAtLeast(0L)
                    ticket.stream = null
                    if (ticket.cancelled) return@execute
                    if (heard.text != null) {
                        ticket.spent = recognizer.spent(ticket.job)
                        val trimmed = heard.text.trim()
                        if (trimmed.isEmpty()) {
                            complete(ticket, "No speech heard")
                            return@execute
                        }
                        val formatted = formatTimed(ticket, trimmed, ticket.options)
                        if (formatted.isEmpty()) complete(ticket, "No speech heard")
                        else complete(ticket, dictationNote(note, heard.note), formatted, trimmed, ticket.options)
                        return@execute
                    }
                }
                // Stream failed to open or failed mid-flight (not cancelled): fall back via decode().
                try { ticket.stream?.close() } catch (_: Throwable) {}
                ticket.stream = null
                if (ticket.cancelled) return@execute
                val rawFallback = ticket.streamFallback.drainWithTail(tail)
                if (rawFallback.isEmpty()) {
                    complete(ticket, dictationNote(note, "Couldn’t transcribe. Try again."), failed = true)
                    return@execute
                }
                val audio = trimAndPadForDecode(rawFallback)
                val heard = recognizer.decode(audio, audio.size, ticket.options, ticket.job)
                ticket.spent = recognizer.spent(ticket.job)
                if (ticket.cancelled) return@execute
                val rawText = heard.text?.trim().orEmpty()
                if (rawText.isEmpty()) {
                    if (heard.text == null) complete(ticket, dictationNote(note, heard.note) ?: "Couldn’t transcribe. Try again.", failed = true)
                    else complete(ticket, "No speech heard")
                    return@execute
                }
                val options = heard.spoken?.let(ticket.options::writtenIn) ?: ticket.options
                val formatted = formatTimed(ticket, rawText, options)
                if (formatted.isEmpty()) complete(ticket, "No speech heard")
                else complete(ticket, dictationNote(note, heard.note), formatted, rawText, options)
            } catch (_: UnsatisfiedLinkError) {
                complete(ticket, "Speech model unavailable", failed = true)
            } catch (_: Exception) {
                complete(ticket, "Couldn’t transcribe. Try again.", failed = true)
            } finally {
                try { ticket.stream?.close() } catch (_: Throwable) {}
                ticket.stream = null
                ticket.streamFallback.clear()
                decoding = null
            }
        }
    }

    /** Recording stopped with audio to transcribe: queue it behind earlier dictations. [note] goes with its text.
     * [skipFinal]: the final segment held no voiced block (the dictation ended right after a seal), so there
     * is nothing in it to decode — decoding silence only risks a hallucinated word joining the text. */
    private fun transcribe(ticket: Ticket, pcm: ShortArray, count: Int, rawFinal: ShortArray?, note: String?,
                           skipFinal: Boolean = false, finalSpeechLast: Int = -1) {
        main.post {
            if (active === ticket) active = null
            if (ticket.cancelled) { publish(current()); return@post }
            if (ticket !in queue && !ticket.done) queue.addLast(ticket)
            publish(current())
        }
        if (ticket.cancelled) return
        transcriber.execute {
            val taskAt = System.nanoTime()
            if (ticket.stoppedAt != 0L) ticket.stages.transcriberWaitNs = (taskAt - ticket.stoppedAt).coerceAtLeast(0L)
            // Set before the check: cancel() either sees it and stops the decode, or this sees the ticket cancelled.
            decoding = ticket
            try {
                if (ticket.cancelled) return@execute
                // Segments held back by the backlog bound decode now, in order, ahead of the final segment.
                val pending = synchronized(ticket) { ticket.pendingChunks.toList().also { ticket.pendingChunks.clear() } }
                for (rawChunk in pending) {
                    if (ticket.cancelled) return@execute
                    try {
                        decodeOrMergeSegment(ticket, rawChunk)
                    } catch (_: Throwable) {
                        storeFailedSegment(ticket, rawChunk)
                    } finally {
                        synchronized(ticket) { ticket.backlogSamples -= rawChunk.size }
                    }
                }
                if (!skipFinal && rawFinal != null) {
                    val spec = ticket.specResult
                    if (spec != null && finalSpeechLast >= 0 && spec.speechLast == finalSpeechLast && spec.heard.text != null) {
                        ticket.specResult = null
                        ticket.specActiveJob = 0L
                        accumulateSpent(ticket, spec.spent)
                        storeSegment(ticket, rawFinal, spec.heard)
                    } else {
                        ticket.specResult = null
                        ticket.specActiveJob = 0L
                        decodeOrMergeSegment(ticket, rawFinal, pretrimmed = pcm)
                    }
                }
                if (ticket.cancelled) return@execute
                val pieces = synchronized(ticket.segmentHeards) {
                    ticket.segmentHeards.mapIndexed { i, h -> SegmentPiece(h, ticket.segmentAudio.getOrNull(i)) }
                }
                val resolved = redecodeSeams(ticket, pieces)
                if (ticket.cancelled) return@execute
                // Build ticket.spent AFTER redecodeSeams so Diagnostics/Usage/ModelChoice include seam re-decodes.
                val latestSpent = recognizer.spent(ticket.job)
                ticket.spent = latestSpent?.let { last ->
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
                    SpeechModel.Spent(ticket.job, if (firstAt != 0L) firstAt else last.startedAt, last.endedAt,
                        cpuTotal, last.timings, last.loaded || loadedAny, last.ran, last.threads, last.choice,
                        if (segMs > 0L) segMs else last.decodeMs)
                }
                // Join the raw words with seam casing repair and format once, exactly as a one-segment
                // dictation always has. Formatting in the language/labels the segments chose.
                val options = segmentOptions(ticket.options, resolved)
                val joined = joinedSegments(resolved, options)
                if (joined.isEmpty()) {
                    if (resolved.isNotEmpty() && resolved.all { it.text == null }) {
                        val reason = dictationNote(note, resolved.firstNotNullOfOrNull { it.note })
                        complete(ticket, reason ?: "Couldn’t transcribe. Try again.", failed = true)
                    } else complete(ticket, "No speech heard")
                    return@execute
                }
                val text = formatTimed(ticket, joined, options)
                if (text.isEmpty()) complete(ticket, "No speech heard")
                else complete(ticket, dictationNote(note, resolved.firstNotNullOfOrNull { it.note }),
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
        // 20 ms blocks match SpeechFrames' native frame size and halve worst-case stop-tap wait (0..20 ms).
        val block = rate / 50
        val minBuffer = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(minBuffer > 0)
        val nativeStream = engineFor(ticket.options) == Engine.TinyAsr
        val pcm = ShortArray(if (nativeStream) block else rate * 60)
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
        val speechFrames = SpeechFrames()
        val streamBuf = if (nativeStream) ShortArray(rate / 2) else ShortArray(0)
        var streamFill = 0
        var streamQueuedSamples = 0L
        // Per-block voiced flags for the current segment so carried tail samples after a seal reuse their
        // original classification instead of being fed through SpeechFrames a second time.
        val blockSlots = if (nativeStream) 0 else pcm.size / block + 2
        val blockStarts = IntArray(blockSlots)
        val blockLens = IntArray(blockSlots)
        val blockVoiced = BooleanArray(blockSlots)
        var blockCount = 0
        // Buffer holds one segment at a time (sealed at a pause, below), so its 60 s is a per-segment bound,
        // not a dictation cap. [edges]/totalCount stay over the whole dictation; segEdges/segCount reset per segment.
        var segCount = 0
        var totalCount = 0
        var voiced = 0
        val edges = SpeechEdges(rate)
        var segEdges = SpeechEdges(rate)
        val segmenter = PauseSegmenter(rate)
        val allowSpeculative = !nativeStream && engineFor(ticket.options) == Engine.Ultra
        val specTracker = if (allowSpeculative) SpeculativeEouTracker(rate) else null
        fun abortSpeculative() {
            val prev = ticket.specActiveJob
            ticket.specActiveJob = 0L
            ticket.specResult = null
            if (prev != 0L) recognizer.abort(prev)
        }
        var lastUpdate = 0L
        var recordingStarted = 0L
        val silence = Silenced(rate)
        var silenced = false
        var interrupted = false
        var hitLimit = false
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
                // Never feed those zeroed samples into SpeechFrames: digital zeros pull its noise floor to -90 dBFS.
                val muted = startMuteSamples(ticket.startPending, ticket.muteEndsAt, recordingStarted, rate)
                val mutedLeft = (muted - totalCount).coerceIn(0, n)
                if (mutedLeft > 0) pcm.fill(0, segCount, segCount + mutedLeft)
                val heardFrom = segCount + mutedLeft
                if (heardFrom < segCount + n && silence.block(pcm, heardFrom, segCount + n)) silenced = true
                var energy = 0.0
                for (i in segCount until segCount + n) energy += pcm[i].toDouble() * pcm[i]
                val rms = sqrt(energy / n) / 32768.0
                val isVoiced = if (mutedLeft >= n) false else speechFrames.classifyBlock(pcm, heardFrom, n - mutedLeft)
                if (isVoiced) voiced += n
                edges.block(totalCount, n, isVoiced)
                totalCount += n
                if (nativeStream) {
                    // TinyASR handles its own VAD, EOU, 20 s caps, and 1–4 s left context internally:
                    // stream 0.5 s slices directly without PauseSegmenter.
                    var off = 0
                    while (off < n) {
                        val copy = minOf(n - off, streamBuf.size - streamFill)
                        pcm.copyInto(streamBuf, streamFill, segCount + off, segCount + off + copy)
                        streamFill += copy
                        off += copy
                        if (streamFill >= streamBuf.size) {
                            val chunk = streamBuf.copyOf(streamFill)
                            streamFill = 0
                            streamQueuedSamples += chunk.size
                            if (streamQueuedSamples > rate.toLong() * SEGMENT_PENDING_MAX_MS / 1000 &&
                                ticket.streamAttempted && (ticket.stream == null || ticket.streamFailed)) {
                                interrupted = true
                                ticket.finish = true
                                if (ticket.tickAt == 0L) ticket.tickAt = System.nanoTime()
                            } else {
                                transcriber.execute {
                                    if (ticket.cancelled) {
                                        try { ticket.stream?.close() } catch (_: Throwable) {}
                                        ticket.stream = null
                                        return@execute
                                    }
                                    if (!ticket.streamAttempted) {
                                        ticket.streamAttempted = true
                                        ticket.stream = recognizer.openStream(ticket.options, ticket.job)
                                    }
                                    if (!ticket.cancelled) ticket.streamFallback.append(chunk)
                                    val s = ticket.stream
                                    if (s != null && !ticket.streamFailed) {
                                        val ok = try { s.push(chunk, chunk.size) } catch (_: Throwable) { false }
                                        if (!ok) ticket.streamFailed = true
                                    }
                                }
                            }
                        }
                    }
                    // Keep segCount at 0 in native stream mode so the scratch array is reused forever.
                } else {
                    if (blockCount < blockVoiced.size) {
                        blockStarts[blockCount] = segCount
                        blockLens[blockCount] = n
                        blockVoiced[blockCount] = isVoiced
                        blockCount++
                    }
                    segEdges.block(segCount, n, isVoiced)
                    val seal = segmenter.block(segCount, n, isVoiced)
                    segCount += n
                    if (seal && !ticket.finish && !ticket.cancelled && !silenced) {
                        abortSpeculative()
                        specTracker?.reset()
                        val hard = segmenter.lastWasHard
                        val cut = if (hard && segEdges.first >= 0)
                            quietestCut(pcm, segCount, rate, minStart = segEdges.first)
                        else segmenter.cutAt.coerceIn(0, segCount)
                        val tail = if (cut in 0 until segCount) pcm.copyOfRange(cut, segCount) else ShortArray(0)
                        // Capture original voiced flags for the carried suffix before resetting.
                        val carriedStarts = ArrayList<Int>()
                        val carriedLens = ArrayList<Int>()
                        val carriedFlags = ArrayList<Boolean>()
                        for (b in 0 until blockCount) {
                            val bEnd = blockStarts[b] + blockLens[b]
                            if (bEnd <= cut) continue
                            val newStart = maxOf(0, blockStarts[b] - cut)
                            val newEnd = bEnd - cut
                            carriedStarts += newStart
                            carriedLens += (newEnd - newStart)
                            carriedFlags += blockVoiced[b]
                        }
                        if (segEdges.first >= 0) {
                            val rawSeg = pcm.copyOfRange(0, cut)
                            val span = speechSpan(segEdges.first, minOf(segEdges.last, cut), cut, rate)
                            val keptSeg = span.last + 1 - span.first
                            ticket.segmentKept += keptSeg
                            if (Log.isLoggable(LOG_TAG, Log.DEBUG))
                                Log.d(LOG_TAG, "sealed segment $keptSeg samples (cut=$cut, hard=$hard) at $totalCount")
                            val (hold, overflow) = synchronized(ticket) {
                                ticket.sealedAny = true
                                val behind = ticket.backlogSamples
                                val holdPending = ticket.pendingChunks.isNotEmpty() ||
                                    behind > rate.toLong() * SEGMENT_BACKLOG_MS / 1000
                                if (holdPending) {
                                    val pendingSamples = ticket.pendingChunks.sumOf { it.size.toLong() }
                                    val over = pendingSamples + rawSeg.size > rate.toLong() * SEGMENT_PENDING_MAX_MS / 1000
                                    ticket.pendingChunks += rawSeg
                                    ticket.backlogSamples += rawSeg.size
                                    holdPending to over
                                } else {
                                    ticket.backlogSamples += rawSeg.size
                                    false to false
                                }
                            }
                            when {
                                overflow -> {
                                    interrupted = true
                                    ticket.finish = true
                                    if (ticket.tickAt == 0L) ticket.tickAt = System.nanoTime()
                                }
                                hold -> schedulePendingDrain(ticket)
                                else -> {
                                    val paddedSeg = maxOf(keptSeg, rate + rate / 10)
                                    val segmentPcm = ShortArray(paddedSeg)
                                    pcm.copyInto(segmentPcm, 0, span.first, span.last + 1)
                                    transcriber.execute { decodeLiveSegment(ticket, segmentPcm, rawSeg) }
                                }
                            }
                        }
                        segCount = 0
                        blockCount = 0
                        segEdges = SpeechEdges(rate)
                        segmenter.reset()
                        if (tail.isNotEmpty()) {
                            tail.copyInto(pcm, 0)
                            segCount = tail.size
                            val carried = SpeechEdges(rate)
                            for (i in carriedFlags.indices) {
                                val st = carriedStarts[i]
                                val ln = carriedLens[i]
                                val fl = carriedFlags[i]
                                if (blockCount < blockVoiced.size) {
                                    blockStarts[blockCount] = st
                                    blockLens[blockCount] = ln
                                    blockVoiced[blockCount] = fl
                                    blockCount++
                                }
                                carried.block(st, ln, fl)
                                segmenter.block(st, ln, fl)
                            }
                            segEdges = carried
                        }
                    } else if (specTracker != null && !ticket.finish && !ticket.cancelled && !silenced) {
                        when (specTracker.block(segEdges.first, segEdges.last, segCount, isVoiced)) {
                            SpeculativeEouAction.Abort -> abortSpeculative()
                            SpeculativeEouAction.Start -> {
                                val canRun = synchronized(ticket) {
                                    ticket.backlogSamples == 0 && ticket.pendingChunks.isEmpty()
                                }
                                if (canRun && segEdges.first >= 0) {
                                    val specSpan = speechSpan(segEdges.first, segEdges.last, segCount, rate)
                                    val specKept = specSpan.last + 1 - specSpan.first
                                    val specAudio = ShortArray(maxOf(specKept, rate + rate / 10))
                                    pcm.copyInto(specAudio, 0, specSpan.first, specSpan.last + 1)
                                    val specJob = jobs.incrementAndGet()
                                    val specLast = segEdges.last
                                    ticket.specActiveJob = specJob
                                    ticket.specResult = null
                                    transcriber.execute {
                                        if (ticket.cancelled || ticket.specActiveJob != specJob) return@execute
                                        val heard = try {
                                            recognizer.decode(specAudio, specAudio.size, ticket.options, specJob)
                                        } catch (_: Throwable) { null }
                                        if (!ticket.cancelled && ticket.specActiveJob == specJob && heard?.text != null) {
                                            ticket.specResult = Ticket.SpeculativeResult(
                                                specJob, specLast, heard, recognizer.spent(specJob))
                                        }
                                    }
                                }
                            }
                            SpeculativeEouAction.None -> {}
                        }
                    }
                    // A stretch the segmenter never seals (no voice at all) fills the buffer: discard it and
                    // keep listening rather than stalling on a zero-length read.
                    if (segCount >= pcm.size) {
                        abortSpeculative()
                        specTracker?.reset()
                        segCount = 0
                        blockCount = 0
                        segEdges = SpeechEdges(rate)
                        segmenter.reset()
                    }
                }
                if (maxDurationMs > 0 && totalCount >= rate.toLong() * maxDurationMs / 1000) {
                    hitLimit = true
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
                if (now - lastUpdate >= 100) {
                    lastUpdate = now
                    main.post { if (active === ticket && phase == SpeechPhase.Listening) meter(rms.toFloat()) }
                }
            }
        } finally {
            val cleanupAt = System.nanoTime()
            val stages = ticket.stages
            if (ticket.tickAt != 0L) stages.stopLoopNs = (cleanupAt - ticket.tickAt).coerceAtLeast(0L)
            // AudioRecord.stop()/release() can block ~100 ms on the audio HAL. Queue the teardown on this
            // single-thread recorder executor (after this task returns) so the tail reaches transcription
            // immediately; a new dictation's recorder task waits behind it in the queue.
            val rec = record
            val am = audioManager
            val focus = focusRequest
            val bt = routedBt
            val heldFocus = hasFocus
            val cleanup = Runnable {
                val tid = android.os.Process.myTid()
                val oldPriority = runCatching { android.os.Process.getThreadPriority(tid) }.getOrDefault(0)
                // This thread normally runs at audio priority; lower it while the audio HAL tears down so the
                // cleanup cannot pre-empt the speech model finishing on the big cores.
                runCatching { android.os.Process.setThreadPriority(tid, android.os.Process.THREAD_PRIORITY_BACKGROUND) }
                try {
                    try {
                        if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                            val started = System.nanoTime()
                            rec.stop()
                            stages.stopRecordNs = System.nanoTime() - started
                        }
                    } finally {
                        val releaseAt = System.nanoTime()
                        try { rec.release() } finally {
                            stages.stopReleaseNs = System.nanoTime() - releaseAt
                            val cleanupStarted = System.nanoTime()
                            if (bt) runCatching { am?.clearCommunicationDevice() }
                            if (heldFocus) runCatching { am?.abandonAudioFocusRequest(focus) }
                            stages.stopCleanupNs = System.nanoTime() - cleanupStarted
                        }
                    }
                } finally {
                    runCatching { android.os.Process.setThreadPriority(tid, oldPriority) }
                }
            }
            try { recorder.execute(cleanup) } catch (_: java.util.concurrent.RejectedExecutionException) { cleanup.run() }
        }
        ticket.stoppedAt = System.nanoTime()
        // Labs › Dictation sounds: the stop sound once the microphone is closed, so the recording never holds it; a
        // dictation whose start sound never played (stopped before the microphone opened) stays silent.
        if (ticket.sounds && !ticket.cancelled) main.post {
            if (ticket.startSounded && !ticket.cancelled) { ticket.stopSoundAt = SystemClock.uptimeMillis(); DictationSounds.play(SoundCue.Stop) }
        }
        ticket.recorded = totalCount
        val stopNote = when {
            interrupted -> RECORDING_INTERRUPTED_NOTE
            hitLimit -> STOPPED_AT_LIMIT_NOTE
            else -> null
        }
        if (ticket.cancelled) {
            if (nativeStream) closeStreamSoon(ticket)
            return
        }
        // A muted capture stops at once with its own note, rather than listening on and reading as a quiet room.
        if (silenced) {
            if (nativeStream) closeStreamSoon(ticket)
            complete(ticket, MIC_MUTED_NOTE, failed = true)
            return
        }
        if (if (nativeStream) totalCount < rate / 16 else (voiced < rate / 10 || totalCount < rate / 4)) {
            if (nativeStream) closeStreamSoon(ticket)
            complete(ticket, "No speech heard")
            return
        }
        if (nativeStream) {
            ticket.kept = if (edges.first >= 0) speechSpan(edges.first, edges.last, totalCount, rate).let { it.last + 1 - it.first } else totalCount
            val tail = if (streamFill > 0) streamBuf.copyOf(streamFill) else null
            transcribeStream(ticket, tail, stopNote)
            return
        }
        // The final (possibly only) segment is whatever followed the last sealed pause, in the reused buffer.
        val span = speechSpan(segEdges.first, segEdges.last, segCount, rate)
        if (Log.isLoggable(LOG_TAG, Log.DEBUG)) Log.d(LOG_TAG, "captured $totalCount samples, $voiced voiced, final kept ${span.first}..${span.last + 1}")
        val skipFinal = skipFinalSegment(segEdges.first, synchronized(ticket) { ticket.sealedAny })
        val sealedAny = synchronized(ticket) { ticket.sealedAny }
        val kept = span.last + 1 - span.first
        ticket.kept = ticket.segmentKept + kept
        val padded = maxOf(kept, rate + rate / 10)
        val trimmed = ShortArray(padded)
        pcm.copyInto(trimmed, 0, span.first, span.last + 1)
        val rawFinal = when {
            skipFinal -> null
            !sealedAny -> ShortArray(0)
            else -> pcm.copyOfRange(0, segCount)
        }
        transcribe(ticket, trimmed, padded, rawFinal, stopNote, skipFinal, segEdges.last)
    }
}
