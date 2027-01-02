package ly.anoma.hex.keyboard.japanese

import ly.anoma.hex.typing.Suggestion

/** Mozc's zero-query suggestions (予測変換): the words it offers for the text already in the field while nothing is
 * being composed (Labs › Keyboard › Japanese predictions). Mozc answers SessionCommand.REQUEST_NWP with the text
 * before the cursor in Input.context (google/mozc src/session/session.cc:390; src/prediction/zero_query_decoder.cc
 * reads Context.preceding_text), and the keyboard asks again after every commit with the text that commit added.
 * [enabled] is the lab, which the keyboard sets only on the 日本語 layout's letters in a plain text field; off,
 * nothing is asked of Mozc and nothing is kept. These never go through the typing models: 日本語 has none
 * (Spoken.Japanese.hasModel is false), so a slot with an id is always Mozc's. */
internal class JapanesePredictions {
    /** Whether Mozc's predictions may be asked for and shown; turning it off forgets what was kept. */
    var enabled: Boolean = false
        set(value) {
            if (value == field) return
            field = value
            if (!value) clear()
        }

    /** Mozc's predictions, best first, each with the id [JapaneseInput.pickPrediction] sends back. */
    var candidates: List<JapaneseEngine.Candidate> = emptyList()
        private set

    /** The strip's slots: the first [Suggestion.SLOTS] predictions, as the composition's candidates are. */
    val slots: List<JapaneseEngine.Candidate> get() = candidates.take(Suggestion.SLOTS)

    /** Keeps [list] to show in the strip while predictions are on. */
    fun replace(list: List<JapaneseEngine.Candidate>) {
        candidates = if (enabled) list else emptyList()
    }

    /** The prediction with Mozc's [id], or without one the first with [text]; null when there is none. */
    fun find(id: Int?, text: String): JapaneseEngine.Candidate? =
        if (id != null) candidates.firstOrNull { it.id == id } else candidates.firstOrNull { it.text == text }

    fun clear() { candidates = emptyList() }
}
