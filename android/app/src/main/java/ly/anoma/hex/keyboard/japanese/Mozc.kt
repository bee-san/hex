package ly.anoma.hex.keyboard.japanese

import android.content.Context
import com.google.android.apps.inputmethod.libs.mozc.session.MozcJni
import java.io.File

/** Japanese typing's engine: Google's Mozc (libmozc.so and its dictionary, mozc.data, built by this fork's
 * mozc-android workflow), one session, set up as Mozc's own Android keyboard sets it for romaji on a QWERTY phone
 * layout. Each call sends one command and returns what the keyboard should now show. */
internal class Mozc private constructor(
    private val session: Long,
    private val transport: (ByteArray) -> ByteArray?,
) : JapaneseEngine {
    override fun type(c: Char) = eval(keyInput(key().int(KEY_CODE, c.code.toLong())))
    override fun useTable(romanjiTable: Int) { output(setRequest(session, romanjiTable)) }

    /** Mozc's zero-query suggestions for the text before the cursor with nothing being composed: SessionCommand
     * REQUEST_NWP (27), which resets the converter and runs Suggest with the input's context (google/mozc
     * src/session/session.cc:390, Session::SwitchSessionCommand; "Explicitly request Next Word Prediction (NWP, zero
     * query suggestion) from the surrounding text", src/protocol/commands.proto). The text goes in
     * Context.preceding_text (Context field 1 under Input.context, field 6), where ZeroQueryDecoder::Decode reads
     * it when there is no history (src/prediction/zero_query_decoder.cc:107), and Input.request_suggestion
     * (field 14) must be true or REQUEST_NWP answers no candidates (SessionTest.RequestNWP,
     * src/session/session_test.cc). */
    override fun predict(precedingText: String) = eval(ProtoWriter()
        .int(INPUT_TYPE, SEND_COMMAND).int(INPUT_ID, session)
        .message(INPUT_COMMAND, ProtoWriter().int(COMMAND_TYPE, REQUEST_NWP))
        .message(INPUT_CONTEXT, ProtoWriter().string(CONTEXT_PRECEDING_TEXT, precedingText))
        .bool(INPUT_REQUEST_SUGGESTION, true))
    override fun space() = eval(specialInput(SPACE))
    override fun enter() = eval(specialInput(ENTER))
    override fun backspace() = eval(specialInput(BACKSPACE))
    override fun submit() = eval(commandInput(SUBMIT))
    override fun pick(id: Int) = eval(commandInput(SUBMIT_CANDIDATE, id))

    /** The F6 to F10 special keys: Mozc's mobile keymap (mobile.tsv) turns them into ConvertToHiragana,
     * ConvertToFullKatakana, ConvertToHalfWidth, ConvertToFullAlphanumeric and ConvertToHalfAlphanumeric, in the
     * Composition and Conversion states alike. */
    override fun convert(action: JapaneseConvert) = eval(specialInput(action.specialKey))
    override fun revert() { eval(commandInput(REVERT)) }
    override fun resetContext() { eval(commandInput(RESET_CONTEXT)) }

    /** Mozc's SessionCommand.UNDO (Session::Undo) restores the context from before the commit and gives a
     * deletion_range for the text it committed. When the commit came from a conversion, that context is the candidate
     * being converted; the Backspace key in Conversion state is Cancel (keymap/mobile.tsv), which puts the hiragana
     * composition back. */
    override fun undo(): JapaneseEngine.Shown? {
        val out = output(commandInput(UNDO)) ?: return null
        val restored = shown(out)
        if (restored.composing.isEmpty()) return restored
        val converting = out.message(OUTPUT_CANDIDATE_WINDOW)?.long(CANDIDATE_CATEGORY) == CATEGORY_CONVERSION
        if (!converting) return restored
        val cancelled = output(specialInput(BACKSPACE)) ?: return restored
        return shown(cancelled, restored.deleted)
    }

    private fun key() = ProtoWriter()
    private fun specialInput(code: Int) = keyInput(key().int(SPECIAL_KEY, code.toLong()))
    private fun keyInput(key: ProtoWriter) = ProtoWriter().int(INPUT_TYPE, SEND_KEY).int(INPUT_ID, session).message(INPUT_KEY, key)
    private fun commandInput(type: Int, id: Int? = null): ProtoWriter {
        val command = ProtoWriter().int(COMMAND_TYPE, type.toLong())
        if (id != null) command.int(COMMAND_ID, id.toLong())
        return ProtoWriter().int(INPUT_TYPE, SEND_COMMAND).int(INPUT_ID, session).message(INPUT_COMMAND, command)
    }

    private fun output(input: ProtoWriter): Proto? = reply(transport, wrap(input), record = false)
    private fun eval(input: ProtoWriter): JapaneseEngine.Shown? = output(input)?.let { shown(it) }

    private fun shown(output: Proto, deleted: Int = 0): JapaneseEngine.Shown {
        val result = output.message(OUTPUT_RESULT)?.string(RESULT_VALUE)
        val preedit = output.message(OUTPUT_PREEDIT)
        val composing = preedit?.messages(PREEDIT_SEGMENT)?.joinToString("") { it.string(SEGMENT_VALUE).orEmpty() }.orEmpty()
        val cursor = preedit?.long(PREEDIT_CURSOR)?.toInt() ?: composing.length
        // Output.all_candidate_words (14) is a CandidateList: focused_index (1), candidates (2), category (3). Its
        // candidates are flattened, subcandidate lists included (engine_output.cc, FillAllCandidateWords); each is a
        // CandidateWord with id (1), value (4) and an optional annotation (5: description 3, shortcut 4).
        val list = output.message(OUTPUT_ALL_CANDIDATES)
        val candidates = list?.messages(LIST_CANDIDATES).orEmpty().mapNotNull { word ->
            val text = word.string(WORD_VALUE) ?: return@mapNotNull null
            val annotation = word.message(WORD_ANNOTATION)
            JapaneseEngine.Candidate(word.long(WORD_ID)?.toInt() ?: return@mapNotNull null, text,
                description = annotation?.string(ANNOTATION_DESCRIPTION),
                shortcut = annotation?.string(ANNOTATION_SHORTCUT))
        }
        val focused = list?.long(LIST_FOCUSED)?.toInt() ?: 0
        val category = list?.long(LIST_CATEGORY)?.toInt()?.let(CandidateCategory::of) ?: CandidateCategory.Conversion
        val range = output.message(OUTPUT_DELETION)
        val deletion = if (deleted > 0) deleted else range?.let { r ->
            val offset = r.long(DELETION_OFFSET)?.toInt() ?: 0
            if (offset <= 0) r.long(DELETION_LENGTH)?.toInt() ?: 0 else 0
        } ?: 0
        return JapaneseEngine.Shown(result, composing, cursor, candidates, output.long(OUTPUT_CONSUMED) == 1L, deletion,
            focused, category)
    }

    companion object {
        // commands.proto and candidate_window.proto field numbers and values.
        private const val INPUT = 1; private const val OUTPUT = 2
        private const val INPUT_TYPE = 1; private const val INPUT_ID = 2; private const val INPUT_KEY = 3
        private const val INPUT_COMMAND = 4; private const val INPUT_REQUEST = 9
        private const val INPUT_CONTEXT = 6; private const val INPUT_REQUEST_SUGGESTION = 14
        private const val CREATE_SESSION = 1L; private const val SEND_KEY = 3L; private const val SEND_COMMAND = 5L
        private const val SET_REQUEST = 17L
        private const val CONTEXT_PRECEDING_TEXT = 1
        private const val REQUEST_NWP = 27L
        private const val KEY_CODE = 1; private const val SPECIAL_KEY = 3
        private const val SPACE = 4; private const val ENTER = 5; private const val BACKSPACE = 12
        private const val COMMAND_TYPE = 1; private const val COMMAND_ID = 2
        private const val REVERT = 1; private const val SUBMIT = 2; private const val SUBMIT_CANDIDATE = 7
        private const val UNDO = 9; private const val RESET_CONTEXT = 10
        private const val OUTPUT_ID = 1; private const val OUTPUT_CONSUMED = 3; private const val OUTPUT_RESULT = 4
        private const val OUTPUT_PREEDIT = 5; private const val OUTPUT_CANDIDATE_WINDOW = 6; private const val OUTPUT_ERROR = 11
        private const val OUTPUT_ALL_CANDIDATES = 14; private const val OUTPUT_DELETION = 16
        private const val CANDIDATE_CATEGORY = 11; private const val CATEGORY_CONVERSION = 0L
        private const val DELETION_OFFSET = 1; private const val DELETION_LENGTH = 2
        private const val SESSION_FAILURE = 1L
        private const val RESULT_VALUE = 2
        private const val PREEDIT_CURSOR = 1; private const val PREEDIT_SEGMENT = 2; private const val SEGMENT_VALUE = 4
        private const val LIST_FOCUSED = 1; private const val LIST_CANDIDATES = 2; private const val LIST_CATEGORY = 3
        private const val WORD_ID = 1; private const val WORD_VALUE = 4; private const val WORD_ANNOTATION = 5
        private const val ANNOTATION_DESCRIPTION = 3; private const val ANNOTATION_SHORTCUT = 4
        // Request: what Mozc's Android keyboard asks for (suggestions with nothing typed, predictions mixed into
        // conversion, and the transliteration table the input mode's keys are looked up in).
        private const val ZERO_QUERY = 1; private const val MIXED_CONVERSION = 2; private const val ROMANJI_TABLE_FIELD = 4
        /** What Mozc's minimal engine (no dictionary) reports as its data version (google/mozc engine/engine.h). */
        private const val MINIMAL_DATA_VERSION = "0.0.0"

        /** Whether the library loaded and onPostLoad returned true; null before any attempt. */
        @Volatile var started: Boolean? = null
            private set
        /** Mozc's data version, read after start: "" when not read, "0.0.0" for its minimal engine (no dictionary). */
        @Volatile var dataVersion: String = ""
            private set
        /** Why Mozc couldn't start, the first cause recorded this process; null when it did or wasn't tried. */
        @Volatile var failure: MozcFailure? = null
            private set

        /** Whether Mozc runs with its dictionary (its data file loaded, not the minimal engine). */
        val dictionaryLoaded get() = started == true && dataVersion.isNotEmpty() && dataVersion != MINIMAL_DATA_VERSION

        /** For tests: forget what this process recorded about starting Mozc. */
        internal fun resetForTest() { started = null; dataVersion = ""; failure = null }

        @Synchronized private fun note(reason: MozcFailure) { if (failure == null) failure = reason }

        private fun wrap(input: ProtoWriter) = ProtoWriter().message(INPUT, input)

        /** Sends [command] (a Command holding its Input) and returns its Output, or null when Mozc gave none. With
         * [record], the cause is kept once per process in [failure]. */
        private fun reply(transport: (ByteArray) -> ByteArray?, command: ProtoWriter, record: Boolean): Proto? {
            val bytes = runCatching { transport(command.toBytes()) }.getOrNull()
            if (bytes == null) { if (record) note(MozcFailure.EvalThrew); return null }
            val output = runCatching { Proto(bytes) }.getOrNull()?.message(OUTPUT)
            if (output == null) { if (record) note(MozcFailure.NoOutput); return null }
            return output
        }

        /** Starts Mozc on a background thread, once; [open] then waits only for what is left of it. */
        fun warm(context: Context) {
            val app = context.applicationContext
            Thread({ ensureStarted(app) }, "Mozc start").start()
        }

        /** Starts Mozc on the calling thread if nothing has tried yet: true when it runs. */
        @Synchronized fun ensureStarted(context: Context): Boolean {
            if (started == null) start(context.applicationContext)
            return started == true
        }

        /** A new session, starting Mozc the first time; null when it can't run (the cause is in [failure]). */
        @Synchronized fun open(context: Context): Mozc? {
            if (!ensureStarted(context)) return null
            return open { bytes -> MozcJni.evalCommand(bytes) }
        }

        /** A new session on [transport]; null (with the cause recorded once) when Mozc doesn't answer or refuses. */
        internal fun open(transport: (ByteArray) -> ByteArray?): Mozc? {
            val created = reply(transport, wrap(ProtoWriter().int(INPUT_TYPE, CREATE_SESSION)), record = true) ?: return null
            // SessionHandler answers a failed command with id 0 and error_code SESSION_FAILURE (session_handler.cc);
            // id 0 is never a session, so it must not be taken for one.
            if (created.long(OUTPUT_ERROR) == SESSION_FAILURE) { note(MozcFailure.Refused); return null }
            val id = created.long(OUTPUT_ID) ?: 0L
            if (id == 0L) { note(MozcFailure.NoSession); return null }
            val set = reply(transport, wrap(setRequest(id, JapaneseInputMode.Romaji.romanjiTable)), record = true) ?: return null
            if (set.long(OUTPUT_ERROR) == SESSION_FAILURE) { note(MozcFailure.Refused); return null }
            return Mozc(id, transport)
        }

        /** The SET_REQUEST that asks a session [id] for suggestions, mixed conversion and [romanjiTable]
         * (Request.SpecialRomanjiTable: 20 for romaji keys, 46 for kana keys). SessionHandler::SetRequest applies it to
         * every open session, table included, so sending it again switches the table. */
        private fun setRequest(id: Long, romanjiTable: Int): ProtoWriter {
            val request = ProtoWriter().bool(ZERO_QUERY, true).bool(MIXED_CONVERSION, true)
                .int(ROMANJI_TABLE_FIELD, romanjiTable.toLong())
            return ProtoWriter().int(INPUT_TYPE, SET_REQUEST).int(INPUT_ID, id).message(INPUT_REQUEST, request)
        }

        /** Loads libmozc.so and its dictionary, copied out of the APK once (Mozc maps it from a file). Records why not
         * in [failure]. */
        private fun start(app: Context): Boolean {
            started = false
            if (runCatching { System.loadLibrary("mozc") }.isFailure) { note(MozcFailure.Library); return false }
            if (!runCatching { MozcJni.initialize() }.getOrDefault(false)) { note(MozcFailure.Initialize); return false }
            val folder = File(app.noBackupFilesDir, "mozc").apply { mkdirs() }
            val data = File(folder, "mozc.data")
            val copied = runCatching {
                val size = app.assets.openFd("mozc.data").use { it.length }
                if (data.length() == size) true else {
                    val part = File(folder, "mozc.data.part")
                    app.assets.open("mozc.data").use { input -> part.outputStream().use { input.copyTo(it) } }
                    part.renameTo(data)
                }
            }.getOrDefault(false)
            if (!copied) { note(MozcFailure.DataFile); return false }
            val profile = File(folder, "profile").apply { mkdirs() }
            // onPostLoad returns true when CreateSessionHandler was made, even if the data file failed to read (Mozc
            // then runs its minimal engine); getDataVersion() says "0.0.0" for that one and "" before any session.
            if (!runCatching { MozcJni.onPostLoad(profile.absolutePath, data.absolutePath) }.getOrDefault(false)) {
                note(MozcFailure.PostLoad); return false
            }
            dataVersion = runCatching { MozcJni.getDataVersion() }.getOrDefault("").orEmpty()
            started = true
            return true
        }
    }
}

/** Why Mozc didn't start, in the words Diagnostics shows. */
internal enum class MozcFailure(val words: String) {
    Library("loading libmozc.so threw"),
    Initialize("MozcJni.initialize() returned false"),
    DataFile("mozc.data is missing from the build or couldn't be copied"),
    PostLoad("MozcJni.onPostLoad() returned false"),
    EvalThrew("Mozc's evalCommand threw or returned nothing"),
    NoOutput("Mozc's reply had no Output"),
    NoSession("Mozc created no session"),
    Refused("Mozc refused the command"),
}
