package ly.anoma.hex.usage

import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.time.LocalDate
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONArray
import org.json.JSONObject

/** One decision the keyboard made, with the words it needs to be understood. These are the examples the person
 * opts into: they are written to the phone and never sent anywhere until the person shares the export. */
internal const val USAGE_EXAMPLES_SCHEMA = 2

internal sealed interface UsageRecord {
    val day: Long
    val session: String
    val seq: Long
    fun json(): JSONObject

    class Session(
        override val day: Long, override val session: String, override val seq: Long,
        val field: UsageField, val language: String, val layout: String, val settings: Long, val version: String,
    ) : UsageRecord {
        override fun json() = usageBase(this, "session")
            .put("field", field.name).put("language", language).put("layout", layout)
            .put("settingsMask", settings).put("appVersion", version)
    }

    class Pick(
        override val day: Long, override val session: String, override val seq: Long,
        val kind: PickKind, val rank: Int, val shown: List<String>, val typed: String, val picked: String,
        val previous: String?, val language: String, val field: UsageField,
    ) : UsageRecord {
        override fun json() = usageBase(this, "pick")
            .put("kind", kind.name).put("rank", rank).put("shown", JSONArray(shown))
            .put("typed", typed).put("picked", picked).put("language", language).put("field", field.name)
            .also { if (!previous.isNullOrEmpty()) it.put("previous", previous) }
    }

    class Fix(
        override val day: Long, override val session: String, override val seq: Long,
        val id: Long, val typed: String, val corrected: String, val previous: String?,
        val category: FixCategory, val language: String, val field: UsageField,
    ) : UsageRecord {
        override fun json() = usageBase(this, "fix")
            .put("id", id).put("typed", typed).put("corrected", corrected).put("category", category.name)
            .put("language", language).put("field", field.name)
            .also { if (!previous.isNullOrEmpty()) it.put("previous", previous) }
    }

    class FixEnd(
        override val day: Long, override val session: String, override val seq: Long,
        val id: Long, val outcome: FixOutcome,
    ) : UsageRecord {
        override fun json() = usageBase(this, "fix_end").put("id", id).put("outcome", outcome.name)
    }

    class Swipe(
        override val day: Long, override val session: String, override val seq: Long,
        val id: Long, val readings: List<String>, val chosen: String, val previous: String?,
        val ms: Long, val language: String, val field: UsageField,
    ) : UsageRecord {
        override fun json() = usageBase(this, "swipe")
            .put("id", id).put("readings", JSONArray(readings)).put("chosen", chosen).put("decodeMs", ms)
            .put("language", language).put("field", field.name)
            .also { if (!previous.isNullOrEmpty()) it.put("previous", previous) }
    }

    class SwipeEnd(
        override val day: Long, override val session: String, override val seq: Long,
        val id: Long, val outcome: SwipeOutcome, val rank: Int,
    ) : UsageRecord {
        override fun json() = usageBase(this, "swipe_end").put("id", id).put("outcome", outcome.name).put("rank", rank)
    }

    class SwipePath(
        override val day: Long, override val session: String, override val seq: Long,
        val id: Long, val points: Int, val path: String,
    ) : UsageRecord {
        override fun json() = usageBase(this, "path").put("id", id).put("points", points).put("path", path)
    }

}

private fun usageBase(record: UsageRecord, event: String) =
    JSONObject().put("schema", USAGE_EXAMPLES_SCHEMA).put("event", event)
        .put("day", LocalDate.ofEpochDay(record.day).toString())
        .put("session", record.session).put("seq", record.seq)

/** What the examples and their files weigh, for the page and the report. */
internal class UsageExamplesStats(val bytes: Long, val files: Int, val records: Long)

/** The append-only example writer. Records are queued on the keyboard's thread and written, flushed and pruned on
 * one daemon thread. A full queue or a full day drops the example and counts it; it never blocks typing. */
