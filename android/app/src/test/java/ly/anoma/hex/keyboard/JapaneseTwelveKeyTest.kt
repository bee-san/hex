package ly.anoma.hex.keyboard

import android.content.SharedPreferences
import android.text.InputType
import android.view.inputmethod.EditorInfo
import ly.anoma.hex.keyboard.japanese.Flick
import ly.anoma.hex.keyboard.japanese.FlickedPin
import ly.anoma.hex.keyboard.japanese.JapaneseComposer
import ly.anoma.hex.keyboard.japanese.JapaneseConvert
import ly.anoma.hex.keyboard.japanese.JapaneseEngine
import ly.anoma.hex.keyboard.japanese.JapaneseInput
import ly.anoma.hex.keyboard.japanese.JapaneseProblem
import ly.anoma.hex.keyboard.japanese.JapaneseTwelveKey
import ly.anoma.hex.keyboard.japanese.flipped
import ly.anoma.hex.speech.DictationLanguage
import ly.anoma.hex.speech.Spoken
import ly.anoma.hex.speech.typingLayout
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

/** Labs › Keyboard › Japanese 12-key layout: Gboard's 12 キー flick board (あ か さ / た な は / ま や ら / 大⇔小 わ 、。),
 * the Mozc FLICK_TO_HIRAGANA key each tap and flick sends, the flick decision, and the board typing through the same
 * composer as 日本語 (a fake engine in place of Mozc). */
class JapaneseTwelveKeyTest {
    /** Every key's label and what it types on a tap and on each flick, with the key code [JapaneseTwelveKey] sends Mozc
     * for it (Mozc's src/data/preedit/flick-hiragana.tsv inputs). */
    private val board = listOf(
        Triple("あ", listOf("あ" to '1', "い" to '_', "う" to ';', "え" to ':', "お" to '@'), null),
        Triple("か", listOf("か" to '2', "き" to 'a', "く" to 'b', "け" to 'c', "こ" to '|'), null),
        Triple("さ", listOf("さ" to '3', "し" to 'd', "す" to 'e', "せ" to 'f', "そ" to '~'), null),
        Triple("た", listOf("た" to '4', "ち" to 'g', "つ" to 'h', "て" to 'i', "と" to '$'), null),
        Triple("な", listOf("な" to '5', "に" to 'j', "ぬ" to 'k', "ね" to 'l', "の" to '%'), null),
        Triple("は", listOf("は" to '6', "ひ" to 'm', "ふ" to 'n', "へ" to 'o', "ほ" to '&'), null),
        Triple("ま", listOf("ま" to '7', "み" to 'p', "む" to 'q', "め" to 'r', "も" to 's'), null),
        Triple("や", listOf("や" to '8', "（" to 't', "ゆ" to 'u', "）" to 'v', "よ" to '^'), null),
        Triple("ら", listOf("ら" to '9', "り" to 'w', "る" to 'x', "れ" to 'y', "ろ" to 'z'), null),
        Triple("わ", listOf("わ" to '0', "を" to '+', "ん" to '/', "ー" to '-', "〜" to '<'), null),
        Triple("大⇔小", listOf("大⇔小" to '*', "゛" to '[', "小" to '`', "゜" to ']'), null),
        Triple("、。", listOf("、" to '#', "。" to ',', "？" to '?', "！" to '!', "…" to '>'), null),
    )
    private val order = listOf(Flick.Tap, Flick.Left, Flick.Up, Flick.Right, Flick.Down)

    @Test fun theBoardIsGboardsTwelveKeysInFourRowsOfThree() {
        assertEquals(listOf(listOf("あ", "か", "さ"), listOf("た", "な", "は"), listOf("ま", "や", "ら"),
            listOf("大⇔小", "わ", "、。")), JapaneseTwelveKey.rows.map { row -> row.map { it.label } })
        assertEquals(12, JapaneseTwelveKey.keys.size)
        // Labs › Keyboard › Japanese 12-key layout: its own layout code, its own name, no typing model.
        assertEquals("日本語 12キー", Spoken.JapaneseTwelve.label)
        assertEquals("ja12", Spoken.JapaneseTwelve.code)
        assertEquals(Spoken.JapaneseTwelve, Spoken.matching("ja12"))
        assertEquals(Spoken.Japanese, Spoken.matching("ja"))
        assertFalse(Spoken.JapaneseTwelve.hasModel)
        assertNull(typingLayout(Spoken.JapaneseTwelve, DictationLanguage.Japanese))
        // The pinned 12キー board dictates as 日本語 does.
        assertEquals(Spoken.Japanese, Spoken.JapaneseTwelve.dictatesAs)
        assertEquals(DictationLanguage.Japanese, DictationLanguage.automatic(Spoken.JapaneseTwelve, listOf("en")))
    }

