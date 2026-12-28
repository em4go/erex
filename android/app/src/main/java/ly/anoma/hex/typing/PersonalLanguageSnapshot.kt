package ly.anoma.hex.typing

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.Inflater

/** Versioned, checksummed, deflated snapshot of the personal-language text format. Pure JVM so the
 * file and corruption paths can be tested without Android. */
internal object PersonalLanguageSnapshot {
    private const val MAGIC = 0x484D4C50 // "HPLM"
    private const val VERSION = 1
    private const val MAX_RAW = 32 * 1024 * 1024
    private const val MAX_COMPRESSED = 32 * 1024 * 1024

    fun pack(text: String): ByteArray {
        val raw = text.toByteArray(Charsets.UTF_8)
        require(raw.size <= MAX_RAW) { "snapshot too large" }
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION)
        deflater.setInput(raw); deflater.finish()
        val compressed = ByteArrayOutputStream(raw.size / 2 + 64)
        val buffer = ByteArray(8192)
        while (!deflater.finished()) {
            val n = deflater.deflate(buffer)
            if (n > 0) compressed.write(buffer, 0, n)
        }
        deflater.end()
        val payload = compressed.toByteArray()
        val out = ByteArrayOutputStream(16 + payload.size)
        DataOutputStream(out).apply {
            writeInt(MAGIC)
            writeInt(VERSION)
            writeInt(raw.size)
            writeLong(CRC32().apply { update(raw) }.value)
            writeInt(payload.size)
            write(payload)
            flush()
        }
        return out.toByteArray()
    }

    fun unpack(bytes: ByteArray): String? {
        try {
            val input = DataInputStream(ByteArrayInputStream(bytes))
            if (input.readInt() != MAGIC || input.readInt() != VERSION) return null
            val rawSize = input.readInt()
            if (rawSize !in 1..MAX_RAW) return null
            val checksum = input.readLong()
            val compressedSize = input.readInt()
            if (compressedSize !in 0..MAX_COMPRESSED) return null
            val compressed = ByteArray(compressedSize)
            input.readFully(compressed)
            if (input.available() != 0) return null
            val raw = ByteArray(rawSize)
            val inflater = Inflater()
            inflater.setInput(compressed)
            var total = 0
            try {
                while (!inflater.finished() && total < rawSize) {
                    val n = inflater.inflate(raw, total, rawSize - total)
                    if (n == 0) {
                        if (inflater.needsInput() || inflater.needsDictionary()) return null
                        break
                    }
                    total += n
                }
            } finally {
                inflater.end()
            }
            if (total != rawSize) return null
            if (CRC32().apply { update(raw) }.value != checksum) return null
            return raw.decodeToString(throwOnInvalidSequence = true)
        } catch (_: Exception) {
            return null
        }
    }

    /** Writes [bytes] to [target] via a synced temp file and atomic rename, keeping the previous
     * generation as [target].prev. Returns false if the write or rename failed. */
    fun writeAtomic(target: File, bytes: ByteArray): Boolean {
        val dir = target.parentFile ?: return false
        if (!dir.exists() && !dir.mkdirs()) return false
        val tmp = File(dir, target.name + ".tmp")
        val prev = File(dir, target.name + ".prev")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            if (target.exists()) {
                if (prev.exists()) prev.delete()
                if (!target.renameTo(prev)) {
                    target.copyTo(prev, overwrite = true)
                    if (!target.delete()) return false
                }
            }
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            return target.exists()
        } catch (_: Exception) {
            runCatching { tmp.delete() }
            return false
        }
    }

    /** Reads [target], falling back to its previous generation when the current file is missing or corrupt. */
    fun readObject(target: File, validate: (ByteArray) -> Boolean = { true }): ByteArray? {
        for (file in listOf(target, File(target.parentFile, target.name + ".prev"))) {
            if (!file.isFile) continue
            val bytes = runCatching { file.readBytes() }.getOrNull() ?: continue
            if (validate(bytes)) return bytes
        }
        return null
    }
}
