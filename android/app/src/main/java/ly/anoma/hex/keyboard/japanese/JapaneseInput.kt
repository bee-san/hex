package ly.anoma.hex.keyboard.japanese

import android.content.Context
import android.os.SystemClock
import ly.anoma.hex.keyboard.KeyboardTextTarget

/** Japanese typing on the 日本語 layout: romaji typed on the letter keys becomes hiragana, shown underlined while it is
 * being written, with Mozc's words for it in the strip. Space converts (again to step through the choices), a word in the
 * strip types that word, Enter types the text as it stands, and Delete takes back what was typed into it. Marks and
 * digits that Mozc doesn't take type the composition first. */
internal class JapaneseInput(
    private val composer: JapaneseComposer,
    private val clock: () -> Long = { SystemClock.uptimeMillis() },
) {
    /** Japanese typing on the phone: Google's Mozc. */
    constructor(context: Context) : this(MozcComposer(context))

    private var engine: JapaneseEngine? = null
    private var tried = false
    private var candidates: List<JapaneseEngine.Candidate> = emptyList()

    /** Whether there is text being written. */
    var composing = false
        private set

    /** The strip's words for the text being written, best first. */
    val words: List<String> get() = candidates.map { it.text }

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
        if (!tried) { tried = true; engine = composer.open() }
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

    /** Sends a typed key to Mozc; false when it isn't one Mozc takes (the composition was typed first). */
    fun type(text: String, target: KeyboardTextTarget): Boolean {
        val c = text.singleOrNull()
        if (c == null || !(c in 'a'..'z' || c in 'A'..'Z' || c in "-,.!?~")) { finish(target); return false }
        val m = session() ?: return false
        return show(m.type(c.lowercaseChar()), target)
    }

    fun space(target: KeyboardTextTarget) = composing && show(engine?.space(), target)
    fun enter(target: KeyboardTextTarget) = composing && show(engine?.submit(), target)
    fun delete(target: KeyboardTextTarget) = composing && show(engine?.backspace(), target)

    /** Types the strip's [text]; false when it isn't one of Mozc's words. */
    fun pick(text: String, target: KeyboardTextTarget): Boolean {
        val candidate = candidates.firstOrNull { it.text == text } ?: return false
        return show(engine?.pick(candidate.id), target)
    }

    /** Types the composition as it stands (another key, the field closing). */
    fun finish(target: KeyboardTextTarget) {
        if (composing) show(engine?.submit(), target)
    }

    /** The field let go of the composition (a tap elsewhere in the text, another field): it stays as shown, and Mozc
     * starts afresh. */
    fun lost() {
        unreported = 0
        if (!composing && candidates.isEmpty()) return
        engine?.revert(); engine?.resetContext()
        composing = false; candidates = emptyList()
    }

    /** Whether the field's selection report means the composition was let go of: the field's own composition is gone
     * ([start] -1), or the cursor left it ([selStart]..[selEnd] not a cursor within [start]..[end]). A report that is
     * the late one for an edit of this composer's own never is. */
    fun letGo(start: Int, end: Int, selStart: Int, selEnd: Int): Boolean {
        if (unreported > 0 && clock() - editedAt < 1000) { unreported--; return false }
        unreported = 0
        return composing && (start < 0 || selStart != selEnd || selStart < start || selStart > end)
    }

    private fun show(shown: JapaneseEngine.Shown?, target: KeyboardTextTarget): Boolean {
        shown ?: return false
        // One batch, so the field reports the finished state once: a commit then a new composition never reads as the
        // composition lost.
        target.beginBatch()
        try {
            shown.committed?.let { target.commit(it) }
            if (shown.composing.isNotEmpty()) target.compose(shown.composing)
            else if (composing && shown.committed == null) target.compose("")
        } finally {
            target.endBatch()
        }
        if (shown.committed != null || shown.composing.isNotEmpty() || composing) {
            unreported++; editedAt = clock()
        }
        composing = shown.composing.isNotEmpty()
        candidates = if (composing) shown.candidates else emptyList()
        return true
    }
}
