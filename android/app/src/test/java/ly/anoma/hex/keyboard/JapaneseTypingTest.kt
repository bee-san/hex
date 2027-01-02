package ly.anoma.hex.keyboard

import android.content.SharedPreferences
import android.text.InputType
import android.view.inputmethod.EditorInfo
import ly.anoma.hex.keyboard.japanese.JapaneseComposer
import ly.anoma.hex.keyboard.japanese.JapaneseEngine
import ly.anoma.hex.keyboard.japanese.JapaneseInput
import ly.anoma.hex.keyboard.japanese.JapaneseProblem
import ly.anoma.hex.keyboard.japanese.flipped
import ly.anoma.hex.speech.DictationLanguage
import ly.anoma.hex.speech.Spoken
import ly.anoma.hex.typing.KeyGrid
import ly.anoma.hex.typing.KeyPoint
import ly.anoma.hex.typing.Suggestion
import ly.anoma.hex.typing.TypingPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Japanese typing on the 日本語 layout: the composer's seam around Mozc, driven by a fake engine (romaji pairs become
 * kana, space steps a small candidate list), the strip's notice when Mozc can't run, and the space-bar flick. */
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

    private class Harness(
        initial: String = "",
        var layout: Spoken = Spoken.Japanese,
        secure: Boolean = false,
        val composer: FakeComposer = FakeComposer(FakeEngine()),
    ) {
        val engineUnderTest: FakeEngine get() = composer.engine!!
        val editor = ComposingEditor(initial)
        val notices = ArrayList<JapaneseProblem>()
        var slots: List<Suggestion?> = emptyList()
        val engine = KeyboardEngine(
            target = editor,
            feedback = TypingPreferences(MemoryPrefs()),
            layoutLanguage = { layout },
            typingLanguage = { null },
            loadDecoder = { error("Japanese has no typing model") },
            clock = { 1_000L },
            main = null,
            japanese = { JapaneseInput(composer, clock = { 1_000L }) },
        ).also {
            it.surface = object : KeyboardSurface {
                override fun showPage(page: KeyboardPage) {}
                override fun shown(slots: List<Suggestion?>) { this@Harness.slots = slots }
                override fun undoDictation(shown: Boolean) {}
                override fun japaneseNotice(problem: JapaneseProblem) { notices += problem }
            }
            it.startInput(EditorInfo().apply {
                inputType = if (secure) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                initialSelStart = initial.length
                initialSelEnd = initial.length
            })
            it.configureTyping()
        }
        private val grid = KeyGrid(mapOf('k' to KeyPoint(20.0, 28.0), 'a' to KeyPoint(30.0, 28.0)), 40.0, 56.0)

        fun type(letters: String) { for (c in letters) engine.letter(c.toString(), 0.0, 0.0, grid) }

        fun shownWords(): List<String> = slots.filterNotNull().map { it.text }
    }

    /** A stand-in for Mozc: romaji pairs become kana, space steps through a small candidate list, and a pick, Enter
     * or submit types what is chosen. Records the calls it gets. */
    private class FakeEngine : JapaneseEngine {
        val calls = ArrayList<String>()
        private val pending = StringBuilder()
        private var composed = ""
        private var choice = -1
        private val pairs = mapOf("ka" to "か", "ki" to "き")
        private val words = mapOf("か" to listOf("火", "日"), "き" to listOf("木", "気"))

        private fun candidates() = words[composed] ?: listOf(composed)
        private fun state(committed: String? = null): JapaneseEngine.Shown {
            val text = if (choice >= 0) candidates()[choice] else composed + pending
            val list = if (composed.isEmpty() && pending.isEmpty()) emptyList()
                else candidates().mapIndexed { i, word -> JapaneseEngine.Candidate(i + 1, word) }
            return JapaneseEngine.Shown(committed, text, text.length, list, true)
        }

        override fun type(c: Char): JapaneseEngine.Shown {
            calls += "type $c"
            pending.append(c)
            val kana = pairs[pending.toString()]
            if (kana != null) { pending.clear(); composed += kana; choice = -1 }
            return state()
        }

        override fun space(): JapaneseEngine.Shown {
            calls += "space"
            if (composed.isEmpty()) return state()
            choice = if (choice < 0) 0 else (choice + 1) % candidates().size
            return state()
        }

        override fun enter(): JapaneseEngine.Shown {
            calls += "enter"
            return commit(if (choice >= 0) candidates()[choice] else composed)
        }

        override fun backspace(): JapaneseEngine.Shown {
            calls += "backspace"
            when {
                pending.isNotEmpty() -> pending.deleteCharAt(pending.length - 1)
                choice >= 0 -> choice = -1
                else -> composed = composed.substring(0, maxOf(0, composed.length - 1))
            }
            return state()
        }

        override fun submit(): JapaneseEngine.Shown {
            calls += "submit"
            return commit(if (choice >= 0) candidates()[choice] else composed)
        }

        override fun pick(id: Int): JapaneseEngine.Shown {
            calls += "pick $id"
            return commit(candidates().getOrNull(id - 1) ?: composed)
        }

        override fun revert() { calls += "revert"; pending.clear(); composed = ""; choice = -1 }
        override fun resetContext() { calls += "resetContext"; pending.clear() }

        private fun commit(text: String): JapaneseEngine.Shown {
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
    private class ComposingEditor(initial: String) : KeyboardTextTarget {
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
        override fun commit(text: String): Boolean { put(text); finishComposing(); return true }
        override fun compose(text: String): Boolean {
            val lo = if (composingStart >= 0) composingStart else cursor
            put(text); composingStart = lo; composingEnd = lo + text.length; composed += text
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
