package ly.anoma.hex.keyboard.japanese

/** The 日本語 layout's input mode, switched by the key at the bottom row's left end:
 * - [Romaji]: the letter keys type romaji letters, through Mozc's `QWERTY_MOBILE_TO_HIRAGANA` table (20).
 * - [Kana]: each letter key types the kana at its position on the JIS kana board (`q` た, `w` て, ...) through Mozc's
 *   `FIFTY_KEYS_TO_HIRAGANA` table (46), which has the kana themselves as its keys.
 *
 * Both tables are [Request.SpecialRomanjiTable] values (google/mozc src/protocol/commands.proto); Mozc picks the table
 * in `Table::InitializeWithRequestAndConfig` (src/composer/table.cc): 20 is `system://qwerty_mobile-hiragana.tsv` and
 * 46 is `system://50keys-hiragana.tsv` (src/data/preedit/50keys-hiragana.tsv). [label] is what the key shows, as
 * Gboard's あ/A key shows the mode it is in. */
internal enum class JapaneseInputMode(val label: String, val romanjiTable: Int, val tableName: String) {
    Romaji("A", 20, "QWERTY_MOBILE_TO_HIRAGANA"),
    Kana("あ", 46, "FIFTY_KEYS_TO_HIRAGANA");

    /** The other mode, for the key that switches between them. */
    fun toggled(): JapaneseInputMode = if (this == Romaji) Kana else Romaji

    /** What a letter key sends to Mozc in this mode: the letter as typed in [Romaji]; in [Kana] the kana at its JIS
     * kana position, or the letter itself where the JIS board has no kana on it. Digits and marks pass through in
     * either mode (Mozc's digits still join the composition). */
    fun key(c: Char): Char = if (this == Kana) KANA_KEYS[c.lowercaseChar()] ?: c else c

    companion object {
        /** The JIS kana board's 26 QWERTY letter positions, JIS X 6002 (the arrangement printed on Japanese keyboards,
         * and the keys of google/mozc's src/data/preedit/50keys-hiragana.tsv): q た, w て, e い, r す, t か, y ん,
         * u な, i に, o ら, p せ; a ち, s と, d し, f は, g き, h く, j ま, k の, l り; z つ, x さ, c そ, v ひ, b こ,
         * n み, m も. The kana JIS puts on the number row and the punctuation keys (ぬ ふ あ う え お や ゆ よ わ ほ
         * へ, れ け む ね る め ろ ー, ゛ ゜) have no keys on this layout's three letter rows. */
        val KANA_KEYS: Map<Char, Char> = mapOf(
            'q' to 'た', 'w' to 'て', 'e' to 'い', 'r' to 'す', 't' to 'か',
            'y' to 'ん', 'u' to 'な', 'i' to 'に', 'o' to 'ら', 'p' to 'せ',
            'a' to 'ち', 's' to 'と', 'd' to 'し', 'f' to 'は', 'g' to 'き',
            'h' to 'く', 'j' to 'ま', 'k' to 'の', 'l' to 'り',
            'z' to 'つ', 'x' to 'さ', 'c' to 'そ', 'v' to 'ひ', 'b' to 'こ',
            'n' to 'み', 'm' to 'も',
        )

        /** The mode saved under [key] in the typing preferences; ローマ字 until switched. */
        fun of(key: String?): JapaneseInputMode = entries.firstOrNull { it.name == key } ?: Romaji
    }
}
