package ly.anoma.hex.typing

import java.io.File
import ly.anoma.hex.keyboard.KeyboardLetters
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression suite for Spanish tilde correction (derived from a failure probe, then from independent
 * counterexample audits — NOT a held-out quality measurement): unaccented spellings typed letter by
 * letter at key centres through the full sentence path (space fixes, retroactive revision at the
 * next word, closing marks), grouped by mechanism. Guards (words that must keep no tilde) are the
 * hard gate: zero false accents there. The maintainer's criterion is fail-quiet: where one word of
 * lookahead cannot separate the readings (sentence-initial "cuando llega..." temporal vs question,
 * "creo que si mañana..." conditional vs affirmative, "sé qué viene" subject vs "sé que viene"
 * declarative), the word stays unaccented and the ¿ Lab / closing "?" owns the question accent.
 * Unbiased quality needs the sealed held-out corpus in quality-gate.py's accent buckets, not this.
 */
class SpanishAccentQualityTest {
    private val esModel by lazy { TypingModel.file(File("src/main/assets/typing/es.hextm"), "es") }

    private fun esGrid(): KeyGrid {
        val rows = KeyboardLetters.rows("es")
        val columns = rows.maxOf { it.length }
        return KeyGrid(buildMap {
            for ((row, letters) in rows.withIndex()) for ((i, c) in letters.withIndex())
                if (c.isLetter()) put(c, KeyPoint(((columns - letters.length) / 2.0 + i + 0.5) * 40.0, (row + 0.5) * 56.0))
        }, 40.0, 56.0, KeyRect(64.76, 212.0, 303.1, 257.0))
    }

    private val grid by lazy { esGrid() }

    private fun baseKey(c: Char): Char = when (c) {
        'á' -> 'a'; 'é' -> 'e'; 'í' -> 'i'; 'ó' -> 'o'; 'ú' -> 'u'
        'Á' -> 'A'; 'É' -> 'E'; 'Í' -> 'I'; 'Ó' -> 'O'; 'Ú' -> 'U'
        else -> c
    }

    /** Type a whole sentence of unaccented forms, ending each word with a space (or [ending]). */
    private fun simulate(sentence: String, ending: Char = ' ', personal: PersonalLanguageModel? = null): String {
        val repair = RetroactiveRepair()
        val policy = RetroactiveRepair.Policy(allowed = true, selection = false, after = "", field = repair.fieldEpoch, now = 1_000L)
        val w = TypingWord(SpatialDecoder(esModel), spatial = true).apply {
            repairMemory = repair
            personalLanguage = personal
        }
        val out = StringBuilder()
        val parts = sentence.split(' ')
        for ((idx, token) in parts.withIndex()) {
            val endChar = if (idx == parts.lastIndex) ending else ' '
            w.reset(out.toString())
            for (raw in token) {
                val c = baseKey(raw)
                val p = grid.centres[c.lowercaseChar()] ?: error("No key for $raw")
                w.letter(c.toString(), p.x, p.y, grid)
            }
            val fix = w.finish(endChar, grid = grid, repair = policy)
            if (fix != null) {
                val trimLen = (fix.original.length - token.length).coerceAtLeast(0)
                if (trimLen > 0) out.setLength(out.length - trimLen)
                out.append(fix.replacement)
            } else out.append(token)
            if (idx < parts.lastIndex || endChar != ' ') out.append(endChar)
        }
        return out.toString()
    }

    private data class Case(val typed: String, val expected: String, val ending: Char = ' ')

    private fun runCategory(name: String, cases: List<Case>, hardGate: Boolean, personal: PersonalLanguageModel? = null): Pair<Int, Int> {
        var ok = 0
        val failures = ArrayList<String>()
        for (case in cases) {
            val got = simulate(case.typed, case.ending, personal)
            if (got == case.expected) ok++ else failures.add("typed='${case.typed}' expected='${case.expected}' got='$got'")
        }
        println("ACCENT $name: $ok/${cases.size}")
        failures.forEach { println("ACCENT $name FAIL: $it") }
        if (hardGate) assertTrue("$name failures: $failures", failures.isEmpty())
        return ok to cases.size
    }

