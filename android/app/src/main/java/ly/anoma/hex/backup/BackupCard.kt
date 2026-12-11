package ly.anoma.hex.backup

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread
import ly.anoma.hex.Action
import ly.anoma.hex.Card
import ly.anoma.hex.Entry
import ly.anoma.hex.Label
import ly.anoma.hex.R
import ly.anoma.hex.Rule

/** Settings › Privacy › Your Erex backup: export everything Erex keeps on this phone to one file the
 * person keeps, and import it back (after a reinstall, say) — replacing, never merging. Importing
 * always asks first; after it, Erex restarts so no in-memory copy of the old data can overwrite the
 * imported one. */
@Composable
internal fun BackupCard() {
    val context = LocalContext.current
    val main = remember { Handler(Looper.getMainLooper()) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var pendingImport by remember { mutableStateOf<Uri?>(null) }
    var imported by remember { mutableStateOf(false) }

    fun run(label: String, work: () -> Unit) {
        busy = true; failed = false
        thread(name = label) {
            val ok = runCatching(work).isSuccess
            main.post { busy = false; failed = !ok }
        }
    }

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) run("erex-backup-export") {
            context.contentResolver.openOutputStream(uri, "wt")?.use { ErexBackup.export(context, it) }
                ?: throw java.io.IOException("no output stream")
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { pendingImport = uri; failed = false }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Label(stringResource(R.string.backup_title), muted = true, size = 14, mod = Modifier.padding(start = 16.dp))
        Card {
            Entry(stringResource(R.string.backup_export), value = "", action = {
                val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.ROOT).format(Date())
                save.launch("erex-backup-$stamp.zip")
            })
            Rule()
            Entry(stringResource(R.string.backup_import), value = "", action = {
                open.launch(arrayOf("application/zip", "application/octet-stream"))
            })
        }
        Label(stringResource(R.string.backup_detail), muted = true, size = 14, lines = Int.MAX_VALUE)
        if (busy) Label(stringResource(R.string.backup_working), muted = true, size = 14)
        if (failed) Label(stringResource(R.string.backup_error), muted = true, size = 14, lines = Int.MAX_VALUE)

        if (pendingImport != null && !imported) {
            Card {
                Label(stringResource(R.string.backup_import_confirm), size = 14, lines = Int.MAX_VALUE,
                    mod = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    Action(stringResource(R.string.usage_cancel)) { pendingImport = null }
                    Action(stringResource(R.string.backup_import_action)) {
                        val uri = pendingImport
                        pendingImport = null
                        if (uri != null) run("erex-backup-import") {
                            context.contentResolver.openInputStream(uri)?.use { ErexBackup.import(context, it) }
                                ?: throw java.io.IOException("no input stream")
                            main.post { imported = true }
                        }
                    }
                }
            }
        }
        if (imported) {
            Card {
                Label(stringResource(R.string.backup_done), size = 14, lines = Int.MAX_VALUE,
                    mod = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    Action(stringResource(R.string.backup_restart)) { restartErex(context) }
                }
            }
        }
    }
}

/** Restarts the app process so every store re-reads the imported preferences: the keyboard service
 * and the settings live in this process and hold their own parsed copies. */
private fun restartErex(context: Context) {
    val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
    if (intent != null) {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
    }
    android.os.Process.killProcess(android.os.Process.myPid())
}
