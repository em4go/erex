package ly.anoma.hex.usage

import android.content.Context
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/** The counters' one file: a small, versioned binary snapshot of the kept days. It never holds text, and it is
 * written atomically on the usage store's own thread, never on the keyboard's. */
internal object UsageStore {
    private const val MAGIC = 0x45524558 // "EREX"
    private const val VERSION = 1
    private const val MAX_DAYS = USAGE_RETENTION_DAYS + 2
    private const val MAX_ARRAYS = 64

    fun file(context: Context) = File(context.filesDir, "usage/summary.bin")

    fun load(file: File): UsageSnapshot? {
        if (!file.isFile) return null
        return runCatching {
            DataInputStream(BufferedInputStream(FileInputStream(file))).use { input ->
                if (input.readInt() != MAGIC || input.readInt() != VERSION) return null
                val dayCount = input.readInt()
                if (dayCount !in 0..MAX_DAYS) return null
                val days = LinkedHashMap<Long, UsageDayData>()
                repeat(dayCount) {
                    val day = input.readLong()
                    val settings = input.readLong()
                    val counters = readLongs(input, Counter.entries.size)
                    val histogramCount = input.readInt()
                    if (histogramCount !in 0..MAX_ARRAYS) return null
                    val histograms = Array(Histogram.entries.size) { h ->
                        if (h < histogramCount) readLongs(input, Histogram.entries[h].buckets)
                        else LongArray(Histogram.entries[h].buckets)
                    }
                    // Skip any stored histogram beyond today's enums, so an old file still loads.
                    for (h in Histogram.entries.size until histogramCount) readLongs(input, 0)
                    days[day] = UsageDayData(counters, histograms, settings)
                }
                UsageSnapshot(days.toSortedMap())
            }
        }.getOrNull()
    }

    fun save(file: File, snapshot: UsageSnapshot) {
        if (snapshot.days.isEmpty()) { file.delete(); return }
        file.parentFile?.mkdirs()
        val part = File(file.parentFile, file.name + ".part")
        DataOutputStream(BufferedOutputStream(FileOutputStream(part))).use { out ->
            out.writeInt(MAGIC)
            out.writeInt(VERSION)
            out.writeInt(snapshot.days.size)
            for ((day, data) in snapshot.days) {
                out.writeLong(day)
                out.writeLong(data.settings)
                writeLongs(out, data.counters, Counter.entries.size)
                out.writeInt(Histogram.entries.size)
                for (h in Histogram.entries) {
                    val stored = data.histograms.getOrNull(h.ordinal) ?: LongArray(h.buckets)
                    writeLongs(out, stored, h.buckets)
                }
            }
        }
        if (!part.renameTo(file)) {
            file.delete()
            if (!part.renameTo(file)) { part.delete(); throw java.io.IOException("usage store rename") }
        }
    }

    fun delete(file: File) { file.delete() }

    private fun readLongs(input: DataInputStream, size: Int): LongArray {
        if (size < 0 || size > 512) throw java.io.IOException("usage store size")
        val count = input.readInt()
        if (count !in 0..512) throw java.io.IOException("usage store count")
        val out = LongArray(size)
        for (i in 0 until count) {
            val value = input.readLong()
            if (i < size) out[i] = value
        }
        return out
    }

    private fun writeLongs(out: DataOutputStream, values: LongArray, size: Int) {
        out.writeInt(minOf(values.size, size))
        for (i in 0 until minOf(values.size, size)) out.writeLong(values[i])
    }
}