    @Test fun everyKeyTapsAndFlicksToItsKanaAndSendsMozcsFlickKey() {
        for ((label, outcomes, _) in board) {
            val key = JapaneseTwelveKey.key(label)
            assertEquals("$label's label", label, key.label)
            assertEquals("$label's flicks", order.take(outcomes.size), key.outcomes.keys.toList())
            for ((i, flick) in order.take(outcomes.size).withIndex()) {
                val expected = outcomes[i]
                val got = key.outcome(flick) ?: throw AssertionError("$label has no $flick")
                assertEquals("$label $flick types", expected.first, got.label)
                assertEquals("$label $flick sends", expected.second, got.code)
            }
        }
        // The marks key and 大⇔小 have no down flick, as the table has none for them; every other key has five.
        assertEquals(listOf(Flick.Tap, Flick.Left, Flick.Up, Flick.Right), JapaneseTwelveKey.key("大⇔小").outcomes.keys.toList())
        assertEquals(listOf(Flick.Tap, Flick.Left, Flick.Up, Flick.Right, Flick.Down),
            JapaneseTwelveKey.key("、。").outcomes.keys.toList())
    }

    @Test fun everyCodeSentIsOneOfMozcsFlickTableKeys() {
        val codes = board.flatMap { (_, outcomes, _) -> outcomes.map { it.second } }.toSet()
        assertEquals(codes, JapaneseTwelveKey.CODES)
        // Mozc's table reads these as its 12-key inputs; no kana or full-width mark is ever sent as it stands.
        for (c in listOf('*', '[', '`', ']', '#', ',', '?', '!', '>', '+', '/', '-', '<', '0', '1', '_', ';', ':', '@', '|')) {
            assertTrue("$c is a key code", c in JapaneseTwelveKey.CODES)
        }
        for (c in listOf('あ', 'か', '、', '。', 'ア', ' ')) assertFalse("$c is not a key code", c in JapaneseTwelveKey.CODES)
    }

    @Test fun aFlickIsTheDirectionTheFingerWentFurthest() {
        val slop = 8f
        assertEquals(Flick.Tap, JapaneseTwelveKey.flick(0f, 0f, slop))
        assertEquals(Flick.Tap, JapaneseTwelveKey.flick(8f, -8f, slop))
        assertEquals(Flick.Left, JapaneseTwelveKey.flick(-8.5f, 0f, slop))
        assertEquals(Flick.Right, JapaneseTwelveKey.flick(60f, 10f, slop))
        assertEquals(Flick.Up, JapaneseTwelveKey.flick(-20f, -40f, slop))
        assertEquals(Flick.Down, JapaneseTwelveKey.flick(30f, 31f, slop))
        // As far across as up: the horizontal direction is taken.
        assertEquals(Flick.Left, JapaneseTwelveKey.flick(-20f, 20f, slop))
        assertEquals(Flick.Right, JapaneseTwelveKey.flick(20f, -20f, slop))
    }

