package ly.anoma.hex.usage

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import ly.anoma.hex.BuildConfig
import ly.anoma.hex.speech.DictationOutcome
import ly.anoma.hex.typing.TypingPreferences

/** The keyboard's local usage study. Counters are primitive, bounded and allocation-free on the key path; examples
 * are sparse records written by one background thread. Nothing here sends anything, and the facade takes no text
 * except the words a decision already holds, in [pick], [fixApplied] and [swipeCompleted]. */
internal object Usage {
    private const val FLUSH_MS = 15 * 60 * 1_000L
    private var dayCache = Long.MIN_VALUE
    private var dayAt = 0L
    private val counters = UsageCounters { today() }

    /** The day bucket, cached for a minute so an event is one atomic increment and no date allocation. */
    private fun today(): Long {
        val now = System.currentTimeMillis()
        if (dayCache == Long.MIN_VALUE || now - dayAt > 60_000L) {
            dayCache = LocalDate.now().toEpochDay()
            dayAt = now
        }
        return dayCache
    }
    private val ids = AtomicLong()
    private val seq = AtomicLong()
    private val generation = AtomicLong()
    private val storeLock = Any()
    private var app: Context? = null
    private var preferences: TypingPreferences? = null
    private var store: File? = null
    private var examples: UsageExamples? = null
    private var loaded = false
    private var loadStarted = false
    @Volatile private var savedVersion = 0L
    private var session = ""
    private var sessionField = UsageField.Text
    private var sessionLanguage = "es"
    private var lastMask = Long.MIN_VALUE
    private var lastSessionDay = Long.MIN_VALUE
    private var pendingSwipe: PendingSwipe? = null
    // Whether the current swipe wrote its example: only a plain text field may keep words.
    private var swipeExample = false
    private val flushExecutor = Executors.newSingleThreadExecutor {
        Thread(it, "hex-usage-store").apply { isDaemon = true }
    }
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val flushTask = object : Runnable {
        override fun run() {
            flush()
            if (enabled) main.postDelayed(this, FLUSH_MS)
        }
    }

    /** The study switch. The engine also gates every field, so a password or a private tab records nothing. */
    @Volatile var enabled = false
        private set
    @Volatile var examplesEnabled = false
        private set
    @Volatile var pathsEnabled = false
        private set
    @Volatile var started = false
        private set

    private class PendingSwipe(val id: Long, val day: Long, val session: String, val path: String?, val points: Int)

    fun start(context: Context, preferences: TypingPreferences) {
        if (app == null) {
            app = context.applicationContext
            store = UsageStore.file(context)
        }
        this.preferences = preferences
        started = true
        sync(preferences)
    }

    /** The switches changed. Turning the study off stops recording and keeps what is stored. */
    fun sync(preferences: TypingPreferences) {
        this.preferences = preferences
        enabled = preferences.usageStudy
        examplesEnabled = enabled && preferences.usageExamples
        pathsEnabled = examplesEnabled && preferences.usageSwipePaths
        if (!enabled) main.removeCallbacks(flushTask)
    }

    /** A new field is open: counts a session, stamps the day's settings and starts the periodic flush. */
    fun session(context: Context, field: UsageField, language: String, layout: String, preferences: TypingPreferences) {
        start(context, preferences)
        session = UUID.randomUUID().toString().take(8)
        sessionField = field
        sessionLanguage = language
        if (!enabled) return
        counters.inc(Counter.Sessions)
        val mask = UsageSettings.mask(preferences)
        counters.settings(mask)
        val day = today()
        if (examplesEnabled && (mask != lastMask || day != lastSessionDay)) {
            examples()?.offer(UsageRecord.Session(day, session, seq.incrementAndGet(), field, language, layout, mask,
                BuildConfig.VERSION_NAME))
            lastMask = mask
            lastSessionDay = day
        }
        ensureLoadedAsync()
        main.removeCallbacks(flushTask)
        main.postDelayed(flushTask, FLUSH_MS)
    }