    @Test fun accentQualityByCategory() {
        val categories = linkedMapOf<String, Pair<List<Case>, Boolean>>(
            // Words invalid without their tilde (SpanishFixes), in ordinary sentences.
            "unambiguous fixes" to (listOf(
                Case("su album favorito", "su álbum favorito"),
                Case("mi telefono nuevo", "mi teléfono nuevo"),
                Case("necesito informacion", "necesito información"),
                Case("yo tambien quiero", "yo también quiero"),
                Case("es muy facil", "es muy fácil"),
                Case("la camara rota", "la cámara rota"),
                Case("escucho musica suave", "escucho música suave"),
                Case("ayer hizo frio", "ayer hizo frío"),
                Case("manana llueve", "mañana llueve"),
                Case("esta manana llueve", "esta mañana llueve"),
                Case("quiero un cafe", "quiero un café.", '.'),
                Case("el menu de hoy", "el menú de hoy"),
            ) to true),
            // está/estás/esté by the word after (adverb, gerund, infinitive phrase).
            "esta family" to (listOf(
                Case("esta bien", "está bien"),
                Case("se ha dejado dos esta bien", "se ha dejado dos está bien"),
                Case("ella esta cansada", "ella está cansada"),
                Case("el documento esta listo", "el documento está listo"),
                Case("mi hermano esta ahi", "mi hermano está ahí"),
                Case("el tren esta en la estacion", "el tren está en la estación"),
                Case("esta lloviendo mucho", "está lloviendo mucho"),
                Case("tus hermanas estan cansadas", "tus hermanas están cansadas"),
                Case("quiero que este listo", "quiero que esté listo"),
            ) to false),
            // sé: space-time (yo/lo), next-word revision (interrogatives, infinitive), closing marks.
            "se family" to (listOf(
                Case("yo se", "yo sé"),
                Case("lo se", "lo sé"),
                Case("no se", "no sé.", '.'),
                Case("ya se", "ya sé.", '.'),
                Case("no se que", "no sé qué.", '.'),
                Case("no se donde esta", "no sé dónde está"),
                Case("no se cuando llega", "no sé cuándo llega"),
                Case("no se nada", "no sé nada"),
                Case("no se nadar", "no sé nadar"),
                Case("ya se vera", "ya se verá"),
                Case("yo se que vienes", "yo sé que vienes"),
            ) to false),
            // Pronoun/preposition diacritics decided by the words around them.
            "pronoun diacritics" to (listOf(
                Case("el llego ayer", "él llegó ayer"),
                Case("el dijo que si", "él dijo que sí.", '.'),
                Case("con el", "con él.", '.'),
                Case("tu sabes la verdad", "tú sabes la verdad"),
                Case("y tu", "y tú?", '?'),
                Case("para mi", "para mí.", '.'),
                Case("a mi me gusta", "a mí me gusta"),
                Case("creo que si", "creo que sí.", '.'),
                Case("claro que si", "claro que sí.", '.'),
                Case("quiero mas cafe por favor", "quiero más café por favor"),
                Case("aun no llega", "aún no llega"),
                Case("quiero un te verde", "quiero un té verde"),
                Case("que me de el libro", "que me dé el libro"),
                Case("no entiendo el porque", "no entiendo el porqué"),
            ) to false),
            // Sentence-initial openings whose interrogative twin would need words not yet typed:
            // causal/temporal/relative/fronted readings must never gain a false tilde. Hard gate.
            "sentence-initial guards" to (listOf(
                Case("como esta lloviendo me quedo en casa", "como está lloviendo me quedo en casa"),
                Case("como es costumbre te escribo", "como es costumbre te escribo"),
                Case("cuando llega el tren te aviso", "cuando llega el tren te aviso"),
                Case("cuando era nino jugaba en la calle", "cuando era niño jugaba en la calle"),
                Case("donde vivo es bonito", "donde vivo es bonito"),
                Case("donde hay confianza no hace falta papel", "donde hay confianza no hace falta papel"),
                Case("quien tiene dudas que pregunte", "quien tiene dudas que pregunte"),
                Case("quien calla otorga", "quien calla otorga"),
                Case("que tal vez llueva manana", "que tal vez llueva mañana"),
                Case("que es una pena verdad", "que es una pena verdad"),
                Case("creo que si manana llueve se suspende", "creo que si mañana llueve se suspende"),
                Case("si bien es cierto que llega tarde", "si bien es cierto que llega tarde"),
                Case("en esta tarde de verano", "en esta tarde de verano"),
                Case("para esta tarde quiero descansar", "para esta tarde quiero descansar"),
                Case("a esta tambien le gusta el cafe", "a esta también le gusta el café"),
                Case("el bebe llora mucho", "el bebé llora mucho"),
                Case("como estas", "cómo estás?", '?'),
                Case("cuanto cuesta esto", "cuánto cuesta esto?", '?'),
            ) to true),
            // Indirect questions after decir/saber/entender triggers.
            "indirect questions" to (listOf(
                Case("no se que hacer", "no sé qué hacer"),
                Case("dime donde estas", "dime dónde estás"),
                Case("dime cuando vienes", "dime cuándo vienes"),
                Case("no entiendo como ocurrio", "no entiendo cómo ocurrió"),
                Case("a ver quien viene", "a ver quién viene"),
            ) to false),
            // Present vs preterite -o/-ó, decided by subject/temporal cues.
            "preterite pairs" to (listOf(
                Case("ayer hablo con ella", "ayer habló con ella"),
                Case("el tren llego tarde", "el tren llegó tarde"),
                Case("la reunion termino a las cinco", "la reunión terminó a las cinco"),
                Case("yo no sabia nada", "yo no sabía nada"),
            ) to false),
            // Noun/verb same-letters pairs decided by determiners and subjects.
            "noun pairs" to (listOf(
                Case("el rio pasa cerca", "el río pasa cerca"),
                Case("yo rio mucho", "yo río mucho"),
                Case("mi papa es medico", "mi papá es médico"),
                Case("su mama cocina bien", "su mamá cocina bien"),
                Case("el parque publico es grande", "el parque público es grande"),
                Case("yo publico fotos", "yo publico fotos"),
                Case("yo numero las paginas", "yo numero las páginas"),
                Case("es el ultimo dia", "es el último día"),
                Case("la critica fue dura", "la crítica fue dura"),
                Case("el termino de la reunion", "el término de la reunión", ' '),
            ) to false),
            // Guards: valid unaccented spellings must never gain a tilde. Hard gate.
            "guards" to (listOf(
                Case("esta casa es grande", "esta casa es grande"),
                Case("estas casas son grandes", "estas casas son grandes"),
                Case("este libro es mio", "este libro es mío"),
                Case("no se puede salir", "no se puede salir"),
                Case("se ve muy bien", "se ve muy bien"),
                Case("el tren llega tarde", "el tren llega tarde"),
                Case("tu casa es grande", "tu casa es grande"),
                Case("para mi madre es igual", "para mi madre es igual"),
                Case("si tienes tiempo ven", "si tienes tiempo ven"),
                Case("te quiero mucho", "te quiero mucho"),
                Case("el libro de mi hermana", "el libro de mi hermana"),
                Case("el libro que quiero", "el libro que quiero"),
                Case("la casa donde vivo", "la casa donde vivo"),
                Case("hazlo como puedas", "hazlo como puedas"),
                Case("como quieras", "como quieras"),
                Case("que tengas buen dia", "que tengas buen día"),
                Case("cuando llegue el momento", "cuando llegue el momento"),
                Case("quien tenga dudas que pregunte", "quien tenga dudas que pregunte"),
                Case("yo hablo con ella", "yo hablo con ella"),
                Case("ahora llego yo", "ahora llego yo"),
                Case("yo paso por tu casa", "yo paso por tu casa"),
                Case("ella es una sabia mujer", "ella es una sabia mujer"),
                Case("camina hacia la casa", "camina hacia la casa"),
                Case("quiero una papa grande", "quiero una papa grande"),
                Case("lloro porque estoy triste", "lloro porque estoy triste"),
                Case("aun que llueva ire", "aunque llueva iré"),
            ) to true),
        )

        var totalOk = 0
        var total = 0
        for ((name, pair) in categories) {
            val (cases, hard) = pair
            val (ok, n) = runCategory(name, cases, hard)
            totalOk += ok; total += n
        }
        // Personal habits (mechanism check, not a quality claim): a model trained on the phrases this
        // writer keeps committing flips the two static-model misses below and leaves the guards intact,
        // even at maximum bonus. Without the personal model both flips stay unaccented (see probe).
        val personal = PersonalLanguageModel { 100L * 86_400_000L }
        fun train(sentence: String, times: Int) {
            repeat(times) {
                var prev2: String? = null
                var prev: String? = null
                var start = true
                for (word in sentence.split(' ')) {
                    personal.record("es", prev, word.lowercase(), beforePrevious = prev2, sentenceStart = start)
                    prev2 = prev; prev = word.lowercase(); start = false
                }
            }
        }
        train("todo está bien", 10)
        train("está bien", 10)
        train("ella hacía la cama todas las mañanas", 8)
        train("no sé qué viene mañana", 10)
        train("no sé qué pasa aquí", 10)
        train("el documento está listo", 6)
        train("mi hermana está cansada", 6)
        val (pOk, pN) = runCategory("personal habits", listOf(
            Case("ella hacia la cama", "ella hacía la cama"),
            Case("en esta bien", "en está bien"),
            Case("todo esta bien", "todo está bien"),
            Case("esta casa es grande", "esta casa es grande"),
            Case("esta manana hace frio", "esta mañana hace frío"),
            Case("no se puede salir", "no se puede salir"),
            Case("se ve muy bien", "se ve muy bien"),
        ), hardGate = true, personal = personal)
        totalOk += pOk; total += pN
        println("ACCENT total: $totalOk/$total")
        assertTrue("overall accent accuracy $totalOk/$total", total * 100 <= 100 * totalOk + 5 * total)
    }
}