    @Test fun flickBoardKeysSendTheirCodesToMozcAndSpaceConverts() {
        val h = Harness()
        // Tap か ('2'), flick up く ('b'): Mozc's flick table composes both into the field's composition.
        h.key('2'); h.key('b')
        assertEquals("かく", h.text())
        assertEquals(0 to 2, h.editor.composingStart to h.editor.composingEnd)
        assertEquals(listOf("type 2", "type b"), h.fake.calls.filter { it.startsWith("type") })
        // Mozc's candidates in the strip: the best one sits beside the first slot (Suggestion.place), so 書き is
        // leftmost and 柿 is the middle slot. Space converts and Enter commits.
        assertEquals(listOf("書き", "柿"), h.slots.filterNotNull().map { it.text })
        assertEquals(listOf(2, 1), h.slots.filterNotNull().map { it.id })
        h.engine.space()
        assertEquals("柿", h.text())
        h.engine.enter()
        assertEquals("柿", h.text())
        assertEquals(-1, h.editor.composingStart)
        assertTrue(h.slots.filterNotNull().isEmpty())
    }

    @Test fun dakutenHandakutenAndSmallChangeTheLastKana() {
        // 大⇔小: tap toggles ゛ and 小 (Mozc's '*'), left is ゛, right is ゜, up is 小.
        val h = Harness()
        h.key('6') // は: tap
        assertEquals("は", h.text())
        h.key('*')
        assertEquals("ば", h.text())
        h.key('*')
        assertEquals("ぱ", h.text())
        h.key('*')
        assertEquals("は", h.text())
        // Left flick ゛ and right flick ゜.
        val flicked = Harness()
        flicked.key('6')
        flicked.key('[')
        assertEquals("ば", flicked.text())
        flicked.key(']')
        assertEquals("ぱ", flicked.text())
        // あ and the up flick 小 is ぁ; つ's tap toggle is っ.
        val small = Harness()
        small.key('1'); small.key('`')
        assertEquals("ぁ", small.text())
        val tsu = Harness()
        tsu.key('4'); tsu.key('h'); tsu.key('*')
        assertEquals("たっ", tsu.text())
        // か with a left flick ゛ is が.
        val voiced = Harness()
        voiced.key('2'); voiced.key('[')
        assertEquals("が", voiced.text())
    }

    @Test fun theBoardAsksMozcForItsFlickTableAndTheQwertyLayoutKeepsItsModeTable() {
        val twelve = Harness()
        twelve.key('2')
        assertEquals(listOf("useTable 13"), twelve.fake.calls.filter { it.startsWith("useTable") })
        // 日本語's romaji keys keep the session Mozc opened with: no table of their own is asked for.
        val qwerty = Harness(layout = Spoken.Japanese)
        qwerty.engine.type("k"); qwerty.engine.type("a")
        assertEquals("ka", qwerty.text())
        assertTrue(qwerty.fake.calls.none { it.startsWith("useTable") })
        // Switching to the 12キー board asks for its flick table straight away (SET_REQUEST on the open session).
        qwerty.layout = Spoken.JapaneseTwelve
        qwerty.engine.configureTyping()
        assertEquals("useTable 13", qwerty.fake.calls.last { it.startsWith("useTable") })
        qwerty.key('2')
        assertEquals("kaか", qwerty.text())
    }

    @Test fun otherLayoutsNeverReachTheComposerFromTheBoardsCodes() {
        val h = Harness(layout = Spoken.English)
        for (c in "\"2ab*") h.engine.type(c.toString())
        assertEquals("\"2ab*", h.text())
        assertTrue(h.fake.calls.isEmpty())
    }

    @Test fun labsOffLeavesAvailableLayoutsAndTheKeyboardPageUnchanged() {
        // Off, the lab layout is not offered: Keyboard › Keyboard layout lists what it always did.
        assertFalse(Spoken.JapaneseTwelve in Spoken.available())
        assertEquals(Spoken.entries - Spoken.Arabic - Spoken.Korean - Spoken.JapaneseTwelve, Spoken.available())
        // On, 日本語 12キー sits right after 日本語, before the other lab layouts.
        val on = Spoken.available(japaneseTwelveKey = true)
        assertEquals(Spoken.entries - Spoken.Arabic - Spoken.Korean, on)
        assertEquals(Spoken.Japanese, on[on.indexOf(Spoken.JapaneseTwelve) - 1])
        // A pin to 日本語 12キー is kept while the lab is off and not used, as العربية's and 한국어's are.
        val prefs = MemoryPrefs()
        val typing = TypingPreferences(prefs)
        typing.layout = Spoken.JapaneseTwelve
        assertEquals("ja12", prefs.getString("layout", null))
        assertEquals(Spoken.JapaneseTwelve, typing.layout)
        assertNull(typing.pinnedLayout)
        typing.japaneseTwelveKey = true
        assertEquals(Spoken.JapaneseTwelve, typing.pinnedLayout)
        typing.japaneseTwelveKey = false
        assertNull(typing.pinnedLayout)
        // The 日本語 page is the one it always was.
        val japanese = page(Spoken.Japanese)
        assertFalse(japanese.twelveKey)
        assertFalse(japanese.twelveKeyLetters)
        assertEquals("ja", japanese.letterLayout)
        assertEquals(listOf("qwertyuiop", "asdfghjkl", "zxcvbnm"), japanese.lines)
        assertEquals("、", japanese.commaText)
        assertEquals("。", japanese.periodText)
        val english = page(Spoken.English)
        assertFalse(english.twelveKey)
        assertEquals(1.5f, KeyboardMetrics.sideWidth(english, english.lines))
    }

