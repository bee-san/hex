package ly.anoma.hex.keyboard

import android.text.InputType
import android.view.inputmethod.EditorInfo
import ly.anoma.hex.keyboard.japanese.JapaneseInputMode
import ly.anoma.hex.speech.Spoken

/** The enter key: the editor's own label, else one of the standard actions, else plain return. */
internal data class EnterKey(val label: String?, val action: Int) {
    companion object {
        const val RETURN = EditorInfo.IME_ACTION_NONE
        fun from(info: EditorInfo?): EnterKey {
            val options = info?.imeOptions ?: 0
            if (options and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0) return EnterKey(null, RETURN)
            return EnterKey(info?.actionLabel?.toString(), options and EditorInfo.IME_MASK_ACTION)
        }
    }
}

/** What the key beside ?123 types on the letters page: Gboard's @ in email fields and / in web
 * addresses, else a comma. */
internal enum class FieldKind(val mark: String) {
    Text(","), Email("@"), Url("/");
    companion object {
        fun of(inputType: Int): FieldKind {
            if (inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return Text
            return when (inputType and InputType.TYPE_MASK_VARIATION) {
                InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS -> Email
                InputType.TYPE_TEXT_VARIATION_URI -> Url
                else -> Text
            }
        }
    }
}

/** What the keys show: one page of one layout, with shift, the enter key and the field's kind. */
internal data class KeyboardPage(
    val language: Spoken,
    val symbols: Boolean,
    val more: Boolean,
    val shifted: Boolean,
    val locked: Boolean,
    val enter: EnterKey,
    val kind: FieldKind = FieldKind.Text,
    val pad: Pad? = null,
    /** Labs › Keyboard › Number row: the letter pages draw 1 to 0 above their letters too. */
    val numberRow: Boolean = false,
    /** Labs › Keyboard › Local currency: the phone's symbol, read once for the page, that the ?123 page shows
     * in place of $ and that d holds on the letters, or null for $. The =< page then shows $ in that symbol's
     * slot, or in ¥'s for one it has none, so both pages keep their keys and neither draws a symbol twice. */
    val currency: Char? = null,
    /** Labs › Keyboard › SwiftKey layout: SwiftKey's held letter symbols and bottom row on the letters, and its
     * 123 and {&= pages in place of Gboard's ?123 and =<. */
    val swiftKey: Boolean = false,
    /** Labs › Keyboard › Compact German layout: German's letters without the ü, ö and ä keys, held on u, o and a. */
    val compactGerman: Boolean = false,
    /** Labs › Keyboard › Hungarian QWERTY layout: Hungarian's letters on QWERTY instead of QWERTZ, the same holds. */
    val hungarianQwerty: Boolean = false,
    /** The 日本語 layout's input mode, shown on the ローマ字/かな key at the letters' bottom row left end. */
    val japaneseMode: JapaneseInputMode = JapaneseInputMode.Romaji,
) {
    /** Which letters the keys draw and hold: [KeyboardLetters.COMPACT_GERMAN] for German with Compact German layout
     * on, [KeyboardLetters.HUNGARIAN_QWERTY] for Hungarian with Hungarian QWERTY layout on, else the layout's own code.
     * 日本語 12キー draws the flick board's own keys (JapaneseTwelveKey.rows) and keeps 日本語's pages and marks. */
    val letterLayout: String get() = when {
        compactGerman && language.layoutCode == "de" -> KeyboardLetters.COMPACT_GERMAN
        hungarianQwerty && language.layoutCode == "hu" -> KeyboardLetters.HUNGARIAN_QWERTY
        twelveKey -> Spoken.Japanese.layoutCode
        else -> language.layoutCode
    }

    /** The lines of letter keys the pages draw, and the digit lines of the symbol pages. 日本語 12キー's letters page
     * draws [ly.anoma.hex.keyboard.japanese.JapaneseTwelveKey.rows] instead of [lines]: its lines are 日本語's QWERTY
     * ones, which its pages share. */
    val lines: List<String> get() = when {
        !symbols -> KeyboardLetters.rows(letterLayout)
        swiftKey && more -> KeyboardLetters.swiftKeySymbols(currency)
        swiftKey -> KeyboardLetters.swiftKeyNumbers(currency)
        japanese && more -> KeyboardLetters.japaneseSymbols()
        japanese -> KeyboardLetters.japaneseNumbers(currency)
        more -> KeyboardLetters.symbols(currency)
        else -> KeyboardLetters.numbers(currency, digitSet, arabic)
    }

    /** Whether the layout is Japanese's: its comma and period keys type 、 and 。 on the letters, and its ?123 and =<
     * pages are Japanese ([KeyboardLetters.japaneseNumbers], [KeyboardLetters.japaneseSymbols]). */
    val japanese: Boolean get() = letterLayout == "ja"

    /** Whether the layout is Arabic's (Labs › Keyboard › Arabic layout): its Eastern Arabic digits, ، ؛ ؟ and
     * its comma key's own mark. */
    val arabic: Boolean get() = letterLayout == "ar"

    /** The digits the keys type: the layout's own set, Arabic's ١ to ٠ for العربية. */
    val digitSet: String get() = KeyboardLetters.digits(letterLayout)

    /** SwiftKey's {&= page has no comma, period or emoji key in its bottom row: these four marks sit between space
     * and enter instead. Every other page has none, and keeps its comma and period keys. */
    val bottomMarks: String get() = if (swiftKey && symbols && more) KeyboardLetters.SWIFTKEY_BOTTOM else ""

    /** What the bottom row's comma key types: the field's own mark on the letters (Gboard's @ in an email
     * field and / in a URL), a comma on ?123, and =<'s <, which that page's seven-key row leaves out.
     * العربية types its own ، where English types a comma, and 日本語 types 、 on its letters page. */
    val commaText: String get() = when {
        !symbols -> if (japanese) "、" else if (arabic && kind == FieldKind.Text) "،" else kind.mark
        swiftKey -> ","
        more -> "<"
        arabic -> "،"
        else -> ","
    }

    /** What the bottom row's period key types: . on the letters and ?123, =<'s >, and 。 on 日本語's letters. */
    val periodText: String get() = when {
        !symbols && japanese -> "。"
        symbols && more && !swiftKey -> ">"
        else -> "."
    }

    /** Whether this is 日本語's letters page (not its symbol pages or the SwiftKey layout): where its 変換 key and its
     * ローマ字/かな input-mode key sit. */
    val japaneseLetters: Boolean get() = language == Spoken.Japanese && !symbols && !swiftKey

    /** Labs › Keyboard › Japanese 12-key layout: 日本語 12キー, Gboard's 12 キー flick board. Its letters page draws the
     * board's 12 keys ([ly.anoma.hex.keyboard.japanese.JapaneseTwelveKey.rows]) in place of letter rows, with no
     * shift key, no typing model, no swipe typing and no Labs number row; its ?123 and =< pages, its 、 and 。 and
     * its digits are 日本語's ([letterLayout]). */
    val twelveKey: Boolean get() = language == Spoken.JapaneseTwelve

    /** Whether the flick board is the page (not its symbol pages and not a number or phone pad). */
    val twelveKeyLetters: Boolean get() = twelveKey && !symbols && pad == null

    /** The 変換 key on the bottom row: 日本語's letters page, beside the space bar, and 日本語 12キー's. It converts or
     * steps to the next candidate while composing and types nothing otherwise. */
    val henkan: Boolean get() = japaneseLetters || twelveKeyLetters

    /** The ten digits above the letter rows while the number row shows; ?123 and the pads keep their own. 日本語 12キー
     * has no number row: its ?123 page draws the digits. */
    val digits: String? get() = if (numberRow && !symbols && pad == null && !twelveKey) digitSet else null

    /** Row 1's digit corner hint, or none while the number row already shows the digit, and none on Arabic's
     * letters: Arabic's row-1 keys hold their hamza seats and forms first, as Apple's Arabic keyboard's do. */
    fun hint(row: Int, index: Int): Char? =
        if (digits != null || arabic) null else KeyboardLetters.digit(row, index, digitSet)
}

/** Sizes in dp, measured from Gboard on a Pixel 8 emulator (API 36, 411 dp wide, default
 * height) in the same field: row 1's keycaps start 52.2 dp below the keyboard's top, keycaps
 * are 47 dp tall on a 58.9 dp row pitch with 5.33 dp between them, and row 4 ends 12.2 dp
 * above the system's bar. Taps type row 1 from 2 dp above its cell, and the gaps and edges type
 * the nearest key, as Gboard's do. Widths are in cells: a tenth of the row for the bottom row and
 * 10-letter rows, an eleventh where a layout has 11 letters. */
internal object KeyboardMetrics {
    const val SIDE = 1.9f
    const val GAP = 5.33f
    const val STRIP = 44.25f
    /** Row 1's touch targets reach this far above its cell, into the strip (Gboard's reach about 2 dp). */
    const val ROW1_REACH = 2f
    /** Where the strip's words and the Hex mark centre, from its top (Gboard's mic: 21.7 dp). */
    const val STRIP_CENTER = 21.7f
    const val ROW = 58.9f
    const val KEY_HEIGHT = 47f
    /** Under row 4's cell, above the system's bar: with half a row gap it is Gboard's 12.2 dp. */
    const val BOTTOM = 6.25f
    // Turned, Gboard's rows are 43 dp apart with 39 dp keycaps (it goes full screen; Hex doesn't).
    const val STRIP_LANDSCAPE = 38f
    const val STRIP_CENTER_LANDSCAPE = 19f
    const val ROW_LANDSCAPE = 43f
    const val KEY_HEIGHT_LANDSCAPE = 39f
    const val BOTTOM_LANDSCAPE = 2f
    const val CORNER = 7f
    /** The Hex key's target at the strip's trailing end: its centre is where Gboard's mic is. */
    const val HEX_KEY = 42.7f
    /** The Hex key's circle when pressed or dictating, and the recording bar's height. */
    const val PILL = 34f
    const val MARK = 24f
    const val MENU_ROWS = 4
    /** A slide on space moves the cursor one character after this much travel, then one more each step
     * (Gboard: about 45 px and 33 px on a 2.625 density Pixel 8). */
    const val CURSOR_START = 17f
    const val CURSOR_STEP = 12.6f
    /** How far a quick flick along the space bar travels to switch English and Japanese, in dp. */
    const val LANGUAGE_FLICK = 40f
    /** A slide left from delete selects a word after this much travel, one more each step; a press
     * that went further than the cancel distance deletes nothing on its own (Gboard: about 140 px,
     * 95 px, and under 107 px on the Pixel 8). Held still, delete repeats every 50 ms after 400 ms. */
    const val DELETE_START = 53f
    const val DELETE_STEP = 36f
    const val DELETE_CANCEL = 32f
    /** Held delete starts repeating unless the finger moved this far first. A thumb resting on the key drifts more
     * than Android's touch slop (8 dp) in the 400 ms before the repeat, which left a held delete deleting nothing
     * until the lift; a slide left that means to select words goes on to [DELETE_START]. */
    const val DELETE_STILL = 24f
    const val DELETE_REPEAT_DELAY = 400L
    const val DELETE_REPEAT_EVERY = 50L
    /** A key held this long shows what it holds (Gboard's long press: between 300 and 350 ms). */
    const val HOLD_MS = 300L
    /** A key held still this long dictates, as the Hex key does (SwiftKey layout's comma). */
    const val TALK_HOLD_MS = 350L
    /** Gboard's pads: 53.3 dp keys on the letters' 58.9 dp rows (a 5.7 dp gap between rows). */
    const val PAD_ROW_GAP = 5.7f
    /** Gboard ticks again as a key lifts when it was held at least this long. */
    const val RELEASE_TICK_MS = 200L

