package ly.anoma.hex.keyboard

import java.util.Locale

/** The word the cursor is in or right after: its letters before the cursor ([head]) and after it ([tail]), the text
 * before the word ([before]) and after it ([after]). Labs › Keyboard › Shift changes a word's case and Fix earlier
 * words act on it. */
internal class CaretWord(val before: String, val head: String, val tail: String, val after: String) {
    val word get() = head + tail

    companion object {
        private fun part(c: Char) = c.isLetter() || c == '\'' || c == '’'

        /** The word around the cursor, from the text before and after it; null where there is none, or where the
         * letters are part of a handle, a path, an address or a number rather than a word. */
        fun at(before: String, after: String): CaretWord? {
            val head = before.takeLastWhile(::part)
            val tail = after.takeWhile(::part)
            val word = head + tail
            if (word.none(Char::isLetter) || word.length > 40) return null
            val rest = before.dropLast(head.length)
            val edge = rest.lastOrNull()
            val next = after.getOrNull(tail.length)
            if (edge != null && (edge.isDigit() || edge in "@#/_\\:.-")) return null
            if (next != null && (next.isDigit() || next in "@/_\\-") ) return null
            return CaretWord(rest, head, tail, after.drop(tail.length))
        }
    }
}

/** Shift tapped at a word (Labs › Keyboard › Shift changes a word's case): lowercase becomes Title, Title becomes
 * ALL CAPS, ALL CAPS becomes lowercase, and a word cased any other way ("iPhone") becomes Title, as on SwiftKey. */
internal object WordCase {
    fun next(word: String, locale: Locale = Locale.ROOT): String {
        val letters = word.filter(Char::isLetter)
        if (letters.isEmpty()) return word
        val allUpper = letters.none(Char::isLowerCase)
        val allLower = letters.none(Char::isUpperCase)
        val title = letters.first().isUpperCase() && letters.drop(1).none(Char::isUpperCase)
        return when {
            allUpper -> word.lowercase(locale)
            allLower -> titled(word, locale)
            title -> word.uppercase(locale)
            else -> titled(word.lowercase(locale), locale)
        }
    }

    private fun titled(word: String, locale: Locale): String {
        val i = word.indexOfFirst(Char::isLetter)
        return if (i < 0) word else word.substring(0, i) + word.substring(i, i + 1).uppercase(locale) + word.substring(i + 1)
    }
}
