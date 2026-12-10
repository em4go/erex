package ly.anoma.hex

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/** The settings search: one field, results grouped by page and Labs group. Tapping a result only navigates. */
@Composable
internal fun SettingsSearchPage(
    query: () -> String,
    onQuery: (String) -> Unit,
    available: (SettingsEntry) -> Boolean,
    onOpen: (SettingsEntry) -> Unit,
    onOpenPage: (Page) -> Unit,
    mod: Modifier = Modifier,
) {
    // Only the field reads the typed text. The page sees whether it is blank and the settled query, so a key
    // does not rebuild the page or its results. The result list waits for a real pause.
    val blank by remember(query) { derivedStateOf { query().isBlank() } }
    var resultsQuery by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        snapshotFlow { query() }.collectLatest { text ->
            if (text.isBlank()) { resultsQuery = ""; return@collectLatest }
            delay(500)
            resultsQuery = text
        }
    }
    Column(mod.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SearchField(query, onQuery)
        if (blank) {
            Label(stringResource(R.string.settings_search_categories), muted = true, size = 14)
            Card {
                listOf(Page.Dictation, Page.Keyboard, Page.Privacy, Page.Labs).forEachIndexed { i, page ->
                    if (i != 0) Rule()
                    Entry(stringResource(page.title), action = { onOpenPage(page) })
                }
            }
            Label(stringResource(R.string.settings_search_try), muted = true, size = 14, lines = 3)
        } else if (resultsQuery.isBlank()) {
            Label(stringResource(R.string.settings_search_loading), muted = true, size = 14)
        } else {
            SearchResults(resultsQuery, available, onOpen, Modifier.weight(1f))
        }
    }
}

/** The result list, keyed by the settled query so a key that does not change it does not rebuild it. */
@Composable
private fun SearchResults(query: String, available: (SettingsEntry) -> Boolean, onOpen: (SettingsEntry) -> Unit,
                              mod: Modifier = Modifier) {
    val context = LocalContext.current
    val results = remember(query, context) { SettingsCatalog.search(context, query) }
    val shown = remember(results) { results.take(RESULT_LIMIT) }
    if (results.isEmpty()) {
        Label(stringResource(R.string.settings_search_empty), weight = FontWeight.Medium, size = 15)
        Label(stringResource(R.string.settings_search_try), muted = true, size = 14, lines = 3)
        return
    }
    val groups = remember(shown) { shown.groupBy { it.path } }
    LazyColumn(mod.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(bottom = 16.dp)) {
        groups.forEach { (path, hits) ->
            item(key = "path:" + path) {
                Label(path, muted = true, size = 14, mod = Modifier.padding(start = 16.dp, top = 8.dp))
            }
            items(hits, key = { it.entry.id }) { hit ->
                val open = available(hit.entry)
                val note = buildList {
                    hit.summary?.let(::add)
                    if (!open) hit.entry.requires?.let {
                        add(context.getString(R.string.settings_search_requires, context.getString(it)))
                    }
                }.joinToString(" · ")
                SearchRow(hit.title, note.ifEmpty { null }) {
                    onOpen(if (open) hit.entry else SettingsCatalog.parentOf(hit.entry) ?: hit.entry)
                }
            }
        }
        if (results.size > shown.size) {
            item(key = "narrow") {
                Label(stringResource(R.string.settings_search_narrow, RESULT_LIMIT), muted = true, size = 14,
                    lines = 3, mod = Modifier.padding(start = 16.dp))
            }
        }
    }
}

/** A result row: the title and an optional note in one text, without the settings page's anchors and effects. */
@Composable
private fun SearchRow(title: String, note: String?, onClick: () -> Unit) {
    val ink = colorResource(R.color.ink)
    val quiet = colorResource(R.color.quiet)
    val text = buildAnnotatedString {
        withStyle(SpanStyle(fontWeight = FontWeight.Medium)) { append(title) }
        if (note != null) {
            append('\n')
            withStyle(SpanStyle(fontSize = 13.sp, color = quiet)) { append(note) }
        }
    }
    BasicText(text, Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
        .background(colorResource(R.color.sheet)).clickable(role = Role.Button, onClick = onClick)
        .heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 10.dp),
        style = TextStyle(fontFamily = inter, fontSize = 16.sp, lineHeight = 21.sp, color = ink),
        maxLines = 4, overflow = TextOverflow.Ellipsis)
}

/** Fewer rows to measure and draw when a broad query matches most of the catalog. */
private const val RESULT_LIMIT = 20

@Composable
private fun SearchField(query: () -> String, onQuery: (String) -> Unit) {
    val ink = colorResource(R.color.ink)
    val quiet = colorResource(R.color.quiet)
    val label = stringResource(R.string.settings_search)
    val hint = stringResource(R.string.settings_search_placeholder)
    val latestQuery by rememberUpdatedState(onQuery)
    var editor by remember { mutableStateOf<EditText?>(null) }
    var hasText by remember { mutableStateOf(false) }
    LaunchedEffect(editor) {
        val view = editor ?: return@LaunchedEffect
        val initial = query()
        if (view.text.toString() != initial) {
            view.setText(initial)
            view.setSelection(initial.length)
            hasText = initial.isNotEmpty()
        }
        view.post {
            view.requestFocus()
            view.context.getSystemService(InputMethodManager::class.java)
                ?.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
        }
    }
    Card {
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Image(painterResource(R.drawable.ic_action_search), null, Modifier.size(20.dp),
                colorFilter = ColorFilter.tint(quiet))
            AndroidView(
                modifier = Modifier.weight(1f),
                factory = { context ->
                    EditText(context).apply {
                        background = null
                        setPadding(0, 0, 0, 0)
                        isSingleLine = true
                        gravity = Gravity.CENTER_VERTICAL
                        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                        imeOptions = EditorInfo.IME_ACTION_SEARCH
                        setTextColor(ink.toArgb())
                        setHintTextColor(quiet.toArgb())
                        this.hint = hint
                        textSize = 16f
                        includeFontPadding = false
                        contentDescription = label
                        useInter(400)
                        setOnEditorActionListener { _, actionId, event ->
                            val search = actionId == EditorInfo.IME_ACTION_SEARCH ||
                                (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER &&
                                    event.action == KeyEvent.ACTION_DOWN)
                            if (search) {
                                clearFocus()
                                context.getSystemService(InputMethodManager::class.java)
                                    ?.hideSoftInputFromWindow(windowToken, 0)
                            }
                            search
                        }
                        addTextChangedListener(object : TextWatcher {
                            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                            override fun afterTextChanged(s: Editable?) {
                                latestQuery(s?.toString().orEmpty())
                                val filled = !s.isNullOrEmpty()
                                if (filled != hasText) hasText = filled
                            }
                        })
                    }
                },
                update = { view ->
                    editor = view
                    view.setTextColor(ink.toArgb())
                    view.setHintTextColor(quiet.toArgb())
                },
            )
            if (hasText) {
                Box(Modifier.size(44.dp).clickable(role = Role.Button) {
                    editor?.setText("")
                    latestQuery("")
                    editor?.requestFocus()
                }, contentAlignment = Alignment.CenterEnd) {
                    Image(painterResource(R.drawable.ic_cancel), stringResource(R.string.settings_search_clear),
                        Modifier.size(18.dp), colorFilter = ColorFilter.tint(quiet))
                }
            }
        }
    }
}
