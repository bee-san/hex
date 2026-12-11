package ly.anoma.hex.speech

/** Labs › Output › Texting shorthand: English Casual dictations are written the way people text, "by the way" as
 * "btw" and "LOL" as "lol". A fixed table of whole phrases, matched without regard to case or apostrophe style;
 * nothing is learned or saved. Only phrases that read the same in any sentence are here: "going to" ("going to the
 * shop") and "got to" ("got to the station") would break, so they stay spelled out. */
internal object Shorthand {
    /** What is said, and how it is texted. Longer phrases first, so "oh my god" wins over a shorter match. */
    val phrases = listOf(
        "as far as i know" to "afaik",
        "talk to you later" to "ttyl",
        "not going to lie" to "ngl",
        "not gonna lie" to "ngl",
        "shaking my head" to "smh",
        "be right back" to "brb",
        "in my opinion" to "imo",
        "laugh out loud" to "lol",
        "to be honest" to "tbh",
        "i don't know" to "idk",
        "oh my god" to "omg",
        "oh my gosh" to "omg",
        "in real life" to "irl",
        "let me know" to "lmk",
        "on my way" to "omw",
        "by the way" to "btw",
        "never mind" to "nvm",
        "right now" to "rn",
        "for real" to "fr",
        "want to" to "wanna",
        "kind of" to "kinda",
        "sort of" to "sorta",
    ).sortedByDescending { it.first.length }

    /** Abbreviations the speech model writes in capitals, texted in lowercase. */
    val lowered = listOf("lol", "lmao", "omg", "idk", "tbh", "btw", "ngl", "imo", "smh", "brb", "lmk", "ttyl", "omw", "nvm")

    private val apostrophes = "['’]"
    // Not inside a longer word, number or contraction: "kind of" in "unkind of" stays.
    private const val BEFORE = "(?<![\\p{L}\\p{N}'’])"
    private const val AFTER = "(?![\\p{L}\\p{N}'’])"

    private val rules: List<Pair<Regex, String>> =
        phrases.map { (said, texted) ->
            val pattern = said.split(' ').joinToString("\\s+") { word ->
                word.split('\'').joinToString(apostrophes) { Regex.escape(it) }
            }
            Regex("(?iu)$BEFORE$pattern$AFTER") to texted
        } + lowered.map { Regex("(?u)$BEFORE${it.uppercase()}$AFTER") to it }

    fun apply(text: String): String = rules.fold(text) { result, (rule, texted) -> rule.replace(result, texted) }
}
