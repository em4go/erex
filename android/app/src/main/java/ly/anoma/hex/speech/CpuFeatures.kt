package ly.anoma.hex.speech

import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Detects ARM64 CPU features from Linux's `/proc/self/auxv` (`AT_HWCAP` and `AT_HWCAP2`) so Hex loads the fastest
 * compatible native library on every device without risking `SIGILL`:
 * 1. `*_v82` (`armv8.2-a+dotprod+fp16+i8mm`) on ARMv8.6+/Cortex-A510/A710/X2+ phones
 * 2. `*_v82dp` (`armv8.2-a+dotprod+fp16`) on ARMv8.2 phones without `i8mm` (Pixel 4–7, Snapdragon 695/778G/855/865/888)
 * 3. baseline (`armv8-a`) on older processors. */
internal object CpuFeatures {
    internal const val AT_HWCAP = 16L
    internal const val AT_HWCAP2 = 26L

    // arm64 Linux asm/hwcap.h bits required by -march=armv8.2-a+dotprod+fp16
    internal const val HWCAP_CRC32 = 1L shl 7
    internal const val HWCAP_ATOMICS = 1L shl 8
    internal const val HWCAP_FPHP = 1L shl 9
    internal const val HWCAP_ASIMDHP = 1L shl 10
    internal const val HWCAP_ASIMDRDM = 1L shl 12
    internal const val HWCAP_ASIMDDP = 1L shl 20
    internal const val REQUIRED_HWCAP = HWCAP_CRC32 or HWCAP_ATOMICS or HWCAP_FPHP or HWCAP_ASIMDHP or HWCAP_ASIMDRDM or HWCAP_ASIMDDP

    internal const val HWCAP2_I8MM = 1L shl 13

    private fun parseHwcaps(auxv: ByteArray): Pair<Long, Long>? {
        if (auxv.size < 16) return null
        val buf = ByteBuffer.wrap(auxv).order(ByteOrder.LITTLE_ENDIAN)
        var hwcap = 0L
        var hwcap2 = 0L
        while (buf.remaining() >= 16) {
            val type = buf.long
            val value = buf.long
            if (type == 0L) break
            when (type) {
                AT_HWCAP -> hwcap = value
                AT_HWCAP2 -> hwcap2 = value
            }
        }
        return hwcap to hwcap2
    }

    /** Whether `/proc/self/auxv` reports every feature required by `armv8.2-a+dotprod+fp16`. */
    internal fun hasArmV82DotProd(auxv: ByteArray): Boolean {
        val (hwcap, _) = parseHwcaps(auxv) ?: return false
        return (hwcap and REQUIRED_HWCAP) == REQUIRED_HWCAP
    }

    /** Parses a 64-bit little-endian `/proc/self/auxv` buffer and returns whether every feature required by
     * `armv8.2-a+dotprod+fp16+i8mm` is reported by the kernel (Linux arm64 only sets a bit when every core has it). */
    internal fun hasArmV82I8mm(auxv: ByteArray): Boolean {
        val (hwcap, hwcap2) = parseHwcaps(auxv) ?: return false
        return (hwcap and REQUIRED_HWCAP) == REQUIRED_HWCAP && (hwcap2 and HWCAP2_I8MM) == HWCAP2_I8MM
    }

    private val auxvBytes: ByteArray by lazy {
        if (System.getProperty("os.arch") != "aarch64") ByteArray(0)
        else runCatching { File("/proc/self/auxv").readBytes() }.getOrDefault(ByteArray(0))
    }
    private val supportsV82I8mm: Boolean by lazy { hasArmV82I8mm(auxvBytes) }
    private val supportsV82DotProd: Boolean by lazy { hasArmV82DotProd(auxvBytes) }

    /** Loads `${baseName}_v82` (dotprod+fp16+i8mm) or `${baseName}_v82dp` (dotprod+fp16) when supported,
     * falling back cleanly to `baseName` (`armv8-a`). */
    fun loadSpeechLibrary(baseName: String): String {
        val candidates = buildList {
            if (supportsV82I8mm) add("${baseName}_v82" to "armv8.2-a+dotprod+fp16+i8mm")
            if (supportsV82DotProd) add("${baseName}_v82dp" to "armv8.2-a+dotprod+fp16")
        }
        for ((lib, desc) in candidates) {
            try {
                System.loadLibrary(lib)
                Log.i("HexSpeech", "loaded $lib ($desc)")
                return lib
            } catch (e: UnsatisfiedLinkError) {
                Log.w("HexSpeech", "failed to load $lib, falling back: ${e.message}")
            } catch (e: SecurityException) {
                Log.w("HexSpeech", "blocked loading $lib, falling back: ${e.message}")
            }
        }
        System.loadLibrary(baseName)
        Log.i("HexSpeech", "loaded $baseName (armv8-a)")
        return baseName
    }
}
