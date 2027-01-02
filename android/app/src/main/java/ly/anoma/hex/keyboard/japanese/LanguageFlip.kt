package ly.anoma.hex.keyboard.japanese

import ly.anoma.hex.speech.DictationLanguage
import ly.anoma.hex.speech.Spoken

/** The dictation language a flick along the space bar switches to: English from the 日本語 layout, and Japanese from
 * every other layout, both for the keys and for dictation. */
internal fun flipped(layout: Spoken): DictationLanguage =
    if (layout == Spoken.Japanese) DictationLanguage.English else DictationLanguage.Japanese
