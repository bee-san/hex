package ly.anoma.hex.keyboard

import android.content.SharedPreferences
import android.text.InputType
import android.view.inputmethod.EditorInfo
import ly.anoma.hex.keyboard.japanese.CandidateCategory
import ly.anoma.hex.keyboard.japanese.CandidateWindow
import ly.anoma.hex.keyboard.japanese.JapaneseComposer
import ly.anoma.hex.keyboard.japanese.JapaneseConvert
import ly.anoma.hex.keyboard.japanese.JapaneseEngine
import ly.anoma.hex.keyboard.japanese.JapaneseInput
import ly.anoma.hex.keyboard.japanese.JapaneseInputMode
import ly.anoma.hex.keyboard.japanese.JapaneseProblem
import ly.anoma.hex.keyboard.japanese.flipped
import ly.anoma.hex.speech.DictationLanguage
import ly.anoma.hex.speech.Spoken
import ly.anoma.hex.typing.KeyGrid
import ly.anoma.hex.typing.KeyPoint
import ly.anoma.hex.typing.SpatialDecoder
import ly.anoma.hex.typing.Suggestion
import ly.anoma.hex.typing.TypingModel
import ly.anoma.hex.typing.TypingPreferences
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Mozc's zero-query suggestions the fake engine gives ([JapaneseTypingTest.FakeEngine.zeroQuery]). */
private val JapanesePredictionsOfFake = listOf("あけましておめでとう", "おめでとうございます",
    "明けましておめでとう", "新年おめでとう")

/** Japanese typing on the 日本語 layout: the composer's seam around Mozc, driven by a fake engine (romaji pairs become
 * kana, space steps a small candidate list), the strip's notice when Mozc can't run, the space-bar flick, Delete-undo
 * after a conversion and the paths that end a composition. */
class JapaneseTypingTest {
    @Test fun romajiLettersComposeInTheFieldAndTheStripShowsTheEnginesCandidates() {
        val h = Harness()
        h.type("ka")
        assertEquals("か", h.editor.text.toString())
        assertEquals(listOf("k", "か"), h.editor.composed)
        assertEquals(0 to 1, h.editor.composingStart to h.editor.composingEnd)
        assertEquals(listOf("日", "火"), h.shownWords())
    }

    @Test fun spaceConvertsAndTheNextSpaceSteps() {
        val h = Harness()
        h.type("ka")
        h.engine.space()
        assertEquals("火", h.editor.text.toString())
        h.engine.space()
        assertEquals("日", h.editor.text.toString())
        h.engine.space()
        assertEquals("火", h.editor.text.toString())
        assertTrue(h.editor.composingStart >= 0)
    }

    @Test fun aStripTapCommitsThatCandidate() {
        val h = Harness()
        h.type("ka")
        h.engine.space()
        h.engine.pickSuggestion("日")
        assertEquals("日", h.editor.text.toString())
        assertEquals(-1, h.editor.composingStart)
        assertTrue(h.editor.composed.last() == "火" || h.editor.composed.last() == "日")
        assertTrue(h.shownWords().isEmpty())
    }

    @Test fun enterCommitsWhatIsWritten() {
        val h = Harness()
        h.type("ka")
        h.engine.enter()
        assertEquals("か", h.editor.text.toString())
        assertEquals(-1, h.editor.composingStart)
    }

    @Test fun deleteTakesBackTheKanaAndTheNextRunComposesAfresh() {
        val h = Harness()
        h.type("ka")
        h.engine.delete()
        assertEquals("", h.editor.text.toString())
        h.type("ki")
        assertEquals("き", h.editor.text.toString())
    }

    @Test fun aFlickAlongTheSpaceBarSwitchesEnglishAndJapanese() {
        // The language HexKeyboard.flipLanguage sets, and the layout that follows it: English's keys to 日本語's.
        assertEquals(DictationLanguage.Japanese, flipped(Spoken.English))
        assertEquals(Spoken.Japanese, flipped(Spoken.English).layout)
        // And back: Japanese's keys to English's.
        assertEquals(DictationLanguage.English, flipped(Spoken.Japanese))
        assertEquals(Spoken.English, flipped(Spoken.Japanese).layout)
        // On 日本語 the letters go to the composer; once the flick has left it, the same key types as typed.
        val h = Harness()
        h.type("ka")
        assertEquals("か", h.editor.text.toString())
        h.engine.settleJapanese()
        h.layout = flipped(h.layout).layout!!
        assertEquals(Spoken.English, h.layout)
        val before = h.engineUnderTest.calls.size
        h.type("k")
        assertEquals("かk", h.editor.text.toString())
        assertEquals(before, h.engineUnderTest.calls.size)
    }

    @Test fun anEngineThatCannotStartTypesTheLettersAndSaysSoOnce() {
        val composer = FakeComposer(engine = null)
        val h = Harness(composer = composer)
        h.type("ka")
        assertEquals("ka", h.editor.text.toString())
        assertEquals(listOf(JapaneseProblem.Unavailable("libmozc.so didn't load")), h.notices)
        h.type("ki")
        assertEquals("kaki", h.editor.text.toString())
        assertEquals(1, h.notices.size)
        assertEquals(1, composer.opened)
    }

    @Test fun anEngineWithoutItsDictionarySaysItsDictionaryFailedInstead() {
        val composer = FakeComposer(FakeEngine(), failure = JapaneseProblem.Dictionary)
        val h = Harness(composer = composer)
        h.type("ka")
        assertEquals("か", h.editor.text.toString())
        assertEquals(listOf(JapaneseProblem.Dictionary), h.notices)
        h.type("ki")
        assertEquals("かき", h.editor.text.toString())
        assertEquals(1, h.notices.size)
    }

    @Test fun aPasswordFieldNeverCallsTheComposer() {
        val composer = FakeComposer(FakeEngine())
        val h = Harness(secure = true, composer = composer)
        h.type("ka")
        assertEquals("ka", h.editor.text.toString())
        assertEquals(0, composer.opened)
        assertTrue(composer.engine!!.calls.isEmpty())
        assertTrue(h.notices.isEmpty())
    }

    @Test fun otherLayoutsNeverCallTheComposer() {
        val composer = FakeComposer(FakeEngine())
        val h = Harness(layout = Spoken.Russian, composer = composer)
        h.type("ka")
        assertEquals("ka", h.editor.text.toString())
        assertEquals(0, composer.opened)
        assertEquals(0, composer.warmed)
        assertTrue(composer.engine!!.calls.isEmpty())
        assertTrue(h.notices.isEmpty())
        assertFalse(h.editor.composed.any { it.isNotEmpty() })
    }

    // Delete-undo, cursor moves, Enter, Space and the paths that end a composition.

