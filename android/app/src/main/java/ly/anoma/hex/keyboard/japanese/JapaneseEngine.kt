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

    /** A typed character: a romaji letter, a kana in かな mode, a digit or a mark. */
    fun type(c: Char): Shown?
    /** Mozc's zero-query suggestions for the text before the cursor ([precedingText]) with nothing being composed:
     * SessionCommand.REQUEST_NWP with Context.preceding_text (google/mozc src/session/session.cc:390 and
     * src/prediction/zero_query_decoder.cc:107). Null when Mozc gave no answer. */
    fun predict(precedingText: String): Shown?
    /** Switches the transliteration table Mozc maps typed keys through (Request.SpecialRomanjiTable): the session's
     * SET_REQUEST again, which SessionHandler::SetRequest applies to the open session (Session::SetTable). */
    fun useTable(romanjiTable: Int)
    fun space(): Shown?
    fun enter(): Shown?
    fun backspace(): Shown?
    /** Types the composition as it stands. */
    fun submit(): Shown?
    /** Types candidate [id] (from [Shown.candidates]). */
    fun pick(id: Int): Shown?
    /** Converts the composition or candidate the way Mozc's F6 to F10 keys do ([JapaneseConvert]). */
    fun convert(action: JapaneseConvert): Shown?
    /** Undoes a commit: puts back the composition as it was before the conversion ended it (the hiragana reading)
     * and says in [Shown.deleted] how much committed text to delete first. */
    fun undo(): Shown?
    /** Drops the composition without typing it. */
    fun revert()
    /** Forgets the text before the cursor, after the cursor moved or the field changed. */
    fun resetContext()
}

/** The conversion the 日本語 key's hold asks for, as the special key Mozc's mobile keymap maps (google/mozc
 * src/protocol/commands.proto KeyEvent.SpecialKey F6..F10, 24..28; src/data/keymap/mobile.tsv Composition and
 * Conversion rows: F6 ConvertToHiragana, F7 ConvertToFullKatakana, F8 ConvertToHalfWidth, F9
 * ConvertToFullAlphanumeric, F10 ConvertToHalfAlphanumeric). [label] is the one-character key the hold shows. */
internal enum class JapaneseConvert(val specialKey: Int, val label: String) {
    Hiragana(24, "あ"),
    Katakana(25, "ア"),
    HalfWidthKatakana(26, "ｱ"),
    FullWidthLatin(27, "Ａ"),
    HalfWidthLatin(28, "A"),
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