internal class UsageExamples(
    private val folder: File,
    private val capBytes: Long = 256L * 1024 * 1024,
    private val maxDayBytes: Long = 32L * 1024 * 1024,
    private val onDrop: (Counter) -> Unit = {},
) {
    private sealed interface Item {
        data class Record(val record: UsageRecord, val generation: Long) : Item
        data object Flush : Item
    }

    private val queue = ArrayBlockingQueue<Item>(512)
    private val lock = Any()
    @Volatile private var running = true
    private val droppedExampleCount = AtomicLong()
    private val droppedPathCount = AtomicLong()
    val droppedExamples: Long get() = droppedExampleCount.get()
    val droppedPaths: Long get() = droppedPathCount.get()
    val dropped: Long get() = droppedExamples + droppedPaths
    private var writer: BufferedWriter? = null
    private var writerFile: File? = null
    private var openDay = Long.MIN_VALUE
    @Volatile private var generation = 0L
    private val worker = Thread(::drain, "hex-usage-examples").apply { isDaemon = true; start() }

    /** Queues [record]; false when the writer is closed or the queue is full, so outcomes can skip orphans. */
    fun offer(record: UsageRecord): Boolean {
        if (!running) return false
        if (!queue.offer(Item.Record(record, generation))) {
            drop(record is UsageRecord.SwipePath)
            return false
        }
        return true
    }

    private fun drop(path: Boolean) {
        if (path) {
            droppedPathCount.incrementAndGet()
            onDrop(Counter.PathsDropped)
        } else {
            droppedExampleCount.incrementAndGet()
            onDrop(Counter.ExamplesDropped)
        }
    }

    /** Asks the writer to push what it has to disk, without waiting. */
    fun flush() { if (running) queue.offer(Item.Flush) }

    fun close() {
        if (!running) return
        running = false
        queue.offer(Item.Flush)
        worker.interrupt()
        runCatching { worker.join(2_000) }
        if (!worker.isAlive) closeWriter()
    }

    fun deleteAll() {
        synchronized(lock) {
            generation++
            queue.clear()
            closeWriter()
            folder.listFiles()?.forEach { it.delete() }
            folder.mkdirs()
            droppedExampleCount.set(0)
            droppedPathCount.set(0)
        }
    }

    fun stats(days: Int, today: Long): UsageExamplesStats = synchronized(lock) {
        flushWriter()
        Companion.stats(folder, days, today)
    }

    fun files(days: Int, today: Long): List<File> = synchronized(lock) {
        flushWriter()
        Companion.files(folder, days, today)
    }

    /** Reads the newest example lines for the page's preview, at most [limit] lines and [days] days. */
    fun recent(days: Int, limit: Int, today: Long): List<String> = synchronized(lock) {
        flushWriter()
        Companion.recent(folder, days, limit, today)
    }

    private fun drain() {
        var hasUnflushed = false
        while (true) {
            val first = try {
                if (hasUnflushed) queue.poll(1, TimeUnit.SECONDS) else queue.take()
            } catch (_: InterruptedException) {
                break
            }
            if (first != null) {
                var item: Item? = first
                while (item != null) {
                    when (item) {
                        is Item.Record -> if (item.generation == generation) {
                            write(item.record, item.generation)
                            hasUnflushed = true
                        }
                        Item.Flush -> {
                            flushWriter()
                            hasUnflushed = false
                        }
                    }
                    item = queue.poll()
                }
                if (hasUnflushed) {
                    flushWriter()
                    hasUnflushed = false
                }
            } else {
                flushWriter()
                hasUnflushed = false
            }
            if (!running) break
        }
        flushWriter()
        closeWriter()
    }

    private fun write(record: UsageRecord, offeredIn: Long) {
        synchronized(lock) {
            if (offeredIn != generation) return
            val file = fileFor(record.day)
            if (file != writerFile) open(file, record.day)
            val line = record.json().toString()
            if (file.length() + line.length > maxDayBytes) {
                drop(record is UsageRecord.SwipePath)
                return
            }
            val out = writer ?: return
            runCatching {
                out.write(line)
                out.newLine()
            }.onFailure { drop(record is UsageRecord.SwipePath) }
        }
    }

    private fun open(file: File, day: Long) {
        closeWriter()
        folder.mkdirs()
        writer = BufferedWriter(FileWriter(file, true))
        writerFile = file
        openDay = day
        prune(day)
    }

    private fun closeWriter() {
        runCatching { writer?.flush() }
        runCatching { writer?.close() }
        writer = null
        writerFile = null
        openDay = Long.MIN_VALUE
    }

    private fun flushWriter() {
        runCatching { writer?.flush() }
    }

    private fun fileFor(day: Long) = File(folder, LocalDate.ofEpochDay(day).toString() + ".ndjson")

    private fun prune(today: Long) {
        if (!folder.isDirectory) return
        val kept = Companion.files(folder, USAGE_RETENTION_DAYS, today)
        val from = today - USAGE_RETENTION_DAYS + 1
        folder.listFiles()?.forEach { file ->
            val day = Companion.dayOf(file)
            if (day != null && day < from) file.delete()
        }
        var total = kept.sumOf { it.length() }
        for (file in kept) {
            if (total <= capBytes) break
            if (file == writerFile) continue
            total -= file.length()
            file.delete()
        }
    }

    companion object {
        fun dayOf(file: File): Long? = runCatching {
            LocalDate.parse(file.name.removeSuffix(".ndjson")).toEpochDay()
        }.getOrNull()

        fun files(folder: File, days: Int, today: Long): List<File> {
            val from = today - days + 1
            return folder.listFiles { file -> file.isFile && file.name.endsWith(".ndjson") }
                ?.mapNotNull { file -> dayOf(file)?.let { it to file } }
                ?.filter { it.first in from..today }
                ?.sortedBy { it.first }
                ?.map { it.second }
                .orEmpty()
        }

        fun stats(folder: File, days: Int, today: Long): UsageExamplesStats {
            val files = files(folder, days, today)
            var records = 0L
            for (file in files) {
                file.bufferedReader().use { reader ->
                    while (reader.readLine() != null) records++
                }
            }
            return UsageExamplesStats(files.sumOf { it.length() }, files.size, records)
        }

        fun delete(folder: File) {
            folder.listFiles()?.forEach { it.delete() }
            folder.delete()
        }

        fun recent(folder: File, days: Int, limit: Int, today: Long): List<String> {
            val files = files(folder, days, today)
            val lines = ArrayList<String>()
            for (file in files.asReversed()) {
                val tail = ArrayDeque<String>()
                file.bufferedReader().useLines { sequence ->
                    for (line in sequence) {
                        if (tail.size == limit) tail.removeFirst()
                        tail.addLast(line)
                    }
                }
                lines.addAll(0, tail)
                if (lines.size >= limit) break
            }
            return lines.takeLast(limit)
        }
    }
}

/** The path of a swipe in key pitches, as a compact "x,y,t;x,y,t" string: two decimals, millisecond steps from
 * the first point. Only failed swipes are written, and the record says how many points it holds. */
internal fun encodeSwipePath(xs: DoubleArray, ys: DoubleArray, times: DoubleArray?, count: Int,
                             pitchX: Double, pitchY: Double): String? {
    if (count < 3 || pitchX <= 0.0 || pitchY <= 0.0) return null
    val start = times?.getOrNull(0) ?: 0.0
    val out = StringBuilder(count * 16)
    for (i in 0 until count) {
        if (i > 0) out.append(';')
        val x = xs[i] / pitchX
        val y = ys[i] / pitchY
        val ms = if (times == null) 0L else ((times[i] - start) * 1000).toLong()
        out.append(round2(x)).append(',').append(round2(y)).append(',').append(ms)
    }
    return out.toString()
}

private fun round2(value: Double): String {
    val rounded = Math.round(value * 100.0) / 100.0
    return if (rounded == rounded.toLong().toDouble()) rounded.toLong().toString() else rounded.toString()
}
