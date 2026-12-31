package ly.anoma.hex.speech

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.AssetManager
import android.util.Log
import ly.anoma.hex.BuildConfig
import ly.anoma.hex.typing.TypingModel
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** A dictation's text (null when it failed), the note that goes with it, if any, and the language Labs › Automatic listens
 * for the language chose for it among several ([spoken]; null when it chose none). */
internal class Heard(val text: String?, val note: String? = null, val spoken: DictationLanguage? = null)

/** Incremental audio stream owned by a single dictation on the transcriber thread. */
internal interface SpeechStream {
    fun push(pcm: ShortArray, count: Int): Boolean
    fun finish(): Heard
    fun close()
}

internal interface Recognizer {
    /** Loads the model [options] dictate with ahead of a dictation, while it records (on the transcription thread).
     * Returns whether it read a model, false when the one it needs was already loaded. */
    fun prepare(options: SpeechOptions, job: Long = 0L): Boolean = false
    /** Opens a native incremental stream for engines that manage their own segmentation (TinyASR), or null. */
    fun openStream(options: SpeechOptions, job: Long): SpeechStream? = null
    /** [job] names this decode, so [abort] can stop it. */
    fun decode(pcm: ShortArray, count: Int, options: SpeechOptions, job: Long = 0): Heard
    /** Stops [job]'s decode, from any thread, if it is running: the person discarded it. */
    fun abort(job: Long) {}
    /** [job]'s decode times for Labs › Diagnostics, once it has run; null for another or none. */
    fun spent(job: Long): SpeechModel.Spent? = null
    /** A dictation's durations once it went in, with the options it started with (Labs › Pick the English model for this
     * phone). */
    fun timed(times: DictationTimes, options: SpeechOptions) {}
}

/** Shown when a shortage of memory sent an English dictation to Whisper; at most once a day. */
internal const val LOW_MEMORY_NOTE = "Low on memory: used standard dictation."
/** Cohere Nano is the default speech model for its eight languages and never falls back to Whisper. */
internal const val COHERE_MISSING_NOTE = "Cohere Nano isn't downloaded. Download it in Dictation settings."
internal const val COHERE_LOW_MEMORY_NOTE = "Not enough memory for Cohere Nano."
internal const val COHERE_LOAD_FAILED_NOTE = "Cohere Nano couldn't load. Try again."
internal const val COHERE_FAILED_NOTE = "Cohere Nano couldn't transcribe. Try again."
/** Available memory (and not Android's low-memory flag) Cohere Nano needs before loading: its own peaks are
 * 602–834 MiB, so 800 MB left no room for the app's heap or the allocator. */
internal const val COHERE_MIN_AVAIL_MEMORY = 1_200_000_000L
/** Free memory above which Cohere's CPU Q8_0 weight repack is used; tighter phones keep the file mapping. */
internal const val COHERE_REPACK_MIN_AVAIL_MEMORY = 1_500_000_000L
internal fun cohereFitsMemory(availMem: Long, lowMemory: Boolean) = !lowMemory && availMem >= COHERE_MIN_AVAIL_MEMORY
internal fun coherePacksWeights(availMem: Long, lowMemory: Boolean) = !lowMemory && availMem >= COHERE_REPACK_MIN_AVAIL_MEMORY
/** Cohere's heterogeneous big.LITTLE threadpool keeps M==1 decode on big cores and splits encoder work
 * across all cores using capacity-weighted ranges. Use up to 8 threads on big.LITTLE SoCs; otherwise keep [fallback]. */
internal fun cohereThreadCount(capacities: List<Int?>, fallback: Int): Int {
    val rated = capacities.filterNotNull()
    if (rated.size == capacities.size && rated.isNotEmpty()) {
        val maxCap = rated.max()
        val minCap = rated.min()
        if (maxCap > 0 && minCap > 0 && minCap * 2 < maxCap) {
            return capacities.size.coerceIn(1, 8)
        }
    }
    return fallback.coerceIn(1, 4)
}

internal class LocalSpeech(private val app: Context) : Recognizer {
    override fun prepare(options: SpeechOptions, job: Long) = SpeechModel.prepare(
        app, engineFor(options), options.spoken.code.takeIf { options.candidates.size <= 1 }, job)
    override fun openStream(options: SpeechOptions, job: Long): SpeechStream? =
        if (engineFor(options) == Engine.TinyAsr) SpeechModel.openTinyAsrStream(app, options, job) else null
    override fun decode(pcm: ShortArray, count: Int, options: SpeechOptions, job: Long): Heard {
        val decoded = SpeechModel.decode(app, pcm, count, options, job)
        val note = decoded.note ?: (if (decoded.lowMemory && lowMemoryNoteDue()) LOW_MEMORY_NOTE else null)
        return Heard(decoded.text, note, decoded.choice?.takeIf { it.probabilities != null }?.language)
    }
    override fun abort(job: Long) = SpeechModel.abort(job)
    override fun spent(job: Long) = SpeechModel.spent(job)
    override fun timed(times: DictationTimes, options: SpeechOptions) = ModelChoiceStore(app).dictated(times, options)

