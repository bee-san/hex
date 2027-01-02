package ly.anoma.hex.keyboard.japanese

import android.content.Context
import java.io.File
import ly.anoma.hex.typing.TypingPreferences

/** Labs › Diagnostics' Japanese typing block: whether Mozc started and why not, its data version and romanji table, and
 * the dictionary file copied out of the APK. */
internal object JapaneseDiagnostics {
    /** Reads the block's facts, starting Mozc on the calling thread if nothing has tried yet, so the report answers
     * whether it starts on this build. Runs on Diagnostics' worker thread, never the main thread. */
    fun facts(context: Context): JapaneseFacts {
        val app = context.applicationContext
        Mozc.ensureStarted(app)
        val asset = runCatching { app.assets.openFd("mozc.data").use { it.length } }.getOrNull()
        val copied = File(app.noBackupFilesDir, "mozc/mozc.data").let { if (it.isFile) it.length() else null }
        // The table it asks for is the one its input mode uses: 20 for ローマ字, 46 for かな.
        val mode = TypingPreferences(app).japaneseInput
        return JapaneseFacts(Mozc.started, Mozc.failure, Mozc.dataVersion, Mozc.dictionaryLoaded, copied, asset,
            mode.romanjiTable, mode.tableName)
    }
}

/** What the block reports: [started] null means nothing tried yet, [failure] is the recorded cause, [copiedBytes] null
 * means the copied dictionary is missing and [assetBytes] null that the APK asset couldn't be opened. */
internal class JapaneseFacts(
    val started: Boolean?,
    val failure: MozcFailure?,
    val dataVersion: String,
    val dictionary: Boolean,
    val copiedBytes: Long?,
    val assetBytes: Long?,
    val romanjiTable: Int,
    val romanjiTableName: String,
)

internal fun japaneseLines(f: JapaneseFacts): List<String> {
    val start = when {
        f.started == true && f.dictionary -> "Mozc started yes, its dictionary loaded"
        f.started == true -> "Mozc started yes without its dictionary (minimal engine)"
        f.started == false -> "Mozc didn't start" + (f.failure?.let { " (${it.words})" } ?: "")
        else -> "Mozc not started yet"
    }
    val file = when {
        f.copiedBytes == null -> "noBackupFilesDir/mozc/mozc.data missing"
        f.assetBytes == null -> "noBackupFilesDir/mozc/mozc.data ${f.copiedBytes} bytes (APK asset unreadable)"
        f.copiedBytes == f.assetBytes -> "noBackupFilesDir/mozc/mozc.data ${f.copiedBytes} bytes, same as the APK asset"
        else -> "noBackupFilesDir/mozc/mozc.data ${f.copiedBytes} bytes, APK asset ${f.assetBytes} bytes (different)"
    }
    return listOf(
        "Japanese typing: $start; MozcJni.getDataVersion() ${f.dataVersion.ifEmpty { "not read" }}; " +
            "romanji table ${f.romanjiTable} (${f.romanjiTableName})",
        "  Dictionary file: $file",
    )
}
