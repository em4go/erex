package ly.anoma.hex.speech

import java.io.File
import java.util.zip.GZIPOutputStream
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TinyAsrTest {
    private fun options(
        spoken: DictationLanguage = DictationLanguage.Spanish,
        translate: Boolean = false,
        tinyAsrSpanish: Boolean = true,
        candidates: List<DictationLanguage> = emptyList(),
        fastEnglish: Boolean = false,
    ) = SpeechOptions(
        style = Style.Polished,
        spoken = spoken,
        clean = true,
        translate = translate,
        fastEnglish = fastEnglish,
        tinyAsrSpanish = tinyAsrSpanish,
        candidates = candidates,
    )

    @Test fun routesOnlySingleLanguageSpanishWhenEnabledAndNotTranslating() {
        assertEquals(Engine.TinyAsr, engineFor(options()))
        assertEquals(Engine.Ultra, engineFor(options(tinyAsrSpanish = false)))
        assertEquals(Engine.Standard, engineFor(options(translate = true)))
        assertEquals(Engine.Ultra, engineFor(options(candidates = listOf(DictationLanguage.Spanish, DictationLanguage.English))))
        assertEquals(Engine.Ultra, engineFor(options(spoken = DictationLanguage.English)))
        assertEquals(Engine.English, engineFor(options(spoken = DictationLanguage.English, fastEnglish = true)))
        assertEquals(Engine.TinyAsr, engineFor(options(candidates = listOf(DictationLanguage.Spanish))))
    }

    @Test fun transcribeSuccessAndFallbacksMatchFastEnglishSemantics() {
        var standardCalls = 0
        val pcm = ShortArray(16_000)

        val ok = transcribe(Engine.TinyAsr, pcm, pcm.size, { false },
            english = { _, _ -> EnglishResult.Text("Hola mundo.") },
            standard = { _, _ -> standardCalls++; "fallback" })
        assertEquals(Decoded("Hola mundo.", RanOn.TinyAsr), ok)
        assertEquals(0, standardCalls)

        val missing = transcribe(Engine.TinyAsr, pcm, pcm.size, { false },
            english = { _, _ -> EnglishResult.Unavailable(Unready.NoFile) },
            standard = { _, _ -> standardCalls++; "whisper text" })
        assertEquals(Decoded("whisper text", RanOn.TinyAsrNoFile), missing)
        assertEquals(1, standardCalls)

        val lowMem = transcribe(Engine.TinyAsr, pcm, pcm.size, { false },
            english = { _, _ -> EnglishResult.Unavailable(Unready.LowMemory) },
            standard = { _, _ -> standardCalls++; "whisper text" })
        assertEquals(Decoded("whisper text", RanOn.TinyAsrLowMemory), lowMem)
        assertFalse(lowMem.lowMemory)
        assertEquals(2, standardCalls)

        val loadFail = transcribe(Engine.TinyAsr, pcm, pcm.size, { false },
            english = { _, _ -> EnglishResult.Unavailable(Unready.LoadFailed) },
            standard = { _, _ -> standardCalls++; "whisper text" })
        assertEquals(Decoded("whisper text", RanOn.TinyAsrLoadFailed), loadFail)
        assertEquals(3, standardCalls)

        val failed = transcribe(Engine.TinyAsr, pcm, pcm.size, { false },
            english = { _, _ -> EnglishResult.Failed },
            standard = { _, _ -> standardCalls++; "whisper text" })
        assertEquals(Decoded("whisper text", RanOn.TinyAsrFailed), failed)
        assertEquals(4, standardCalls)

        val aborted = transcribe(Engine.TinyAsr, pcm, pcm.size, { true },
            english = { _, _ -> EnglishResult.Failed },
            standard = { _, _ -> standardCalls++; "should not run" })
        assertNull(aborted.text)
        assertEquals(RanOn.TinyAsr, aborted.ran)
        assertEquals(4, standardCalls)
    }

    @Test fun unpackGzipExtractsReusesAndUpdatesWhenSourceIsNewer() {
        val dir = createTempDirectory().toFile()
        val gz = File(dir, "tinyasr-en-es-it-pt-hash.tzf.gz")
        val target = TinyAsrFiles.unpackedModelFile(gz)
        assertEquals("tinyasr-en-es-it-pt-hash.tzf", target.name)

        GZIPOutputStream(gz.outputStream()).use { it.write("primero".toByteArray()) }
        gz.setLastModified(10_000L)

        assertEquals(target, TinyAsrFiles.unpackGzip(gz, target))
        assertEquals("primero", target.readText())
        assertTrue(target.lastModified() >= gz.lastModified())

        // Sentinel content stays untouched while target is at least as new as source.
        target.writeText("cache")
        target.setLastModified(20_000L)
        assertEquals(target, TinyAsrFiles.unpackGzip(gz, target))
        assertEquals("cache", target.readText())

        // A newer source forces a fresh unpack.
        GZIPOutputStream(gz.outputStream()).use { it.write("segundo".toByteArray()) }
        gz.setLastModified(30_000L)
        assertEquals(target, TinyAsrFiles.unpackGzip(gz, target))
        assertEquals("segundo", target.readText())
        assertFalse(File(dir, "${target.name}.tmp").exists())
    }

    @Test fun stripTrailingTinyAsrEllipsisRemovesOnlySyntheticAsciiSuffix() {
        assertEquals("Hola mundo", stripTrailingTinyAsrEllipsis("Hola mundo..."))
        assertEquals("Hola mundo", stripTrailingTinyAsrEllipsis("Hola mundo ..."))
        assertEquals("Hola…", stripTrailingTinyAsrEllipsis("Hola…"))
        assertEquals("Hola... mundo.", stripTrailingTinyAsrEllipsis("Hola... mundo."))
        assertEquals("Hola.", stripTrailingTinyAsrEllipsis("Hola."))
        assertEquals("", stripTrailingTinyAsrEllipsis("..."))
    }

    @Test fun recognizerStreamDefaultReturnsNullAndCustomStreamFollowsLifecycle() {
        val opts = options()
        val fallbackRecognizer = object : Recognizer {
            override fun decode(pcm: ShortArray, count: Int, options: SpeechOptions, job: Long) = Heard("fallback")
        }
        assertNull(fallbackRecognizer.openStream(opts, 1L))

        val events = mutableListOf<String>()
        val streamingRecognizer = object : Recognizer {
            override fun decode(pcm: ShortArray, count: Int, options: SpeechOptions, job: Long) = Heard("unused")
            override fun openStream(options: SpeechOptions, job: Long): SpeechStream = object : SpeechStream {
                override fun push(pcm: ShortArray, count: Int): Boolean { events += "push:$count"; return true }
                override fun finish(): Heard { events += "finish"; close(); return Heard("hola") }
                override fun close() { events += "close" }
            }
        }
        val stream = streamingRecognizer.openStream(opts, 2L)!!
        assertTrue(stream.push(ShortArray(8_000), 8_000))
        assertEquals("hola", stream.finish().text)
        assertEquals(listOf("push:8000", "finish", "close"), events)
    }
}
