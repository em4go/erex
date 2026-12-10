package ly.anoma.hex

import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import kotlinx.coroutines.delay

/** Where a search result should land: the page and the row's title. */
internal data class SettingsTarget(val page: Page, val title: String)

/** A search result's landing state. Rows register themselves by page and title, so the UI needs no row ids. */
internal class SettingsRevealState {
    var target by mutableStateOf<SettingsTarget?>(null)
        private set

    fun reveal(page: Page, title: String) {
        target = SettingsTarget(page, title)
    }

    fun clear(target: SettingsTarget?) {
        if (target != null && this.target == target) this.target = null
    }
}

internal val LocalSettingsPage = staticCompositionLocalOf<Page?> { null }
internal val LocalSettingsReveal = staticCompositionLocalOf<SettingsRevealState?> { null }

/** A row's anchor: it scrolls itself into view when it is the search result's target. */
internal data class SettingAnchor(val modifier: Modifier, val highlighted: Boolean)

@Composable
internal fun rememberSettingAnchor(title: String): SettingAnchor {
    val reveal = LocalSettingsReveal.current
    val page = LocalSettingsPage.current
    val requester = remember { BringIntoViewRequester() }
    val target = reveal?.target
    val active = reveal != null && page != null
    val highlighted = active && target != null && target.page == page && target.title == title
    LaunchedEffect(target) {
        val hit = target ?: return@LaunchedEffect
        val state = reveal ?: return@LaunchedEffect
        if (!active || !highlighted) return@LaunchedEffect
        requester.bringIntoView()
        delay(1_200)
        state.clear(hit)
    }
    return SettingAnchor(if (active) Modifier.bringIntoViewRequester(requester) else Modifier, highlighted)
}
