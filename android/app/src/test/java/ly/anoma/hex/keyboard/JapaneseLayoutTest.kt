package ly.anoma.hex.keyboard

import ly.anoma.hex.keyboard.japanese.JapaneseInputMode
import ly.anoma.hex.speech.DictationLanguage
import ly.anoma.hex.speech.Spoken
import ly.anoma.hex.speech.typingLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 日本語's keys and pages on the 日本語 layout alone: English's QWERTY rows, 、 and 。 on the bottom row, its Japanese
 * ?123 and =< pages with full-width digits (held for the half-width digits), and Japanese punctuation held on 。. */
class JapaneseLayoutTest {
    private fun page(language: Spoken = Spoken.Japanese, symbols: Boolean = false, more: Boolean = false,
                     currency: Char? = null, kind: FieldKind = FieldKind.Text,
                     japaneseMode: JapaneseInputMode = JapaneseInputMode.Romaji) =
        KeyboardPage(language, symbols, more, shifted = false, locked = false, enter = EnterKey(null, 0), kind = kind,
            currency = currency, japaneseMode = japaneseMode)

    @Test fun japaneseIsQwertyWithJapaneseCommaAndPeriod() {
        assertEquals(Spoken.Japanese, Spoken.matching("ja"))
        assertEquals(listOf("qwertyuiop", "asdfghjkl", "zxcvbnm"), KeyboardLetters.rows("ja"))
        assertFalse(Spoken.Japanese.hasModel)
        assertNull(typingLayout(Spoken.Japanese, DictationLanguage.English))
        val letters = page()
        assertEquals(listOf("qwertyuiop", "asdfghjkl", "zxcvbnm"), letters.lines)
        assertEquals("、", letters.commaText)
        assertEquals("。", letters.periodText)
        // In an email or URL field too, and the corner digits stay half-width 1 to 0.
        assertEquals("、", page(kind = FieldKind.Email).commaText)
        assertEquals("。", page(kind = FieldKind.Url).periodText)
        assertEquals("1234567890", KeyboardLetters.digits("ja"))
        assertEquals("1", letters.hint(0, 0)?.toString())
    }

    @Test fun japaneseSymbolPagesDrawFullWidthDigitsJapaneseMarksAndEveryAsciiMark() {
        val numbers = page(symbols = true)
        assertEquals(listOf("１２３４５６７８９０", "？！「」〜ー・…（）", "\$*\"';:?"), numbers.lines)
        assertEquals(listOf("１", "1"), LetterFeedback.symbolHolds('１'))
        assertEquals(listOf("７", "7"), LetterFeedback.symbolHolds('７'))
        val more = page(symbols = true, more = true)
        assertEquals(listOf("#%&()+-=/@", "[\\]^_`{|}~!", "『』【】《》¥"), more.lines)
        // Both pages keep the shared bottom marks.
        assertEquals(",", numbers.commaText)
        assertEquals(".", numbers.periodText)
        assertEquals("<", more.commaText)
        assertEquals(">", more.periodText)
        // The currency key keeps $ in its hold when a local currency takes its place.
        val euro = page(symbols = true, currency = '€')
        assertEquals("€*\"';:?", euro.lines[2])
        assertEquals("\$", LetterFeedback.symbolHolds('€', '€').first())
        // Every non-letter printable ASCII character is drawn on the two pages or held from one of them.
        val typed = LinkedHashSet<Char>()
        for (shown in listOf(numbers, more)) {
            for (line in shown.lines) for (c in line) {
                typed += c
                typed += LetterFeedback.symbolHolds(c, shown.currency).flatMap { it.toList() }
            }
            typed += shown.commaText[0]
            typed += shown.periodText[0]
        }
        val missing = ('!'..'~').filter { !it.isLetter() && it !in typed }
        assertEquals(emptyList<Char>(), missing)
    }

