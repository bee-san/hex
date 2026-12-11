package ly.anoma.hex.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Clean up what I say for Japanese (#3757): hesitations and self-corrections go, and everything else stays as heard. */
class JapaneseCleanupTest {
    private fun clean(text: String) = JapaneseCleanup.clean(text)

    @Test fun hesitationSoundsGoWhereverAClauseStarts() {
        assertEquals("明日は3時に集合です。", clean("えーと、明日は3時に集合です。"))
        assertEquals("明日は、3時に集合です。", clean("明日は、えー、3時に集合です。"))
        assertEquals("それでお願いします。", clean("あのー、うーん、それでお願いします。"))
        assertEquals("会議は中止です。", clean("えっと会議は中止です。"))
        assertEquals("了解です。", clean("んー、了解です。"))
        assertEquals("資料を送ります。", clean("ええと、資料を送ります、えー。"))
    }

    @Test fun wordsThatAreFillersOnlyWithAPauseStayInsideSentences() {
        assertEquals("駅で待ってます。", clean("あの、駅で待ってます。"))
        assertEquals("いいと思う。", clean("まあ、いいと思う。"))
        // Not fillers here: "that person", "that matter", "so-so".
        assertEquals("あの人に聞いてください。", clean("あの人に聞いてください。"))
        assertEquals("その件は明日話します。", clean("その件は明日話します。"))
        assertEquals("まあまあだった。", clean("まあまあだった。"))
    }

    @Test fun aTimeOrDayPutRightKeepsTheRestOfTheSentence() {
        assertEquals("会議は4時からです。", clean("会議は3時、いや、4時からです。"))
        assertEquals("会議は4時からです。", clean("会議は3時、じゃなくて4時からです。"))
        assertEquals("明後日に行きます。", clean("明日、じゃなくて明後日に行きます。"))
        assertEquals("集合は金曜日です。", clean("集合は木曜日、違う、金曜日です。"))
        assertEquals("5人で予約しました。", clean("4人、いや5人で予約しました。"))
    }

    @Test fun aPhrasePutRightGoesWhole() {
        assertEquals("佐藤さんに送ってください。", clean("田中さんに、いや、佐藤さんに送ってください。"))
        assertEquals("会議の時間は変わりません。", clean("会議の場所は、いや、時間は変わりません。"))
    }

    @Test fun whatIsNotACorrectionStays() {
        // "いやだ" is a word, and a sentence opening with "いや" has nothing before it to correct.
        assertEquals("それは、いやだ。", clean("それは、いやだ。"))
        assertEquals("いや、行かない。", clean("いや、行かない。"))
        // Unsure what the fix replaces: left as said rather than guessed.
        val unsure = "明日の会議は、いや、明後日の会議は中止です。"
        assertEquals(unsure, clean(unsure))
    }

    @Test fun twoCorrectionsInOneDictation() {
        assertEquals("会議は4時から、場所は3階です。", clean("会議は3時、いや4時から、場所は2階、じゃなくて3階です。"))
        assertEquals("会議は4時から、5人です。", clean("会議は3時、いや4時から、4人、いや5人です。"))
    }

    @Test fun cleanupIsOnForJapaneseAndRunsFromDictation() {
        assertTrue(SpokenCleanup.supports("ja"))
        assertEquals("会議は4時からです。", SpokenCleanup.clean("えー、会議は3時、いや、4時からです。", "ja"))
        // Hesitations go in every style but Verbatim, with Clean up what I say off too.
        assertEquals("会議は3時からです。", SpokenText.style("えーと、会議は3時からです。", Style.Polished, "ja"))
        assertEquals("えーと、会議は3時からです。", SpokenText.style("えーと、会議は3時からです。", Style.Verbatim, "ja"))
    }
}
