package ly.anoma.hex

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/** The settings search: one field, results grouped by page and Labs group. Tapping a result only navigates. */
@Composable
internal fun SettingsSearchPage(
    query: () -> String,
    onQuery: (String) -> Unit,
    available: (SettingsEntry) -> Boolean,
    onOpen: (SettingsEntry) -> Unit,
    onOpenPage: (Page) -> Unit,
) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalFocusManager.current
    LaunchedEffect(Unit) { focus.requestFocus() }
    val text = query()
    // The field always shows the latest key; the results wait for a short pause, so typing does not rebuild
    // the list for every intermediate letter. The first letter and clearing are immediate.
    var resultsQuery by remember { mutableStateOf(text) }
    LaunchedEffect(text) {
        if (text.isBlank()) { resultsQuery = ""; return@LaunchedEffect }
        if (resultsQuery.isBlank()) { resultsQuery = text; return@LaunchedEffect }
        delay(45)
        resultsQuery = text
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SearchField(text, onQuery, focus) { keyboard.clearFocus() }
        if (text.isBlank()) {
            Label(stringResource(R.string.settings_search_categories), muted = true, size = 14)
            Card {
                listOf(Page.Dictation, Page.Keyboard, Page.Privacy, Page.Labs).forEachIndexed { i, page ->
                    if (i != 0) Rule()
                    Entry(stringResource(page.title), action = { onOpenPage(page) })
                }
            }
            Label(stringResource(R.string.settings_search_try), muted = true, size = 14, lines = 3)
        } else {
            SearchResults(resultsQuery, available, onOpen)
        }
    }
}

/** The result list, keyed by the settled query so a key that does not change it does not rebuild it. */
@Composable
private fun SearchResults(query: String, available: (SettingsEntry) -> Boolean, onOpen: (SettingsEntry) -> Unit) {
    val context = LocalContext.current
    val results = remember(query, context) { SettingsCatalog.search(context, query) }
    if (results.isEmpty()) {
        Label(stringResource(R.string.settings_search_empty), weight = FontWeight.Medium, size = 15)
        Label(stringResource(R.string.settings_search_try), muted = true, size = 14, lines = 3)
        return
    }
    results.groupBy { it.path }.forEach { (path, hits) ->
        Label(path, muted = true, size = 14)
        Card {
            hits.forEachIndexed { i, hit ->
                if (i != 0) Rule()
                val open = available(hit.entry)
                val note = buildList {
                    hit.summary?.let(::add)
                    if (!open) hit.entry.requires?.let {
                        add(context.getString(R.string.settings_search_requires, context.getString(it)))
                    }
                }.joinToString(" · ")
                Entry(hit.title, note.ifEmpty { null }, action = {
                    onOpen(if (open) hit.entry else SettingsCatalog.parentOf(hit.entry) ?: hit.entry)
                })
            }
        }
    }
}

@Composable
private fun SearchField(query: String, onQuery: (String) -> Unit, focus: FocusRequester, onSearch: () -> Unit) {
    val ink = colorResource(R.color.ink)
    val label = stringResource(R.string.settings_search)
    Card {
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Image(painterResource(R.drawable.ic_action_search), null, Modifier.size(20.dp),
                colorFilter = ColorFilter.tint(colorResource(R.color.quiet)))
            BasicTextField(value = query, onValueChange = onQuery, singleLine = true,
                modifier = Modifier.weight(1f).focusRequester(focus).semantics { contentDescription = label },
                textStyle = TextStyle(color = ink, fontFamily = inter, fontSize = 16.sp),
                cursorBrush = SolidColor(ink),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSearch() }),
                decorationBox = { field ->
                    Box {
                        if (query.isEmpty()) Label(stringResource(R.string.settings_search_placeholder), muted = true)
                        field()
                    }
                })
            if (query.isNotEmpty()) {
                Box(Modifier.size(44.dp).clickable(role = Role.Button) { onQuery("") },
                    contentAlignment = Alignment.CenterEnd) {
                    Image(painterResource(R.drawable.ic_cancel), stringResource(R.string.settings_search_clear),
                        Modifier.size(18.dp), colorFilter = ColorFilter.tint(colorResource(R.color.quiet)))
                }
            }
        }
    }
}
