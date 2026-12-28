package ly.anoma.hex

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ly.anoma.hex.typing.ImportedWords
import ly.anoma.hex.typing.LexiconWord
import ly.anoma.hex.typing.PersonalDictionary
import ly.anoma.hex.typing.PersonalLanguageStore
import ly.anoma.hex.typing.PersonalLexicon
import ly.anoma.hex.typing.TypingModel
import ly.anoma.hex.typing.UserBlockedWords
import ly.anoma.hex.typing.WordSource

/** Settings › Keyboard › Your words: one place to see and manage everything the keyboard suggests:
 * words learned on this phone, Android's personal dictionary words and shortcuts, imported SwiftKey
 * words, and blocked suggestions. Every removal acts on one word at a time; nothing leaves the phone. */
@Composable
internal fun MyWordsPage(revision: Int, language: String, onChanged: () -> Unit) {
    val context = LocalContext.current
    val app = remember(context) { context.applicationContext ?: context }
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var loaded by remember { mutableStateOf(false) }
    var learned by remember { mutableStateOf(emptyList<LexiconWord>()) }
    var dictionary by remember { mutableStateOf(emptyList<LexiconWord>()) }
    var imported by remember { mutableStateOf(emptyList<LexiconWord>()) }
    val blocked = remember(revision, tick) {
        UserBlockedWords.entries(context).map { (lang, word) -> LexiconWord(word, WordSource.Blocked, lang) }
    }

    // Loading reads the snapshot file and Android's dictionary, so it always runs off the main thread.
    LaunchedEffect(revision, tick) {
        val snapshot = withContext(Dispatchers.IO) {
            val model = PersonalLanguageStore.get(app)
            val learnedWords = model.languages().flatMap { lang ->
                // Only words the static dictionary does not know: those are the ones Erex actually
                // teaches the keyboard, and the only ones forgetting can remove from suggestions.
                val static = runCatching { TypingModel.sharedAsset(app.assets, lang) }.getOrNull()
                model.learnedWords(lang)
                    .filter { w -> static == null || PersonalLexicon.isNewWord(w) { lower ->
                        static.known(lower) || static.index(lower) >= 0
                    } }
                    .map { LexiconWord(it, WordSource.Learned, lang) }
            }
            val dictionaryWords = PersonalDictionary.entries(app.contentResolver).map {
                LexiconWord(it.word, WordSource.Dictionary, it.locale, shortcut = it.shortcut, id = it.id)
            }
            val importedWords = if (ImportedWords.count(app) > 0) {
                ImportedWords.read(app).map { LexiconWord(it, WordSource.Imported) }
                    .sortedWith(compareBy { it.word.lowercase(Locale.ROOT) })
            } else emptyList()
            Triple(learnedWords, dictionaryWords, importedWords)
        }
        learned = snapshot.first
        dictionary = snapshot.second
        imported = snapshot.third
        loaded = true
    }

    val groups = remember(learned, dictionary, imported, blocked) {
        PersonalLexicon.groups(learned, dictionary, imported, blocked)
    }
    val filtered = remember(groups, query) {
        groups.map { it.copy(entries = PersonalLexicon.filter(it.entries, query)) }
    }
    val searching = query.isNotBlank()
    val learnedGroup = filtered.first { it.source == WordSource.Learned }
    val dictionaryGroup = filtered.first { it.source == WordSource.Dictionary }
    val importedGroup = filtered.first { it.source == WordSource.Imported }
    val blockedGroup = filtered.first { it.source == WordSource.Blocked }
    val shownTotal = filtered.sumOf { it.entries.size }

    var wordDraft by rememberSaveable { mutableStateOf("") }
    var shortcutDraft by rememberSaveable { mutableStateOf("") }
    var addProblem by remember { mutableStateOf<Int?>(null) }
    var addFailed by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    fun changed() { tick++; onChanged() }

    fun forgetLearned(entry: LexiconWord) {
        learned = learned.filterNot { it.source == WordSource.Learned && it.word.equals(entry.word, ignoreCase = true) }
        scope.launch {
            withContext(Dispatchers.IO) { PersonalLanguageStore.get(app).forgetEverywhere(entry.word) }
            changed()
        }
    }

    fun removeDictionary(entry: LexiconWord) {
        val id = entry.id ?: return
        dictionary = dictionary.filterNot { it.source == WordSource.Dictionary && it.id == id }
        scope.launch {
            val removed = withContext(Dispatchers.IO) { PersonalDictionary.remove(app.contentResolver, id) }
            if (removed) changed() else tick++
        }
    }

    fun removeImported(entry: LexiconWord) {
        imported = imported.filterNot { it.source == WordSource.Imported && it.word == entry.word }
        scope.launch {
            val removed = withContext(Dispatchers.IO) { ImportedWords.remove(app, entry.word) }
            if (removed) changed() else tick++
        }
    }

    fun unblock(entry: LexiconWord) {
        val lang = entry.language ?: return
        if (UserBlockedWords.unblock(context, lang, entry.word)) changed() else tick++
    }

    fun addDictionary() {
        if (adding) return
        val problem = PersonalLexicon.dictionaryProblem(wordDraft, shortcutDraft)
        if (problem != null) {
            addProblem = problemText(problem)
            addFailed = false
            return
        }
        addProblem = null
        addFailed = false
        adding = true
        val word = wordDraft.trim()
        val shortcut = shortcutDraft.trim().takeIf { it.isNotEmpty() }
        scope.launch {
            val ok = withContext(Dispatchers.IO) { PersonalDictionary.add(app, word, language, shortcut) }
            adding = false
            if (ok) {
                wordDraft = ""
                shortcutDraft = ""
                changed()
            } else addFailed = true
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Label(stringResource(R.string.my_words_intro), muted = true, size = 14, lines = Int.MAX_VALUE)
        Card {
            val ink = colorResource(R.color.ink)
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = TextStyle(color = ink, fontFamily = inter, fontSize = 16.sp),
                    cursorBrush = SolidColor(ink),
                    decorationBox = { field ->
                        Box {
                            if (query.isEmpty()) Label(stringResource(R.string.my_words_filter), muted = true)
                            field()
                        }
                    },
                )
            }
        }
        if (searching && shownTotal == 0) {
            Label(stringResource(R.string.my_words_no_matches), muted = true, size = 14, lines = Int.MAX_VALUE,
                mod = Modifier.padding(horizontal = 16.dp))
        }
        if (!searching || dictionaryGroup.entries.isNotEmpty()) {
            WordsSectionLabel(R.string.my_words_dictionary_section, dictionaryGroup.entries.size)
            Card {
                if (!searching) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Label(stringResource(R.string.my_words_add_title), weight = FontWeight.Medium, size = 15)
                        WordsField(wordDraft, { wordDraft = it; addProblem = null; addFailed = false },
                            R.string.my_words_add_word)
                        WordsField(shortcutDraft, { shortcutDraft = it; addProblem = null; addFailed = false },
                            R.string.my_words_add_shortcut)
                        addProblem?.let {
                            Label(stringResource(it), size = 13, muted = true, lines = Int.MAX_VALUE)
                        }
                        if (addFailed) {
                            Label(stringResource(R.string.my_words_add_failed), size = 13, muted = true, lines = Int.MAX_VALUE)
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Label(
                                stringResource(R.string.my_words_add_language,
                                    languageLabel(language, stringResource(R.string.my_words_any_language))),
                                muted = true, size = 12, lines = 2, mod = Modifier.weight(1f),
                            )
                            Action(stringResource(R.string.my_words_add_action)) { addDictionary() }
                        }
                    }
                    Rule()
                }
                WordList(
                    entries = dictionaryGroup.entries,
                    total = groups.first { it.source == WordSource.Dictionary }.entries.size,
                    loaded = loaded,
                    emptyText = R.string.my_words_dictionary_empty,
                    actionLabel = stringResource(R.string.my_words_remove),
                    onAction = { removeDictionary(it) },
                )
                if (!searching) {
                    Rule()
                    Entry(
                        stringResource(R.string.settings_personal_dictionary),
                        stringResource(R.string.settings_personal_dictionary_detail),
                        "↗",
                        {
                            try {
                                context.startActivity(android.content.Intent(android.provider.Settings.ACTION_USER_DICTIONARY_SETTINGS))
                            } catch (_: android.content.ActivityNotFoundException) {}
                        },
                    )
                }
            }
        }
        if (!searching || learnedGroup.entries.isNotEmpty()) {
            WordsSectionLabel(R.string.my_words_learned_section, learnedGroup.entries.size)
            Card {
                WordList(
                    entries = learnedGroup.entries,
                    total = groups.first { it.source == WordSource.Learned }.entries.size,
                    loaded = loaded,
                    emptyText = R.string.my_words_learned_empty,
                    actionLabel = stringResource(R.string.my_words_forget),
                    onAction = { forgetLearned(it) },
                )
            }
        }
        if (groups.first { it.source == WordSource.Imported }.entries.isNotEmpty() &&
            (!searching || importedGroup.entries.isNotEmpty())) {
            WordsSectionLabel(R.string.my_words_imported_section, importedGroup.entries.size)
            Card {
                WordList(
                    entries = importedGroup.entries,
                    total = groups.first { it.source == WordSource.Imported }.entries.size,
                    loaded = loaded,
                    emptyText = R.string.my_words_imported_empty,
                    actionLabel = stringResource(R.string.my_words_remove),
                    onAction = { removeImported(it) },
                )
            }
        }
        if (groups.first { it.source == WordSource.Blocked }.entries.isNotEmpty() &&
            (!searching || blockedGroup.entries.isNotEmpty())) {
            WordsSectionLabel(R.string.my_words_blocked_section, blockedGroup.entries.size)
            Card {
                WordList(
                    entries = blockedGroup.entries,
                    total = groups.first { it.source == WordSource.Blocked }.entries.size,
                    loaded = true,
                    emptyText = R.string.my_words_blocked_empty,
                    actionLabel = stringResource(R.string.blocked_words_unblock),
                    onAction = { unblock(it) },
                )
            }
        }
        Label(stringResource(R.string.my_words_privacy_note), muted = true, size = 12, lines = Int.MAX_VALUE,
            mod = Modifier.padding(horizontal = 16.dp))
    }
}

