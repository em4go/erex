package ly.anoma.hex.updates

import android.content.Context
import androidx.compose.runtime.Composable
import ly.anoma.hex.keyboard.StripNotice

/** Empty updater for builds with no update system: debug builds and upstream Play releases. Google Play updates
 * them, and Play forbids an app updating itself any other way. Hex Preview's updater is in src/preview; Erex's
 * release APK has its own in src/release. These do nothing and are inlined where they are called, so not even
 * this object reaches such a build's code. */
@Suppress("NOTHING_TO_INLINE", "UNUSED_PARAMETER")
internal object Updates {
    inline fun appOpened(context: Context) = Unit
    inline fun keyboardShown(context: Context, secure: Boolean, show: (StripNotice?) -> Unit) = Unit
    @Composable inline fun HomeCard() = Unit
    @Composable inline fun SettingsCard() = Unit
}