    private fun lowMemoryNoteDue(): Boolean {
        val prefs = app.getSharedPreferences("speech", Context.MODE_PRIVATE)
        val today = LocalDate.now().toEpochDay()
        if (prefs.getLong("lowMemoryNoteDay", -1) == today) return false
        prefs.edit().putLong("lowMemoryNoteDay", today).apply()
        return true
    }
}

/** The one speech model in Hex's process, shared by the keyboard and Home. It loads when a dictation
 * starts (the downloaded model, else the bundled one, or Labs › Faster English dictation's for English),
 * stays loaded between dictations and is freed after [KEEP_MS] without one, or when Android asks for
 * memory. Nothing runs while it waits. Loading one model frees the other. */
internal object SpeechModel {
    private const val KEEP_MS = 120_000L
    private val timer = Executors.newSingleThreadScheduledExecutor { Thread(it, "Hex speech model").apply { isDaemon = true } }
    private var pending: ScheduledFuture<*>? = null
    /** Generation of the pending keep check; release() invalidates an already-queued expiry. */
    private var keepGeneration = 0L
    /** System.nanoTime of the last speech-model activity; the timer checks it instead of being rescheduled per chunk. */
    private var lastActivityAt = 0L
    private var handle = 0L
    /** The loaded model: the downloaded file's path, "" for the bundled one, null for none. */
    private var loaded: String? = null
    /** Active transcribe.cpp session (Faster English's Parakeet 110M or multilingual Cohere Nano), while it is loaded. */
    private var parakeet = 0L
    /** Which Parakeet model is currently loaded in [parakeet], or null when none is loaded. */
    private var parakeetKind: Engine? = null
    /** Whether the currently loaded Parakeet/Cohere session was opened with CPU_REPACK enabled. */
    private var parakeetPacked = false
    /** Whether libhexenglish.so has been loaded in this process: until then nothing touches [Parakeet]. */
    @Volatile private var englishUsed = false
    /** Active TinyASR models handle (Labs › Fast Spanish dictation), while it is loaded. */
    private var tinyAsr = 0L
    /** Number of open incremental TinyASR streams; prevents releasing [tinyAsr] mid-dictation. */
    private var activeTinyAsrStreams = 0
    /** Whether a release request arrived while a TinyASR stream was open. */
    private var releaseDeferred = false
    /** Whether libhextinyasr.so has been loaded in this process: until then nothing touches [TinyAsr]. */
    @Volatile private var tinyAsrUsed = false
    /** Android's available memory below which a Parakeet dictation keeps today's model, when that is the one loaded,
     * rather than load another: loading is what gets the keyboard's process killed. */
    private const val SHORT_OF_MEMORY = 300_000_000L
    /** TinyASR keeps ~46 MB of INT4 weights in RAM. */
    private const val TINYASR_SHORT_OF_MEMORY = 150_000_000L

    /** Debug builds only: core ratings that stand in for the kernel's, so an emulator (which rates none) can take the
     * pinned branch once. MainActivity sets it from `--es cpu_capacity 300,300,1024,1024` before anything reads them. */
    @Volatile var capacityOverride: List<Int?>? = null

    /** The kernel's cpu_capacity for each core, or null for one it doesn't rate (an emulator's). */
    private val capacities: List<Int?> by lazy {
        capacityOverride?.takeIf { BuildConfig.DEBUG } ?: (0 until Runtime.getRuntime().availableProcessors()).map {
            runCatching { File("/sys/devices/system/cpu/cpu$it/cpu_capacity").readText().trim().toInt() }.getOrNull()
        }
    }

    /** One thread per fast core, at most four: the work is split evenly, so a slow core holds up the
     * rest. A core is fast with at least half the strongest core's capacity as the kernel rates it
     * (cpu_capacity: 2 of 8 on a Snapdragon 695, all 8 on an 8 Elite); unrated cores all count. */
    internal val threads: Int by lazy {
        val rated = capacities.filterNotNull()
        val fast = if (rated.size == capacities.size && rated.max() > 0) rated.count { it * 2 >= rated.max() } else capacities.size
        fast.coerceIn(1, 4)
    }

    /** Thread count for Cohere Nano ([Engine.Ultra]), allowing up to 8 cores on big.LITTLE SoCs. */
    internal val cohereThreads: Int by lazy { cohereThreadCount(capacities, threads) }

    /** The cores [threads] counts, for the pool the model keeps ([open]): 0 when Hex can't tell them apart. */
    internal val poolMask: Long by lazy { fastCoreMask(capacities) }

    /** Where dictation's threads are kept, for Labs › Diagnostics: the loaded model's pool (-1 for none, 0 for any core,
     * else a bit per core), or, before a model loads, where its pool would be (the same check, the kernel asked). */
    @Synchronized fun dictationCores(): Long =
        (if (handle != 0L) Whisper.poolCores(handle) else -1L).takeIf { it >= 0 } ?: Whisper.usableCores(poolMask, threads)

