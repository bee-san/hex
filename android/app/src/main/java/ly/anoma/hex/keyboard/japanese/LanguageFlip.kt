package ly.anoma.hex.keyboard.japanese

import ly.anoma.hex.speech.DictationLanguage
import ly.anoma.hex.speech.Spoken

/** The dictation language a flick along the space bar switches to: English from the 日本語 and 日本語 12キー layouts, and
 * Japanese from every other layout, both for the keys and for dictation. */
internal fun flipped(layout: Spoken): DictationLanguage =
    if (layout == Spoken.Japanese || layout == Spoken.JapaneseTwelve) DictationLanguage.English
    else DictationLanguage.Japanese

/** The layout pin a space-bar flick leaves, with Labs › Keyboard › Japanese 12-key layout on.
 *
 * A flick away from a pinned layout drops the pin (the keys then follow dictation): English from 日本語 or 日本語 12キー,
 * 日本語 from English. Japanese dictation's own layout is 日本語's romaji board, so without keeping the pin the flick
 * back from English would leave the pinned 12キー board for 日本語. Here a pin to 日本語 12キー is kept for that flick
 * back and dropped after it, so a flick away and back returns to the board that was pinned, and a pin to any other
 * layout is still dropped by the flick away. */
internal class FlickedPin {
    private var twelveKey = false

    /** The pin to set after a flick from the [pinned] layout to [next]'s language, or null for none. */
    fun after(pinned: Spoken?, next: DictationLanguage): Spoken? {
        if (next != DictationLanguage.Japanese) {
            twelveKey = pinned == Spoken.JapaneseTwelve
            return null
        }
        val back = twelveKey && pinned == null
        twelveKey = false
        return if (back) Spoken.JapaneseTwelve else null
    }
}
