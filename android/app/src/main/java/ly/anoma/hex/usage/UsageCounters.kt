package ly.anoma.hex.usage

import java.time.LocalDate
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicLongArray

/** How many days of counts and examples are kept. */
internal const val USAGE_RETENTION_DAYS = 90

/** One day's numbers, as the store writes them and the report reads them. */
internal class UsageDayData(val counters: LongArray, val histograms: Array<LongArray>, val settings: Long)

/** The fixed, bounded set of days the app keeps. */
internal class UsageSnapshot(val days: Map<Long, UsageDayData>)

/** Counters and histograms for the last [USAGE_RETENTION_DAYS] days. Every cell is atomic so the keyboard can
 * increment on its main thread while the store reads a snapshot on its own thread. There is no lock on the hot
 * path, no allocation and no text. */
internal class UsageCounters(private val today: () -> Long = { LocalDate.now().toEpochDay() }) {
    internal class Day(val day: Long) {
        val counters = AtomicLongArray(Counter.entries.size)
        val histograms = Array(Histogram.entries.size) { AtomicLongArray(Histogram.entries[it].buckets) }
        val settings = AtomicLong()

        fun inc(counter: Counter) { counters.incrementAndGet(counter.ordinal) }
        fun bucket(histogram: Histogram, bucket: Int) {
            if (bucket in 0 until histogram.buckets) histograms[histogram.ordinal].incrementAndGet(bucket)
        }
        fun add(counter: Counter, delta: Long) { if (delta != 0L) counters.addAndGet(counter.ordinal, delta) }
        fun addBucket(histogram: Histogram, bucket: Int, delta: Long) {
            if (delta != 0L && bucket in 0 until histogram.buckets) histograms[histogram.ordinal].addAndGet(bucket, delta)
        }
        fun data() = UsageDayData(
            LongArray(counters.length()) { counters.get(it) },
            Array(histograms.size) { h -> LongArray(histograms[h].length()) { histograms[h].get(it) } },
            settings.get(),
        )
        companion object {
            fun from(day: Long, data: UsageDayData): Day {
                val out = Day(day)
                for (i in 0 until minOf(out.counters.length(), data.counters.size)) out.counters.set(i, data.counters[i])
                for (h in Histogram.entries) {
                    val stored = data.histograms.getOrNull(h.ordinal) ?: continue
                    for (i in 0 until minOf(out.histograms[h.ordinal].length(), stored.size)) out.histograms[h.ordinal].set(i, stored[i])
                }
                out.settings.set(data.settings)
                return out
            }
        }
    }

    private val slots = arrayOfNulls<Day>(USAGE_RETENTION_DAYS)
    private val mutations = AtomicLong()
    val version: Long get() = mutations.get()

    /** The bucket for [day], creating it (and dropping whatever occupied the slot) when the day turns. */
    fun day(day: Long = today()): Day {
        val index = Math.floorMod(day, USAGE_RETENTION_DAYS.toLong()).toInt()
        val current = slots[index]
        if (current != null && current.day == day) return current
        return synchronized(this) {
            val again = slots[index]
            if (again != null && again.day == day) again
            else Day(day).also { slots[index] = it }
        }
    }

    fun inc(counter: Counter) { day().inc(counter); mutations.incrementAndGet() }
    fun add(counter: Counter, delta: Long) { if (delta != 0L) { day().add(counter, delta); mutations.incrementAndGet() } }
    fun hist(histogram: Histogram, bucket: Int) { day().bucket(histogram, bucket); mutations.incrementAndGet() }
    fun settings(mask: Long) { day().settings.updateAndGet { it or mask }; mutations.incrementAndGet() }

    /** A copy of every kept day, newest last. Days older than the retention window are dropped here. */
    @Synchronized fun snapshot(now: Long = today()): UsageSnapshot {
        val from = now - USAGE_RETENTION_DAYS + 1
        val out = LinkedHashMap<Long, UsageDayData>()
        for (slot in slots) if (slot != null && slot.day >= from) out[slot.day] = slot.data()
        return UsageSnapshot(out.toSortedMap())
    }

    /** Adds a stored snapshot to what this process has counted, keeping the newer value on a slot collision. */
    @Synchronized fun merge(snapshot: UsageSnapshot, now: Long = today()) {
        val from = now - USAGE_RETENTION_DAYS + 1
        for ((day, data) in snapshot.days) {
            if (day < from || day > now) continue
            val index = Math.floorMod(day, USAGE_RETENTION_DAYS.toLong()).toInt()
            val current = slots[index]
            if (current != null && current.day == day) {
                for (counter in Counter.entries) current.add(counter, data.counters.getOrElse(counter.ordinal) { 0 })
                for (h in Histogram.entries) {
                    val stored = data.histograms.getOrNull(h.ordinal) ?: continue
                    for (i in 0 until minOf(h.buckets, stored.size)) current.addBucket(h, i, stored[i])
                }
                current.settings.updateAndGet { it or data.settings }
            } else if (current == null || current.day < day) {
                slots[index] = Day.from(day, data)
            }
        }
    }

    @Synchronized fun clear() { slots.fill(null) }

    @Synchronized fun hasData(): Boolean = slots.any { slot ->
        slot != null && (slot.settings.get() != 0L ||
            (0 until slot.counters.length()).any { slot.counters.get(it) != 0L } ||
            slot.histograms.any { h -> (0 until h.length()).any { h.get(it) != 0L } })
    }
}