    fun endSession() {
        main.removeCallbacks(flushTask)
        if (!enabled && counters.version == savedVersion && examples == null) return
        flush()
    }

    /** The keyboard service is going away: save the counts and close the example writer. */
    fun close() {
        main.removeCallbacks(flushTask)
        flush()
        examples?.close()
        examples = null
    }

    /** Counters go to disk now and then; examples are already queued. Never blocks the keyboard. */
    fun flush() {
        val file = store ?: return
        examples?.flush()
        if (counters.version == savedVersion) return
        val current = generation.get()
        flushExecutor.execute {
            synchronized(storeLock) {
                if (generation.get() != current) return@synchronized
                loadLocked(file)
                if (generation.get() != current) return@synchronized
                val targetVersion = counters.version
                if (targetVersion == savedVersion) return@synchronized
                if (runCatching { UsageStore.save(file, counters.snapshot()) }.isSuccess) {
                    savedVersion = targetVersion
                }
            }
        }
    }

    private fun ensureLoadedAsync() {
        val file = store ?: return
        if (loaded || loadStarted) return
        loadStarted = true
        flushExecutor.execute { loadLocked(file) }
    }

    @Synchronized private fun loadLocked(file: File) {
        if (loaded) return
        UsageStore.load(file)?.let(counters::merge)
        loaded = true
    }

    private fun examples(): UsageExamples? {
        if (!examplesEnabled) return null
        examples?.let { return it }
        val context = app ?: return null
        return UsageExamples(File(context.filesDir, "usage/examples"), onDrop = { count(it) }).also { examples = it }
    }

    // MARK: counters and examples

    fun count(counter: Counter) { if (enabled) counters.inc(counter) }

    fun keyTyped() { if (enabled) counters.inc(Counter.Keys) }

    fun wordTyped(language: String, field: UsageField, length: Int) {
        if (!enabled) return
        counters.inc(Counter.Words)
        val lang = languageBucket(language)
        if (lang >= 0) counters.hist(Histogram.WordsByLanguage, lang)
        counters.hist(Histogram.WordsByField, field.ordinal)
        counters.hist(Histogram.WordLength, wordLengthBucket(length))
    }

    fun pick(kind: PickKind, rank: Int, shown: List<String>, typed: String, picked: String, previous: String?,
             language: String, field: UsageField) {
        if (!enabled) return
        counters.inc(Counter.Picks)
        val lang = languageBucket(language)
        if (lang >= 0) counters.hist(Histogram.PicksByLanguage, lang)
        counters.hist(Histogram.PicksByKind, kind.ordinal)
        counters.hist(Histogram.PickRanks, rankBucket(rank))
        if (examplesEnabled && field == UsageField.Text) {
            examples()?.offer(UsageRecord.Pick(today(), session, seq.incrementAndGet(), kind, rank,
                shown.take(3), typed, picked, previous, language, field))
        }
    }

    fun nextShown() { count(Counter.NextShown) }
    fun nextPicked() { count(Counter.NextPicked) }
    fun nextDismissed() { count(Counter.NextDismissed) }

    /** Records a correction and returns the id its outcome will use; 0 when the study is off. */
    fun fixApplied(typed: String, corrected: String, previous: String?, category: FixCategory,
                   language: String, field: UsageField): Long {
        if (!enabled) return 0
        val id = ids.incrementAndGet()
        counters.inc(Counter.Fixes)
        val lang = languageBucket(language)
        if (lang >= 0) counters.hist(Histogram.FixesByLanguage, lang)
        counters.hist(Histogram.FixesByField, field.ordinal)
        counters.hist(Histogram.FixesByCategory, category.ordinal)
        if (examplesEnabled && field == UsageField.Text) {
            examples()?.offer(UsageRecord.Fix(today(), session, seq.incrementAndGet(), id, typed,
                corrected, previous, category, language, field))
        }
        return id
    }