    /** The debug ratings standing in for the kernel's, or null (always null outside debug builds). */
    val debugRatings: List<Int?>? get() = capacityOverride?.takeIf { BuildConfig.DEBUG }

    /** Dictation's pool, made on the calling thread (the transcription thread) when the model has none, as after the
     * speed test, which leaves none of its own behind. A no-op when it is already there. */
    private fun ensurePool() { if (handle != 0L) Whisper.threadPool(handle, threads, poolMask) }

    /** Models opened since the process started (today's or the faster one), so a caller can tell whether a load read one. */
    private var opened = 0L

    @Synchronized fun prepare(app: Context, engine: Engine, language: String? = null, job: Long = 0L): Boolean {
        val before = opened
        when (engine) {
            Engine.Standard -> { load(app); ensurePool() }
            Engine.TinyAsr -> {
                val unavailable = openTinyAsr(app)
                if (unavailable != null) { load(app); ensurePool() }
            }
            else -> {
                val unavailable = openParakeet(app, engine)
                // Faster English's existing fallback can preload Whisper; Cohere never falls back.
                if (unavailable != null && engine == Engine.English) { load(app); ensurePool() }
                // Cohere initializes its scheduler, KV cache and persistent threadpool lazily on the first decode;
                // do a short discardable warm-up now, while the person is still speaking.
                if (engine == Engine.Ultra && unavailable == null && opened != before) warmUpUltra(language, job)
            }
        }
        keep()
        return opened != before
    }

    /** A dictation decode's times for Labs › Diagnostics: its start and end (System.nanoTime), the process's processor
     * time over it (-1: unreadable), whisper.cpp's timings when today's model ran, copied before the speed test can
     * replace them, whether it loaded a model itself, the model that wrote the text, the threads it ran on and the language
     * Labs › Automatic listens for the language chose. Only [decode] writes it; the speed test's [measure] never does. */
    class Spent(val job: Long, val startedAt: Long, val endedAt: Long, val cpuMs: Long, val timings: LongArray?, val loaded: Boolean,
                val ran: RanOn = RanOn.Standard, val threads: Int = 0, val choice: LanguageChoice? = null,
                /** Actual decode compute time (ms) of this segment or of all segments of the dictation. */
                val decodeMs: Long = (endedAt - startedAt) / 1_000_000)
    @Volatile private var spent: Spent? = null
    fun spent(job: Long) = spent?.takeIf { it.job == job }
    private fun cpuMs() = runCatching { android.os.Process.getElapsedCpuTime() }.getOrDefault(-1L)
    /** When this decode's first model call began (System.nanoTime, 0: none yet) and the processor time then; a load
     * before it isn't counted, as before. [whisperRan]: today's model decoded, so whisper.cpp's timings are this one's. */
    private var decodeAt = 0L
    private var decodeCpu = -1L
    private var whisperRan = false
    private fun decodeStarts() { if (decodeAt == 0L) { decodeAt = System.nanoTime(); decodeCpu = cpuMs() } }

    /** The last decode stopped by [abort]: its empty result says nothing about the model. */
    @Volatile private var abandoned = 0L

    /** The job whose quick engine already failed once: later segments of the same dictation go straight
     * to today's model instead of paying a doomed quick try (and possibly a model reload) per segment. */
    private var quickFailedJob = -1L

    @Synchronized fun decode(app: Context, pcm: ShortArray, count: Int, options: SpeechOptions, job: Long): Decoded {
        val before = opened
        decodeAt = 0L; decodeCpu = -1L; whisperRan = false
        val requested = engineFor(options)
        // Faster English and TinyASR fall back to Whisper on failure; later segments skip retrying the failed engine.
        val engine = if ((requested == Engine.English || requested == Engine.TinyAsr) && job == quickFailedJob)
            Engine.Standard else requested
        val decoded = transcribe(engine, pcm, count, { abandoned == job },
            english = { audio, n ->
                when (engine) {
                    Engine.TinyAsr -> openTinyAsr(app) ?: decodeTinyAsr(app, audio, n, options, job)
                    Engine.Ultra -> openParakeet(app, engine) ?: decodeUltra(audio, n, options.spoken, options.recognitionHints,
                        options.spoken.code.takeIf { options.candidates.size <= 1 }, job)
                    else -> openParakeet(app, engine) ?: decodeEnglish(app, audio, n, options.recognitionHints, job)
                }
            },
            standard = { audio, n -> decodeStandard(app, audio, n, options.languages.joinToString(",") { it.code }, options.translate,
                whisperPrompt(options.recognitionHints), job) })
        if (requested == Engine.English && decoded.ran != RanOn.Faster) quickFailedJob = job
        if (requested == Engine.TinyAsr && decoded.ran != RanOn.TinyAsr) quickFailedJob = job
        val ended = System.nanoTime()
        val started = if (decodeAt != 0L) decodeAt else ended
        val processor = cpuMs().let { if (it < 0 || decodeCpu < 0) -1L else it - decodeCpu }
        val choice = languageChoice(options.candidates)
        spent = Spent(job, started, ended, processor, if (whisperRan) runCatching { Whisper.timings() }.getOrNull() else null,
            opened != before, decoded.ran, threads, choice)
        keep()
        return decoded.copy(choice = choice)
    }

