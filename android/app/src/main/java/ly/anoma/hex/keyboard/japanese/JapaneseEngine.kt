package ly.anoma.hex.keyboard.japanese

/** The calls Japanese typing makes on its engine (Google's Mozc on the phone, a fake in tests). Each returns what the
 * keyboard should now show, or null when the engine gave no answer. */
internal interface JapaneseEngine {
    /** What Mozc answered: text to type now ([committed]), the composition to show underlined ([composing], its cursor
     * at [cursor]), and the candidates, best first, each with the id [pick] takes, what Mozc says about it
     * ([Candidate.description], [Candidate.shortcut], from CandidateWord.annotation) and the list's
     * [category] and [focused] candidate (Mozc's CandidateList.category and focused_index; 0 when Mozc named none).
     * [deleted] is how many characters of text already in the field go before the composition (Mozc's
     * Output.deletion_range, used by [undo]). */
    data class Shown(val committed: String?, val composing: String, val cursor: Int, val candidates: List<Candidate>,
                     val consumed: Boolean, val deleted: Int = 0, val focused: Int = 0,
                     val category: CandidateCategory = CandidateCategory.Conversion)
    data class Candidate(val id: Int, val text: String, val description: String? = null, val shortcut: String? = null)

    /** A typed character: a romaji letter or a mark. */
    fun type(c: Char): Shown?
    fun space(): Shown?
    fun enter(): Shown?
    fun backspace(): Shown?
    /** Types the composition as it stands. */
    fun submit(): Shown?
    /** Types candidate [id] (from [Shown.candidates]). */
    fun pick(id: Int): Shown?
    /** Undoes a commit: puts back the composition as it was before the conversion ended it (the hiragana reading)
     * and says in [Shown.deleted] how much committed text to delete first. */
    fun undo(): Shown?
    /** Drops the composition without typing it. */
    fun revert()
    /** Forgets the text before the cursor, after the cursor moved or the field changed. */
    fun resetContext()
}

/** Why Japanese typing can't run properly; null when Mozc runs with its dictionary. */
internal sealed interface JapaneseProblem {
    /** Mozc can't start; [reason] is the recorded cause, as Diagnostics words it. */
    data class Unavailable(val reason: String) : JapaneseProblem
    /** Mozc runs without its dictionary (its minimal engine): kana only, no words in the strip. */
    data object Dictionary : JapaneseProblem
}

/** Where Japanese typing gets its engine: Mozc on the phone, a fake in tests. */
internal interface JapaneseComposer {
    /** Starts the engine in the background, once, when the 日本語 layout comes up. */
    fun warm()
    /** Opens a session; null when the engine can't start, and [problem] says why. */
    fun open(): JapaneseEngine?
    /** Why Japanese typing can't run properly, or null when all is well. */
    val problem: JapaneseProblem?
}