    fun fixKept(id: Long) {
        if (!enabled || id <= 0) return
        counters.hist(Histogram.FixOutcomes, FixOutcome.Kept.ordinal)
        if (examplesEnabled) examples()?.offer(UsageRecord.FixEnd(today(), session,
            seq.incrementAndGet(), id, FixOutcome.Kept))
    }

    fun fixUndone(id: Long, byDelete: Boolean) {
        if (!enabled || id <= 0) return
        counters.inc(Counter.FixesUndone)
        val outcome = if (byDelete) FixOutcome.UndoneDelete else FixOutcome.UndoneTool
        counters.hist(Histogram.FixOutcomes, outcome.ordinal)
        if (examplesEnabled) examples()?.offer(UsageRecord.FixEnd(today(), session,
            seq.incrementAndGet(), id, outcome))
    }

    /** A swipe began; its id links the readings, the path and the outcome. */
    fun swipeStarted(): Long {
        if (!enabled) return 0
        counters.inc(Counter.SwipesStarted)
        swipeExample = false
        pendingSwipe = null
        return ids.incrementAndGet()
    }

    fun swipeCompleted(id: Long, readings: List<String>, chosen: String, previous: String?, ms: Long,
                       language: String, field: UsageField, path: String?, points: Int) {
        if (!enabled) return
        counters.inc(Counter.Swipes)
        if (readings.isNotEmpty()) counters.inc(Counter.SwipesRead)
        val lang = languageBucket(language)
        if (lang >= 0) counters.hist(Histogram.SwipesByLanguage, lang)
        counters.hist(Histogram.SwipesByField, field.ordinal)
        counters.hist(Histogram.SwipeMs, latencyBucket(ms * 1_000_000))
        if (id <= 0) return
        swipeExample = examplesEnabled && field == UsageField.Text
        if (swipeExample) {
            examples()?.offer(UsageRecord.Swipe(today(), session, seq.incrementAndGet(), id,
                readings.take(8), chosen, previous, ms, language, field))
            if (pathsEnabled && path != null) {
                pendingSwipe = PendingSwipe(id, today(), session, path, points)
            }
        } else {
            pendingSwipe = null
        }
    }

    /** The swipe typed nothing: the decoder's failure, recorded with its path when paths are on. */
    fun swipeNoReading(readings: List<String>, previous: String?, ms: Long, language: String, field: UsageField,
                       path: String?, points: Int) {
        if (!enabled) return
        counters.hist(Histogram.SwipeMs, latencyBucket(ms * 1_000_000))
        counters.hist(Histogram.SwipesByOutcome, SwipeOutcome.NoReading.ordinal)
        if (!examplesEnabled || field != UsageField.Text) return
        val id = ids.incrementAndGet()
        examples()?.offer(UsageRecord.Swipe(today(), session, seq.incrementAndGet(), id,
            readings.take(8), "", previous, ms, language, field))
        examples()?.offer(UsageRecord.SwipeEnd(today(), session, seq.incrementAndGet(), id,
            SwipeOutcome.NoReading, 0))
        if (pathsEnabled && path != null) {
            examples()?.offer(UsageRecord.SwipePath(today(), session, seq.incrementAndGet(), id,
                points, path))
        }
    }

    fun swipeOutcome(id: Long, outcome: SwipeOutcome, rank: Int = 0) {
        if (!enabled || id <= 0) return
        counters.hist(Histogram.SwipesByOutcome, outcome.ordinal)
        if (!examplesEnabled || !swipeExample) { swipeExample = false; pendingSwipe = null; return }
        val today = today()
        examples()?.offer(UsageRecord.SwipeEnd(today, session, seq.incrementAndGet(), id, outcome, rank))
        val pending = pendingSwipe ?: return
        if (pending.id != id) return
        if (outcome == SwipeOutcome.Alternative || outcome == SwipeOutcome.Deleted) {
            pending.path?.let {
                examples()?.offer(UsageRecord.SwipePath(pending.day, pending.session, seq.incrementAndGet(), id,
                    pending.points, it))
            }
        }
        pendingSwipe = null
    }