    /** What Labs › Automatic listens for the language chose this decode, read from hexspeech.cpp: null with the lab off
     * (no [candidates]), or when today's model didn't run or chose nothing (it failed first); one candidate is no choice. */
    private fun languageChoice(candidates: List<DictationLanguage>): LanguageChoice? {
        if (candidates.size <= 1) return candidates.firstOrNull()?.let { LanguageChoice(candidates, 0, null) }
        val made = if (whisperRan) runCatching { Whisper.language() }.getOrNull() else null
        val chosen = made?.takeIf { it.size >= 2 + candidates.size }?.get(0)?.toInt() ?: return null
        if (chosen !in candidates.indices) return null
        return LanguageChoice(candidates, chosen, candidates.indices.map { made[2 + it] / 1e6 }, made[1])
    }

    private fun decodeEnglish(app: Context, pcm: ShortArray, count: Int, vocabulary: List<String>, job: Long): EnglishResult {
        decodeStarts()
        return Parakeet.decode(parakeet, pcm, count, vocabulary.takeIf { it.isNotEmpty() }?.toTypedArray(), null, true, job)
            ?.decodeToString()?.let { decoded ->
                // A formatting step never costs a dictation: if it fails, the model's text goes out as it came.
                try {
                    SentenceEnds.restore(decoded, pcm, count) { word -> lowercaseEnglish(app, word) }
                } catch (e: Exception) {
                    Log.w("HexSpeech", "sentence ends skipped: ${e.javaClass.simpleName}")
                    decoded.substringBefore('\n')
                }
            }?.let { text ->
                try {
                    SpokenNumbers.digits(text, vocabulary)
                } catch (e: Exception) {
                    Log.w("HexSpeech", "numbers as digits skipped: ${e.javaClass.simpleName}")
                    text
                }
            }?.let { PromptEcho.drop(it, vocabulary) }?.trim()
            ?.let(EnglishResult::Text) ?: EnglishResult.Failed
    }

    /** Decodes with the multilingual model, Cohere Transcribe 2.0 Nano. It already punctuates sentence ends properly,
     * so English-only SentenceEnds is skipped; SpokenNumbers runs only for English dictations. Its language hint is the
     * dictation language; Automatic choosing among several leaves the language to the model's own detection. */
    private fun decodeUltra(pcm: ShortArray, count: Int, spoken: DictationLanguage, vocabulary: List<String>,
                            language: String?, job: Long): EnglishResult {
        decodeStarts()
        // Cohere ignores recognition hints and does not echo a prompt (it takes none), so don't copy the vocabulary
        // across JNI or run PromptEcho on its text. SpokenNumbers still uses the terms for spoken numbers.
        return Parakeet.decode(parakeet, pcm, count, null, language, false, job)
            ?.decodeToString()?.substringBefore('\n')?.let { text ->
                if (spoken != DictationLanguage.English) text else try {
                    SpokenNumbers.digits(text, vocabulary)
                } catch (e: Exception) {
                    Log.w("HexSpeech", "numbers as digits skipped: ${e.javaClass.simpleName}")
                    text
                }
            }?.trim()
            ?.let(EnglishResult::Text) ?: EnglishResult.Failed
    }

    /** English's typing model, shared with the keyboard when both run in the same process, for [SentenceEnds]. */
    private fun lowercaseEnglish(app: Context, word: String): Boolean {
        val model = TypingModel.sharedAsset(app.assets, "en")
        return model.index(word) >= 0 && (model.capitals?.percent(word) ?: -1) < 0 && model.spellings?.of(word) == null
    }

    private fun decodeStandard(app: Context, pcm: ShortArray, count: Int, language: String, translate: Boolean, prompt: String?, job: Long): String? {
        val small = load(app)
        ensurePool()
        decodeStarts()
        // whisper.cpp's timings belong to this decode only once one ran; with no model they are an earlier one's.
        if (handle != 0L) whisperRan = true
        var bytes = if (handle != 0L) Whisper.decode(handle, small, pcm, count, threads, language, translate, prompt, job) else null
        // Unusable downloaded weights are removed and fall back to the bundled model.
        if (bytes == null && small && abandoned != job) {
            unload()
            ModelStore.small.delete(app)
            if (open(app, null)) { whisperRan = true; bytes = Whisper.decode(handle, false, pcm, count, threads, language, translate, prompt, job) }
        }
        // The short path already re-decodes without its prompt when the native echo check fires
        // (againWhy); the long-form path (timestamps, >30 s) has no such retry, so its echo clauses
        // are dropped here instead, as desktop drops them (prompt_echo.rs).
        return bytes?.decodeToString()?.trim()?.let { text ->
            if (prompt.isNullOrEmpty()) text else PromptEcho.drop(text, prompt.split(','))
        }
    }

