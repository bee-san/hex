package ly.anoma.hex.backup

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import ly.anoma.hex.Card
import ly.anoma.hex.Entry
import ly.anoma.hex.Label
import ly.anoma.hex.MainActivity
import ly.anoma.hex.R
import ly.anoma.hex.Rule
import java.io.IOException

/** Settings › Privacy's backup rows: save everything Hex learned to a file, or replace it with a file's, after a second
 * tap that says what will happen. */
@Composable
internal fun BackupRows() {
    val context = LocalContext.current
    val res = context.resources
    var status by remember { mutableStateOf<String?>(null) }
    var picked by remember { mutableStateOf<BackupContents?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(HexBackup.MIME_TYPE)) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        status = try {
            val contents = HexBackup.collect(context)
            context.contentResolver.openOutputStream(uri, "wt")?.use { HexBackup.write(it, contents) } ?: throw IOException()
            res.getString(R.string.backup_exported)
        } catch (_: Exception) { res.getString(R.string.backup_export_failed) }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        picked = null
        status = try {
            picked = context.contentResolver.openInputStream(uri)?.use { HexBackup.read(it) } ?: throw IOException()
            null
        } catch (_: HexBackup.NotABackup) { res.getString(R.string.backup_not_a_backup) }
        catch (_: Exception) { res.getString(R.string.backup_import_failed) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Label(stringResource(R.string.backup), muted = true, size = 14, mod = Modifier.padding(start = 16.dp))
        Card {
            Entry(stringResource(R.string.backup_export), stringResource(R.string.backup_export_detail), noteLines = Int.MAX_VALUE,
                action = { picked = null; save.launch(HexBackup.FILE_NAME) })
            Rule()
            Entry(stringResource(R.string.backup_import), stringResource(R.string.backup_import_detail), noteLines = Int.MAX_VALUE,
                action = { status = null; open.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) })
            picked?.let { backup ->
                Rule()
                Entry(stringResource(R.string.backup_replace), stringResource(R.string.backup_replace_detail), value = "",
                    noteLines = Int.MAX_VALUE, action = {
                        status = try { HexBackup.restore(context, backup); restart(context); null }
                        catch (_: Exception) { res.getString(R.string.backup_import_failed) }
                        picked = null
                    })
            }
        }
        status?.let { Label(it, muted = true, size = 13, lines = Int.MAX_VALUE, mod = Modifier.padding(horizontal = 16.dp)) }
    }
}

/** Starts Hex afresh, so the keyboard and settings read what was restored instead of what they held in memory. */
private fun restart(context: Context) {
    context.startActivity(Intent.makeRestartActivityTask(Intent(context, MainActivity::class.java).component))
    Runtime.getRuntime().exit(0)
}