private fun problemText(problem: PersonalLexicon.Problem): Int = when (problem) {
    PersonalLexicon.Problem.Empty -> R.string.my_words_problem_empty
    PersonalLexicon.Problem.TooLong -> R.string.my_words_problem_long
    PersonalLexicon.Problem.NotAWord -> R.string.my_words_problem_word
    PersonalLexicon.Problem.BadShortcut -> R.string.my_words_problem_shortcut
    PersonalLexicon.Problem.ShortcutSameAsWord -> R.string.my_words_problem_same
}

@Composable
private fun WordsSectionLabel(title: Int, count: Int) {
    Label(stringResource(R.string.my_words_section_title, stringResource(title), count), muted = true, size = 14,
        mod = Modifier.padding(start = 16.dp))
}

@Composable
private fun WordsField(value: String, onChange: (String) -> Unit, placeholder: Int) {
    val ink = colorResource(R.color.ink)
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
        .background(colorResource(R.color.page)).padding(horizontal = 12.dp, vertical = 11.dp)) {
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            textStyle = TextStyle(color = ink, fontFamily = inter, fontSize = 16.sp),
            cursorBrush = SolidColor(ink),
            decorationBox = { field ->
                Box {
                    if (value.isEmpty()) Label(stringResource(placeholder), muted = true)
                    field()
                }
            },
        )
    }
}