    /** Labs › Diagnostics' speed test: decodes [pcm] as English on [threads] threads, as a dictation does, the model
     * already loaded, and returns the text and whisper.cpp's timings, or null when it failed. [pool] threads are kept
     * ready with the model for this decode, on the cores [mask] names (0: any core), or none (0 threads: new ones for
     * every graph, ggml's default). Each run makes its own pool on the calling thread (the test's), so its workers take
     * that thread's name, which is how the core sampler finds them, and frees it afterwards: no worker the test made,
     * pinned or not, outlives the run, and dictation makes its own pool again on its own thread when it next starts. */
    @Synchronized fun measure(app: Context, pcm: ShortArray, threads: Int, pool: Int, mask: Long, job: Long,
                              language: String = "en"): Measured? {
        val small = load(app)
        if (handle == 0L) return null
        try {
            Whisper.threadPool(handle, 0, 0)
            if (pool > 0 && !Whisper.threadPool(handle, pool, mask)) return null
            val cpu = android.os.Process.getElapsedCpuTime()
            val started = System.nanoTime()
            val bytes = Whisper.decode(handle, small, pcm, pcm.size, threads, language, false, null, job)
            val wall = (System.nanoTime() - started) / 1_000_000
            val processor = android.os.Process.getElapsedCpuTime() - cpu
            val timings = Whisper.timings()
            keep()
            return if (bytes == null || timings == null) null
                else Measured(small, wall, processor, timings, bytes.decodeToString().trim())
        } finally {
            // This run's pool goes, whatever the decode did: its workers exit (they were pinned on a fast-cores run), and the
            // thread that measured had its own affinity put back by decode. Dictation's next start makes its pool again.
            Whisper.threadPool(handle, 0, 0)
        }
    }
    /** Labs › Diagnostics' speed test with Faster English dictation's model, as an English dictation with that switch on
     * runs it (its own thread count, SentenceEnds included); null when that model isn't downloaded or failed. Opening it
     * frees today's model, as a dictation would; the timing starts once it is open. */
    @Synchronized fun measureEnglish(app: Context, pcm: ShortArray, job: Long): Measured? {
        if (ModelStore.english.installed(app) == null || openParakeet(app, Engine.English) != null) return null
        val cpu = android.os.Process.getElapsedCpuTime()
        val started = System.nanoTime()
        val result = decodeEnglish(app, pcm, pcm.size, emptyList(), job)
        val wall = (System.nanoTime() - started) / 1_000_000
        val processor = android.os.Process.getElapsedCpuTime() - cpu
        keep()
        return (result as? EnglishResult.Text)?.let { Measured(true, wall, processor, LongArray(0), it.text) }
    }
    /** Labs › Diagnostics' speed test with the multilingual model (Cohere Nano), once downloaded. */
    @Synchronized fun measureUltra(app: Context, pcm: ShortArray, job: Long,
                                   language: DictationLanguage = DictationLanguage.English): Measured? {
        if (ModelStore.ultra.installed(app) == null || openParakeet(app, Engine.Ultra) != null) return null
        val cpu = android.os.Process.getElapsedCpuTime()
        val started = System.nanoTime()
        val result = decodeUltra(pcm, pcm.size, language, emptyList(), language.code, job)
        val wall = (System.nanoTime() - started) / 1_000_000
        val processor = android.os.Process.getElapsedCpuTime() - cpu
        keep()
        return (result as? EnglishResult.Text)?.let { Measured(true, wall, processor, LongArray(0), it.text) }
    }
    /** [wallMs] and [cpuMs] (the whole process's processor time) cover the decode alone. */
    class Measured(val downloaded: Boolean, val wallMs: Long, val cpuMs: Long, val timings: LongArray, val text: String)

    /** Ends [job]'s decode at whisper.cpp's next check (after an encoder pass or a token). Not under the lock,
     * which that decode holds. */
    fun abort(job: Long) { abandoned = job; Whisper.abort(job); if (englishUsed) Parakeet.abort(job); if (tinyAsrUsed) TinyAsr.abort(job) }

    /** Frees the model off the caller's thread (it may wait for a dictation in progress). */
    fun releaseSoon() { timer.execute(::release) }

    @Synchronized private fun release() {
        keepGeneration++
        pending?.cancel(false); pending = null
        releaseLocked()
    }

    private fun releaseLocked() {
        unload(); freeParakeet()
        if (activeTinyAsrStreams > 0) { releaseDeferred = true; return }
        releaseDeferred = false
        freeTinyAsr()
    }

    /** The keep check runs once per idle window, not once per audio chunk: chunks only update [lastActivityAt]. */
    private fun expire(gen: Long) {
        synchronized(SpeechModel) {
            if (gen != keepGeneration) return
            pending = null
            val idleMs = (System.nanoTime() - lastActivityAt) / 1_000_000
            if (idleMs < KEEP_MS) {
                val next = ++keepGeneration
                pending = timer.schedule({ expire(next) }, KEEP_MS - idleMs, TimeUnit.MILLISECONDS)
            } else releaseLocked()
        }
    }