    @Test fun holdingPeriodOffersJapanesePunctuationAndOtherLayoutsKeepTheirs() {
        val marks = LetterFeedback.japanesePeriodHolds.flatten()
        assertEquals(marks.size, marks.toSet().size)
        assertEquals("、", marks[LetterFeedback.JAPANESE_PERIOD_DEFAULT])
        for (c in listOf("！", "？", "「", "」", "〜", "ー", "・", "…", "（", "）")) assertEquals(true, c in marks)
        // The English and Japanese hold lists are separate, and no other layout reads Japanese's.
        assertEquals(",", LetterFeedback.periodHolds[0][LetterFeedback.PERIOD_DEFAULT])
        assertEquals(18, LetterFeedback.periodHolds.flatten().size)
        assertEquals("、", page().commaText)
        assertEquals(",", page(Spoken.English).commaText)
        assertEquals(".", page(Spoken.English).periodText)
        assertEquals("،", page(Spoken.Arabic).commaText)
    }

    @Test fun japaneseKanaModeMapsTheLetterKeysToTheJisKanaAtTheirPositionsAndShowsTheMode() {
        fun kana(letters: String) = letters.map { JapaneseInputMode.Kana.key(it) }.joinToString("")
        assertEquals("たていすかんなにらせ", kana("qwertyuiop"))
        assertEquals("ちとしはきくまのり", kana("asdfghjkl"))
        assertEquals("つさそひこみも", kana("zxcvbnm"))
        // Romaji mode keeps the letters, and digits and marks pass through either mode as they are.
        assertEquals("qwertyuiop", "qwertyuiop".map { JapaneseInputMode.Romaji.key(it) }.joinToString(""))
        assertEquals('5', JapaneseInputMode.Kana.key('5'))
        assertEquals('。', JapaneseInputMode.Kana.key('。'))
        // Each mode's label and the Request.SpecialRomanjiTable it asks Mozc for; ローマ字 is the default.
        assertEquals("A", JapaneseInputMode.Romaji.label)
        assertEquals("あ", JapaneseInputMode.Kana.label)
        assertEquals(20 to "QWERTY_MOBILE_TO_HIRAGANA", JapaneseInputMode.Romaji.romanjiTable to JapaneseInputMode.Romaji.tableName)
        assertEquals(46 to "FIFTY_KEYS_TO_HIRAGANA", JapaneseInputMode.Kana.romanjiTable to JapaneseInputMode.Kana.tableName)
        assertEquals(JapaneseInputMode.Romaji, JapaneseInputMode.of(null))
        assertEquals(JapaneseInputMode.Kana, JapaneseInputMode.of("Kana"))
        assertEquals(JapaneseInputMode.Kana, JapaneseInputMode.Romaji.toggled())
        assertEquals(JapaneseInputMode.Romaji, JapaneseInputMode.Kana.toggled())
        // The mode key sits on 日本語's letters page alone: not on its symbol pages nor on any other layout.
        assertTrue(page().japaneseLetters)
        assertTrue(page(japaneseMode = JapaneseInputMode.Kana).japaneseLetters)
        assertEquals(JapaneseInputMode.Kana, page(japaneseMode = JapaneseInputMode.Kana).japaneseMode)
        assertFalse(page(symbols = true).japaneseLetters)
        assertFalse(page(Spoken.English).japaneseLetters)
        assertFalse(page(Spoken.Russian).japaneseLetters)
        // Other layouts' bottom rows keep their widths: the mode key only narrows 日本語's.
        assertTrue(KeyboardMetrics.SPACE_WITH_INPUT_MODE < KeyboardMetrics.SPACE_WITH_HENKAN)
        assertEquals(10f, KeyboardMetrics.INPUT_MODE + KeyboardMetrics.JAPANESE_MODE + KeyboardMetrics.COMMA +
            KeyboardMetrics.EMOJI + KeyboardMetrics.SPACE_WITH_INPUT_MODE + KeyboardMetrics.JAPANESE_HENKAN +
            KeyboardMetrics.PERIOD + KeyboardMetrics.JAPANESE_ENTER, 0.0001f)
    }
}