    // The bottom row, in tenths: ?123, comma, emoji, space, period, enter (Gboard's with its emoji key).
    const val MODE = 1.5f
    const val COMMA = 1f
    const val EMOJI = 1f
    const val SPACE = 4f
    const val PERIOD = 1f
    const val ENTER = 1.5f
    /** The 変換 key on 日本語's bottom row, between space and period: space gives up its cells so no key is moved off
     * the row. */
    const val HENKAN = 1.5f
    const val SPACE_WITH_HENKAN = SPACE - HENKAN
    /** The ローマ字/かな input-mode key at 日本語's bottom row left end, where Gboard's あ/A key sits, and the slightly
     * narrower ?123, 変換 and enter keys beside it so the space bar still has 2.25 cells of the row's ten. */
    const val INPUT_MODE = 1f
    const val JAPANESE_MODE = 1.25f
    const val JAPANESE_HENKAN = 1.25f
    const val JAPANESE_ENTER = 1.25f
    const val SPACE_WITH_INPUT_MODE = 10f - INPUT_MODE - JAPANESE_MODE - COMMA - EMOJI - JAPANESE_HENKAN - PERIOD - JAPANESE_ENTER
    /** 日本語 12キー's bottom row (Labs › Keyboard › Japanese 12-key layout), in tenths: ?123, emoji, space, 変換, delete
     * and enter. The board draws its own 、。 key, so the row has no comma or period, and delete comes to it from the
     * letter rows, where every other layout puts it. */
    const val TWELVE_MODE = 1.25f
    const val TWELVE_EMOJI = 1f
    const val TWELVE_HENKAN = 1.25f
    const val TWELVE_DELETE = 1.5f
    const val TWELVE_ENTER = 1.5f
    const val TWELVE_SPACE = 10f - TWELVE_MODE - TWELVE_EMOJI - TWELVE_HENKAN - TWELVE_DELETE - TWELVE_ENTER
    /** The emoji grid's cell, as Gboard's (a 45 dp row pitch, nine across in portrait). */
    const val EMOJI_CELL = 45f
    const val EMOJI_CELL_LANDSCAPE = 38f
    /** The emoji picker's own category bar above the grid, and a category's title in it. */
    const val EMOJI_HEADER = 42f
    const val EMOJI_TITLE = 24f
    /** Gboard's emoji panel stands this much taller than its keyboard (Pixel 8 emulator: 325 px). */
    const val EMOJI_GROW = 124f

    /** Cells across the letter rows: the longer of rows 1 and 2. */
    fun columns(lines: List<String>) = maxOf(lines[0].length, lines[1].length)
    /** Shift and delete (or the symbol pages' switch) beside row 3's keys, in that row's cells. */
    fun sideWidth(page: KeyboardPage, lines: List<String>): Float =
        if (page.symbols) 1.5f else (columns(lines) - lines[2].length) / 2f
}
