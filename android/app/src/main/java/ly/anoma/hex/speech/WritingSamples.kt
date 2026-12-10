package ly.anoma.hex.speech

import android.content.Context
import java.io.File
import org.json.JSONArray

/** The last messages you typed with Hex's keyboard (Dictation › Learn how I write), kept on the phone only, so
 * "compact this" can write the way you do. Never from a password field, a field that asks not to be learned from
 * (an incognito tab) or an address field, and never a message that had dictation in it. */
internal object WritingSamples {
    /** How many messages are kept, newest last. */
    const val KEPT = 30
    /** The longest message kept; a longer one keeps its start. */
    const val LONGEST = 600

    private fun file(app: Context) = File(app.noBackupFilesDir, "writing-samples.json")

    /** The kept messages, oldest first. */
    @Synchronized fun read(app: Context): List<String> = runCatching {
        val array = JSONArray(file(app).readText())
        List(array.length()) { array.getString(it) }
    }.getOrDefault(emptyList())

    /** Keeps [message], unless it's too short to say anything about how you write. A message that carries on from the
     * last one kept (the keyboard went away and came back mid-message) takes its place; one the last already holds
     * isn't kept again. */
    @Synchronized fun add(app: Context, message: String) {
        val text = message.trim().take(LONGEST)
        if (!worthKeeping(text)) return
        val kept = read(app).toMutableList()
        val last = kept.lastOrNull()
        if (last != null && last.startsWith(text)) return
        if (last != null && text.startsWith(last)) kept.removeAt(kept.lastIndex)
        val array = JSONArray()
        (kept + text).takeLast(KEPT).forEach { array.put(it) }
        val file = file(app)
        val part = File(file.parentFile, file.name + ".part")
        runCatching { part.writeText(array.toString()); part.renameTo(file) }
    }

    /** Forgets every kept message. */
    @Synchronized fun clear(app: Context) { file(app).delete() }

    /** Whether [text] is long enough to show how you write: three words, or eight characters of Japanese. */
    fun worthKeeping(text: String): Boolean =
        text.split(Regex("\\s+")).count { it.isNotEmpty() } >= 3 || text.count { it.code >= 0x3000 } >= 8
}
