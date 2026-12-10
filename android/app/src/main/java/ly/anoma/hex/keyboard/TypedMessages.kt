package ly.anoma.hex.keyboard

import android.os.Handler

/** Dictation › Learn how I write: follows the message you're typing and hands it to [keep] once it goes: Enter sends
 * it (the field's action), the app empties the field after its own send button, or you leave the field. Only a field
 * it was told it may learn from is read, only once you've typed there, and a message dictation went into (as "compact
 * this" writes) or one you deleted yourself isn't kept. The text is read in a pause in typing, not on every key. */
internal class TypedMessages(
    private val target: KeyboardTextTarget,
    private val keep: (String) -> Unit,
    private val clock: () -> Long,
    private val main: Handler?,
) {
    private companion object {
        /** The pause in typing after which the field's text is read. */
        const val QUIET_MS = 600L
        /** A field emptied this soon after Delete was emptied by you, not sent. */
        const val DELETED_MS = 1_500L
        /** How much of the field around the cursor is read. */
        const val READ = 2_000
    }

    private var watching = false
    private var draft = ""
    private var typed = false
    private var dictated = false
    private var deletedAt = Long.MIN_VALUE / 2
    private val read = Runnable { snapshot() }

    /** A new field, whose text may be kept when [learns]. Call [left] first, for the last one. */
    fun field(learns: Boolean) {
        watching = learns
        reset()
    }

    /** You typed in the field. */
    fun typed() { if (watching) typed = true }

    /** Delete was pressed: a field that empties now was emptied by you. */
    fun deleted() { deletedAt = clock() }

    /** Dictation or a paste went into the message: it isn't kept. */
    fun dictated() { if (watching) dictated = true }

    /** The field's text changed or its cursor moved, to [selStart]..[selEnd]. */
    fun changed(selStart: Int, selEnd: Int) {
        if (!watching) return
        if (selStart == 0 && selEnd == 0 && draft.isNotEmpty()) {
            val now = text() ?: return
            if (now.isBlank()) {
                if (clock() - deletedAt > DELETED_MS) out()
                reset()
                return
            }
        }
        if (main == null) snapshot() else { main.removeCallbacks(read); main.postDelayed(read, QUIET_MS) }
    }

    /** Enter is about to run the field's action: the message as it stands now is the one sent. */
    fun sending() { if (watching) snapshot() }

    /** Enter ran the field's action: the message went. */
    fun sent() { if (watching) { out(); reset() } }

    /** The field went away: what was typed there, as last read, is kept. Its text isn't read again here: by now the
     * connection may be the next field's. */
    fun left() {
        main?.removeCallbacks(read)
        if (watching) out()
        watching = false
        reset()
    }

    private fun text(): String? {
        val before = target.before(READ) ?: return null
        return before + target.after(READ).orEmpty()
    }

    private fun snapshot() { if (watching) text()?.let { draft = it } }

    private fun out() { if (typed && !dictated && draft.isNotBlank()) keep(draft.trim()) }

    private fun reset() { draft = ""; typed = false; dictated = false }
}
