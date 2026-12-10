package ly.anoma.hex.speech

/** Faster English dictation (Labs), and Japanese dictation: Cohere Transcribe 2.0 Nano through transcribe.cpp, in
 * libhexenglish.so, which is loaded the first time this is used. */
internal object Parakeet {
    init { System.loadLibrary("hexenglish") }
    /** A session, or 0 when it failed ([outOfMemory] says whether memory was why). */
    external fun load(file: String, threads: Int): Long
    external fun outOfMemory(): Boolean
    external fun free(handle: Long)
    /** UTF-8: the text, then one "start\tend\tword" line per word (ms), or null when it failed or [abort] stopped it.
     * [vocabulary] is the person's own words, in order; [language] the one spoken ("en" or "ja"). */
    external fun decode(handle: Long, pcm: ShortArray, count: Int, vocabulary: Array<String>?, language: String, job: Long): ByteArray?
    external fun abort(job: Long)
}
