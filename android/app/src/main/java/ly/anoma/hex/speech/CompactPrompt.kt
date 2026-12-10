package ly.anoma.hex.speech

/** What Gemma is asked for "compact this": the dictation as the shorter message you'd send, with the messages you've
 * typed ([WritingSamples]) in its system turn for your tone and words. Your mechanical habits (small letters, no full
 * stop at the end) are applied to its answer by [styled] instead of asked for: Gemma 4 E2B, shown them, wrote whole
 * dictations as one run-on line and stopped shortening them. */
internal object CompactPrompt {
    /** How many of your messages Gemma is shown, newest, and how much of them at most. */
    private const val SHOWN = 12
    private const val SHOWN_CHARS = 1_500
    /** Fewer messages than this say too little about your habits to apply them. */
    private const val HABIT_SAMPLES = 3

    private val contractions = setOf("dont", "cant", "wont", "im", "ive", "thats", "isnt", "doesnt", "didnt", "youre",
        "theyre", "wasnt", "shouldnt", "couldnt", "wouldnt", "whats", "lets", "ill", "id")

    /** How you write, as far as code can follow it. */
    data class Habits(val smallStarts: Boolean = false, val smallI: Boolean = false, val noFinalStop: Boolean = false,
                      val noApostrophes: Boolean = false)

    fun japanese(text: String) = text.any { it in '぀'..'ヿ' || it in '一'..'鿿' }

    /** Gemma 4's turn format; no thinking turn, so it answers straight away. */
    fun prompt(text: String, samples: List<String>): String {
        val japanese = japanese(text)
        val shown = shown(samples, japanese)
        val system = if (shown.isEmpty()) "" else
            "<|turn>system\nYou write short messages for me, in my voice. This is how I write, from messages I've typed; " +
                "use the same tone and kinds of words:\n<my_messages>\n${shown.joinToString("\n")}\n</my_messages><turn|>\n"
        // The language is named: told "the language I said it in", Gemma wrote an English dictation in Indonesian.
        val language = if (japanese) "Japanese" else "English"
        return system + "<|turn>user\n" +
            "Compact what I said below into the short message I'd send, in $language: a few short sentences, as me, " +
            "first person. Keep every point I made: each name, date, time, number, decision, question, request and " +
            "suggestion. Write times, dates and numbers exactly as I said them. Leave out filler, repeats and anything " +
            "I corrected, and add nothing I didn't say. Write only the message.\n\n" +
            "${text.trim()}<turn|>\n<|turn>model\n"
    }

    /** The newest of [samples] in the dictation's script when there are enough of them, else the newest of all. */
    private fun shown(samples: List<String>, japanese: Boolean): List<String> {
        val same = samples.filter { japanese(it) == japanese }
        val pool = if (same.size >= HABIT_SAMPLES) same else samples
        val out = ArrayDeque<String>()
        var chars = 0
        for (sample in pool.asReversed()) {
            val line = sample.replace('\n', ' ')
            if (out.size == SHOWN || chars + line.length > SHOWN_CHARS) break
            out.addFirst(line); chars += line.length
        }
        return out
    }

    /** The habits most of your English [samples] share. */
    fun habits(samples: List<String>): Habits {
        val english = samples.filter { !japanese(it) }.map { it.trim() }.filter { it.isNotEmpty() }
        if (english.size < HABIT_SAMPLES) return Habits()
        val starts = english.mapNotNull { s -> s.firstOrNull { it.isLetter() } }
        val words = english.flatMap { it.split(Regex("\\s+")) }.map { it.trim { c -> !c.isLetter() && c != '\'' && c != '’' } }
        val smallI = words.count { it == "i" }; val bigI = words.count { it == "I" }
        val bare = words.count { it.lowercase() in contractions }
        val apostrophes = words.count { it.contains('\'') || it.contains('’') }
        return Habits(
            smallStarts = starts.count { it.isLowerCase() } * 5 >= starts.size * 3,
            smallI = smallI > bigI,
            noFinalStop = english.count { it.last() != '.' && it.last() != '!' } * 5 >= english.size * 3,
            noApostrophes = bare > apostrophes,
        )
    }

    private val sentenceStart = Regex("""(^|[.!?]\s+)(\p{Lu})(\p{Ll}*)\b""")
    private val bigI = Regex("""\bI(?=\b|['’])""")
    private val apostrophe = Regex("""\b(\p{L}+)['’](t|m|ve|re|s|ll|d)\b""")

    /** Gemma's [text] with your [habits]: a sentence's first word in small letters (not "PR" or "iPhone"), "i", no full
     * stop at the end, and "dont" for "don't". Japanese is left as written. */
    fun styled(text: String, habits: Habits): String {
        if (japanese(text)) return text
        var out = text.trim()
        if (habits.smallI) out = bigI.replace(out, "i")
        if (habits.smallStarts) out = sentenceStart.replace(out) { m ->
            m.groupValues[1] + m.groupValues[2].lowercase() + m.groupValues[3]
        }
        if (habits.noApostrophes) out = apostrophe.replace(out) { m ->
            val word = m.groupValues[1] + m.groupValues[2]
            if (word.lowercase() in contractions) word else m.value
        }
        if (habits.noFinalStop && out.endsWith('.') && !out.endsWith("..")) out = out.dropLast(1)
        return out
    }
}
