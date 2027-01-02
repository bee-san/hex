package ly.anoma.hex.keyboard.japanese

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The candidate window's pages: six candidates a page ([CandidateWindow.PAGE_SIZE], two columns), the first 50 of
 * Mozc's list ([CandidateWindow.LIMIT]), Mozc's focused candidate and the page that holds it. */
class JapaneseCandidateWindowTest {
    private fun list(count: Int) = (0 until count).map { JapaneseEngine.Candidate(100 + it, "語${it + 1}") }

    @Test fun sixCandidatesToAPageAndFiftyAtMost() {
        val window = CandidateWindow.of(list(60), focused = 7, category = CandidateCategory.Conversion)
        assertEquals(CandidateWindow.LIMIT, window.candidates.size)
        assertEquals(9, window.pageCount) // 50 over 6, the last page of two
        assertEquals((0..5).toList(), window.pageItems.map { it.index })
        assertEquals(CandidateWindow.PAGE_SIZE, CandidateWindow.COLUMNS * 3)
    }

    @Test fun pagesClampAtTheFirstAndLast() {
        val window = CandidateWindow.of(list(40), focused = 0, category = CandidateCategory.Prediction)
        assertEquals(7, window.pageCount)
        assertEquals(0, window.pagedBy(-1).page)
        val last = window.pagedBy(99)
        assertEquals(6, last.page)
        assertEquals(listOf(36, 37, 38, 39), last.pageItems.map { it.index })
    }

    @Test fun followingMozcGoesToThePageOfItsFocusedCandidate() {
        val followed = CandidateWindow.follow(list(40), focused = 7, category = CandidateCategory.Conversion)
        assertEquals(1, followed.page)
        assertEquals(7, followed.focused)
        assertEquals(6, followed.pageItems.first().index)
        // A focused candidate past what the window lists stays on the last page, marked at the last entry shown.
        val clamped = CandidateWindow.follow(list(80), focused = 70, category = CandidateCategory.Conversion)
        assertEquals(8, clamped.page)
        assertEquals(CandidateWindow.LIMIT - 1, clamped.focused)
        assertTrue(CandidateWindow.of(emptyList(), 0, null).pageItems.isEmpty())
    }
}
