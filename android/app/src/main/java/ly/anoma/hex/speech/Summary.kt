package ly.anoma.hex.speech

import android.content.Context
import com.google.mlkit.genai.common.DownloadCallback
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.summarization.Summarization
import com.google.mlkit.genai.summarization.SummarizationRequest
import com.google.mlkit.genai.summarization.Summarizer
import com.google.mlkit.genai.summarization.SummarizerOptions
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/** "Compact this": a dictation that ends with those words is summarised before it's typed, on the phone. Gemini Nano
 * (ML Kit through Android's AICore) writes it on the phones that have it; Gemma 4 E2B through llama.cpp in
 * libhexsummary.so writes it once downloaded, when it's chosen in Labs or Gemini Nano can't. With neither, the
 * dictation is typed as said, less the command. */
internal object Summary {
    /** The command, said at the end: "compact this", with any punctuation the speech model put around it. */
    private val command = Regex("""[\s,.;:!?-]*\bcompact\s+this\b[\s.,!?]*$""", RegexOption.IGNORE_CASE)

    /** [text] without the command when it ends with it, else null. */
    fun asked(text: String): String? = command.find(text)?.let { text.substring(0, it.range.first) }

    external fun load(file: String, threads: Int): Long
    external fun free(handle: Long)
    external fun abort(job: Long)
    external fun generate(handle: Long, prompt: ByteArray, most: Int, job: Long): ByteArray?

    private val library by lazy { runCatching { System.loadLibrary("hexsummary") }.isSuccess }
    private var handle = 0L
    private var used = false
    /** Gemini Nano's summary under way, and its dictation's job, so discarding the dictation stops it. */
    @Volatile private var nanoRunning: Pair<Long, Future<*>>? = null
    /** The last dictation discarded: its summary isn't started, or carried on to Gemma when Gemini Nano was stopped. */
    @Volatile private var discarded = Long.MIN_VALUE

    /** The summary of [text], or null when no model could write it or [job] was discarded. */
    @Synchronized fun summarise(app: Context, text: String, job: Long): String? {
        if (text.isBlank() || discarded == job) return null
        if (!SpeechPreferences(app).summariseWithGemma || ModelStore.summary.verified(app) == null)
            nano(app, text, job)?.let { return it }
        if (discarded == job) return null
        return gemma(app, text, job)
    }

    /** Whether [text] is Japanese, which Gemini Nano is told: it summarises English, Japanese and Korean. */
    private fun japanese(text: String) = text.any { it in '぀'..'ヿ' || it in '一'..'鿿' }

    private fun nanoOptions(app: Context, japanese: Boolean) = SummarizerOptions.builder(app)
        .setInputType(SummarizerOptions.InputType.ARTICLE)
        .setOutputType(SummarizerOptions.OutputType.THREE_BULLETS)
        .setLanguage(if (japanese) SummarizerOptions.Language.JAPANESE else SummarizerOptions.Language.ENGLISH)
        .setLongInputAutoTruncationEnabled(true)
        .build()

    /** Gemini Nano's summary, or null when this phone doesn't have it ready, the text is too short for it (under
     * about 400 characters), AICore refuses (as it may for a keyboard) or [job] was discarded. */
    private fun nano(app: Context, text: String, job: Long): String? {
        val summarizer = runCatching { Summarization.getClient(nanoOptions(app, japanese(text))) }.getOrNull() ?: return null
        return try {
            if (summarizer.checkFeatureStatus().get(5, TimeUnit.SECONDS) != FeatureStatus.AVAILABLE) return null
            val future = summarizer.runInference(SummarizationRequest.builder(text.trim()).build())
            nanoRunning = job to future
            future.get(60, TimeUnit.SECONDS).summary.trim().takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        } finally {
            nanoRunning = null
            summarizer.close()
        }
    }

    /** Gemma 4 E2B's summary, or null when it isn't downloaded, failed or [job] was discarded. */
    private fun gemma(app: Context, text: String, job: Long): String? {
        val file = ModelStore.summary.verified(app) ?: return null
        if (!library) return null
        if (handle == 0L) handle = load(file.absolutePath, 6)
        if (handle == 0L) return null
        used = true
        if (discarded == job) return null
        // Gemma 4's own turn format, with no system turn: <|think|> there would have it think out loud first.
        val prompt = "<|turn>user\nSummarise what I said below in a few short sentences, in my own voice, first person, " +
            "in the language I said it in. Keep every decision, name, date and number. Write only the summary.\n\n" +
            "${text.trim()}<turn|>\n<|turn>model\n"
        val answer = generate(handle, prompt.toByteArray(), 400, job)?.decodeToString()?.trim()
        return answer?.takeIf { it.isNotBlank() }
    }

    /** Gemini Nano on this phone: [FeatureStatus.AVAILABLE], DOWNLOADABLE, DOWNLOADING or UNAVAILABLE (also when
     * AICore can't be asked). Blocks: call it off the main thread. */
    fun nanoStatus(app: Context): Int = runCatching {
        Summarization.getClient(nanoOptions(app, false)).use { s -> s.checkFeatureStatus().get(10, TimeUnit.SECONDS) }
    }.getOrDefault(FeatureStatus.UNAVAILABLE)

    /** Asks AICore to download Gemini Nano's summariser, and whether it's ready after. Blocks: call it off the main
     * thread. */
    fun downloadNano(app: Context): Boolean = runCatching {
        Summarization.getClient(nanoOptions(app, false)).use { s ->
            s.downloadFeature(object : DownloadCallback {
                override fun onDownloadStarted(bytesToDownload: Long) {}
                override fun onDownloadProgress(totalBytesDownloaded: Long) {}
                override fun onDownloadCompleted() {}
                override fun onDownloadFailed(e: GenAiException) {}
            }).get(30, TimeUnit.MINUTES)
            true
        }
    }.getOrDefault(false)

    /** Stops the summary of [job], when the person discards the dictation. */
    fun discard(job: Long) {
        discarded = job
        nanoRunning?.takeIf { it.first == job }?.second?.cancel(true)
        if (used) abort(job)
    }

    /** Frees the model, when Android asks for memory. */
    @Synchronized fun release() { if (handle != 0L) free(handle); handle = 0L }

    private inline fun <R> Summarizer.use(block: (Summarizer) -> R): R =
        try { block(this) } finally { close() }
}
