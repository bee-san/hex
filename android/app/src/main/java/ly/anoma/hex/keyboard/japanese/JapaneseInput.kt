package ly.anoma.hex.keyboard.japanese

import android.content.Context
import android.os.SystemClock
import ly.anoma.hex.keyboard.KeyboardTextTarget
import ly.anoma.hex.typing.Suggestion

/** Japanese typing on the 日本語 layout: romaji typed on the letter keys becomes hiragana, shown underlined while it is
 * being written, with Mozc's first candidates in the strip. Space and the 変換 key convert (again to step through the
 * choices), the strip's ▾ opens the candidate window over the keys (Mozc's whole list, up to [CandidateWindow.LIMIT],
 * in pages), a word in the strip or the window types it by its Mozc id, Enter types the text as it stands, and Delete
 * takes back what was typed into it. Delete right after a conversion commits puts the hiragana composition back. A
 * hold on 変換 cancels the composition. Digits and the marks Mozc takes join the composition (123 offers １２３ and
 * 百二十三); [convert] runs Mozc's F6 to F10 conversions; marks and digits Mozc doesn't take type the composition
 * first. [mode] switches the letter keys between romaji and the JIS kana at their positions ([JapaneseInputMode]); the
 * 日本語 12キー flick board ([flick]) sends its keys' codes through Mozc's FLICK_TO_HIRAGANA table instead.
 * With Labs › Keyboard › Japanese predictions on, [predict] asks Mozc for its zero-query suggestions for the text
 * before the cursor (SessionCommand.REQUEST_NWP), which [pickPrediction] types by id with no space after. */
