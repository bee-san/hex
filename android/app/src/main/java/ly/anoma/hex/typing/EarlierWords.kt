package ly.anoma.hex.typing

import java.util.Locale

/** Labs › Keyboard › Fix earlier words (#3019): what the strip offers for a word already finished, once the cursor goes
 * back into it. First what you typed, if autocorrect changed it; then the word of its own group the words around it
 * favour ("its" or "it's"); then real words one slip away that fit the words on both sides better, so "by" in
 * "I want to by a car" offers "buy". You went back into the word because something is wrong with it, so the nearest
 * words are offered even where the words around them barely tell them apart, likeliest first. */
internal object EarlierWords {
    /** At most [MAX] spellings to offer for [word], cased as it is; [typed] is what autocorrect replaced, if it did. */
    fun options(model: TypingModel, word: String, previous: String?, next: String?, startsSentence: Boolean,
                typed: String? = null, blocked: (String) -> Boolean = { false }): List<String> {
        val out = LinkedHashSet<String>()
        val lower = word.lowercase(Locale.ROOT)
        fun add(option: String) {
            if (out.size < MAX && !option.equals(word, ignoreCase = true) && !blocked(option.lowercase(Locale.ROOT)))
                out.add(cased(word, option))
        }
        typed?.let { out.add(it) }
        val prev = previous?.lowercase(Locale.ROOT)
        val after = next?.lowercase(Locale.ROOT)
        ContextWords.choice(model, word, prev, after, startsSentence)?.let(::add)
        val own = cost(model, lower, prev, after)
        // Real words one slip away, likeliest with the words around them first, and none far less likely than the word.
        val near = slips(model, lower).mapNotNull { (spelling, slip) ->
            val c = cost(model, spelling, prev, after) + slip
            if (c < own + WITHIN) spelling to c else null
        }.sortedBy { it.second }
        for ((spelling, _) in near) add(spelling)
        return out.toList()
    }

    private const val MAX = 3
    // Nats a slip's spelling may be less likely than the word and still be offered.
    private const val WITHIN = 4.0
    private const val UNKNOWN = 15.0

    private fun cost(model: TypingModel, word: String, previous: String?, next: String?): Double {
        var c = model.cost(word, previous) ?: UNKNOWN
        if (next != null) c += model.cost(next, word) ?: UNKNOWN
        return c
    }

    /** Real words one edit from [word] (a letter left out, added, swapped with its neighbour, or typed for another),
     * each with what the slip costs: a neighbouring key's letter is the commonest slip, any other letter a rarer one. */
    private fun slips(model: TypingModel, word: String): List<Pair<String, Double>> {
        if (word.length !in 2..MAX_LENGTH) return emptyList()
        val letters = (1..model.alphabet).map { model.character(it) }.filter { it.isLetter() || it == '\'' }
        val out = HashMap<String, Double>()
        fun offer(spelling: String, slip: Double) {
            if (spelling.isEmpty() || spelling == word || model.index(spelling) < 0) return
            out[spelling] = minOf(out[spelling] ?: Double.MAX_VALUE, slip)
        }
        for (i in word.indices) {
            offer(word.removeRange(i, i + 1), LEFT_OUT)
            if (i + 1 < word.length) offer(word.substring(0, i) + word[i + 1] + word[i] + word.substring(i + 2), SWAPPED)
            for (c in letters) if (c != word[i])
                offer(word.substring(0, i) + c + word.substring(i + 1), if (neighbours(word[i], c)) NEIGHBOUR else OTHER_KEY)
        }
        for (i in 0..word.length) for (c in letters) offer(word.substring(0, i) + c + word.substring(i), ADDED)
        return out.toList()
    }
    private const val MAX_LENGTH = 16
    private const val NEIGHBOUR = 0.5
    private const val SWAPPED = 1.0
    private const val LEFT_OUT = 1.5
    private const val ADDED = 1.0
    private const val OTHER_KEY = 3.0

    private val rows = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
    /** Whether two letters' keys touch on a QWERTY layout. */
    private fun neighbours(a: Char, b: Char): Boolean {
        fun at(c: Char) = rows.withIndex().firstNotNullOfOrNull { (r, row) -> row.indexOf(c).takeIf { it >= 0 }?.let { r to it } }
        val (ra, ca) = at(a) ?: return false
        val (rb, cb) = at(b) ?: return false
        return kotlin.math.abs(ra - rb) <= 1 && kotlin.math.abs(ca - cb) <= 1
    }

    /** [option] in [word]'s case: a capital first letter or all capitals carry over. */
    private fun cased(word: String, option: String): String = when {
        word.length > 1 && word.all { !it.isLetter() || it.isUpperCase() } -> option.uppercase(Locale.ROOT)
        word.first().isUpperCase() -> option.replaceFirstChar { it.uppercase(Locale.ROOT) }
        else -> option
    }
}
