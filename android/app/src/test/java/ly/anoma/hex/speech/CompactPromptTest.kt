package ly.anoma.hex.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CompactPromptTest {
    private val casual = listOf(
        "tbh the labs are a massive mess. i just wanna be able to use the app",
        "while its building, is there a good spellcheck model we could use?",
        "so i'm using the japanese keyboard and it works really well",
        "nah i cant make it tonight sorry, work ran late. tmrw?",
        "lol yeah thats fine, see u at 6 then",
    )

    @Test fun habitsAreReadFromYourMessages() {
        assertEquals(CompactPrompt.Habits(smallStarts = true, smallI = true, noFinalStop = true, noApostrophes = true),
            CompactPrompt.habits(casual))
        assertEquals(CompactPrompt.Habits(), CompactPrompt.habits(casual.take(2)))
        assertEquals(CompactPrompt.Habits(), CompactPrompt.habits(listOf("I'll be there at six.", "Thanks, see you then.",
            "Could you send me the slides?")))
    }

    @Test fun gemmasAnswerTakesYourHabits() {
        val habits = CompactPrompt.Habits(smallStarts = true, smallI = true, noFinalStop = true, noApostrophes = true)
        assertEquals("i think we should push the trip back a week. sarah cant get off until the 20th, and im told PR 42 is done",
            CompactPrompt.styled("I think we should push the trip back a week. Sarah can't get off until the 20th, and I'm told PR 42 is done.", habits))
        assertEquals("Meeting at half three?", CompactPrompt.styled("Meeting at half three?", CompactPrompt.Habits(noFinalStop = true)))
        assertEquals("明日は11時からです。", CompactPrompt.styled("明日は11時からです。", habits))
    }

    @Test fun thePromptNamesTheLanguageAndShowsYourMessagesOnlyWhenThereAreAny() {
        val plain = CompactPrompt.prompt("um so the meeting is at half three", emptyList())
        assertTrue(plain.contains("in English"))
        assertFalse(plain.contains("<|turn>system"))
        assertTrue(plain.endsWith("um so the meeting is at half three<turn|>\n<|turn>model\n"))
        val styled = CompactPrompt.prompt("um so the meeting is at half three", casual)
        assertTrue(styled.startsWith("<|turn>system\n"))
        assertTrue(styled.contains("lol yeah thats fine, see u at 6 then"))
        assertTrue(CompactPrompt.prompt("明日の打ち合わせは11時からです", casual).contains("in Japanese"))
    }

    @Test fun japaneseDictationIsShownYourJapaneseMessagesWhenThereAreEnough() {
        val japanese = listOf("了解、明日行くね", "ごめん今日は無理かも", "それでいいよ、ありがとう")
        val prompt = CompactPrompt.prompt("明日の打ち合わせは11時からです", casual + japanese)
        assertTrue(prompt.contains("ごめん今日は無理かも"))
        assertFalse(prompt.contains("see u at 6"))
    }
}
