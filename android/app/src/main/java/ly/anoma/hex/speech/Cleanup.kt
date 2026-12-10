package ly.anoma.hex.speech

import android.content.Context
import java.io.File
import java.util.zip.ZipInputStream

/** Clean up what I say (on in this build): desktop Hex's cleanup tagger, in libhexcleanup.so (android/cleanup). It takes
 * the ums, stutters and "x, wait, no, y" corrections out of an English dictation and writes emails, times and the like
 * as text, before the style. A model that is missing, late or failing leaves the words as heard. */
internal object Cleanup {
    /** The tagger's folder, unpacked from [ModelStore.cleanup]'s archive. */
    private const val FOLDER = "cleanup-v3"

    @JvmStatic private external fun clean(folder: String, text: String, words: Array<String>, casual: Boolean, model: Int): String?
    @JvmStatic private external fun warm(folder: String)
    @JvmStatic private external fun release()

    private val loaded by lazy { runCatching { System.loadLibrary("hexcleanup") }.isSuccess }

    /** Whether a dictation in [options] is one the tagger cleans: English, in any style but Verbatim. */
    fun applies(options: SpeechOptions) =
        (options.spoken == DictationLanguage.English || options.translate) && options.style != Style.Verbatim

    /** [text] cleaned, or as it was when the tagger can't run. [english] says the faster English model wrote it. */
    fun apply(app: Context, text: String, options: SpeechOptions, english: Boolean): String {
        if (!applies(options) || text.isBlank()) return text
        val folder = folder(app) ?: return text
        if (!loaded) return text
        return runCatching {
            clean(folder.absolutePath, text, options.vocabulary.toTypedArray(), options.style == Style.Casual, if (english) 0 else 2)
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: text
    }

    /** Loads the model ahead of the first dictation, once it is downloaded. */
    fun prepare(app: Context) {
        val folder = folder(app) ?: return
        if (loaded) runCatching { warm(folder.absolutePath) }
    }

    /** Frees the model, when Android asks for memory. */
    fun free() { if (loaded) runCatching { release() } }

    /** The unpacked folder, unpacking the verified archive the first time; null while it isn't downloaded. */
    @Synchronized private fun folder(app: Context): File? {
        val store = ModelStore.cleanup
        val folder = File(app.noBackupFilesDir, FOLDER)
        val pin = File(folder, ".pin")
        if (pin.isFile && pin.readText() == store.sha256) return folder
        val archive = store.verified(app) ?: return null
        val fresh = File(app.noBackupFilesDir, "$FOLDER.part")
        fresh.deleteRecursively()
        fresh.mkdirs()
        val ok = runCatching {
            ZipInputStream(archive.inputStream().buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val name = entry.name.removePrefix("$FOLDER/")
                    // Only the three files the tagger reads, each straight in the folder.
                    if (entry.isDirectory || name !in setOf("runtime.json", "tokenizer.json", "cleanup_tagger_v3.int8.onnx")) continue
                    File(fresh, name).outputStream().use { zip.copyTo(it) }
                }
            }
            listOf("runtime.json", "tokenizer.json", "cleanup_tagger_v3.int8.onnx").all { File(fresh, it).isFile }
        }.getOrDefault(false)
        if (!ok) { fresh.deleteRecursively(); return null }
        File(fresh, ".pin").writeText(store.sha256)
        folder.deleteRecursively()
        if (!fresh.renameTo(folder)) { fresh.deleteRecursively(); return null }
        return folder
    }
}