    @Test fun deleteAfterACommittedCandidatePutsTheHiraganaBackAndSpaceConvertsAgain() {
        val h = Harness()
        h.type("nihongo")
        assertEquals("にほんご", h.editor.text.toString())
        h.engine.space()
        assertEquals(listOf("二本語", "日本語", "日本後"), h.shownWords())
        val third = h.shownWords()[2]
        h.engine.pickSuggestion(third)
        assertEquals(third, h.editor.text.toString())
        assertEquals(-1, h.editor.composingStart)

        h.engine.delete()
        assertEquals("undo", h.engineUnderTest.calls.last())
        assertEquals("にほんご", h.editor.text.toString())
        assertEquals(0 to 4, h.editor.composingStart to h.editor.composingEnd)
        assertEquals(listOf("二本語", "日本語", "日本後"), h.shownWords())

        h.engine.space()
        assertEquals("日本語", h.editor.text.toString())
        assertTrue(h.editor.composingStart >= 0)
    }

    @Test fun aDeleteAfterTheUndoConversionGoesBackToMozc() {
        val h = Harness()
        h.type("nihongo")
        h.engine.space()
        h.engine.pickSuggestion(h.shownWords()[2])
        h.engine.delete()
        assertEquals("にほんご", h.editor.text.toString())
        assertEquals("undo", h.engineUnderTest.calls.last())

        // Space converts the restored composition again...
        h.engine.space()
        assertEquals("日本語", h.editor.text.toString())
        // ...and Delete is Mozc's Backspace again: first it cancels the conversion, then takes the last kana off.
        h.engine.delete()
        assertEquals("backspace", h.engineUnderTest.calls.last())
        assertEquals("にほんご", h.editor.text.toString())
        h.engine.delete()
        assertEquals("backspace", h.engineUnderTest.calls.last())
        assertEquals("にほん", h.editor.text.toString())
        assertEquals(0 to 3, h.editor.composingStart to h.editor.composingEnd)
    }

    @Test fun aSecondDeleteAfterTheUndoGoesBackToMozc() {
        val h = Harness()
        h.type("nihongo")
        h.engine.space()
        h.engine.pickSuggestion(h.shownWords()[2])
        h.engine.delete()
        assertEquals("undo", h.engineUnderTest.calls.last())
        assertEquals("にほんご", h.editor.text.toString())
        // The next Delete is Mozc's again: one kana back.
        h.engine.delete()
        assertEquals("backspace", h.engineUnderTest.calls.last())
        assertEquals("にほん", h.editor.text.toString())
        assertEquals(0 to 3, h.editor.composingStart to h.editor.composingEnd)
    }

    @Test fun deleteRightAfterAnEnterCommitUndoesIt() {
        val h = Harness()
        h.type("ka")
        h.engine.enter()
        assertEquals("か", h.editor.text.toString())
        assertEquals(-1, h.editor.composingStart)
        h.engine.delete()
        assertEquals("undo", h.engineUnderTest.calls.last())
        assertEquals("か", h.editor.text.toString())
        assertEquals(0 to 1, h.editor.composingStart to h.editor.composingEnd)
    }

    @Test fun aDeleteAfterAnotherKeyDoesNotUndoTheCommit() {
        val h = Harness()
        h.type("ka")
        h.engine.space()
        h.engine.pickSuggestion("日")
        assertEquals("日", h.editor.text.toString())
        // A space on 日本語 with nothing composing is a plain space, and it ends the undo the conversion offered.
        h.engine.space()
        assertEquals("日 ", h.editor.text.toString())
        h.engine.delete()
        assertEquals("日", h.editor.text.toString())
        assertFalse(h.engineUnderTest.calls.contains("undo"))
    }

    @Test fun aDeleteAfterTheTextFieldMovedDoesNotUndoTheCommit() {
        val h = Harness(initial = "ab")
        h.type("ka")
        h.engine.space()
        h.engine.pickSuggestion("日")
        assertEquals("ab日", h.editor.text.toString())
        // The field's text (or cursor) moved on without the keyboard: the committed word is no longer right before it.
        h.editor.cursor = 0
        h.engine.delete()
        assertFalse(h.engineUnderTest.calls.contains("undo"))
        assertEquals("ab日", h.editor.text.toString())
        assertEquals(-1, h.editor.composingStart)
    }

    @Test fun aLateSelectionReportWithinASecondOfOurOwnEditIsNotTheFieldLettingGo() {
        val h = Harness()
        h.type("ka")
        // The field reports the composition gone a moment after the keyboard's own edit: that is the late report of
        // "k" replaced by "か", not the field letting go.
        h.now = 1_500L
        h.engine.compositionRegion(-1, -1, 0, 0)
        assertEquals("か", h.editor.text.toString())
        assertTrue(h.editor.composingStart >= 0)
        assertFalse(h.engineUnderTest.calls.contains("revert"))

        // A second later the same report is the field letting go: the text stays as written and Mozc starts afresh.
        h.now = 2_600L
        h.engine.compositionRegion(-1, -1, 0, 0)
        assertEquals("か", h.editor.text.toString())
        assertEquals(-1, h.editor.composingStart)
        assertTrue(h.engineUnderTest.calls.contains("revert"))
        assertTrue(h.engineUnderTest.calls.contains("resetContext"))
    }

    @Test fun aCursorMovedInsideTheCompositionEndsItAsWritten() {
        val h = Harness()
        h.type("ka")
        assertEquals("か", h.editor.text.toString())
        h.now = 3_000L
        // A tap or arrow key puts the cursor inside the underlined text (0..1): the composition ends as written there.
        h.engine.compositionRegion(0, 1, 0, 0)
        assertEquals("か", h.editor.text.toString())
        assertEquals(-1, h.editor.composingStart)
        assertTrue(h.editor.cursor == 0 || h.editor.cursor == 1)
        assertTrue(h.engineUnderTest.calls.contains("revert"))
        assertTrue(h.shownWords().isEmpty())
    }

    @Test fun aCursorMovedOutsideTheCompositionKeepsItAsShownAndResetsMozc() {
        val h = Harness(initial = "ab")
        h.type("ka")
        assertEquals("abか", h.editor.text.toString())
        h.now = 3_000L
        h.engine.compositionRegion(-1, -1, 0, 0)
        assertEquals("abか", h.editor.text.toString())
        assertEquals(-1, h.editor.composingStart)
        assertTrue(h.engineUnderTest.calls.contains("revert"))
        assertTrue(h.engineUnderTest.calls.contains("resetContext"))
        assertTrue(h.shownWords().isEmpty())
    }

    @Test fun enterWhileComposingCommitsAndAddsNoNewline() {
        val h = Harness(multiline = true)
        h.type("ka")
        h.engine.enter()
        assertEquals("か", h.editor.text.toString())
        assertFalse(h.editor.text.contains("\n"))
        assertEquals(-1, h.editor.composingStart)
        assertTrue(h.engineUnderTest.calls.contains("submit"))
    }

