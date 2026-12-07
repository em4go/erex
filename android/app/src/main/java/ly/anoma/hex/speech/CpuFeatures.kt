package ly.anoma.hex.speech

import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Detects ARM64 CPU features from Linux's `/proc/self/auxv` (`AT_HWCAP` and `AT_HWCAP2`) so Hex loads the faster
 * `armv8.2-a+dotprod+fp16+i8mm` native libraries on modern phones and falls back cleanly to the baseline `armv8-a`
 * libraries on older processors without risking `SIGILL`. */
internal object CpuFeatures {
    internal const val AT_HWCAP = 16L
    internal const val AT_HWCAP2 = 26L

    // arm64 Linux asm/hwcap.h bits required by -march=armv8.2-a+dotprod+fp16+i8mm
    internal const val HWCAP_CRC32 = 1L shl 7
    internal const val HWCAP_ATOMICS = 1L shl 8
    internal const val HWCAP_FPHP = 1L shl 9
    internal const val HWCAP_ASIMDHP = 1L shl 10
    internal const val HWCAP_ASIMDRDM = 1L shl 12
    internal const val HWCAP_ASIMDDP = 1L shl 20
    internal const val REQUIRED_HWCAP = HWCAP_CRC32 or HWCAP_ATOMICS or HWCAP_FPHP or HWCAP_ASIMDHP or HWCAP_ASIMDRDM or HWCAP_ASIMDDP

    internal const val HWCAP2_I8MM = 1L shl 13

    /** Parses a 64-bit little-endian `/proc/self/auxv` buffer and returns whether every feature required by
     * `armv8.2-a+dotprod+fp16+i8mm` is reported by the kernel (Linux arm64 only sets a bit when every core has it). */
    internal fun hasArmV82I8mm(auxv: ByteArray): Boolean {
        if (auxv.size < 16) return false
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
        return (hwcap and REQUIRED_HWCAP) == REQUIRED_HWCAP && (hwcap2 and HWCAP2_I8MM) == HWCAP2_I8MM
    }

    private val supportsV82I8mm: Boolean by lazy {
        if (System.getProperty("os.arch") != "aarch64") return@lazy false
        runCatching { hasArmV82I8mm(File("/proc/self/auxv").readBytes()) }.getOrDefault(false)
    }

    /** Loads `${baseName}_v82` when the processor supports `armv8.2-a+dotprod+fp16+i8mm`, else falls back to `baseName`. */
    fun loadSpeechLibrary(baseName: String): String {
        if (supportsV82I8mm) {
            val fast = "${baseName}_v82"
            try {
                System.loadLibrary(fast)
                Log.i("HexSpeech", "loaded $fast (armv8.2-a+dotprod+fp16+i8mm)")
                return fast
            } catch (e: UnsatisfiedLinkError) {
                Log.w("HexSpeech", "failed to load $fast, falling back to $baseName: ${e.message}")
            } catch (e: SecurityException) {
                Log.w("HexSpeech", "blocked loading $fast, falling back to $baseName: ${e.message}")
            }
        }
        System.loadLibrary(baseName)
        Log.i("HexSpeech", "loaded $baseName (armv8-a)")
        return baseName
    }
}
