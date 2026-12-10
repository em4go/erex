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
import androidx.compose.runtime.remember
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

/** The settings search: one field, results grouped by page and Labs group. Tapping a result only navigates. */
@Composable
internal fun SettingsSearchPage(
    query: String,
    onQuery: (String) -> Unit,
    available: (SettingsEntry) -> Boolean,
    onOpen: (SettingsEntry) -> Unit,
    onOpenPage: (Page) -> Unit,
) {
    val context = LocalContext.current
    val focus = remember { FocusRequester() }
    val keyboard = LocalFocusManager.current
    LaunchedEffect(Unit) { focus.requestFocus() }
    val results = remember(query, context) { SettingsCatalog.search(context, query) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SearchField(query, onQuery, focus) { keyboard.clearFocus() }
        if (query.isBlank()) {
            Label(stringResource(R.string.settings_search_categories), muted = true, size = 14)
            Card {
                listOf(Page.Dictation, Page.Keyboard, Page.Privacy, Page.Labs).forEachIndexed { i, page ->
                    if (i != 0) Rule()
                    Entry(stringResource(page.title), action = { onOpenPage(page) })
                }
            }
            Label(stringResource(R.string.settings_search_try), muted = true, size = 14, lines = 3)
        } else if (results.isEmpty()) {
            Label(stringResource(R.string.settings_search_empty), weight = FontWeight.Medium, size = 15)
            Label(stringResource(R.string.settings_search_try), muted = true, size = 14, lines = 3)
        } else {
            results.groupBy { it.path(context) }.forEach { (path, entries) ->
                Label(path, muted = true, size = 14)
                Card {
                    entries.forEachIndexed { i, entry ->
                        if (i != 0) Rule()
                        val note = buildList {
                            entry.summary?.let { add(context.getString(it)) }
                            if (!available(entry)) entry.requires?.let {
                                add(context.getString(R.string.settings_search_requires, context.getString(it)))
                            }
                        }.joinToString(" · ")
                        Entry(context.getString(entry.title), note.ifEmpty { null }, action = {
                            val target = if (available(entry)) entry else SettingsCatalog.parentOf(entry) ?: entry
                            onOpen(target)
                        })
                    }
                }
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
