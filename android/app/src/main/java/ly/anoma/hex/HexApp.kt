package ly.anoma.hex

import android.app.Application
import ly.anoma.hex.speech.SpeechModel

/** Process-wide trim callbacks: screens without the keyboard (Home, Quick Settings, speech requests)
 * release speech weights under real memory pressure too; routine UI_HIDDEN/BACKGROUND trims keep Cohere warm. */
/** Android components are instantiated reflectively. */
class HexApp : Application() {
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        SpeechModel.onTrimMemory(level)
    }
}
