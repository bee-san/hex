package ly.anoma.hex.keyboard.japanese

import android.content.Context
import ly.anoma.hex.keyboard.KeyboardTextTarget

/** Japanese typing on the 日本語 layout: romaji typed on the letter keys becomes hiragana, shown underlined while it is
 * being written, with Mozc's words for it in the strip. Space converts (again to step through the choices), a word in the
 * strip types that word, Enter types the text as it stands, and Delete takes back what was typed into it. Marks and
 * digits that Mozc doesn't take type the composition first. */
internal class JapaneseInput(context: Context) {
    private val app = context.applicationContext
    private var mozc: Mozc? = null
    private var tried = false
    private var candidates: List<Mozc.Candidate> = emptyList()

    /** Whether there is text being written. */
    var composing = false
        private set

    /** The strip's words for the text being written, best first. */
    val words: List<String> get() = candidates.map { it.text }

    private fun session(): Mozc? {
        if (!tried) { tried = true; mozc = Mozc.open(app) }
        return mozc
    }

    /** Sends a typed key to Mozc; false when it isn't one Mozc takes (the composition was typed first). */
    fun type(text: String, target: KeyboardTextTarget): Boolean {
        val c = text.singleOrNull()
        if (c == null || !(c in 'a'..'z' || c in 'A'..'Z' || c in "-,.!?~")) { finish(target); return false }
        val m = session() ?: return false
        return show(m.type(c.lowercaseChar()), target)
    }

    fun space(target: KeyboardTextTarget) = composing && show(mozc?.space(), target)
    fun enter(target: KeyboardTextTarget) = composing && show(mozc?.submit(), target)
    fun delete(target: KeyboardTextTarget) = composing && show(mozc?.backspace(), target)

    /** Types the strip's [text]; false when it isn't one of Mozc's words. */
    fun pick(text: String, target: KeyboardTextTarget): Boolean {
        val candidate = candidates.firstOrNull { it.text == text } ?: return false
        return show(mozc?.pick(candidate.id), target)
    }

    /** Types the composition as it stands (another key, the field closing). */
    fun finish(target: KeyboardTextTarget) {
        if (composing) show(mozc?.submit(), target)
    }

    /** The field let go of the composition (a tap elsewhere in the text, another field): it stays as shown, and Mozc
     * starts afresh. */
    fun lost() {
        if (!composing && candidates.isEmpty()) return
        mozc?.revert(); mozc?.resetContext()
        composing = false; candidates = emptyList()
    }

    private fun show(shown: Mozc.Shown?, target: KeyboardTextTarget): Boolean {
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
        composing = shown.composing.isNotEmpty()
        candidates = if (composing) shown.candidates else emptyList()
        return true
    }
}
