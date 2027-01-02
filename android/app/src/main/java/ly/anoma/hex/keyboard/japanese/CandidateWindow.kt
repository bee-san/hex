package ly.anoma.hex.keyboard.japanese

/** Mozc's CandidateList.category (google/mozc src/protocol/candidate_window.proto, field 3 of Output.all_candidate_words' CandidateList). Mozc's engine fills it from the request it answered (src/engine/engine_output.cc, FillAllCandidateWords): CONVERSION while converting, PREDICTION for its predictions and SUGGESTION for suggestions (PARTIAL_PREDICTION and PARTIAL_SUGGESTION count as SUGGESTION). TRANSLITERATION and USAGE are in the protocol but Mozc's engine sends no candidate list of either. */
internal enum class CandidateCategory(val wire: Int) {
    Conversion(0), Prediction(1), Suggestion(2), Transliteration(3), Usage(4);

    companion object {
        fun of(wire: Int): CandidateCategory? = entries.firstOrNull { it.wire == wire }
    }
}

/** The candidate window over the keys while composing on 日本語: up to [LIMIT] of Mozc's candidates, best first, in
 * pages of [PAGE_SIZE] laid out in [COLUMNS] columns, with the candidate Mozc says is focused ([focused], its index in
 * [candidates]) marked. The strip goes on showing the first [Suggestion.SLOTS] as before. */
internal data class CandidateWindow(
    val candidates: List<JapaneseEngine.Candidate>,
    val focused: Int,
    val category: CandidateCategory?,
    val page: Int = 0,
) {
    /** Pages the list runs to; 0 for an empty list (the window never opens on one). */
    val pageCount: Int get() = if (candidates.isEmpty()) 0 else (candidates.size + PAGE_SIZE - 1) / PAGE_SIZE

    /** The candidates on the current page, left to right and top to bottom, each with its index in [candidates]. */
    val pageItems: List<IndexedValue<JapaneseEngine.Candidate>>
        get() = candidates.withIndex().drop(page.coerceIn(0, maxOf(0, pageCount - 1)) * PAGE_SIZE).take(PAGE_SIZE)

    fun withPage(page: Int): CandidateWindow = copy(page = page.coerceIn(0, maxOf(0, pageCount - 1)))

    /** Turned by [delta] pages (◀ ▶, a sideways swipe), stopping at the first and last. */
    fun pagedBy(delta: Int): CandidateWindow = withPage(page + delta)

    companion object {
        /** The most of Mozc's candidates the window offers. */
        const val LIMIT = 50
        /** Candidates on one page: three rows of two. */
        const val PAGE_SIZE = 6
        const val COLUMNS = 2

        /** The window on [shown]'s candidates ([shown] as Mozc sent them, focused at [focused]). */
        fun of(shown: List<JapaneseEngine.Candidate>, focused: Int, category: CandidateCategory?, page: Int = 0): CandidateWindow {
            val list = shown.take(LIMIT)
            val pageCount = maxOf(1, (list.size + PAGE_SIZE - 1) / PAGE_SIZE)
            return CandidateWindow(list, focused.coerceIn(0, maxOf(0, list.size - 1)), category, page.coerceIn(0, pageCount - 1))
        }

        /** The same window after Mozc sent a new list (Space or 変換 stepped, or another reading came in): the page
         * holding the candidate Mozc now focuses. */
        fun follow(shown: List<JapaneseEngine.Candidate>, focused: Int, category: CandidateCategory?): CandidateWindow {
            val window = of(shown, focused, category)
            return window.withPage(window.focused / PAGE_SIZE)
        }
    }
}