    /** Returns whether the downloaded model is the one loaded. */
    private fun load(app: Context): Boolean {
        val installed = ModelStore.small.installed(app)?.absolutePath
        if (handle != 0L && loaded == (installed ?: "")) return installed != null
        unload(); freeParakeet(); freeTinyAsr()
        val path = ModelStore.small.verified(app)?.absolutePath
        if (path != null) {
            if (open(app, path)) return true
            ModelStore.small.delete(app)
        }
        open(app, null)
        return false
    }

    private fun open(app: Context, path: String?): Boolean {
        handle = Whisper.load(app.assets, path)
        opened++
        loaded = if (handle != 0L) path ?: "" else null
        // One pool, reused by every decode: ggml otherwise starts and joins one for every graph, each encoder pass and
        // each decoded token, and those short-lived threads land on slow cores.
        if (handle != 0L) Whisper.threadPool(handle, threads, poolMask)
        return handle != 0L
    }

    private fun unload() { if (handle != 0L) Whisper.free(handle); handle = 0L; loaded = null }

    /** Opens the requested transcribe.cpp model ([Engine.English] or [Engine.Ultra]), freeing any other loaded;
     * null when ready, else why it can't run. Its file is checked by SHA-256 ([ModelStore.verified]); a marker with its
     * length and mtime lets later processes skip hashing it again. */
    private fun openParakeet(app: Context, kind: Engine): EnglishResult.Unavailable? {
        if (parakeet != 0L && parakeetKind == kind) return null
        val store = if (kind == Engine.Ultra) ModelStore.ultra else ModelStore.english
        if (store.installed(app) == null) return EnglishResult.Unavailable(Unready.NoFile)
        // Check memory before hashing a model file that wouldn't be loaded anyway (the marker makes this cheap after
        // the first check, but a fresh or changed file is 135–528 MB).
        val outOfMemory = if (kind == Engine.Ultra) !cohereMemoryOk(app) else shortOfMemory(app, SHORT_OF_MEMORY)
        if (outOfMemory) return EnglishResult.Unavailable(Unready.LowMemory)
        val file = store.verified(app) ?: return EnglishResult.Unavailable(Unready.NoFile)
        unload(); freeParakeet(); freeTinyAsr()
        val pack = if (kind == Engine.Ultra) ultraCpuPack(app) else true
        // Cohere's GGML threadpool pins big cores for M==1 decode and uses capacity-weighted scheduling across
        // all cores for the encoder, so pass fastCores=0L to avoid restricting it to big cores alone.
        val loadThreads = if (kind == Engine.Ultra) cohereThreads else threads
        val loadMask = if (kind == Engine.Ultra) 0L else poolMask
        val loadedSession = try {
            Parakeet.load(file.absolutePath, loadThreads, loadMask, pack)
        } catch (_: UnsatisfiedLinkError) {
            return EnglishResult.Unavailable(Unready.LoadFailed)
        }
        opened++
        if (loadedSession == 0L) {
            return EnglishResult.Unavailable(if (Parakeet.outOfMemory()) Unready.LowMemory else Unready.LoadFailed)
        }
        parakeet = loadedSession
        parakeetKind = kind
        parakeetPacked = pack
        englishUsed = true
        if (BuildConfig.DEBUG && kind == Engine.Ultra) {
            Log.d("HexSpeech", "cohere loaded pack=$pack threads=$threads")
        }
        return null
    }

    private fun freeParakeet() {
        if (parakeet != 0L) Parakeet.free(parakeet)
        parakeet = 0L; parakeetKind = null; parakeetPacked = false
    }

    /** Opens TinyASR (Labs › Fast Spanish dictation), freeing any other loaded model. */
    private fun openTinyAsr(app: Context): EnglishResult.Unavailable? {
        if (tinyAsr != 0L) return null
        if (ModelStore.tinyAsr.installed(app) == null) return EnglishResult.Unavailable(Unready.NoFile)
        if (shortOfMemory(app, TINYASR_SHORT_OF_MEMORY)) return EnglishResult.Unavailable(Unready.LowMemory)
        val gz = ModelStore.tinyAsr.verified(app) ?: return EnglishResult.Unavailable(Unready.NoFile)
        val (tzf, vad) = try {
            TinyAsrFiles.unpackGzip(gz, TinyAsrFiles.unpackedModelFile(gz)) to TinyAsrFiles.ensureVadFile(app)
        } catch (_: IOException) {
            return EnglishResult.Unavailable(Unready.LoadFailed)
        }
        unload(); freeParakeet(); freeTinyAsr()
        val loadedModels = try {
            TinyAsr.load(tzf.absolutePath, vad.absolutePath, threads, poolMask)
        } catch (_: UnsatisfiedLinkError) {
            return EnglishResult.Unavailable(Unready.LoadFailed)
        }
        opened++
        if (loadedModels == 0L) return EnglishResult.Unavailable(Unready.LoadFailed)
        tinyAsr = loadedModels
        tinyAsrUsed = true
        return null
    }

