package ly.anoma.hex.keyboard.japanese

import ly.anoma.hex.typing.Suggestion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Mozc's zero-query predictions kept for the strip: only while the lab is on, the first [Suggestion.SLOTS] of them,
 * and each found by Mozc's id (or, with no id, by its text). */
class JapanesePredictionsTest {
    private fun list(n: Int) = (0 until n).map { JapaneseEngine.Candidate(100 + it, "予測${it + 1}") }

    @Test fun keepsTheFirstSlotsOnlyAndForgetsThemWhenTurnedOff() {
        val predictions = JapanesePredictions()
        predictions.replace(list(1)) // off: nothing is kept
        assertTrue(predictions.candidates.isEmpty())
        predictions.enabled = true
        predictions.replace(list(5))
        assertEquals(Suggestion.SLOTS, predictions.slots.size)
        assertEquals(listOf("予測1", "予測2", "予測3"), predictions.slots.map { it.text })
        predictions.enabled = false
        assertTrue(predictions.candidates.isEmpty())
    }

    @Test fun findsAPredictionByMozcsIdOrByItsText() {
        val predictions = JapanesePredictions()
        predictions.enabled = true
        predictions.replace(listOf(JapaneseEngine.Candidate(7, "同じ"), JapaneseEngine.Candidate(8, "同じ")))
        assertEquals(8, predictions.find(8, "同じ")!!.id)
        assertEquals(7, predictions.find(null, "同じ")!!.id)
        assertNull(predictions.find(9, "同じ"))
        predictions.clear()
        assertNull(predictions.find(7, "同じ"))
    }
}