@Composable
private fun WordList(
    entries: List<LexiconWord>,
    total: Int,
    loaded: Boolean,
    emptyText: Int,
    actionLabel: String,
    onAction: (LexiconWord) -> Unit,
) {
    when {
        !loaded -> WordsNote(stringResource(R.string.my_words_loading))
        total == 0 -> WordsNote(stringResource(emptyText))
        entries.isEmpty() -> WordsNote(stringResource(R.string.my_words_no_matches))
        else -> {
            val shown = entries.take(PersonalLexicon.SHOW_LIMIT)
            shown.forEachIndexed { index, entry ->
                if (index > 0) Rule()
                WordRow(entry.word, wordNote(entry), actionLabel) { onAction(entry) }
            }
            if (entries.size > shown.size) {
                Rule()
                WordsNote(stringResource(R.string.my_words_show_more, shown.size, entries.size))
            }
        }
    }
}

@Composable
private fun WordsNote(text: String) {
    Label(text, muted = true, size = 13, lines = Int.MAX_VALUE,
        mod = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
}

@Composable
private fun WordRow(word: String, note: String?, actionLabel: String, onAction: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            Label(word, size = 15, lines = 2)
            if (note != null) Label(note, size = 12, muted = true, lines = 2)
        }
        Action(actionLabel, onAction)
    }
}

@Composable
private fun wordNote(entry: LexiconWord): String? {
    val all = stringResource(R.string.my_words_any_language)
    val lang = if (entry.language.isNullOrBlank()) all else languageLabel(entry.language, all)
    return when {
        entry.shortcut != null -> listOfNotNull(lang, stringResource(R.string.my_words_shortcut_note, entry.shortcut))
            .joinToString(" · ")
        entry.source == WordSource.Imported -> null
        else -> lang
    }
}

private fun languageLabel(code: String?, all: String): String {
    if (code.isNullOrBlank()) return all
    val tag = code.replace('_', '-')
    val name = try {
        Locale.forLanguageTag(tag).getDisplayLanguage(Locale.getDefault())
    } catch (_: Exception) { "" }
    if (name.isNotBlank() && !name.equals(tag, ignoreCase = true)) {
        return name.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString() }
    }
    return code.uppercase(Locale.ROOT)
}