    private fun freeTinyAsr() {
        if (activeTinyAsrStreams > 0) { releaseDeferred = true; return }
        if (tinyAsr != 0L) TinyAsr.free(tinyAsr)
        tinyAsr = 0L
    }

    /** Lock-free ES+EN bigram LM wrapper over mmap'd TypingModels for TinyASR ILME+ELM+MBR N-best rescoring (< 0.4 ms). */
    private fun tinyAsrLm(app: Context): TinyAsrLm? {
        val es = runCatching { TypingModel.sharedAsset(app.assets, "es") }.getOrNull() ?: return null
        val en = runCatching { TypingModel.sharedAsset(app.assets, "en") }.getOrNull()
        return typingModelTinyAsrLm(es, en)
    }

    private fun decodeTinyAsr(app: Context, pcm: ShortArray, count: Int, options: SpeechOptions, job: Long): EnglishResult {
        decodeStarts()
        val vocab = options.recognitionHints.takeIf { it.isNotEmpty() }?.toTypedArray()
        val lm = tinyAsrLm(app)
        val nwp = if (!options.translate && options.spoken == DictationLanguage.Spanish)
            ly.anoma.hex.typing.NeuralLmStore.getIfLoaded("es") else null
        return TinyAsr.decode(tinyAsr, pcm, count, vocab, options.spoken.code, job)
            ?.let {
                PromptEcho.drop(
                    joinTinyAsrPieces(it, options, lm, nwp).let(::stripTrailingTinyAsrEllipsis),
                    options.recognitionHints,
                )
            }
            ?.let(EnglishResult::Text) ?: EnglishResult.Failed
    }

    /** Opens an incremental `tinyasr_file` stream for a Spanish dictation, keeping [tinyAsr] alive until closed.
     * Returns null if TinyASR cannot open so [MicCapture] falls back cleanly to Whisper via [decode]. */
    @Synchronized fun openTinyAsrStream(app: Context, options: SpeechOptions, job: Long): SpeechStream? {
        if (abandoned == job) return null
        val before = opened
        if (openTinyAsr(app) != null || tinyAsr == 0L) return null
        val loadedOnOpen = opened != before
        val vocab = options.recognitionHints.takeIf { it.isNotEmpty() }?.toTypedArray()
        val handle = try {
            TinyAsr.streamOpen(tinyAsr, vocab, options.spoken.code)
        } catch (_: UnsatisfiedLinkError) {
            return null
        }
        if (handle == 0L) return null
        activeTinyAsrStreams++
        keep()
        val choice = languageChoice(options.candidates)
        return object : SpeechStream {
            private var stream = handle
            private var firstStartedAt = 0L
            private var firstCpuMs = -1L
            private var totalDecodeMs = 0L

            override fun push(pcm: ShortArray, count: Int): Boolean = synchronized(SpeechModel) {
                if (stream == 0L || abandoned == job) return false
                if (firstStartedAt == 0L) {
                    firstCpuMs = cpuMs()
                    firstStartedAt = System.nanoTime()
                }
                val startNs = System.nanoTime()
                val ok = TinyAsr.streamPush(stream, pcm, count, job)
                if (!ok && abandoned != job) quickFailedJob = job
                totalDecodeMs += (System.nanoTime() - startNs) / 1_000_000
                keep()
                ok
            }

            override fun finish(): Heard = synchronized(SpeechModel) {
                try {
                    if (stream == 0L || abandoned == job) return Heard(null)
                    if (firstStartedAt == 0L) {
                        firstCpuMs = cpuMs()
                        firstStartedAt = System.nanoTime()
                    }
                    val startNs = System.nanoTime()
                    val bytes = TinyAsr.streamFinish(stream, job)
                    val endNs = System.nanoTime()
                    val endCpu = cpuMs()
                    totalDecodeMs += (endNs - startNs) / 1_000_000
                    val totalCpuMs = if (firstCpuMs >= 0 && endCpu >= 0) endCpu - firstCpuMs else -1L
                    spent = Spent(job, firstStartedAt, endNs, totalCpuMs,
                        null, loadedOnOpen, RanOn.TinyAsr, threads, choice, totalDecodeMs)
                    keep()
                    val lm = tinyAsrLm(app)
                    val nwp = if (!options.translate && options.spoken == DictationLanguage.Spanish)
                        ly.anoma.hex.typing.NeuralLmStore.getIfLoaded("es") else null
                    val text = bytes?.let {
                        PromptEcho.drop(
                            joinTinyAsrPieces(it, options, lm, nwp).let(::stripTrailingTinyAsrEllipsis),
                            options.recognitionHints,
                        )
                    }
                    if (text == null && abandoned != job) quickFailedJob = job
                    Heard(text)
                } finally {
                    close()
                }
            }

            override fun close() = synchronized(SpeechModel) {
                if (stream == 0L) return
                TinyAsr.streamClose(stream)
                stream = 0L
                activeTinyAsrStreams = (activeTinyAsrStreams - 1).coerceAtLeast(0)
                if (activeTinyAsrStreams == 0 && releaseDeferred) {
                    releaseDeferred = false
                    release()
                }
            }
        }
    }

