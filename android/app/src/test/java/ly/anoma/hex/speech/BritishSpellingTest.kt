package ly.anoma.hex.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BritishSpellingTest {
    @Test fun americanSpellingsBecomeBritish() {
        assertEquals("My favourite colour is grey.", BritishSpelling.apply("My favorite color is gray."))
        assertEquals("I realised we should analyse the theatre's defence.",
            BritishSpelling.apply("I realized we should analyze the theater's defense."))
        assertEquals("We travelled to the centre and cancelled the catalogue.",
            BritishSpelling.apply("We traveled to the center and canceled the catalog."))
        assertEquals("my mum's neighbourhood", BritishSpelling.apply("my mom's neighborhood"))
    }
    @Test fun everyFormOfAFamilyIsRespelled() {
        assertEquals("organise organises organised organising organisation organisations organiser",
            BritishSpelling.apply("organize organizes organized organizing organization organizations organizer"))
        assertEquals("honour honours honoured honouring honourable dishonour",
            BritishSpelling.apply("honor honors honored honoring honorable dishonor"))
        assertEquals("behaviour behavioural unfavourable", BritishSpelling.apply("behavior behavioral unfavorable"))
    }
    @Test fun capitalsAreKept() {
        assertEquals("Colour", BritishSpelling.apply("Color"))
        assertEquals("COLOUR", BritishSpelling.apply("COLOR"))
        assertEquals("Realise it", BritishSpelling.apply("Realize it"))
    }
    @Test fun lookalikeWordsStay() {
        for (word in listOf("size", "prize", "seize", "capsize", "doctor", "error", "actor", "humorous", "vigorous",
            "laborious", "honorary", "humoral", "citizen", "meter", "license", "practice", "program", "check", "tire")) {
            assertEquals(word, BritishSpelling.apply(word))
        }
    }
    @Test fun onlyWholeWordsChange() {
        assertEquals("colorado", BritishSpelling.apply("colorado"))
        assertEquals("multicoloured watercolours", BritishSpelling.apply("multicolored watercolors"))
        assertEquals("colour-coded", BritishSpelling.apply("color-coded"))
        assertEquals("color2", BritishSpelling.apply("color2"))
    }
    @Test fun britishWordsAndSlangAreLeftAlone() {
        val text = "Fancy a cuppa in front of the telly? Television's rubbish, innit."
        assertEquals(text, BritishSpelling.apply(text))
    }
    /** Vocabulary matches regardless of case, as VocabularySpelling forces it afterwards. */
    @Test fun customVocabularyTermsKeepTheirSpelling() {
        assertEquals("Color is our app, in my favourite color",
            BritishSpelling.apply("Color is our app, in my favorite color", vocabulary = listOf("Color")))
    }
    @Test fun noBritishSpellingIsItselfRespelled() {
        val british = BritishSpelling.respellings.values.toSet()
        assertFalse(BritishSpelling.respellings.keys.any { it in british })
        assertTrue(BritishSpelling.respellings.keys.all { it == it.lowercase() })
    }
}
