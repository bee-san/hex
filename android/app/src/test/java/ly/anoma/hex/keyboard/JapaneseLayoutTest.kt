package ly.anoma.hex.keyboard

import ly.anoma.hex.speech.DictationLanguage
import ly.anoma.hex.speech.Spoken
import ly.anoma.hex.speech.typingLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** 日本語's keys and pages on the 日本語 layout alone: English's QWERTY rows, 、 and 。 on the bottom row, its Japanese
 * ?123 and =< pages with full-width digits (held for the half-width digits), and Japanese punctuation held on 。. */
class JapaneseLayoutTest {
    private fun page(language: Spoken = Spoken.Japanese, symbols: Boolean = false, more: Boolean = false,
                     currency: Char? = null, kind: FieldKind = FieldKind.Text) =
        KeyboardPage(language, symbols, more, shifted = false, locked = false, enter = EnterKey(null, 0), kind = kind,
            currency = currency)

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
}