internal class JapaneseInput(
    private val composer: JapaneseComposer,
    private val clock: () -> Long = { SystemClock.uptimeMillis() },
) {
    /** Japanese typing on the phone: Google's Mozc. */
    constructor(context: Context) : this(MozcComposer(context))

    private var engine: JapaneseEngine? = null
    private var tried = false
    /** The 日本語 layout's input mode: ローマ字 until the bottom row's mode key switches it. Mozc is asked for the
     * mode's transliteration table at the next session or, on an open one, straight away (SET_REQUEST). */
    var mode: JapaneseInputMode = JapaneseInputMode.Romaji
        set(value) {
            if (value == field) return
            field = value
            engine?.useTable(table)
        }
    /** Whether the 日本語 12キー flick board is typing (Labs › Keyboard › Japanese 12-key layout): its keys send Mozc
     * the key codes of its FLICK_TO_HIRAGANA table ([JapaneseTwelveKey.CODES]) as typed keys, so the ローマ字/かな
     * mode's alphabets aren't applied and Mozc is asked for [JapaneseTwelveKey.TABLE]. On an open session the table
     * switches straight away (SET_REQUEST), as the mode key's does. */
    var flick: Boolean = false
        set(value) {
            if (value == field) return
            field = value
            engine?.useTable(table)
        }
    /** The transliteration table Mozc is asked for: the flick board's while it is up, else the input mode's. */
    private val table get() = if (flick) JapaneseTwelveKey.TABLE else mode.romanjiTable
    private var candidates: List<JapaneseEngine.Candidate> = emptyList()
    private var focused = 0
    private var category: CandidateCategory? = null
    private val undo = JapaneseUndo()
    /** Mozc's zero-query suggestions shown while nothing is being written (Labs › Keyboard › Japanese predictions). */
    val predictions = JapanesePredictions()

    /** Whether there is text being written. */
    var composing = false
        private set

    /** The strip's words for the text being written, best first. */
    val words: List<String> get() = candidates.map { it.text }

    /** The strip's candidates: the first [Suggestion.SLOTS] of Mozc's list, best first, each with the id [pick] takes. */
    val slots: List<JapaneseEngine.Candidate> get() = candidates.take(Suggestion.SLOTS)

    /** The strip's predictions while nothing is being written: the first [Suggestion.SLOTS] of Mozc's zero-query
     * suggestions, best first, each with the id [pickPrediction] takes. */
    val predictionSlots: List<JapaneseEngine.Candidate> get() = predictions.slots

    /** The candidate window while it is open, or null. */
    var window: CandidateWindow? = null
        private set

    /** Whether there is a list for the strip's ▾ to open the candidate window on. */
    val canOpenCandidates get() = composing && candidates.isNotEmpty()

    /** Why Japanese typing can't run properly, for the strip to show once; null once shown, or when all is well. */
    var notice: JapaneseProblem? = null
        private set
    private var announced = false

    // Edits this composer made whose selection reports haven't come back yet, and when the last was made: the field
    // reports each edit later, so a report of the composition gone can be the late one for a commit just before a new
    // composition started, not the composition being let go of.
    private var unreported = 0
    private var editedAt = 0L

    private fun session(): JapaneseEngine? {
        if (!tried) {
            tried = true
            val opened = composer.open()
            engine = opened
            // A session starts on Mozc's romaji table (Mozc.open); かな asks for its 50-key kana table at once, and
            // the 12-key board for its flick table.
            if (opened != null && table != JapaneseInputMode.Romaji.romanjiTable) opened.useTable(table)
        }
        // The first key says so when Mozc can't start, or runs without its dictionary: once, not on every key.
        if (!announced && (engine == null || composer.problem != null)) {
            announced = true
            notice = composer.problem ?: JapaneseProblem.Unavailable("Mozc didn't start")
        }
        return engine
    }

    /** The keyboard showed [notice]. */
    fun noticeShown() { notice = null }

    /** Starts Mozc in the background, when the 日本語 layout comes up, so the first key doesn't wait for its dictionary. */
    fun warm() { if (!tried && !warmed) { warmed = true; composer.warm() } }
    private var warmed = false

    /** Sends a typed key to Mozc; false when it isn't one Mozc takes (the composition was typed first). Romaji
     * letters and ASCII digits start or continue the composition (Mozc's number candidates turn 123 into １２３ or
     * 百二十三, and 3じ composes); the marks Mozc's QWERTY_MOBILE_TO_HIRAGANA table takes (google/mozc
     * src/data/preedit/qwerty_mobile-hiragana.tsv: ASCII , - .) and the raw marks ! ? ~ go to Mozc as typed. In かな
     * mode each letter goes as the kana at its JIS position ([JapaneseInputMode.key]) and Mozc's 50keys-hiragana
     * table composes it. While [flick] (the 12-key board), each code of [JapaneseTwelveKey] goes to Mozc as it is
     * and its FLICK_TO_HIRAGANA table reads it. Any other character is not Mozc's: the composition is typed as it
     * stands and the character follows. Where the composer isn't used (a password field, or Mozc can't start) every
     * key, digits included, types as tapped. */
    fun type(text: String, target: KeyboardTextTarget): Boolean {
        undo.clear()
        val c = text.singleOrNull()
        if (c == null || !accepts(c)) { finish(target); return false }
        val m = session() ?: return false
        return show(m.type(if (flick) c else mode.key(c)), target)
    }
    private fun accepts(c: Char) = if (flick) c in JapaneseTwelveKey.CODES else
        c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "-,.!?~" ||
        (mode == JapaneseInputMode.Kana && (c in '\u3041'..'\u3096' || c == 'ー' || c == '゛' || c == '゜'))

    /** A conversion of the composition by Mozc's F6 to F10 keys; false when nothing is being written. */
    fun convert(action: JapaneseConvert, target: KeyboardTextTarget): Boolean {
        if (!composing) { undo.clear(); return false }
        undo.clear()
        return committed(engine?.convert(action), target)
    }

    fun space(target: KeyboardTextTarget): Boolean {
        if (!composing) { undo.clear(); return false }
        undo.clear()
        return committed(engine?.space(), target, keepWindow = true)
    }

    /** The 変換 key: converts or steps to the next candidate like Space while something is being written; with nothing
     * composing it does nothing. */
    fun henkan(target: KeyboardTextTarget): Boolean {
        if (!composing) { undo.clear(); return false }
        val m = session() ?: return false
        undo.clear()
        return committed(m.space(), target, keepWindow = true)
    }

    /** The 変換 key held (or a second key): cancels the composition, as Mozc's REVERT does (it drops the composition
     * without typing it), and the field's underlined text goes with it. */
    fun cancel(target: KeyboardTextTarget): Boolean {
        if (!composing) return false
        undo.clear()
        engine?.revert()
        target.compose("")
        target.finishComposing()
        unreported++; editedAt = clock()
        composing = false; candidates = emptyList(); window = null; predictions.clear()
        return true
    }

    fun enter(target: KeyboardTextTarget): Boolean {
        if (!composing) { undo.clear(); return false }
        undo.clear()
        return committed(engine?.submit(), target)
    }

    /** Delete: right after a conversion committed, puts the composition back; then (or otherwise) takes back from Mozc. */
    fun delete(target: KeyboardTextTarget): Boolean {
        val undone = undo.take(target.selected(), target::before)
        if (undone != null) {
            val restored = engine?.undo()
            if (restored != null && restored.composing.isNotEmpty() && show(restored, target)) return true
        }
        return composing && show(engine?.backspace(), target)
    }

    /** Types Mozc's candidate [id] (the strip's or the candidate window's, from CandidateWord.id); a null [id] falls
     * back to the first candidate with [text], for callers that only know the word. False when there is neither. */
    fun pick(text: String, id: Int?, target: KeyboardTextTarget): Boolean {
        val chosen = id ?: candidates.firstOrNull { it.text == text }?.id ?: return false
        undo.clear()
        return committed(engine?.pick(chosen), target)
    }

    /** Types a zero-query prediction from the strip by Mozc's [id] (or, with a null [id], the first prediction with
     * [text]), with nothing being written and no space after it; false when there is no such prediction. Delete after
     * one is an ordinary Delete: it is not a conversion, so there is nothing to put back. */
    fun pickPrediction(text: String, id: Int?, target: KeyboardTextTarget): Boolean {
        if (composing) return false
        val chosen = predictions.find(id, text) ?: return false
        undo.clear()
        return committed(engine?.pick(chosen.id), target, rememberUndo = false)
    }

    /** Asks Mozc for its zero-query suggestions for the text before the cursor, [precedingText], when predictions
     * are on and nothing is being written; returns whether there are any to show. Off, or with no text before the
     * cursor (nothing for Mozc to predict from), no call is made. */
    fun predict(precedingText: String): Boolean {
        if (!predictions.enabled || composing) return false
        if (precedingText.isEmpty()) { predictions.clear(); return false }
        val m = session() ?: return false
        val shown = m.predict(precedingText)
        if (shown == null) { predictions.clear(); return false }
        predictions.replace(shown.candidates)
        return predictions.candidates.isNotEmpty()
    }

    /** Forgets the predictions: the strip is showing something else now. */
    fun clearPredictions() { predictions.clear() }

    /** Opens the candidate window on Mozc's list, up to [CandidateWindow.LIMIT] candidates; false when there is
     * nothing to show. */
    fun openCandidates(): Boolean {
        if (!canOpenCandidates) return false
        window = CandidateWindow.of(candidates, focused, category)
        return true
    }

    /** Turns the open window's page by [delta] (◀ ▶, a sideways swipe), stopping at the first and last page; returns
     * the window, or null when it isn't open. */
    fun pageCandidates(delta: Int): CandidateWindow? {
        val open = window ?: return null
        window = open.pagedBy(delta)
        return window
    }

    /** Closes the candidate window without touching the composition. */
    fun closeCandidates() { window = null }

    /** Shows a conversion's answer, remembering a commit so the next Delete can put the composition back. */
    private fun committed(shown: JapaneseEngine.Shown?, target: KeyboardTextTarget, keepWindow: Boolean = false,
                          rememberUndo: Boolean = true): Boolean {
        if (!show(shown, target, keepWindow)) return false
        if (rememberUndo && shown != null && shown.committed != null && shown.composing.isEmpty()) undo.remember(shown.committed)
        return true
    }

    /** Types the composition as it stands (another key, the field closing). */
    fun finish(target: KeyboardTextTarget) {
        undo.clear()
        if (composing) show(engine?.submit(), target)
    }

    /** Commits the composition as typed and forgets the text before the cursor: the field or keyboard is going. */
    fun leave(target: KeyboardTextTarget) {
        undo.clear()
        if (composing) {
            show(engine?.submit(), target)
            // A field that is going away may not take commitText: finishComposingText keeps the text as it is shown.
            target.finishComposing()
        }
        engine?.resetContext()
        composing = false; candidates = emptyList(); window = null; predictions.clear()
    }

    /** Another key or menu took over: the next Delete is an ordinary Delete. */
    fun clearUndo() { undo.clear() }

    /** The field let go of the composition (a tap elsewhere in the text, another field): it stays as shown, and Mozc
     * starts afresh. */
    fun lost() {
        undo.clear()
        unreported = 0
        if (!composing && candidates.isEmpty()) return
        engine?.revert(); engine?.resetContext()
        composing = false; candidates = emptyList(); window = null; predictions.clear()
    }

    /** Whether the field's selection report means the composition was let go of: the field's own composition is gone
     * ([start] -1), a selection ([selStart]..[selEnd] not a cursor), or the cursor moved off the composition's end
     * ([end]) - inside it or outside it. The composition then ends as it is written. A report that is the late one for
     * an edit of this composer's own never does. */
    fun letGo(start: Int, end: Int, selStart: Int, selEnd: Int): Boolean {
        if (unreported > 0 && clock() - editedAt < 1000) { unreported--; return false }
        unreported = 0
        return composing && (start < 0 || selStart != selEnd || selStart != end)
    }

    private fun show(shown: JapaneseEngine.Shown?, target: KeyboardTextTarget, keepWindow: Boolean = false): Boolean {
        shown ?: return false
        // New state from Mozc: predictions belonged to the text and composition from before it.
        predictions.clear()
        // One batch, so the field reports the finished state once: a commit then a new composition never reads as the
        // composition lost.
        target.beginBatch()
        try {
            if (shown.deleted > 0) target.deleteCodePointsBefore(shown.deleted)
            shown.committed?.let { target.commit(it) }
            if (shown.composing.isNotEmpty()) target.compose(shown.composing)
            else if (composing && shown.committed == null && shown.deleted == 0) target.compose("")
        } finally {
            target.endBatch()
        }
        if (shown.deleted > 0 || shown.committed != null || shown.composing.isNotEmpty() || composing) {
            unreported++; editedAt = clock()
        }
        composing = shown.composing.isNotEmpty()
        candidates = if (composing) shown.candidates else emptyList()
        focused = shown.focused
        category = shown.category
        // The window follows the focus while converting (Space, 変換); typing or a commit closes it.
        window = when {
            !composing -> null
            window == null -> null
            keepWindow -> CandidateWindow.follow(candidates, focused, category)
            else -> null
        }
        return true
    }
}
