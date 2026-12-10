package ly.anoma.hex.keyboard.japanese

import android.content.Context
import com.google.android.apps.inputmethod.libs.mozc.session.MozcJni
import java.io.File

/** Japanese typing's engine: Google's Mozc (libmozc.so and its dictionary, mozc.data, built by this fork's
 * mozc-android workflow), one session, set up as Mozc's own Android keyboard sets it for romaji on a QWERTY phone
 * layout. Each call sends one command and returns what the keyboard should now show. */
internal class Mozc private constructor(private val session: Long) {
    /** What Mozc answered: text to type now ([committed]), the composition to show underlined ([composing], its cursor
     * at [cursor]), and the candidates for the strip, each with the id [pick] takes. */
    data class Shown(val committed: String?, val composing: String, val cursor: Int, val candidates: List<Candidate>, val consumed: Boolean)
    data class Candidate(val id: Int, val text: String)

    /** A typed character: a romaji letter or a mark. */
    fun type(c: Char) = send(key().int(KEY_CODE, c.code.toLong()))
    fun space() = special(SPACE)
    fun enter() = special(ENTER)
    fun backspace() = special(BACKSPACE)
    /** Types the composition as it stands. */
    fun submit() = command(SUBMIT)
    /** Types candidate [id] (from [Shown.candidates]). */
    fun pick(id: Int) = command(SUBMIT_CANDIDATE, id)
    /** Drops the composition without typing it. */
    fun revert() = command(REVERT)
    /** Forgets the text before the cursor, after the cursor moved or the field changed. */
    fun resetContext() = command(RESET_CONTEXT)

    private fun key() = ProtoWriter()
    private fun special(code: Int) = send(key().int(SPECIAL_KEY, code.toLong()))
    private fun send(key: ProtoWriter) = eval(ProtoWriter().int(INPUT_TYPE, SEND_KEY).int(INPUT_ID, session).message(INPUT_KEY, key))
    private fun command(type: Int, id: Int? = null): Shown? {
        val command = ProtoWriter().int(COMMAND_TYPE, type.toLong())
        if (id != null) command.int(COMMAND_ID, id.toLong())
        return eval(ProtoWriter().int(INPUT_TYPE, SEND_COMMAND).int(INPUT_ID, session).message(INPUT_COMMAND, command))
    }

    private fun eval(input: ProtoWriter): Shown? {
        val output = call(input)?.message(OUTPUT) ?: return null
        val result = output.message(OUTPUT_RESULT)?.string(RESULT_VALUE)
        val preedit = output.message(OUTPUT_PREEDIT)
        val composing = preedit?.messages(PREEDIT_SEGMENT)?.joinToString("") { it.string(SEGMENT_VALUE).orEmpty() }.orEmpty()
        val cursor = preedit?.long(PREEDIT_CURSOR)?.toInt() ?: composing.length
        val candidates = output.message(OUTPUT_ALL_CANDIDATES)?.messages(LIST_CANDIDATES).orEmpty().mapNotNull { word ->
            val text = word.string(WORD_VALUE) ?: return@mapNotNull null
            Candidate(word.long(WORD_ID)?.toInt() ?: return@mapNotNull null, text)
        }
        return Shown(result, composing, cursor, candidates, output.long(OUTPUT_CONSUMED) == 1L)
    }

    companion object {
        // commands.proto field numbers and values.
        private const val INPUT = 1; private const val OUTPUT = 2
        private const val INPUT_TYPE = 1; private const val INPUT_ID = 2; private const val INPUT_KEY = 3
        private const val INPUT_COMMAND = 4; private const val INPUT_REQUEST = 9
        private const val CREATE_SESSION = 1L; private const val SEND_KEY = 3L; private const val SEND_COMMAND = 5L
        private const val SET_REQUEST = 17L
        private const val KEY_CODE = 1; private const val SPECIAL_KEY = 3
        private const val SPACE = 4; private const val ENTER = 5; private const val BACKSPACE = 12
        private const val COMMAND_TYPE = 1; private const val COMMAND_ID = 2
        private const val REVERT = 1; private const val SUBMIT = 2; private const val SUBMIT_CANDIDATE = 7
        private const val RESET_CONTEXT = 10
        private const val OUTPUT_ID = 1; private const val OUTPUT_CONSUMED = 3; private const val OUTPUT_RESULT = 4
        private const val OUTPUT_PREEDIT = 5; private const val OUTPUT_ALL_CANDIDATES = 14
        private const val RESULT_VALUE = 2
        private const val PREEDIT_CURSOR = 1; private const val PREEDIT_SEGMENT = 2; private const val SEGMENT_VALUE = 4
        private const val LIST_CANDIDATES = 2; private const val WORD_ID = 1; private const val WORD_VALUE = 4
        // Request: what Mozc's Android keyboard asks for (suggestions with nothing typed, predictions mixed into
        // conversion, romaji typed on a phone's QWERTY keys).
        private const val ZERO_QUERY = 1; private const val MIXED_CONVERSION = 2; private const val ROMANJI_TABLE = 4
        private const val QWERTY_MOBILE_TO_HIRAGANA = 20L

        private var ready: Boolean? = null

        private fun call(input: ProtoWriter): Proto? =
            runCatching { MozcJni.evalCommand(ProtoWriter().message(INPUT, input).toBytes()) }.getOrNull()?.let(::Proto)

        /** Starts Mozc on a background thread, once; [open] then waits only for what is left of it. */
        fun warm(context: Context) {
            val app = context.applicationContext
            Thread({ synchronized(this) { if (ready == null) ready = start(app) } }, "Mozc start").start()
        }

        /** A new session, starting Mozc the first time; null when it can't run (its library or dictionary missing). */
        @Synchronized fun open(context: Context): Mozc? {
            if (ready == null) ready = start(context.applicationContext)
            if (ready != true) return null
            val id = call(ProtoWriter().int(INPUT_TYPE, CREATE_SESSION))?.message(OUTPUT)?.long(OUTPUT_ID) ?: return null
            val request = ProtoWriter().bool(ZERO_QUERY, true).bool(MIXED_CONVERSION, true).int(ROMANJI_TABLE, QWERTY_MOBILE_TO_HIRAGANA)
            call(ProtoWriter().int(INPUT_TYPE, SET_REQUEST).int(INPUT_ID, id).message(INPUT_REQUEST, request))
            return Mozc(id)
        }

        /** Loads libmozc.so and its dictionary, copied out of the APK once (Mozc maps it from a file). */
        private fun start(app: Context): Boolean = runCatching {
            System.loadLibrary("mozc")
            if (!MozcJni.initialize()) return false
            val folder = File(app.noBackupFilesDir, "mozc").apply { mkdirs() }
            val data = File(folder, "mozc.data")
            val size = app.assets.openFd("mozc.data").use { it.length }
            if (data.length() != size) {
                val part = File(folder, "mozc.data.part")
                app.assets.open("mozc.data").use { input -> part.outputStream().use { input.copyTo(it) } }
                if (!part.renameTo(data)) return false
            }
            val profile = File(folder, "profile").apply { mkdirs() }
            MozcJni.onPostLoad(profile.absolutePath, data.absolutePath)
        }.getOrDefault(false)
    }
}