    @Test fun spaceWithNothingComposingOnJapaneseIsPlainAndDoubleSpaceNeverMakesAFullStop() {
        val h = Harness()
        h.engine.space()
        h.engine.space()
        assertEquals("  ", h.editor.text.toString())
        assertFalse(h.editor.text.contains("."))
        assertTrue(h.shownWords().isEmpty())
        assertTrue(h.engineUnderTest.calls.isEmpty())
    }

    @Test fun aDictationStartCommitsTheCompositionFirst() {
        val log = ArrayList<String>()
        val h = Harness(log = log, composer = FakeComposer(FakeEngine(log)))
        h.type("ka")
        h.engine.clearForDictation()
        assertEquals("か", h.editor.text.toString())
        assertEquals(-1, h.editor.composingStart)
        assertTrue(h.engineUnderTest.calls.contains("submit"))
        assertTrue(log.indexOf("engine:submit") in 0 until log.indexOf("commit:か"))
    }

    @Test fun aDictationInsertCommitsTheCompositionBeforeItsText() {
        val log = ArrayList<String>()
        val h = Harness(log = log, composer = FakeComposer(FakeEngine(log)))
        h.type("ka")
        h.engine.insertDictation("hello", "en")
        val text = h.editor.text.toString()
        assertTrue(text.startsWith("か"))
        assertTrue(text.endsWith("hello"))
        assertEquals(-1, h.editor.composingStart)
        val submitted = log.indexOf("engine:submit")
        val dictated = log.indexOfFirst { it.startsWith("commit:") && it.contains("hello") }
        assertTrue(submitted in 0 until dictated)
    }

    @Test fun flipLanguageCommitsTheCompositionFirst() {
        val log = ArrayList<String>()
        val h = Harness(log = log, composer = FakeComposer(FakeEngine(log)))
        h.type("ka")
        // What HexKeyboard.flipLanguage does: settle Japanese, then switch the layout.
        h.engine.settleJapanese()
        h.layout = flipped(h.layout).layout!!
        assertEquals("か", h.editor.text.toString())
        assertEquals(-1, h.editor.composingStart)
        assertTrue(h.engineUnderTest.calls.contains("submit"))
        assertTrue(log.indexOf("engine:submit") in 0 until log.indexOf("commit:か"))
    }

    @Test fun theHexMenuCommitsTheCompositionFirst() {
        val h = Harness()
        h.type("ka")
        h.engine.menuOpened()
        assertEquals("か", h.editor.text.toString())
        assertEquals(-1, h.editor.composingStart)
        assertTrue(h.engineUnderTest.calls.contains("submit"))
    }

    @Test fun theSymbolsPageCommitsTheCompositionFirst() {
        val h = Harness()
        h.type("ka")
        h.engine.mode()
        assertEquals("か", h.editor.text.toString())
        assertEquals(-1, h.editor.composingStart)
        assertTrue(h.engineUnderTest.calls.contains("submit"))
        val calls = h.engineUnderTest.calls.size
        h.engine.moreSymbols()
        assertEquals(calls, h.engineUnderTest.calls.size)
        assertEquals("か", h.editor.text.toString())
    }

    @Test fun aPasteCommitsTheCompositionFirst() {
        val log = ArrayList<String>()
        val h = Harness(log = log, composer = FakeComposer(FakeEngine(log)))
        h.type("ka")
        // What HexKeyboard.pasteCopied does: settle Japanese, commit the clipboard text, tell the engine it was pasted.
        h.engine.settleJapanese()
        h.editor.commit("paste")
        h.engine.pasted()
        assertEquals("かpaste", h.editor.text.toString())
        assertEquals(-1, h.editor.composingStart)
        assertTrue(h.engineUnderTest.calls.contains("submit"))
        assertTrue(log.indexOf("engine:submit") in 0 until log.indexOf("commit:か"))
        assertTrue(log.indexOf("commit:か") < log.indexOf("commit:paste"))
    }

    @Test fun switchingKeyboardsCommitsTheCompositionFirst() {
        val h = Harness()
        h.type("ka")
        // What HexKeyboard.nextIme does, and what the leaving field then sees.
        h.engine.settleJapanese()
        h.engine.leave()
        assertEquals("か", h.editor.text.toString())
        assertEquals(-1, h.editor.composingStart)
        assertTrue(h.engineUnderTest.calls.contains("submit"))
    }

    @Test fun leavingTheFieldCommitsTheCompositionAsTyped() {
        val log = ArrayList<String>()
        val h = Harness(log = log, composer = FakeComposer(FakeEngine(log)))
        h.type("ka")
        h.engine.leave()
        assertEquals("か", h.editor.text.toString())
        assertEquals(-1, h.editor.composingStart)
        assertTrue(h.engineUnderTest.calls.contains("submit"))
        assertTrue(h.engineUnderTest.calls.contains("resetContext"))
        assertTrue(log.indexOf("engine:submit") in 0 until log.indexOf("commit:か"))
    }

    @Test fun switchingFieldsCommitsTheCompositionAsTyped() {
        val h = Harness()
        h.type("ka")
        h.engine.startInput(EditorInfo().apply {
            inputType = InputType.TYPE_CLASS_TEXT
            initialSelStart = 1
            initialSelEnd = 1
        })
        assertEquals("か", h.editor.text.toString())
        assertEquals(-1, h.editor.composingStart)
        assertTrue(h.engineUnderTest.calls.contains("submit"))
        assertTrue(h.engineUnderTest.calls.contains("resetContext"))
    }

    // The candidate window, its pages and categories, picking by id, the 変換 key and its hold.

    @Test fun theStripKeepsItsSlotsWhileTheWindowListsAllOfMozcsCandidatesInPages() {
        val h = Harness(composer = FakeComposer(FakeEngine(wide = true)))
        h.type("ka")
        // The strip keeps showing three (SLOTS) of the 40; the first two are the same word with their own ids.
        assertEquals(3, h.slots.filterNotNull().size)
        assertEquals(listOf("日本", "日本", "語3"), h.shownWords())
        assertEquals(listOf(101, 100, 102), h.slots.filterNotNull().map { it.id })
        h.engine.openJapaneseCandidates()
        val opened = h.window!!
        assertEquals(40, opened.candidates.size)
        assertEquals(CandidateCategory.Prediction, opened.category)
        assertEquals(7, opened.pageCount)
        assertEquals(listOf(0, 1, 2, 3, 4, 5), opened.pageItems.map { it.index })
        // Mozc's focused candidate and its annotation come through.
        assertEquals(0, opened.focused)
        assertEquals("カタカナ", opened.candidates[0].description)
        assertEquals("1", opened.candidates[0].shortcut)
        // ▶ turns a page; the last page holds the remaining four, and paging stops at both ends.
        h.engine.pageJapaneseCandidates(1)
        assertEquals(1, h.window!!.page)
        assertEquals("語7", h.window!!.pageItems.first().value.text)
        assertEquals(6, h.window!!.pageItems.first().index)
        h.engine.pageJapaneseCandidates(99)
        assertEquals(6, h.window!!.page)
        assertEquals(listOf(36, 37, 38, 39), h.window!!.pageItems.map { it.index })
        h.engine.pageJapaneseCandidates(-99)
        assertEquals(0, h.window!!.page)
    }