    @Test fun theTwelveKeyPageIsJapaneseWithNoShiftAndNoNumberRow() {
        val letters = page(Spoken.JapaneseTwelve)
        assertTrue(letters.twelveKey)
        assertTrue(letters.twelveKeyLetters)
        assertTrue(letters.henkan)
        assertTrue(letters.japanese)
        assertEquals("ja", letters.letterLayout)
        assertEquals("、", letters.commaText)
        assertEquals("。", letters.periodText)
        // No number row on the flick board; its ?123 page draws the digits.
        assertNull(page(Spoken.JapaneseTwelve, numberRow = true).digits)
        assertEquals("１２３４５６７８９０", page(Spoken.JapaneseTwelve, symbols = true).lines[0])
        // Its pages are 日本語's, and they are not the board.
        assertFalse(page(Spoken.JapaneseTwelve, symbols = true).twelveKeyLetters)
        assertEquals(page(Spoken.Japanese, symbols = true).lines, page(Spoken.JapaneseTwelve, symbols = true).lines)
        assertEquals(page(Spoken.Japanese, symbols = true, more = true).lines,
            page(Spoken.JapaneseTwelve, symbols = true, more = true).lines)
        assertFalse(page(Spoken.JapaneseTwelve, pad = Pad.Number).twelveKeyLetters)
        // A number field's pad, and ?123, never draw the board.
        assertNull(JapaneseTwelveKey.rows.firstOrNull { r -> r.any { it.label == "English" } })
    }

    @Test fun theTwelveKeyBottomRowFillsTheKeyboard() {
        val total = KeyboardMetrics.TWELVE_MODE + KeyboardMetrics.TWELVE_EMOJI + KeyboardMetrics.TWELVE_SPACE +
            KeyboardMetrics.TWELVE_HENKAN + KeyboardMetrics.TWELVE_DELETE + KeyboardMetrics.TWELVE_ENTER
        assertEquals(10f, total, 0.0001f)
        assertEquals(1.5f, KeyboardMetrics.TWELVE_ENTER, 0f)
        assertTrue(KeyboardMetrics.TWELVE_SPACE > KeyboardMetrics.SPACE_WITH_HENKAN)
    }

    @Test fun aFlickAwayFromThePinnedTwelveKeyBoardComesBackToIt() {
        // English from either Japanese board, Japanese from anything else.
        assertEquals(DictationLanguage.English, flipped(Spoken.JapaneseTwelve))
        assertEquals(DictationLanguage.Japanese, flipped(Spoken.English))
        assertEquals(DictationLanguage.Japanese, flipped(Spoken.German))
        // Flicking away from the pinned 12キー board drops the pin (English's keys) and flicking back lands on the board
        // that was pinned again; a pin to 日本語's romaji board is dropped for good, as it always was.
        val pin = FlickedPin()
        assertNull(pin.after(Spoken.JapaneseTwelve, DictationLanguage.English))
        assertEquals(Spoken.JapaneseTwelve, pin.after(null, DictationLanguage.Japanese))
        assertNull(pin.after(Spoken.JapaneseTwelve, DictationLanguage.English))
        assertEquals(Spoken.JapaneseTwelve, pin.after(null, DictationLanguage.Japanese))
        val romaji = FlickedPin()
        assertNull(romaji.after(Spoken.Japanese, DictationLanguage.English))
        assertNull(romaji.after(null, DictationLanguage.Japanese))
        // With nothing pinned, a flick English → Japanese lands on 日本語's romaji board, as before.
        val unpinned = FlickedPin()
        assertNull(unpinned.after(null, DictationLanguage.Japanese))
    }

