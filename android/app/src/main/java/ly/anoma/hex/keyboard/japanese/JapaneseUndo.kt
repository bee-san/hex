package ly.anoma.hex.keyboard.japanese

/** The conversion just committed on 日本語: the next Delete puts the hiragana back, as Gboard does, unless another key
 * or a field edit came between. The text check is made against the field, so an edit nobody told us about still stops
 * the undo. */
internal class JapaneseUndo {
    private var committed: String? = null

    /** A conversion committed [text] into the field. */
    fun remember(text: String) { committed = text }

    /** Another key, menu or edit took over: Delete is an ordinary Delete again. */
    fun clear() { committed = null }

    /** The committed text a Delete should put back as composition, or null when it no longer can: nothing was committed,
     * text is selected, or the field no longer ends in that text. */
    fun take(selected: String?, before: (Int) -> String?): String? {
        val text = committed ?: return null
        committed = null
        if (!selected.isNullOrEmpty()) return null
        return text.takeIf { before(it.length) == it }
    }
}