    @Test fun theWindowCommitsTheFocusedCandidatesIdByMozcId() {
        val h = Harness(composer = FakeComposer(FakeEngine(wide = true)))
        h.type("ka")
        h.engine.openJapaneseCandidates()
        // Space steps Mozc's conversion while the window stays open and follows the focused candidate.
        h.engine.space()
        assertEquals("日本", h.editor.text.toString())
        assertEquals(CandidateCategory.Conversion, h.window!!.category)
        repeat(4) { h.engine.space() }
        assertEquals(4, h.window!!.focused)
        val focused = h.window!!.candidates[h.window!!.focused]
        assertEquals(104, focused.id)
        h.engine.pickJapaneseCandidate(focused.id)
        assertEquals("pick 104", h.engineUnderTest.calls.last())
        assertEquals("語5", h.editor.text.toString())
        assertEquals(-1, h.editor.composingStart)
        assertNull(h.window)
        assertTrue(h.shownWords().isEmpty())
    }

    @Test fun aStripTapSendsTheCandidatesIdSoADuplicatePicksItsOwnEntry() {
        val h = Harness(composer = FakeComposer(FakeEngine(wide = true)))
        h.type("ka")
        // Both slots show 日本; the first slot shown is Mozc's second candidate, id 101.
        assertEquals(listOf("日本", "日本", "語3"), h.shownWords())
        assertEquals(101, h.slots.filterNotNull()[0].id)
        h.engine.pickSuggestion("日本", 101)
        assertEquals("pick 101", h.engineUnderTest.calls.last())
        assertEquals("日本", h.editor.text.toString())
        // The window sends ids the same way: its second 日本 is id 101, the first id 100.
        val h2 = Harness(composer = FakeComposer(FakeEngine(wide = true)))
        h2.type("ka")
        h2.engine.openJapaneseCandidates()
        assertEquals("日本", h2.window!!.candidates[0].text)
        assertEquals("日本", h2.window!!.candidates[1].text)
        h2.engine.pickJapaneseCandidate(101)
        assertEquals("pick 101", h2.engineUnderTest.calls.last())
    }

    @Test fun closingTheWindowWithoutChoosingKeepsTheComposition() {
        val h = Harness(composer = FakeComposer(FakeEngine(wide = true)))
        h.type("ka")
        h.engine.openJapaneseCandidates()
        assertTrue(h.window != null)
        val before = h.engineUnderTest.calls.toList()
        h.engine.closeJapaneseCandidates()
        assertNull(h.window)
        // No SUBMIT_CANDIDATE, submit, enter or revert: the composition and its strip stay.
        assertEquals(before, h.engineUnderTest.calls)
        assertEquals("か", h.editor.text.toString())
        assertTrue(h.editor.composingStart >= 0)
        assertTrue(h.shownWords().isNotEmpty())
        // Space still converts it afterwards.
        h.engine.space()
        assertEquals("日本", h.editor.text.toString())
    }

    @Test fun theConversionKeyConvertsAndStepsWhileComposingAndTypesNothingOtherwise() {
        val h = Harness()
        h.engine.henkan()
        assertEquals("", h.editor.text.toString())
        assertTrue(h.engineUnderTest.calls.isEmpty())
        h.type("ka")
        h.engine.henkan()
        assertEquals("火", h.editor.text.toString())
        assertEquals("space", h.engineUnderTest.calls.last())
        h.engine.henkan()
        assertEquals("日", h.editor.text.toString())
        // It steps round the list as Space does.
        h.engine.henkan()
        assertEquals("火", h.editor.text.toString())
    }

    @Test fun holdingTheConversionKeyCancelsTheComposition() {
        val h = Harness()
        h.type("ka")
        h.engine.openJapaneseCandidates()
        h.engine.cancelJapanese()
        assertEquals("revert", h.engineUnderTest.calls.last())
        assertEquals("", h.editor.text.toString())
        assertEquals(-1, h.editor.composingStart)
        assertTrue(h.shownWords().isEmpty())
        assertNull(h.window)
        // With nothing composing the key does nothing.
        val calls = h.engineUnderTest.calls.size
        h.engine.cancelJapanese()
        h.engine.henkan()
        assertEquals(calls, h.engineUnderTest.calls.size)
        assertEquals("", h.editor.text.toString())
    }

    @Test fun aKeyOrATapInTheFieldKeepsTheCompositionWhileTheWindowIsOpen() {
        val h = Harness(composer = FakeComposer(FakeEngine(wide = true)))
        h.type("ka")
        h.engine.openJapaneseCandidates()
        // A letter typed while the window is open closes the window and joins the composition.
        h.type("i")
        assertNull(h.window)
        assertTrue(h.editor.composingStart >= 0)
        assertEquals("かi", h.editor.text.toString())
        // A tap at the end of the composition (the field's report) keeps it, and the open window stays open.
        val h2 = Harness(composer = FakeComposer(FakeEngine(wide = true)))
        h2.type("ka")
        h2.engine.openJapaneseCandidates()
        h2.now = 3_000L
        h2.engine.compositionRegion(0, 1, 1, 1)
        assertTrue(h2.editor.composingStart >= 0)
        assertEquals("か", h2.editor.text.toString())
        assertTrue(h2.window != null)
        // Space converts while the window is open and the window follows Mozc's focused candidate.
        h2.engine.space()
        assertEquals(CandidateCategory.Conversion, h2.window!!.category)
        assertEquals(0, h2.window!!.focused)
        h2.engine.space()
        assertEquals(1, h2.window!!.focused)
        // Enter commits and the window goes.
        h2.engine.enter()
        assertNull(h2.window)
        assertTrue(h2.shownWords().isEmpty())
    }

    @Test fun digitsJoinTheCompositionAndConvertToFullWidthOrKanjiNumbers() {
        val h = Harness()
        h.typeSymbol("123")
        assertEquals("123", h.editor.text.toString())
        assertEquals(listOf("type 1", "type 2", "type 3"), h.engineUnderTest.calls)
        // The strip shows the likeliest word in the middle slot, the next to its left (as English's does).
        assertEquals(listOf("百二十三", "１２３"), h.shownWords())
        h.engine.space()
        assertEquals("１２３", h.editor.text.toString())
        h.engine.space()
        assertEquals("百二十三", h.editor.text.toString())
    }