    private fun page(language: Spoken, symbols: Boolean = false, more: Boolean = false, numberRow: Boolean = false,
                     pad: Pad? = null) =
        KeyboardPage(language, symbols, more, shifted = false, locked = false, enter = EnterKey(null, 0),
            kind = FieldKind.Text, pad = pad, numberRow = numberRow)

    private class Harness(
        var layout: Spoken = Spoken.JapaneseTwelve,
        initial: String = "",
    ) {
        val fake = FakeFlickEngine()
        val englishDecoder = lazy { SpatialDecoder(TypingModel.file(File("src/main/assets/typing/en.hextm"), "en")) }
        val preferences = TypingPreferences(MemoryPrefs())
        val editor = ComposingEditor(initial)
        var page: KeyboardPage? = null
        var slots: List<Suggestion?> = emptyList()
        private val composer = FakeComposer(fake)
        val engine = KeyboardEngine(
            target = editor,
            feedback = preferences,
            layoutLanguage = { layout },
            typingLanguage = { if (layout == Spoken.English) "en" else null },
            loadDecoder = { englishDecoder.value },
            clock = { 1_000L },
            main = null,
            japanese = { JapaneseInput(composer, clock = { 1_000L }) },
        ).also {
            it.surface = object : KeyboardSurface {
                override fun showPage(page: KeyboardPage) { this@Harness.page = page }
                override fun shown(slots: List<Suggestion?>) { this@Harness.slots = slots }
                override fun undoDictation(shown: Boolean) {}
            }
            it.startInput(EditorInfo().apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                initialSelStart = initial.length
                initialSelEnd = initial.length
            })
            it.configureTyping()
        }

        /** A key of the board typed: its tap or flick sends [c], the key code [JapaneseTwelveKey] gives it. */
        fun key(c: Char) = engine.type(c.toString())