    fun swipeCancelled() {
        if (enabled) counters.hist(Histogram.SwipesByOutcome, SwipeOutcome.Cancelled.ordinal)
        swipeExample = false
    }

    fun blockSuggestion() = count(Counter.Blocks)

    /** A dictation went into the editor, in [language]'s code ("en" when translated, as inserted). Languages
     * with no [ly.anoma.hex.speech.Spoken] entry (nl, pl) count in the total but in no per-language bucket. */
    fun dictationInserted(language: String? = null) {
        if (!enabled) return
        counters.inc(Counter.Dictations)
        if (language != null) {
            val lang = languageBucket(language)
            if (lang >= 0) counters.hist(Histogram.DictationsByLanguage, lang)
        }
    }
    fun dictationUndone() = count(Counter.DictationUndos)

    /** How a tracked dictation settled (kept, edited, rewritten…), with the words the person changed in it.
     * Numbers only: the tracker holds the text in memory and this takes none of it. */
    fun dictationOutcome(outcome: DictationOutcome, changedWords: Int) {
        if (!enabled) return
        counters.hist(Histogram.DictationOutcomes, outcome.ordinal)
        if (changedWords > 0) counters.add(Counter.DictationChangedWords, changedWords.toLong())
    }

    /** How long one decode took, in milliseconds from the dictation's own timings (✓ to text, decode only). */
    fun dictationDecode(ms: Long) {
        if (!enabled || ms < 0L) return
        counters.hist(Histogram.DecodeMs, decodeBucket(ms))
    }

    /** Times a commit to the editor, only when the study is on. Returns 0 when it is off. */
    fun nano(): Long = if (enabled) System.nanoTime() else 0L
    fun commit(started: Long) {
        if (started != 0L) counters.hist(Histogram.CommitMs, latencyBucket(System.nanoTime() - started))
    }
    fun strip(started: Long) {
        if (started != 0L) counters.hist(Histogram.StripMs, latencyBucket(System.nanoTime() - started))
    }

    // MARK: reading, sharing and deleting

    fun snapshot(context: Context): UsageSnapshot {
        if (app == null) start(context, TypingPreferences(context))
        synchronized(storeLock) {
            val file = store ?: return counters.snapshot()
            if (!loaded) loadLocked(file)
            return counters.snapshot()
        }
    }

    fun report(context: Context, days: Int): UsageReport {
        val today = today()
        val snapshot = snapshot(context)
        return UsageReport.build(snapshot, today, days, examplesStats(context, days), examples?.dropped ?: 0L)
    }

    fun examplesStats(context: Context, days: Int): UsageExamplesStats {
        val today = today()
        return examples?.stats(days, today)
            ?: UsageExamples.stats(File(context.filesDir, "usage/examples"), days, today)
    }

    fun recentExamples(context: Context, days: Int, limit: Int): List<String> =
        UsageExamples.recent(File(context.filesDir, "usage/examples"), days, limit, today())

    fun hasData(context: Context): Boolean =
        counters.hasData() || UsageStore.file(context).isFile ||
            File(context.filesDir, "usage/examples").listFiles()?.isNotEmpty() == true

    fun deleteAll(context: Context) {
        synchronized(storeLock) {
            generation.incrementAndGet()
            counters.clear()
            savedVersion = counters.version
            loaded = true
            pendingSwipe = null
            examples?.deleteAll()
            UsageExamples.delete(File(context.filesDir, "usage/examples"))
            UsageStore.delete(store ?: UsageStore.file(context))
        }
    }

    fun deleteExamples(context: Context) {
        pendingSwipe = null
        swipeExample = false
        examples?.deleteAll()
        UsageExamples.delete(File(context.filesDir, "usage/examples"))
    }
}
