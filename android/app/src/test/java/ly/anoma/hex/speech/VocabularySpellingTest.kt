package ly.anoma.hex.speech

import java.io.File
import ly.anoma.hex.typing.TypingModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VocabularySpellingTest {
    private val esModel by lazy { TypingModel.file(File("src/main/assets/typing/es.hextm"), "es") }
    private val isKnownEs: (String) -> Boolean = { word -> esModel.index(word) >= 0 || esModel.known(word) }

    private val vocab100 = listOf(
        "Ximena Torres", "Ernesto", "Erex", "Iñaki", "Begoña", "Arantxa", "Gorka", "Atocha", "Chamartín", "Guadalajara",
        "Euskadi", "Joaquín", "Txema", "Oihana", "Aitziber", "Álvaro", "Nuria", "Albacete", "Valladolid", "Badajoz",
        "Zaragoza", "Cádiz", "Prado", "Móstoles", "Leganés", "Santander", "Pamplona", "Algeciras", "Girona", "Lleida",
        "Kubernetes", "Docker", "TypeScript", "GitHub", "PostgreSQL", "FastAPI", "Zipformer", "Whisper", "Cohere", "Next.js",
        "Node.js", "C++", "Rust", "Python", "GraphQL", "WebAssembly", "Claude", "Gemini", "Antigravity", "PyTorch",
        "ONNX", "Kotlin", "Gradle", "Silero", "Parakeet", "Terraform", "OAuth", "CI/CD", "SQLite", "Prometheus",
        "Grafana", "Redis", "Kafka", "Tailscale", "WireGuard", "Go", "AI", "UI", "PR", "C#",
        "llama.cpp", "OpenCode", "iPhone", "Android", "Compose", "Coroutines", "Ktor", "Firebase", "Supabase", "Cloudflare",
        "Vercel", "Stripe", "Linear", "Notion", "Figma", "Obsidian", "Barcelona", "Sevilla", "Bilbao", "Donostia",
        "Málaga", "Murcia", "Oviedo", "Burgos", "Toledo", "Segovia", "Salamanca", "Coruña", "Vigo", "Tenerife",
    )

    @Test fun accentedTermsMatchWhenTheModelDropsTheAccent() {
        assertEquals("Vivo en México.", VocabularySpelling.apply(listOf("México"), "Vivo en Mexico."))
        assertEquals("Tomo café.", VocabularySpelling.apply(listOf("café"), "Tomo cafe."))
        assertEquals("Escribo a José.", VocabularySpelling.apply(listOf("José"), "Escribo a Jose."))
    }

    @Test fun shortHomographsAndEverydayWordsAreNotRewrittenByAccentFallback() {
        assertEquals("El coche.", VocabularySpelling.apply(listOf("él"), "El coche."))
        assertEquals("Esta casa.", VocabularySpelling.apply(listOf("está"), "Esta casa."))
        assertEquals("Sí, claro.", VocabularySpelling.apply(listOf("si"), "Sí, claro."))
    }

    @Test fun spanishPhoneticFuzzyRescuesTermsAndProtectsRealSpanishLexicon() {
        // Real es.hextm holds common words outside es.valid; verify guard sees them.
        assertTrue(isKnownEs("corre"))
        assertTrue(isKnownEs("eres"))
        assertEquals("El modelo corre sobre Cohere.",
            VocabularySpelling.applySpanishPhoneticFuzzy(vocab100, "El modelo corre sobre Cohere.", isKnownEs))
        assertEquals("Tú eres usuario de Erex.",
            VocabularySpelling.applySpanishPhoneticFuzzy(vocab100, "Tú eres usuario de Erex.", isKnownEs))

        // Measured P2.2 rescues from TinyASR C-ABI output.
        assertEquals("Hablé con Iñaki en Euskadi.",
            VocabularySpelling.applySpanishPhoneticFuzzy(vocab100, "Hablé con Piñaki en USCADI.", isKnownEs))
        assertEquals("Subí el repo a GitHub y usé PyTorch con Gradle y Terraform.",
            VocabularySpelling.applySpanishPhoneticFuzzy(vocab100,
                "Subí el repo a GitHuby y usé PyTorchá con Gradley y terraformo.", isKnownEs))

        // URLs, emails, paths and underscore identifiers are never rewritten.
        val protected = "Escribe a uscadiz@ejemplo.com o abre https://githuby.dev/terraformo/mi_gradle."
        assertEquals(protected, VocabularySpelling.applySpanishPhoneticFuzzy(vocab100, protected, isKnownEs))

        // SpokenText.format integration passes through fuzzy rescue for Spanish only.
        val esOpts = SpeechOptions(Style.Polished, DictationLanguage.Spanish, clean = true, translate = false,
            vocabulary = vocab100)
        assertEquals("Subí el repo a GitHub.",
            SpokenText.format("subí el repo a GitHuby", esOpts, isKnownEs))
        val enOpts = esOpts.copy(spoken = DictationLanguage.English)
        assertEquals("Subí el repo a GitHuby.",
            SpokenText.format("subí el repo a GitHuby", enOpts, isKnownEs))
    }

    @Test fun spanishPhoneticFuzzyHasZeroFalseRewritesOnBenchmarkReferences() {
        val refs = ArrayList<String>()
        val refsFile = File("../benchmark/es/refs.tsv")
        assertTrue("Missing ${refsFile.path}", refsFile.isFile)
        refsFile.readLines().filter { it.isNotBlank() }.forEach { line ->
            val parts = line.split('\t')
            if (parts.size >= 3) refs += parts[2]
        }
        val scriptC = File("../benchmark/es/script-c.txt")
        assertTrue("Missing ${scriptC.path}", scriptC.isFile)
        scriptC.readLines().map(String::trim).filter { it.isNotEmpty() && !it.startsWith('#') }.forEach { refs += it }
        assertTrue(refs.size >= 85)

        val mismatches = ArrayList<String>()
        for (line in refs) {
            val exact = VocabularySpelling.apply(vocab100, line)
            val fuzzy = VocabularySpelling.applySpanishPhoneticFuzzy(vocab100, exact, isKnownEs)
            if (fuzzy != exact) mismatches += "$exact => $fuzzy"
        }
        assertEquals("Unexpected fuzzy rewrites on clean Spanish refs:\n${mismatches.joinToString("\n")}",
            emptyList<String>(), mismatches)
    }

    @Test fun spanishPhoneticKeySeparatesChAndHardGuAndProtectsEnglishCodeSwitching() {
        // "ch" before e/i must never collapse into 's' ("cache" != "case", "noche" != "nose").
        assertTrue(VocabularySpelling.spanishPhoneticKey("cache") != VocabularySpelling.spanishPhoneticKey("case"))
        assertTrue(VocabularySpelling.spanishPhoneticKey("noche") != VocabularySpelling.spanishPhoneticKey("nose"))
        assertTrue(VocabularySpelling.spanishPhoneticKey("leche") != VocabularySpelling.spanishPhoneticKey("lese"))
        // Hard "gu" before e/i must never collapse into 'j' ("guerra" != "jera").
        assertTrue(VocabularySpelling.spanishPhoneticKey("guerra") != VocabularySpelling.spanishPhoneticKey("jera"))

        // With English typing model also guarding isKnownWord, common English code-switched words are never rewritten.
        val enModel = TypingModel.file(File("src/main/assets/typing/en.hextm"), "en")
        val isKnownEsEn: (String) -> Boolean = { word ->
            esModel.index(word) >= 0 || esModel.known(word) || enModel.index(word) >= 0 || enModel.known(word)
        }
        val trapVocab = listOf("Deplo", "Debuk", "Backen", "Serber", "Ropmap")
        val codeSwitched = "Voy a hacer deploy tras el debug en el backend del server."
        assertEquals(codeSwitched, VocabularySpelling.applySpanishPhoneticFuzzy(trapVocab, codeSwitched, isKnownEsEn))
    }
}