    @Test fun aDigitInsideACompositionIsSentToMozcAndJoinsKana() {
        val h = Harness()
        h.typeSymbol("3")
        h.type("ji")
        assertEquals("3じ", h.editor.text.toString())
        assertTrue(h.engineUnderTest.calls.contains("type 3"))
        assertEquals("3じ", h.editor.composed.last())
    }

    @Test fun digitsWhereTheComposerIsntUsedTypeHalfWidthAsTheyAre() {
        // A password field never reaches Mozc; the number row and corner digits type half-width 4 5 6.
        val secure = Harness(secure = true)
        secure.typeSymbol("456")
        assertEquals("456", secure.editor.text.toString())
        assertTrue(secure.engineUnderTest.calls.isEmpty())
        assertEquals(-1, secure.editor.composingStart)
        // With Mozc unable to start, the same keys type as tapped and the strip says so once.
        val composer = FakeComposer(engine = null)
        val h = Harness(composer = composer)
        h.typeSymbol("12")
        assertEquals("12", h.editor.text.toString())
        assertEquals(1, h.notices.size)
    }

    @Test fun japaneseCommaAndPeriodCommitTheCompositionAndFollow() {
        val h = Harness()
        h.type("ka")
        assertEquals("か", h.editor.text.toString())
        h.typeSymbol("、")
        assertEquals("か、", h.editor.text.toString())
        assertEquals(-1, h.editor.composingStart)
        assertEquals("submit", h.engineUnderTest.calls.last())
        // With nothing composing, either mark goes straight in and Mozc isn't called.
        val before = h.engineUnderTest.calls.size
        h.typeSymbol("。")
        assertEquals("か、。", h.editor.text.toString())
        assertEquals(before, h.engineUnderTest.calls.size)
        assertEquals(-1, h.editor.composingStart)
    }

    @Test fun theConversionActionSendsTheDocumentedSpecialKey() {
        // The five conversions are Mozc's F6 to F10 special keys (24 to 28), mapped by its mobile keymap.
        assertEquals(listOf(24, 25, 26, 27, 28), JapaneseConvert.entries.map { it.specialKey })
        val h = Harness()
        h.type("ka")
        assertTrue(h.convert(JapaneseConvert.Katakana))
        assertEquals("convert Katakana 25", h.engineUnderTest.calls.last())
        assertEquals("カ", h.editor.text.toString())
        // Nothing composing: no conversion and no engine call.
        val calls = h.engineUnderTest.calls.size
        assertFalse(h.convert(JapaneseConvert.Hiragana))
        assertEquals(calls, h.engineUnderTest.calls.size)
    }

    @Test fun theModeKeySwitchesTheKeysBetweenRomajiAndJisKanaAndShowsTheMode() {
        val h = Harness()
        assertEquals(JapaneseInputMode.Romaji, h.page?.japaneseMode)
        assertEquals("A", h.page?.japaneseMode?.label)
        assertEquals(JapaneseInputMode.Romaji, h.preferences.japaneseInput)
        h.type("t")
        assertEquals("t", h.editor.text.toString())
        // The switch commits what is being composed as it stood (the engine's submit), then asks Mozc for the kana
        // table (46, FIFTY_KEYS_TO_HIRAGANA), putting the page on かな so the key reads あ.
        h.engine.toggleJapaneseInput()
        assertEquals(listOf("type t", "submit", "useTable 46"), h.engineUnderTest.calls)
        assertEquals(JapaneseInputMode.Kana, h.page?.japaneseMode)
        assertEquals("あ", h.page?.japaneseMode?.label)
        assertEquals(JapaneseInputMode.Kana, h.preferences.japaneseInput)
        // t is か (the kana at t's JIS kana position) and goes to Mozc as that kana.
        h.type("t")
        assertEquals("tか", h.editor.text.toString())
        assertEquals("type か", h.engineUnderTest.calls.last())
        // Back to romaji: the QWERTY table again (20), and t is t.
        h.engine.settleJapanese()
        h.engine.toggleJapaneseInput()
        assertEquals("A", h.page?.japaneseMode?.label)
        assertEquals("useTable 20", h.engineUnderTest.calls.last())
        h.type("t")
        assertEquals("tかt", h.editor.text.toString())
        assertEquals("type t", h.engineUnderTest.calls.last())
    }

    @Test fun theModeIsKeptInTheTypingPreferencesAcrossFieldsAndOnlyTheJapaneseLayoutUsesIt() {
        val prefs = MemoryPrefs()
        val first = Harness(prefs = prefs)
        first.engine.toggleJapaneseInput()
        assertEquals(JapaneseInputMode.Kana, TypingPreferences(prefs).japaneseInput)
        // A fresh engine reading the same typing preferences (another field, or after a restart) comes back in かな,
        // and its first session asks for the kana table.
        val second = Harness(prefs = prefs)
        assertEquals(JapaneseInputMode.Kana, second.page?.japaneseMode)
        second.type("q")
        assertEquals("た", second.editor.text.toString())
        assertEquals(listOf("useTable 46", "type た"), second.engineUnderTest.calls)
        // English has no mode key (its page is not 日本語's letters) and never touches the mode: a key types as it would
        // and the Japanese layout's choice is left as it was.
        val englishDecoder = lazy { SpatialDecoder(TypingModel.file(File("src/main/assets/typing/en.hextm"), "en")) }
        val english = Harness(prefs = prefs, layout = Spoken.English, decoder = { englishDecoder.value })
        assertFalse(english.page?.japaneseLetters == true)
        english.engine.toggleJapaneseInput()
        assertEquals(JapaneseInputMode.Kana, TypingPreferences(prefs).japaneseInput)
        english.type("k")
        assertEquals("k", english.editor.text.toString())
        assertTrue(english.engineUnderTest.calls.none { it.startsWith("useTable") })
    }

    @Test fun kanaModeUsesTheKanaAtEachKeysJisPositionAndRomajiModeTheLetter() {
        val h = Harness()
        h.engine.toggleJapaneseInput()
        h.type("qwne")
        assertEquals("たてみい", h.editor.text.toString())
        assertEquals(listOf("type た", "type て", "type み", "type い"),
            h.engineUnderTest.calls.filter { it.startsWith("type ") })
        h.engine.toggleJapaneseInput()
        assertEquals("たてみい", h.editor.text.toString())
        h.type("k")
        assertEquals("たてみいk", h.editor.text.toString())
        assertEquals("type k", h.engineUnderTest.calls.last())
    }

    // Labs › Keyboard › Japanese predictions: Mozc's zero-query suggestions in the strip while nothing is composed.