    /** A tiny discardable Cohere decode to build its lazy scheduler/KV/threadpool while the user speaks;
     * output, timings and usage are ignored. Uses the dictation's [job] so cancelling aborts it promptly. */
    private fun warmUpUltra(language: String?, job: Long) {
        if (parakeet == 0L || (job != 0L && abandoned == job)) return
        try {
            val pcm = ShortArray(8_000)
            Parakeet.decode(parakeet, pcm, pcm.size, null, language, false, job)
        } catch (_: Throwable) {}
    }

    /** CPU packing is faster but copies the weights into anonymous memory; keep it only when plenty of RAM is free. */
    private fun ultraCpuPack(app: Context): Boolean {
        if (BuildConfig.DEBUG && Log.isLoggable("HexCpuPack", Log.DEBUG)) return false
        val info = ActivityManager.MemoryInfo()
        app.getSystemService(ActivityManager::class.java)?.getMemoryInfo(info) ?: return true
        return coherePacksWeights(info.availMem, info.lowMemory)
    }

    private fun cohereMemoryOk(app: Context): Boolean {
        if (BuildConfig.DEBUG && Log.isLoggable("HexLowMemory", Log.DEBUG)) return false
        val info = ActivityManager.MemoryInfo()
        app.getSystemService(ActivityManager::class.java)?.getMemoryInfo(info) ?: return true
        return cohereFitsMemory(info.availMem, info.lowMemory)
    }

    /** Android memory pressure: release the model under real pressure only. Routine UI_HIDDEN/BACKGROUND
     * callbacks (20/40) keep it warm; a later dictation shouldn't pay a cold load. */
    fun onTrimMemory(level: Int) {
        if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE) releaseSoon()
    }

    private fun shortOfMemory(app: Context, threshold: Long = SHORT_OF_MEMORY): Boolean {
        // Debug builds only: "adb shell setprop log.tag.HexLowMemory DEBUG" acts out a shortage, to see the fallback.
        if (BuildConfig.DEBUG && Log.isLoggable("HexLowMemory", Log.DEBUG)) return true
        val info = ActivityManager.MemoryInfo()
        app.getSystemService(ActivityManager::class.java)?.getMemoryInfo(info) ?: return false
        return info.lowMemory || info.availMem < threshold
    }

    /** Called under the SpeechModel lock: record the activity and only arm the timer when none is pending. */
    private fun keep() {
        lastActivityAt = System.nanoTime()
        if (pending != null) return
        val gen = ++keepGeneration
        pending = timer.schedule({ expire(gen) }, KEEP_MS, TimeUnit.MILLISECONDS)
    }
}

/** One bit per core the kernel rates at least half as strong as the strongest (cpu_capacity), the rule [SpeechModel.threads]
 * counts: a decode then runs its workers, and itself, on those cores instead of landing on slow ones.
 * 0, no restriction, when a core is unrated, when none has a positive rating, or when every core counts as fast (an 8
 * Elite: the rule can't tell them apart). Cores past 63 can't be named. */
internal fun fastCoreMask(capacities: List<Int?>): Long {
    if (capacities.isEmpty() || capacities.size > 64) return 0
    val rated = capacities.map { it ?: return 0 }
    val top = rated.max()
    if (top <= 0) return 0
    val fast = rated.withIndex().filter { (_, capacity) -> capacity * 2 >= top }
    if (fast.size == rated.size) return 0
    return fast.fold(0L) { mask, (core, _) -> mask or (1L shl core) }
}

internal object Whisper {
    init { CpuFeatures.loadSpeechLibrary("hexspeech") }
    external fun load(assets: AssetManager, file: String?): Long
    external fun free(handle: Long)
    external fun decode(handle: Long, small: Boolean, pcm: ShortArray, count: Int, threads: Int,
                        language: String, translate: Boolean, prompt: String?, job: Long): ByteArray?
    external fun abort(job: Long)
    /** The last decode's timings, for Labs › Diagnostics (hexspeech.cpp says what each is). */
    external fun timings(): LongArray?
    /** What the last decode chose among the languages it was given (hexspeech.cpp says what each value is). */
    external fun language(): LongArray?
    /** Keeps [threads] worker threads ready with the model [handle] for its decodes, or none (0, ggml's default: new
     * threads for every graph), on the cores [fastCores] has a bit for (0: no restriction, and also what a mask leaves
     * fewer cores than [threads] of). The pool is freed with the model. */
    external fun threadPool(handle: Long, threads: Int, fastCores: Long): Boolean
    /** The file this library loaded from, for Labs › Diagnostics. */
    external fun library(): String?
    /** The cores of [fast] a pool of [threads] would be kept on from this thread: 0 (any core) when fewer than [threads]
     * are usable or the kernel refuses to pin to them. */
    external fun usableCores(fast: Long, threads: Int): Long
    /** The cores model [handle]'s pool is kept on: -1 for no pool, 0 for any core. */
    external fun poolCores(handle: Long): Long
}
