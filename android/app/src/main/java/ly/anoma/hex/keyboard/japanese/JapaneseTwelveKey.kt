package ly.anoma.hex.keyboard.japanese

import kotlin.math.abs

/** The direction a finger flicked from the key it went down on: [Tap] while it never left the key's touch slop,
 * else the one of the four compass directions it travelled furthest in. */
internal enum class Flick { Tap, Left, Up, Right, Down }

/** One key of Gboard's Japanese 12-key board (12 キー): its [label] and what each flick sends Mozc. */
internal class TwelveKey(val label: String, val outcomes: Map<Flick, Outcome>) {
    /** What a flick sends: [code] is the key's character in Mozc's FLICK_TO_HIRAGANA table, which the keyboard sends
     * Mozc as a typed key (SEND_KEY, KeyEvent.key_code), and [label] is the kana or mark the key draws while that
     * flick is aimed at. */
    data class Outcome(val code: Char, val label: String)

    /** What [flick] sends, or null for a direction this key has none in (大⇔小 has no down flick). */
    fun outcome(flick: Flick): Outcome? = outcomes[flick]
}

/** Gboard's Japanese 12-key board (12 キー), the flick board, as the keys and the Mozc key each one sends.
 *
 * The grid is four rows of three keys: あ か さ / た な は / ま や ら / 大⇔小 わ 、。 (Google's guide to flick typing,
 * android.com/intl/ja_jp/articles/129: 「大⇔小」 at the keyboard's bottom left and the marks at its bottom right, the
 * kana in their usual gojūon rows; Flick Practice's Gboard pages for the same board). Not measured on an emulator here.
 *
 * A key taps its あ-row kana and flicks to the rest of its row: left い, up う, right え, down お (Google's guide: あ's
 * key flicks 左 い, 上 う, 右 え, 下 お; 「こ」 is か flicked down, 「ん」 is わ flicked up). The や key has no い- and
 * e-row kana, so its left and right flicks are （ and ） (android.com/intl/ja_jp/articles/460); the わ key has を
 * (left), ん (up), ー (right) and 〜 (down); and the marks key 「、。?!」 has 、 (tap), 。 (left), ？ (up), ！ (right)
 * and … (down) (Google's guide to the marks' positions; Flick Practice). 大⇔小 (leftmost on the bottom row) gives ゛
 * (left flick, or a tap), ゜ (right flick) and 小 (up flick): Gboard's tap applies ゛ or 小 to the kana before it.
 *
 * Mozc's own 12-key client is not in google/mozc (src/android holds only the JNI glue), so what each key sends is
 * Mozc's flick table: FLICK_TO_HIRAGANA (Request.SpecialRomanjiTable 13, google/mozc src/protocol/commands.proto at
 * 2b9916deb820) loads src/data/preedit/flick-hiragana.tsv, whose single-character inputs are the board's key codes
 * ('1' あ, '_' い, ';' う, ':' え, '@' お, '2' か, 'a' き, ...). In every row from か to ら its letters run in the
 * order left, up, right, down ('a' き 'b' く 'c' け '|' こ), the same order Google's guide gives for the vowels, and
 * や's are 't'（ 'u' ゆ 'v'） '^' よ; so the table's codes are the direction map itself. 大⇔小 sends the table's
 * modifier keys: '*' toggles は→ば→ぱ→は and あ→ぁ→あ, '[' is ゛, ']' is ゜ and '`' is 小.
 *
 * See [ly.anoma.hex.keyboard.TwelveKeyPad] for the view that draws these, and [Flick] for the gesture. */
internal object JapaneseTwelveKey {
    /** Request.SpecialRomanjiTable.FLICK_TO_HIRAGANA: the table whose keys this board's codes are looked up in. */
    const val TABLE = 13

    /** The board's four rows of three keys, top to bottom. */
    val rows: List<List<TwelveKey>> = listOf(
        listOf(
            key("あ", "あ" to '1', "い" to '_', "う" to ';', "え" to ':', "お" to '@'),
            key("か", "か" to '2', "き" to 'a', "く" to 'b', "け" to 'c', "こ" to '|'),
            key("さ", "さ" to '3', "し" to 'd', "す" to 'e', "せ" to 'f', "そ" to '~'),
        ),
        listOf(
            key("た", "た" to '4', "ち" to 'g', "つ" to 'h', "て" to 'i', "と" to '$'),
            key("な", "な" to '5', "に" to 'j', "ぬ" to 'k', "ね" to 'l', "の" to '%'),
            key("は", "は" to '6', "ひ" to 'm', "ふ" to 'n', "へ" to 'o', "ほ" to '&'),
        ),
        listOf(
            key("ま", "ま" to '7', "み" to 'p', "む" to 'q', "め" to 'r', "も" to 's'),
            key("や", "や" to '8', "（" to 't', "ゆ" to 'u', "）" to 'v', "よ" to '^'),
            key("ら", "ら" to '9', "り" to 'w', "る" to 'x', "れ" to 'y', "ろ" to 'z'),
        ),
        listOf(
            // 大⇔小: tap toggles ゛ and 小 (Mozc's '*'), left is ゛, up is 小, right is ゜; no down flick.
            key("大⇔小", "大⇔小" to '*', "゛" to '[', "小" to '`', "゜" to ']'),
            key("わ", "わ" to '0', "を" to '+', "ん" to '/', "ー" to '-', "〜" to '<'),
            key("、。", "、" to '#', "。" to ',', "？" to '?', "！" to '!', "…" to '>'),
        ),
    )

    /** Every key of the board, top row first. */
    val keys: List<TwelveKey> get() = rows.flatten()

    /** Every key code the board sends Mozc: the single-character inputs of Mozc's FLICK_TO_HIRAGANA table. */
    val CODES: Set<Char> = keys.flatMap { it.outcomes.values.map(TwelveKey.Outcome::code) }.toSet()

    /** The key that types [label], as the board draws it. */
    fun key(label: String): TwelveKey = keys.first { it.label == label }

    /** The flick of a finger that went down at (0, 0) and is now at ([dx], [dy]), [slop] being the touch slop it must
     * leave (Gboard's own flick threshold, in dp, was not measured here): [Flick.Tap] inside the slop, else the
     * direction it went furthest in, the horizontal one when both are as far. */
    fun flick(dx: Float, dy: Float, slop: Float): Flick {
        if (abs(dx) <= slop && abs(dy) <= slop) return Flick.Tap
        if (abs(dx) >= abs(dy)) return if (dx < 0) Flick.Left else Flick.Right
        return if (dy < 0) Flick.Up else Flick.Down
    }

    /** A key from its label and its outcomes in the order tap, left, up, right, down; [down] null for a key with no
     * down flick. Each outcome is the label it draws and the key code Mozc's flick table gives that kana or mark. */
    private fun key(label: String, tap: Pair<String, Char>, left: Pair<String, Char>, up: Pair<String, Char>,
                    right: Pair<String, Char>, down: Pair<String, Char>? = null): TwelveKey {
        val outcomes = LinkedHashMap<Flick, TwelveKey.Outcome>()
        outcomes[Flick.Tap] = TwelveKey.Outcome(tap.second, tap.first)
        outcomes[Flick.Left] = TwelveKey.Outcome(left.second, left.first)
        outcomes[Flick.Up] = TwelveKey.Outcome(up.second, up.first)
        outcomes[Flick.Right] = TwelveKey.Outcome(right.second, right.first)
        if (down != null) outcomes[Flick.Down] = TwelveKey.Outcome(down.second, down.first)
        return TwelveKey(label, outcomes)
    }
}
