package ly.anoma.hex.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShorthandTest {
    @Test fun phrasesAreTexted() {
        assertEquals("btw we're out of milk", Shorthand.apply("by the way we're out of milk"))
        assertEquals("tbh idk", Shorthand.apply("to be honest i don't know"))
        assertEquals("ngl that was kinda good", Shorthand.apply("not gonna lie that was kind of good"))
        assertEquals("omw, lmk if u need anything", Shorthand.apply("on my way, let me know if u need anything"))
        assertEquals("do you wanna come rn?", Shorthand.apply("do you want to come right now?"))
    }
    @Test fun caseAndApostrophesDoNotMatter() {
        assertEquals("btw, idk", Shorthand.apply("By the way, I don’t know"))
        assertEquals("omg", Shorthand.apply("Oh My God"))
    }
    @Test fun capitalAbbreviationsAreLowered() {
        assertEquals("lol that's so funny lmao", Shorthand.apply("LOL that's so funny LMAO"))
        assertEquals("omg wait", Shorthand.apply("OMG wait"))
    }
    @Test fun onlyWholeWordsMatch() {
        assertEquals("that was unkind of him", Shorthand.apply("that was unkind of him"))
        assertEquals("the forreal deal", Shorthand.apply("the forreal deal"))
        assertEquals("i don't knowingly do that", Shorthand.apply("i don't knowingly do that"))
        assertEquals("Lolita", Shorthand.apply("Lolita"))
    }
    @Test fun phrasesThatChangeMeaningStaySpelledOut() {
        assertEquals("i'm going to the shop", Shorthand.apply("i'm going to the shop"))
        assertEquals("we got to the station", Shorthand.apply("we got to the station"))
    }
    @Test fun phrasesSpanningALineBreakOrExtraSpacesStillMatch() {
        assertEquals("btw", Shorthand.apply("by  the\nway"))
    }
    @Test fun eachPhraseIsListedOnceInLowercase() {
        val said = Shorthand.phrases.map { it.first }
        assertEquals(said.size, said.toSet().size)
        assertTrue(said.all { it == it.lowercase() })
    }
}
