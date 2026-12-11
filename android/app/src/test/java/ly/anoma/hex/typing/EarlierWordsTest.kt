package ly.anoma.hex.typing

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Labs › Keyboard › Fix earlier words: what the strip offers for a finished word (#3019). */
class EarlierWordsTest {
    private val model by lazy { TypingModel.file(File("src/main/assets/typing/en.hextm"), "en") }
    private fun options(word: String, previous: String?, next: String?, typed: String? = null, start: Boolean = false) =
        EarlierWords.options(model, word, previous, next, start, typed)

    @Test fun aRealWordTheWordsAroundItDontFitOffersTheOneThatDoes() {
        assertTrue(options("by", "to", "a").toString(), "buy" in options("by", "to", "a"))
        assertTrue(options("form", "came", "the").toString(), "from" in options("form", "came", "the"))
        assertTrue(options("tot", "want", "go").toString(), "to" in options("tot", "want", "go"))
    }

    @Test fun whatAutocorrectReplacedComesFirst() {
        assertEquals("teh", options("the", "of", "house", typed = "teh").first())
    }

    @Test fun aWordTheWordsAroundItFitWellOffersNothingFarLessLikely() {
        assertEquals(emptyList<String>(), options("the", "of", "house"))
        assertEquals(emptyList<String>(), options("from", "came", "the"))
    }

    @Test fun theLikeliestNearWordComesFirst() {
        assertEquals("from", options("form", "came", "the").first())
        assertEquals("to", options("tot", "want", "go").first())
        assertEquals("the", options("teh", "i", "cat").first())
    }

    @Test fun groupWordsComeFromTheWordsAroundThem() {
        assertTrue(options("its", null, "raining", start = true).toString(), "It's" in options("Its", null, "raining", start = true))
    }

    @Test fun aCapitalCarriesOver() {
        assertTrue(options("By", "to", "a").toString(), "Buy" in options("By", "to", "a"))
    }

    @Test fun neverMoreThanThree() {
        assertTrue(options("tge", "of", "house", typed = "tge").size <= 3)
    }
}
