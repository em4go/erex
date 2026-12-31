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

    @Test fun tinyAsrPiecesDecodeSplitAndRepairSeams() {
        assertEquals(listOf("Hola.", "Mundo."), tinyAsrPieces(arrayOf(
            "Hola.".encodeToByteArray(), ByteArray(0), " ".encodeToByteArray(), "Mundo.".encodeToByteArray())))

        // A piece split at a pause can gain a dangling period and a fresh-clip capital.
        val split = arrayOf("Quiero que vengas.".encodeToByteArray(), "Porque mañana no puedo".encodeToByteArray())
        assertEquals("Quiero que vengas porque mañana no puedo", joinTinyAsrPieces(split, options()))

        // Names and vocabulary terms keep their capital at a repaired seam.
        val name = arrayOf("Vamos a.".encodeToByteArray(), "Madrid mañana".encodeToByteArray())
        assertEquals("Vamos a Madrid mañana", joinTinyAsrPieces(name, options()))

        // The end-of-stream synthetic ellipsis is still stripped after joining, while a pause before "Y" repairs the period.
        val trailingContinue = arrayOf("Primera parte.".encodeToByteArray(), "Y esto sigue...".encodeToByteArray())
        assertEquals("Primera parte y esto sigue", stripTrailingTinyAsrEllipsis(joinTinyAsrPieces(trailingContinue, options())))
        val trailingNewSentence = arrayOf("Primera parte.".encodeToByteArray(), "Ahora esto sigue...".encodeToByteArray())
        assertEquals("Primera parte. Ahora esto sigue", stripTrailingTinyAsrEllipsis(joinTinyAsrPieces(trailingNewSentence, options())))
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

    @Test fun defaultListenForLanguageDisablesAutoListenForSingleLanguageLabs() {
        assertTrue(defaultListenForLanguage(fastEnglish = false, tinyAsrSpanish = false))
        assertFalse(defaultListenForLanguage(fastEnglish = true, tinyAsrSpanish = false))
        assertFalse(defaultListenForLanguage(fastEnglish = false, tinyAsrSpanish = true))
        assertFalse(defaultListenForLanguage(fastEnglish = true, tinyAsrSpanish = true))

        // With listenForLanguage off (empty candidates), single-language Spanish Automatic routes to TinyASR.
        assertEquals(Engine.TinyAsr, engineFor(options(tinyAsrSpanish = true, candidates = emptyList())))
        // If a user explicitly overrides listenForLanguage on and candidates holds two languages, Cohere runs.
        assertEquals(Engine.Ultra, engineFor(options(tinyAsrSpanish = true,
            candidates = listOf(DictationLanguage.Spanish, DictationLanguage.English))))
    }

    @Test fun streamFallbackBufferRetainsAllChunksForMidFlightAndFinishFailures() {
        // 1. Mid-flight push failure on chunk 3 of 5: chunks 1-5 plus tail must all survive in exact order.
        val buffer = StreamFallbackBuffer(maxSamples = 100L)
        val chunks = (0 until 5).map { idx -> ShortArray(4) { i -> (idx * 10 + i + 1).toShort() } }
        var failed = false
        for ((idx, chunk) in chunks.withIndex()) {
            buffer.append(chunk)
            if (!failed && idx == 2) failed = true
        }
        assertTrue(failed)
        val tail = shortArrayOf(91, 92)
        assertEquals(20L, buffer.samples)
        val expected = shortArrayOf(
            1, 2, 3, 4,
            11, 12, 13, 14,
            21, 22, 23, 24,
            31, 32, 33, 34,
            41, 42, 43, 44,
            91, 92,
        )
        assertTrue(expected.contentEquals(buffer.drainWithTail(tail)))
        assertEquals(0L, buffer.samples)

        // 2. openStream failure or finish failure preserves full audio + tail.
        chunks.forEach(buffer::append)
        assertTrue(expected.contentEquals(buffer.drainWithTail(tail)))
        assertEquals(0L, buffer.samples)

        // 3. Cap prevents unbounded retention.
        val capped = StreamFallbackBuffer(maxSamples = 10L)
        capped.append(shortArrayOf(1, 2, 3, 4, 5, 6))
        capped.append(shortArrayOf(7, 8, 9, 10, 11))
        assertEquals(6L, capped.samples)
        assertTrue(shortArrayOf(1, 2, 3, 4, 5, 6).contentEquals(capped.drainWithTail(null)))

        // 4. clear() leaves zero retained samples.
        capped.append(shortArrayOf(1, 2, 3))
        capped.clear()
        assertEquals(0L, capped.samples)
        assertTrue(capped.drainWithTail(null).isEmpty())
    }

    @Test fun replacementHintsFilterSnippetsAndRespectPriorityAndLimits() {
        val replacements = listOf(
            WordReplacement("jimena torres", "Ximena Torres"),
            WordReplacement("posgre", "PostgreSQL"),
            WordReplacement("duplicado", "postgresql"),
            WordReplacement("correo", "ernesto@ejemplo.com"),
            WordReplacement("web", "https://ejemplo.com/docs"),
            WordReplacement("firma", "Saludos,\nEquipo"),
            WordReplacement("muy largo", "Una frase demasiado larga para un hint"),
            WordReplacement("cuatro", "uno dos tres cuatro"),
            WordReplacement("una letra", "a"),
        )
        assertEquals(listOf("Ximena Torres", "PostgreSQL"), replacementHints(replacements))

        val hints = recognitionHints(
            terms = listOf("Euskadi", "PostgreSQL"),
            learned = listOf(DictationFix("clod", "Claude", 2, 0)),
            learning = true,
            translated = false,
            replacements = replacements,
        )
        assertEquals(listOf("Euskadi", "PostgreSQL", "Ximena Torres", "Claude"), hints)

        // When translated, only custom vocabulary terms are hinted.
        val translatedHints = recognitionHints(
            terms = listOf("Euskadi"),
            learned = listOf(DictationFix("clod", "Claude", 2, 0)),
            learning = true,
            translated = true,
            replacements = replacements,
        )
        assertEquals(listOf("Euskadi"), translatedHints)

        // When learnFixes is off, SpeechOptions.recognitionHints still includes eligible replacement outputs.
        val optsNoLearn = SpeechOptions(
            style = Style.Polished,
            spoken = DictationLanguage.Spanish,
            clean = true,
            translate = false,
            vocabulary = listOf("Euskadi"),
            learnFixes = false,
            replacements = replacements,
        )
        assertEquals(listOf("Euskadi", "Ximena Torres", "PostgreSQL"), optsNoLearn.recognitionHints)

        // Custom vocabulary keeps priority when combined list exceeds the 100-term cap.
        val ninetyNine = (1..99).map { "Term$it" }
        val capped = recognitionHints(
            terms = ninetyNine,
            learned = emptyList(),
            learning = false,
            translated = false,
            replacements = listOf(WordReplacement("a", "Primero"), WordReplacement("b", "Segundo")),
        )
        assertEquals(100, capped.size)
        assertEquals("Term1", capped.first())
        assertEquals("Term99", capped[98])
        assertEquals("Primero", capped.last())
    }

    @Test fun spanishNumbersPunctuationQuestionMarksAndContinuationFixes() {
        val esOpts = options()
        // Hundreds without "y", "la una", "menos diez", multi-digit decimals, folded "esta" in "dos puntos".
        assertEquals("El presupuesto es de 125 € y $230.",
            SpokenText.format("El presupuesto es de ciento veinticinco euros y doscientos treinta dólares.", esOpts))
        assertEquals("1250", SpokenNumbersSpanish.digits("mil doscientos cincuenta"))
        assertEquals("105", SpokenNumbersSpanish.digits("ciento cinco"))
        assertEquals("230", SpokenNumbersSpanish.digits("doscientos treinta"))
        assertEquals("Quedamos a la 1:30 o a las 2:50.",
            SpokenNumbersSpanish.digits("Quedamos a la una y media o a las tres menos diez."))
        assertEquals("Mide 3,25 metros.", SpokenNumbersSpanish.digits("Mide tres coma veinticinco metros."))
        assertEquals("Tengo 2 puntos está bien.", SpokenNumbersSpanish.digits("Tengo dos puntos está bien."))

        // Non-plural Spanish words ending in 's' must not convert small numbers 2..9.
        assertEquals("Quiero dos más y tres menos.", SpokenNumbersSpanish.digits("Quiero dos más y tres menos."))
        assertEquals("Los dos nos fuimos después.", SpokenNumbersSpanish.digits("Los dos nos fuimos después."))
        assertEquals("Dos después y tres antes.", SpokenNumbersSpanish.digits("Dos después y tres antes."))

        // "mm" (millimeters) is preserved while "mmm" hesitation is stripped.
        assertEquals("El tornillo mide 10 mm.", SpokenText.format("El tornillo mide diez mm.", esOpts))
        assertEquals("Creo que sí.", SpokenText.format("Mmm creo que sí.", esOpts))

        // Spoken punctuation guards for "barra" and "hashtag" in Spanish.
        val punctOpts = esOpts.copy(spokenPunctuation = true)
        assertEquals("Mostrar barra lateral y poner hashtag en el título.",
            SpokenText.format("mostrar barra lateral y poner hashtag en el título", punctOpts))

        // URL/API query paths never receive a Spanish opening question mark.
        assertEquals("Abre localhost:8080/items?page=2.",
            SpokenText.format("Abre localhost:8080/items?page=2", esOpts))
        assertEquals("Llama a /api/users?id=5.",
            SpokenText.format("Llama a /api/users?id=5", esOpts))

        // Mid-sentence continuation lowercases through leading ¿/¡/“.
        assertEquals("¿qué tal?", SpokenText.continuing("¿Qué tal?", "Hola, ", "es"))
        assertEquals("¡qué bien!", SpokenText.continuing("¡Qué bien!", "Hola, ", "es"))

        // Multi-word vocabulary terms do not protect bare articles at piece seams.
        val articleSeam = arrayOf("Vamos a.".encodeToByteArray(), "El parque mañana".encodeToByteArray())
        val optsWithTerm = esOpts.copy(vocabulary = listOf("El Corte Inglés"))
        assertEquals("Vamos a el parque mañana", joinTinyAsrPieces(articleSeam, optsWithTerm))
        val fullTermSeam = arrayOf("Vamos a.".encodeToByteArray(), "El Corte Inglés mañana".encodeToByteArray())
        assertEquals("Vamos a El Corte Inglés mañana", joinTinyAsrPieces(fullTermSeam, optsWithTerm))

        // FieldWords Spanish stoplist excludes common greetings and abbreviations.
        val extracted = FieldWords.extract("Hola, mira el aviso de SR y DR sobre Kubernetes y FastAPI hoy.")
        assertTrue("Kubernetes" in extracted)
        assertTrue("FastAPI" in extracted)
        assertFalse("SR" in extracted)
        assertFalse("DR" in extracted)
        assertFalse("Hola" in extracted)
    }

    @Test fun canonicalSpanishSpellingsApplySafelyAndYieldToCustomVocabulary() {
        val esModel = ly.anoma.hex.typing.TypingModel.file(File("src/main/assets/typing/es.hextm"), "es")
        val spellings: (String) -> String? = { word -> esModel.spellings?.of(word) }
        val esOpts = options()

        assertEquals("Abre un pull request en GitHub con TypeScript y Docker.",
            SpokenText.format("abre un pull request en github con typescript y docker", esOpts, spellings = spellings))
        assertEquals("Mándame el PDF por WhatsApp con el API.",
            SpokenText.format("mándame el pdf por whatsapp con el api", esOpts, spellings = spellings))
        // URLs, emails and paths are never altered.
        assertEquals("Abre https://github.com/api/pdf o escribe a api@github.com.",
            SpokenText.format("Abre https://github.com/api/pdf o escribe a api@github.com.", esOpts, spellings = spellings))
        // Custom vocabulary and lowercase option still take precedence.
        assertEquals("Uso github en minúsculas.",
            SpokenText.format("uso github en minúsculas", esOpts.copy(vocabulary = listOf("github")), spellings = spellings))
        assertEquals("uso github con api.",
            SpokenText.format("uso github con api", esOpts.copy(lowercase = true), spellings = spellings))
    }

    @Test fun selectTinyAsrCandidateRescoresOovAndCoverageWithoutTruncating() {
        val esModel = ly.anoma.hex.typing.TypingModel.file(File("src/main/assets/typing/es.hextm"), "es")
        val enModel = ly.anoma.hex.typing.TypingModel.file(File("src/main/assets/typing/en.hextm"), "en")
        val isKnown: (String) -> Boolean = { w ->
            esModel.index(w) >= 0 || esModel.known(w) || esModel.spellings?.of(w) != null ||
                enModel.index(w) >= 0 || enModel.known(w) || enModel.spellings?.of(w) != null
        }

        // Plain UTF-8 pieces pass through untouched.
        assertEquals("Hola mundo.", selectTinyAsrCandidate("Hola mundo.", isKnown))

        // OOV rescue within delta <= 4.0 prefers the real word over an acoustic non-word.
        val oovPiece = "-10.0\u001Fson un poco egocéntripos\u001E-10.8\u001Fson un poco egocéntricos"
        assertEquals("son un poco egocéntricos", selectTinyAsrCandidate(oovPiece, isKnown))

        // Bilingual English runner-up beats phonetic Spanish garble within delta <= 4.0.
        val csPiece = "-12.0\u001Fsubimos el baquen hoy\u001E-13.1\u001Fsubimos el backend hoy"
        assertEquals("subimos el backend hoy", selectTinyAsrCandidate(csPiece, isKnown))

        // Acoustic margin > 4.0 is never overridden.
        val tooFar = "-10.0\u001Fson un poco egocéntripos\u001E-14.5\u001Fson un poco egocéntricos"
        assertEquals("son un poco egocéntripos", selectTinyAsrCandidate(tooFar, isKnown))

        // No-truncation guard: a shorter hypothesis with fewer OOVs never wins over a longer top-1.
        val truncated = "-10.0\u001Fhacemos el baquen del proyecto\u001E-10.2\u001Fhacemos el proyecto"
        assertEquals("hacemos el baquen del proyecto", selectTinyAsrCandidate(truncated, isKnown))

        // Coverage rescue: when top-1 collapsed to <= 3 words and a close beam has >= +3 words, pick the full beam.
        val coverage = "-8.0\u001FAbro GitHub\u001E-11.2\u001FAbro GitHub para revisar el pull request"
        assertEquals("Abro GitHub para revisar el pull request", selectTinyAsrCandidate(coverage, isKnown))

        // Anti-inflation guard (esh042): 1 OOV word must not split into 2 IV words just for a +2.0 OOV reward.
        val inflate = "-10.0\u001FMendoza fue arquirillado.\u001E-10.9\u001FMendoza fue aquel lado."
        assertEquals("Mendoza fue arquirillado.", selectTinyAsrCandidate(inflate, isKnown))

        // Modern tech terms missing from base ES/EN lexicons (e.g. middleware) are recognized as valid.
        val techPiece = "-10.0\u001FConfigura el middlewer hoy.\u001E-11.2\u001FConfigura el middleware hoy."
        assertEquals("Configura el middleware hoy.", selectTinyAsrCandidate(techPiece, isKnown))

        // Exact Mean-Encoder ILME + Bilingual Bigram ELM + MBR rescues valid-word Spanish bigram errors.
        val lm = typingModelTinyAsrLm(esModel, enModel)
        val bigramPiece = "-14.0\u001F-22.0\u001FElla desea verde cerca el mapa.\u001E-14.3\u001F-26.0\u001FElla desea ver de cerca el mapa."
        assertEquals("Ella desea ver de cerca el mapa.", selectTinyAsrCandidate(bigramPiece, lm))

        val pluralPiece = "-12.0\u001F-19.5\u001FMe duelen las rodilla hoy.\u001E-12.5\u001F-22.0\u001FMe duelen las rodillas hoy."
        assertEquals("Me duelen las rodillas hoy.", selectTinyAsrCandidate(pluralPiece, lm))

        // User recognitionHints/vocabulary count as known words in joinTinyAsrPieces.
        val customOpts = options().copy(vocabulary = listOf("FastAPI"))
        val customPiece = "-9.0\u001Fuso fastapí ahora\u001E-10.1\u001Fuso FastAPI ahora".encodeToByteArray()
        assertEquals("uso FastAPI ahora", joinTinyAsrPieces(arrayOf(customPiece), customOpts, isKnown))

        // Compound-join allowlist (Case 1): "back end" -> "backend" is allowed when OOVs do not increase.
        val joinPiece = "-10.0\u001F-15.0\u001FAbro el back end hoy.\u001E-10.1\u001F-15.0\u001FAbro el backend hoy."
        assertEquals("Abro el backend hoy.", selectTinyAsrCandidate(joinPiece, lm))

        // Faro NWP ES tie-breaker Rule A (OOV -> IV) and Rule B (bidirectional IV -> IV).
        val fakeNwp = object : ly.anoma.hex.typing.NeuralLanguageModel {
            override val language = "es"
            override fun predict(contextWords: List<String>, prefix: String, limit: Int) = emptyList<String>()
            override fun scoreWords(contextWords: List<String>, candidates: List<String>): FloatArray =
                FloatArray(candidates.size) { i ->
                    when (candidates[i]) {
                        "peino" -> Float.NaN
                        "pedido" -> -9.2f
                        "ayer" -> -11.0f
                        "hallar" -> -5.0f
                        "ket" -> Float.NaN
                        "que" -> -4.0f
                        else -> Float.NaN
                    }
                }
            override fun scoreReplacements(contextWords: List<String>, words: List<String>, nextWord: String): FloatArray {
                val n = words.size
                val out = FloatArray(n * 2) { Float.NaN }
                val base = scoreWords(contextWords, words)
                for (i in 0 until n) out[i] = base[i]
                if (nextWord == "una") {
                    for (i in 0 until n) {
                        out[n + i] = when (words[i]) {
                            "ayer" -> -8.0f
                            "hallar" -> -2.0f
                            else -> Float.NaN
                        }
                    }
                }
                return out
            }
        }
        val ruleA = "-10.0\u001F-15.0\u001FEl peino cuesta quince euros.\u001E-10.5\u001F-15.0\u001FEl pedido cuesta quince euros."
        assertEquals("El pedido cuesta quince euros.", selectTinyAsrCandidate(ruleA, lm, neuralLm = fakeNwp))

        // Rule A respects len(w0) >= 4 guard (test neuralTieBreak in isolation with a flat LM).
        val flatLm = object : TinyAsrLm {
            override fun isKnown(word: String) = true
            override fun bilingualCost(prev: String?, word: String) = null
        }
        val ruleAShort = "-10.0\u001F-15.0\u001FHabla de ket hoy aquí.\u001E-10.3\u001F-15.0\u001FHabla de que hoy aquí."
        assertEquals("Habla de ket hoy aquí.", selectTinyAsrCandidate(ruleAShort, flatLm, neuralLm = fakeNwp))

        // Rule B uses bidirectional scoreReplacements: 0.6 * ((-5 - -11) + (-2 - -8)) - 1.2 = 6.0 > 2.0.
        val ruleB = "-10.0\u001F-15.0\u001FQuiero ayer una solución mejor.\u001E-11.2\u001F-15.0\u001FQuiero hallar una solución mejor."
        assertEquals("Quiero hallar una solución mejor.", selectTinyAsrCandidate(ruleB, lm, neuralLm = fakeNwp))

        // Rule A protects user knownTerms (test neuralTieBreak in isolation with flatLm).
        val ruleAProtected = "-10.0\u001F-15.0\u001FEl peino cuesta quince euros.\u001E-10.5\u001F-15.0\u001FEl pedido cuesta quince euros."
        assertEquals("El peino cuesta quince euros.", selectTinyAsrCandidate(ruleAProtected, flatLm, knownTerms = setOf("peino"), neuralLm = fakeNwp))
    }

    @Test fun personalDictationHintsFilterDomainTermsAndStayOutOfForcedVocabulary() {
        val esModel = ly.anoma.hex.typing.TypingModel.file(File("src/main/assets/typing/es.hextm"), "es")
        val learned = listOf(
            "cuando", "entonces", "trabajo",
            "GitHub", "backend", "frontend", "kerning", "fartlek", "FastAPI",
            "bloqueada", "ernesto@ejemplo.com", "https://github.com", "12345", "ok", "TypeScript", "github",
        )
        val extracted = PersonalDictationHints.extract(
            learnedWords = learned,
            isSpanishWord = { esModel.index(it) >= 0 || esModel.known(it) },
            isBlocked = { it.equals("bloqueada", ignoreCase = true) },
            existing = listOf("TypeScript"),
            limit = 5,
        )
        assertEquals(listOf("GitHub", "backend", "frontend", "kerning", "fartlek"), extracted)

        val opts = options().copy(vocabulary = listOf("Euskadi")).withFieldHints(listOf("Docker")).withPersonalHints(extracted)
        assertEquals(listOf("Euskadi"), opts.vocabulary)
        assertEquals(listOf("Euskadi", "Docker", "GitHub", "backend", "frontend", "kerning", "fartlek"), opts.recognitionHints)

        // Translation ignores personalHints.
        val translated = options(translate = true).copy(vocabulary = listOf("Euskadi")).withPersonalHints(extracted)
        assertEquals(listOf("Euskadi"), translated.recognitionHints)

        // Combined recognitionHints never exceed MAX_RECOGNITION_HINTS (108), reserving headroom for personal hints.
        val many = (1..100).map { "Term$it" }
        val extra = (1..25).map { "Personal$it" }
        val capped = options().copy(vocabulary = many).withPersonalHints(extra)
        assertEquals(SpeechOptions.MAX_RECOGNITION_HINTS, capped.recognitionHints.size)
        assertEquals("Term1", capped.recognitionHints.first())
        assertEquals("Personal25", capped.recognitionHints.last())
    }

    @Test fun spanishPausePeriodRepairFixesMidSentencePausesWithoutBreakingRealSentences() {
        val esOpts = options()
        // Spurious mid-sentence periods before Spanish continuation words are repaired in Polished and Casual.
        assertEquals("Abro el repositorio y hago el pull request.",
            SpokenText.format("Abro el repositorio. Y hago el pull request.", esOpts))
        assertEquals("Entreno series porque mañana descanso.",
            SpokenText.format("Entreno series. Porque mañana descanso.", esOpts))
        assertEquals("Ajusto el diseño sin perder contraste.",
            SpokenText.format("Ajusto el diseño. Sin perder contraste.", esOpts))
        assertEquals("No quiero café sino té verde.",
            SpokenText.format("No quiero café. Sino té verde.", esOpts))
        assertEquals("Hablando de diseño gráfico con tipografías modernas.",
            SpokenText.format("Hablando de diseño gráfico. Con tipografías modernas.", esOpts))
        assertEquals("abro el repositorio y hago el pull request",
            SpokenText.format("Abro el repositorio. Y hago el pull request.", esOpts.copy(style = Style.Casual)))

        // Real sentences, questions, ellipses, abbreviations, initials, digits, Verbatim and Notes stay untouched.
        assertEquals("Todo bien. ¿Y tú?", SpokenText.format("Todo bien. Y tú?", esOpts))
        assertEquals("Terminé el sprint. Mañana desplegamos.",
            SpokenText.format("Terminé el sprint. Mañana desplegamos.", esOpts))
        assertEquals("Bueno... Y luego vemos.", SpokenText.format("Bueno... Y luego vemos.", esOpts))
        assertEquals("Hablamos con el Dr. Y la Sra. García.",
            SpokenText.repairSpanishPausePeriods("Hablamos con el Dr. Y la Sra. García."))
        assertEquals("Usamos etc. Y otras cosas.",
            SpokenText.repairSpanishPausePeriods("Usamos etc. Y otras cosas."))
        assertEquals("Abro el repositorio. Y hago el pull request.",
            SpokenText.format("Abro el repositorio. Y hago el pull request.", esOpts.copy(style = Style.Verbatim)))
        assertEquals("- Abro el repositorio\n- Y hago el pull request",
            SpokenText.format("Abro el repositorio. Y hago el pull request.", esOpts.copy(style = Style.Notes)))

        // Zero unintended edits across real Spanish benchmark references.
        val refsFile = File("benchmark/es/refs.tsv").takeIf { it.isFile }
            ?: File("../benchmark/es/refs.tsv").takeIf { it.isFile }
        if (refsFile != null) {
            val refs = refsFile.readLines().mapNotNull { line -> line.split('\t').getOrNull(1)?.takeIf(String::isNotBlank) }
            assertTrue(refs.isNotEmpty())
            val changed = refs.filter { SpokenText.repairSpanishPausePeriods(it) != it }
            assertEquals("Unexpected edits on real Spanish refs: $changed", emptyList<String>(), changed)
        }
    }
}