        fun text(): String = editor.text.toString()
    }

    /** A stand-in for Mozc on the 12-key board: each of the board's key codes composes the kana it stands for, and the
     * modifier codes change the last kana as Mozc's flick table does (は*→ば, ば*→ぱ, ぱ*→は, あ*→ぁ, か[→が,
     * は]→ぱ, あ`→ぁ). Space steps through a small candidate list for the composition. Records the calls it gets. */
    private class FakeFlickEngine : JapaneseEngine {
        val calls = ArrayList<String>()
        private val composed = StringBuilder()
        private var choice = -1
        private val kana: Map<Char, String> = buildMap {
            for (key in JapaneseTwelveKey.keys) {
                if (key.label == "大⇔小") continue
                for ((flick, outcome) in key.outcomes) put(outcome.code, if (flick == Flick.Tap) key.label else outcome.label)
            }
        }
        private val words = mapOf("かく" to listOf("柿", "書き"), "か" to listOf("火", "日"), "かき" to listOf("柿", "牡蠣"),
            "は" to listOf("葉", "歯"), "ば" to listOf("場", "ば"), "ぱ" to listOf("パ", "ぱ"))

        private fun record(call: String) { calls += call }
        private var table = 20
        private fun list(): List<JapaneseEngine.Candidate> =
            (words[composed.toString()] ?: listOf(composed.toString())).mapIndexed { i, word -> JapaneseEngine.Candidate(i + 1, word) }
        private fun state(committed: String? = null): JapaneseEngine.Shown {
            val list = if (composed.isEmpty()) emptyList() else list()
            val text = if (choice >= 0 && composed.isNotEmpty()) list()[choice].text else composed.toString()
            return JapaneseEngine.Shown(committed, text, text.length, list, true, focused = if (choice >= 0) choice else 0)
        }

        override fun type(c: Char): JapaneseEngine.Shown {
            record("type $c")
            // Only the flick table (13) is modelled: 日本語's romaji and kana tables keep the letter as typed.
            if (table != 13) { composed.append(c); choice = -1; return state() }
            when (c) {
                '*', '[', ']', '`' -> change(c)
                else -> kana[c]?.let { composed.append(it); choice = -1 }
            }
            return state()
        }

        /** Mozc's flick table's modifier rules for the kana this fake composes. */
        private fun change(c: Char) {
            if (composed.isEmpty()) return
            val last = composed.last()
            val next = when (c) {
                '*' -> when (last) { 'は' -> 'ば'; 'ば' -> 'ぱ'; 'ぱ' -> 'は'; 'か' -> 'が'; 'が' -> 'か'
                    'あ' -> 'ぁ'; 'ぁ' -> 'あ'; 'つ' -> 'っ'; 'っ' -> 'づ'; 'づ' -> 'つ'; else -> last }
                '[' -> when (last) { 'か' -> 'が'; 'は' -> 'ば'; 'ぱ' -> 'ば'; 'う' -> 'ゔ'; else -> last }
                ']' -> if (last == 'は' || last == 'ば') 'ぱ' else last
                '`' -> when (last) { 'あ' -> 'ぁ'; 'つ' -> 'っ'; 'や' -> 'ゃ'; 'う' -> 'ぅ'; else -> last }
                else -> last
            }
            composed.setLength(composed.length - 1); composed.append(next); choice = -1
        }

        override fun useTable(romanjiTable: Int) { record("useTable $romanjiTable"); table = romanjiTable }

        override fun predict(precedingText: String): JapaneseEngine.Shown? {
            record("predict $precedingText")
            return null
        }

        override fun space(): JapaneseEngine.Shown {
            record("space")
            if (composed.isEmpty()) return state()
            choice = if (choice < 0) 0 else (choice + 1) % list().size
            return state()
        }

        override fun enter(): JapaneseEngine.Shown {
            record("enter")
            return commit(if (choice >= 0) list()[choice].text else composed.toString())
        }

        override fun backspace(): JapaneseEngine.Shown {
            record("backspace")
            if (choice >= 0) choice = -1
            else if (composed.isNotEmpty()) composed.setLength(composed.length - 1)
            return state()
        }

        override fun submit(): JapaneseEngine.Shown {
            record("submit")
            return commit(if (choice >= 0) list()[choice].text else composed.toString())
        }

        override fun pick(id: Int): JapaneseEngine.Shown {
            record("pick $id")
            return commit(list().firstOrNull { it.id == id }?.text ?: composed.toString())
        }

        override fun convert(action: JapaneseConvert): JapaneseEngine.Shown {
            record("convert ${action.name}")
            return commit(composed.toString())
        }

        override fun undo(): JapaneseEngine.Shown = JapaneseEngine.Shown(null, "", 0, emptyList(), true)

        override fun revert() { record("revert"); composed.setLength(0); choice = -1 }

        override fun resetContext() { record("resetContext") }

        private fun commit(text: String): JapaneseEngine.Shown {
            composed.setLength(0); choice = -1
            return JapaneseEngine.Shown(text, "", 0, emptyList(), true)
        }
    }

    private class FakeComposer(private val engine: FakeFlickEngine) : JapaneseComposer {
        var opened = 0
        override fun warm() {}
        override fun open(): JapaneseEngine? { opened++; return engine }
        override val problem: JapaneseProblem? get() = null
    }

    /** An editor with a composing region, as Android's InputConnection keeps one. */
    private class ComposingEditor(initial: String) : KeyboardTextTarget {
        val text = StringBuilder(initial)
        var cursor = initial.length
        var composingStart = -1
        var composingEnd = -1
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
        override fun commit(text: String): Boolean { put(text); finishComposing(); return true }
        override fun compose(text: String): Boolean {
            val lo = if (composingStart >= 0) composingStart else cursor
            put(text); composingStart = lo; composingEnd = lo + text.length
            return true
        }
        override fun finishComposing() { composingStart = -1; composingEnd = -1 }
        override fun deleteBefore(length: Int): Boolean {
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