    @Test fun japanesePredictionsShowWhenTheFieldOpensAndAgainAfterACommit() {
        val h = Harness(initial = "あけまして", predictions = true)
        // The field opens with text before the cursor: Mozc is asked for its predictions for that text
        // (SessionCommand.REQUEST_NWP with Context.preceding_text), and the strip shows the first three.
        assertEquals(listOf("predict あけまして"), h.engineUnderTest.calls)
        assertEquals(listOf("おめでとうございます", "あけましておめでとう", "明けましておめでとう"), h.shownWords())
        assertEquals(listOf(902, 901, 903), h.slots.filterNotNull().map { it.id })
        assertEquals(Suggestion.SLOTS, h.slots.size)
        assertEquals(-1, h.editor.composingStart)
        // A letter starts a composition: Mozc's candidates for it replace the predictions, as before, and no
        // prediction is asked for while something is being written.
        h.type("ka")
        assertEquals("あけましてか", h.editor.text.toString())
        assertEquals(listOf("日", "火"), h.shownWords())
        assertEquals(1, h.engineUnderTest.calls.count { it.startsWith("predict") })
        // Enter commits it: Mozc is asked again, for the text now before the cursor, and the strip predicts again.
        h.engine.enter()
        assertEquals("あけましてか", h.editor.text.toString())
        assertEquals("predict あけましてか", h.engineUnderTest.calls.last())
        assertEquals(listOf("おめでとうございます", "あけましておめでとう", "明けましておめでとう"), h.shownWords())
        // A candidate picked after Space commits too, and the predictions are refreshed for the longer text.
        h.type("ki")
        h.engine.space()
        h.engine.pickSuggestion("木")
        assertEquals("あけましてか木", h.editor.text.toString())
        assertEquals("predict あけましてか木", h.engineUnderTest.calls.last())
        assertEquals(listOf(902, 901, 903), h.slots.filterNotNull().map { it.id })
    }

    @Test fun aTapOnAPredictionTypesItsIdWithNoSpaceAfterItAndDeleteIsPlain() {
        val h = Harness(initial = "あけまして", predictions = true)
        assertEquals(listOf(902, 901, 903), h.slots.filterNotNull().map { it.id })
        h.engine.pickSuggestion("おめでとうございます", 902)
        // Mozc's id for that prediction goes back as SUBMIT_CANDIDATE, and nothing follows the word.
        assertEquals("pick 902", h.engineUnderTest.calls[h.engineUnderTest.calls.size - 2])
        assertEquals("あけましておめでとうございます", h.editor.text.toString())
        assertEquals(-1, h.editor.composingStart)
        // Mozc is asked again for the text now before the cursor.
        assertEquals("predict あけましておめでとうございます", h.engineUnderTest.calls.last())
        assertEquals(listOf(902, 901, 903), h.slots.filterNotNull().map { it.id })
        // Delete after a prediction is an ordinary Delete: no UNDO of a conversion, one character gone, strip clear.
        h.engine.delete()
        assertEquals("あけましておめでとうございま", h.editor.text.toString())
        assertTrue(h.engineUnderTest.calls.none { it == "undo" || it.startsWith("undo ") })
        assertTrue(h.shownWords().isEmpty())
    }

    @Test fun aLetterReplacesThePredictionsWithTheCompositionsCandidates() {
        val h = Harness(initial = "あけまして", predictions = true)
        assertEquals(listOf("おめでとうございます", "あけましておめでとう", "明けましておめでとう"), h.shownWords())
        h.type("ka")
        assertEquals(listOf("日", "火"), h.shownWords())
        assertTrue(h.slots.filterNotNull().all { it.id in listOf(1, 2) })
        assertEquals(1, h.engineUnderTest.calls.count { it.startsWith("predict") })
    }

    @Test fun withTheLabOffNoPredictionIsAskedAndTheStripStaysAsItWas() {
        assertFalse(TypingPreferences(MemoryPrefs()).japanesePredictions)
        val composer = FakeComposer(FakeEngine())
        val h = Harness(initial = "あけまして", composer = composer)
        // Opening the field asks Mozc nothing (it has not even started) and the strip is empty, as before.
        assertTrue(h.engineUnderTest.calls.isEmpty())
        assertEquals(0, composer.opened)
        assertTrue(h.shownWords().isEmpty())
        // A commit asks nothing either and shows nothing.
        h.type("ka")
        h.engine.enter()
        assertEquals("あけましてか", h.editor.text.toString())
        assertTrue(h.engineUnderTest.calls.none { it.startsWith("predict") })
        assertTrue(h.shownWords().isEmpty())
    }

    @Test fun aPasswordFieldGetsNoPredictions() {
        val h = Harness(initial = "secret", secure = true, predictions = true)
        assertTrue(h.engineUnderTest.calls.none { it.startsWith("predict") })
        assertEquals(0, h.opened)
        assertTrue(h.shownWords().isEmpty())
    }

    @Test fun predictionsStayOffInEmailUrlTerminalNumberFieldsTheSymbolPageAndTheHardwareStrip() {
        // Email, URL, terminal and number fields never ask Mozc.
        val email = Harness(initial = "a@b.c", predictions = true,
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        val url = Harness(initial = "example.com", predictions = true,
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val terminal = Harness(initial = "ls", predictions = true, inputType = InputType.TYPE_NULL)
        val number = Harness(predictions = true, inputType = InputType.TYPE_CLASS_NUMBER)
        for (h in listOf(email, url, terminal, number)) {
            assertTrue(h.engineUnderTest.calls.none { it.startsWith("predict") })
            assertTrue(h.shownWords().isEmpty())
        }
        // The hardware keyboard's strip has no keys to type 日本語 on: none there either.
        val hardware = Harness(initial = "あけまして", predictions = true, hardware = true)
        assertTrue(hardware.engineUnderTest.calls.none { it.startsWith("predict") })
        assertTrue(hardware.shownWords().isEmpty())
        // The ?123 page clears them, and coming back to the letters asks for none.
        val h = Harness(initial = "あけまして", predictions = true)
        assertEquals(3, h.shownWords().size)
        h.engine.mode()
        assertTrue(h.shownWords().isEmpty())
        h.engine.letters()
        assertTrue(h.shownWords().isEmpty())
        assertTrue(h.engineUnderTest.calls.none { it.startsWith("predict") && it != "predict あけまして" })
    }

    @Test fun englishSuggestionsAndJapanesePredictionsNeverMix() {
        val englishDecoder = lazy { SpatialDecoder(TypingModel.file(File("src/main/assets/typing/en.hextm"), "en")) }
        fun englishTurn() = Harness(layout = Spoken.English, decoder = { englishDecoder.value }, predictions = true,
            typing = "en").also { it.type("hel") }
        val before = englishTurn()
        val english = before.shownWords()
        assertTrue(english.isNotEmpty())
        assertTrue(before.slots.filterNotNull().all { it.id == null })
        assertTrue(english.none { it in JapanesePredictionsOfFake })
        assertTrue(before.engineUnderTest.calls.none { it.startsWith("predict") })
        // A Japanese turn: Mozc's predictions, each with its id, and no English word among them.
        val japanese = Harness(initial = "私は", predictions = true)
        assertEquals(listOf("おめでとうございます", "あけましておめでとう", "明けましておめでとう"), japanese.shownWords())
        assertTrue(japanese.slots.filterNotNull().all { it.id != null })
        assertTrue(japanese.shownWords().none { it in english })
        // English again after it: the model's own suggestions, with no Mozc id and nothing from 日本語.
        val after = englishTurn()
        assertTrue(after.shownWords().isNotEmpty())
        assertTrue(after.slots.filterNotNull().all { it.id == null })
        assertTrue(after.shownWords().none { it in JapanesePredictionsOfFake })
        assertTrue(after.engineUnderTest.calls.none { it.startsWith("predict") })
    }

    private class Harness(
        initial: String = "",
        var layout: Spoken = Spoken.Japanese,
        secure: Boolean = false,
        multiline: Boolean = false,
        prefs: MemoryPrefs = MemoryPrefs(),
        decoder: ((String) -> ly.anoma.hex.typing.SpatialDecoder)? = null,
        val log: MutableList<String> = ArrayList(),
        composer: FakeComposer? = null,
        predictions: Boolean = false,
        inputType: Int? = null,
        hardware: Boolean = false,
        typing: String? = null,
    ) {
        val preferences = TypingPreferences(prefs).also { it.japanesePredictions = predictions }
        val fake: FakeComposer = composer ?: FakeComposer(FakeEngine(log))
        var now = 1_000L
        val engineUnderTest: FakeEngine get() = fake.engine!!
        val editor = ComposingEditor(initial, log)
        val notices = ArrayList<JapaneseProblem>()
        var slots: List<Suggestion?> = emptyList()
        var window: CandidateWindow? = null
        var page: KeyboardPage? = null
        val engine = KeyboardEngine(
            target = editor,
            feedback = preferences,
            layoutLanguage = { layout },
            typingLanguage = { typing },
            loadDecoder = decoder ?: { error("Japanese has no typing model") },
            clock = { now },
            main = null,
            japanese = { JapaneseInput(fake, clock = { now }) },
            hardwareKeyboard = { hardware },
        ).also {
            it.surface = object : KeyboardSurface {
                override fun showPage(page: KeyboardPage) { this@Harness.page = page }
                override fun shown(slots: List<Suggestion?>) { this@Harness.slots = slots }
                override fun undoDictation(shown: Boolean) {}
                override fun japaneseNotice(problem: JapaneseProblem) { notices += problem }
                override fun japaneseCandidates(window: CandidateWindow?) { this@Harness.window = window }
            }
            it.startInput(EditorInfo().apply {
                val flags = (if (secure) InputType.TYPE_TEXT_VARIATION_PASSWORD else 0) or
                    (if (multiline) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0)
                this.inputType = inputType ?: (InputType.TYPE_CLASS_TEXT or flags or
                    (if (!secure && !multiline) InputType.TYPE_TEXT_FLAG_CAP_SENTENCES else 0))
                initialSelStart = initial.length
                initialSelEnd = initial.length
            })
            it.configureTyping()
        }
        /** How many times the composer was opened ([FakeComposer.open]). */
        val opened get() = fake.opened
        private val grid = KeyGrid(mapOf('k' to KeyPoint(20.0, 28.0), 'a' to KeyPoint(30.0, 28.0)), 40.0, 56.0)

        fun type(letters: String) { for (c in letters) engine.letter(c.toString(), 0.0, 0.0, grid) }

        /** A digit or mark typed from a key that isn't a letter's ([KeyboardEngine.type]), one key at a time. */
        fun typeSymbol(text: String) { for (c in text) engine.type(c.toString()) }

        fun convert(action: JapaneseConvert) = engine.japaneseConvert(action)

        fun shownWords(): List<String> = slots.filterNotNull().map { it.text }
    }

    /** A stand-in for Mozc: romaji pairs become kana, space steps through a small candidate list, and a pick, Enter
     * or submit types what is chosen. Records the calls it gets. [undo] puts back the hiragana reading from before the
     * commit, as the engine's contract says, with the committed text's length to delete first. */
    private class FakeEngine(private val log: MutableList<String>? = null, private val wide: Boolean = false) : JapaneseEngine {
        val calls = ArrayList<String>()
        private val pending = StringBuilder()
        private var composed = ""
        private var choice = -1
        private var undoPending: String? = null
        private var undoComposed: String? = null
        private var undoCommitted: String? = null
        private var hasUndo = false
        private val pairs = mapOf("ka" to "か", "ki" to "き", "ji" to "じ", "ni" to "に", "ho" to "ほ", "go" to "ご")
        private val words = mapOf("か" to listOf("火", "日"), "き" to listOf("木", "気"),
            "にほんご" to listOf("日本語", "二本語", "日本後"), "123" to listOf("１２３", "百二十三"))
        /** Mozc's zero-query suggestions for the text before the cursor ([predict]): four of them, so the strip shows
         * the first [Suggestion.SLOTS] and drops the rest, each with its own id. */
        val zeroQuery = listOf(
            JapaneseEngine.Candidate(901, "あけましておめでとう"), JapaneseEngine.Candidate(902, "おめでとうございます"),
            JapaneseEngine.Candidate(903, "明けましておめでとう"), JapaneseEngine.Candidate(904, "新年おめでとう"))
        // Wide mode: 40 candidates for か, 日本 twice with its own id each ([0] also annotated カタカナ), and Mozc's
        // category PREDICTION before a conversion and CONVERSION once Space stepped into the list.
        private val wideList: List<JapaneseEngine.Candidate> = (0 until 40).map { i ->
            JapaneseEngine.Candidate(100 + i, if (i == 0 || i == 1) "日本" else "語${i + 1}",
                description = if (i == 0) "カタカナ" else null, shortcut = if (i == 0) "1" else null)
        }

        private fun record(call: String) { calls += call; log?.add("engine:$call") }

        private fun candidates(): List<String> = words[composed] ?: listOf(composed)
        private fun list(): List<JapaneseEngine.Candidate> =
            if (wide) wideList else candidates().mapIndexed { i, word -> JapaneseEngine.Candidate(i + 1, word) }
        private fun state(committed: String? = null): JapaneseEngine.Shown {
            val text = if (choice >= 0) list()[choice].text else composed + pending
            val list = if (composed.isEmpty() && pending.isEmpty()) emptyList() else list()
            val focused = (if (choice >= 0) choice else 0).coerceIn(0, maxOf(0, list.size - 1))
            val category = if (wide && choice < 0) CandidateCategory.Prediction else CandidateCategory.Conversion
            return JapaneseEngine.Shown(committed, text, text.length, list, true, focused = focused, category = category)
        }

        override fun type(c: Char): JapaneseEngine.Shown {
            record("type $c")
            // かな mode: Mozc's 50keys-hiragana table composes each kana typed as it stands.
            if (c in '\u3041'..'\u3096') {
                composed += c
                choice = -1
                return state()
            }
            pending.append(c)
            // Mozc keeps a digit in the composition as typed; kana after it join the same composition.
            if (c in '0'..'9') {
                while (pending.isNotEmpty() && pending[0] in '0'..'9') { composed += pending[0]; pending.deleteCharAt(0) }
                choice = -1
                return state()
            }
            // Romaji pairs, with a lone n before a consonant as ん ("nihongo" is にほんご).
            while (true) {
                val text = pending.toString()
                val kana = pairs[text]
                if (kana != null) { pending.clear(); composed += kana; choice = -1; break }
                if (text.length == 2 && text[0] == 'n' && text[1] !in "aiueo") {
                    composed += "ん"; pending.deleteCharAt(0); choice = -1
                } else break
            }
            return state()
        }

        override fun useTable(romanjiTable: Int) { record("useTable $romanjiTable") }

        /** SessionCommand.REQUEST_NWP: Mozc's suggestions for [precedingText] as the text before the cursor, or none
         * when there is no text before it (the zero-query dictionary needs a key). */
        override fun predict(precedingText: String): JapaneseEngine.Shown? {
            record("predict $precedingText")
            if (precedingText.isEmpty()) return null
            return JapaneseEngine.Shown(null, "", 0, zeroQuery, true, category = CandidateCategory.Prediction)
        }

        override fun space(): JapaneseEngine.Shown {
            record("space")
            if (composed.isEmpty()) return state()
            choice = if (choice < 0) 0 else (choice + 1) % list().size
            return state()
        }

        override fun enter(): JapaneseEngine.Shown {
            record("enter")
            return commit(if (choice >= 0) list()[choice].text else composed)
        }

        override fun backspace(): JapaneseEngine.Shown {
            record("backspace")
            when {
                pending.isNotEmpty() -> pending.deleteCharAt(pending.length - 1)
                choice >= 0 -> choice = -1
                else -> composed = composed.substring(0, maxOf(0, composed.length - 1))
            }
            return state()
        }

        override fun submit(): JapaneseEngine.Shown {
            record("submit")
            return commit(if (choice >= 0) list()[choice].text else composed + pending)
        }

        override fun pick(id: Int): JapaneseEngine.Shown {
            record("pick $id")
            zeroQuery.lastOrNull { it.id == id }?.let { return commit(it.text) }
            return commit(list().firstOrNull { it.id == id }?.text ?: composed)
        }

        /** Mozc's F6 to F10 keys: the special key the keyboard sent ([action]'s specialKey) converts the composition,
         * which here commits it (katakana for か). */
        override fun convert(action: JapaneseConvert): JapaneseEngine.Shown {
            record("convert ${action.name} ${action.specialKey}")
            val text = composed + pending
            return commit(if (action == JapaneseConvert.Katakana) text.replace('か', 'カ') else text)
        }

        override fun undo(): JapaneseEngine.Shown? {
            record("undo")
            if (!hasUndo) return JapaneseEngine.Shown(null, "", 0, emptyList(), true)
            val committed = undoCommitted.orEmpty()
            pending.setLength(0); pending.append(undoPending.orEmpty())
            composed = undoComposed.orEmpty()
            choice = -1
            hasUndo = false
            val text = composed + pending
            val list = if (text.isEmpty()) emptyList() else list()
            return JapaneseEngine.Shown(null, text, text.length, list, true,
                committed.codePointCount(0, committed.length))
        }

        override fun revert() { record("revert"); pending.clear(); composed = ""; choice = -1 }
        override fun resetContext() { record("resetContext"); pending.clear() }

        private fun commit(text: String): JapaneseEngine.Shown {
            undoPending = pending.toString()
            undoComposed = composed
            undoCommitted = text
            hasUndo = true
            pending.clear(); composed = ""; choice = -1
            return JapaneseEngine.Shown(text, "", 0, emptyList(), true)
        }
    }

    private class FakeComposer(
        val engine: FakeEngine?,
        private val failure: JapaneseProblem? = null,
    ) : JapaneseComposer {
        var warmed = 0
        var opened = 0
        override val problem: JapaneseProblem?
            get() = failure ?: if (engine == null) JapaneseProblem.Unavailable("libmozc.so didn't load") else null

        override fun warm() { warmed++ }
        override fun open(): JapaneseEngine? { opened++; return engine }
    }

    /** An editor with a composing region, as Android's InputConnection keeps one. */
    private class ComposingEditor(initial: String, private val log: MutableList<String>? = null) : KeyboardTextTarget {
        val text = StringBuilder(initial)
        var cursor = initial.length
        var composingStart = -1
        var composingEnd = -1
        val composed = ArrayList<String>()
        override val connected = true
        override fun before(length: Int) = text.substring(0, cursor).takeLast(length)
        override fun after(length: Int) = text.substring(cursor, minOf(text.length, cursor + length))
        override fun selected() = ""
        override fun capsMode(mask: Int) = mask
        private fun put(value: String) {
            val lo = if (composingStart >= 0) composingStart else cursor
            val hi = if (composingStart >= 0) composingEnd else cursor
            text.replace(lo, hi, value)
            cursor = lo + value.length
        }
        override fun commit(text: String): Boolean { log?.add("commit:$text"); put(text); finishComposing(); return true }
        override fun compose(text: String): Boolean {
            log?.add("compose:$text")
            val lo = if (composingStart >= 0) composingStart else cursor
            put(text); composingStart = lo; composingEnd = lo + text.length; composed += text
            return true
        }
        override fun finishComposing() { composingStart = -1; composingEnd = -1 }
        override fun deleteBefore(length: Int): Boolean {
            log?.add("delete:$length")
            val lo = (cursor - length).coerceAtLeast(0)
            text.delete(lo, cursor); cursor = lo; finishComposing()
            return true
        }
        override fun deleteCodePointsBefore(count: Int): Boolean {
            var idx = cursor
            repeat(count) { if (idx > 0) idx = Character.offsetByCodePoints(text, idx, -1) }
            return deleteBefore(cursor - idx)
        }
        override fun beginBatch() {}
        override fun endBatch() {}
        override fun setSelection(start: Int, end: Int) = true
        override fun performEditorAction(id: Int) = true
        override fun defaultEditorAction() = true
        override fun sendKey(code: Int) {}
    }

    private class MemoryPrefs : SharedPreferences {
        private val map = HashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = HashMap(map)
        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (map[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val edits = HashMap<String, Any?>()
            override fun putString(key: String?, value: String?) = apply { if (key != null) edits[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) edits[key] = values?.toSet() }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) edits[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) edits[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) edits[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) edits[key] = value }
            override fun remove(key: String?) = apply { if (key != null) edits.remove(key) }
            override fun clear() = apply { edits.clear() }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() { map.putAll(edits) }
        }
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }
}
