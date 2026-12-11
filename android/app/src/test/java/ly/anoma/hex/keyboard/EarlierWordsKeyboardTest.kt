package ly.anoma.hex.keyboard

import android.content.SharedPreferences
import android.text.InputType
import android.view.inputmethod.EditorInfo
import java.io.File
import ly.anoma.hex.speech.Spoken
import ly.anoma.hex.typing.KeyGrid
import ly.anoma.hex.typing.KeyPoint
import ly.anoma.hex.typing.KeyRect
import ly.anoma.hex.typing.SpatialDecoder
import ly.anoma.hex.typing.Suggestion
import ly.anoma.hex.typing.TouchPlane
import ly.anoma.hex.typing.TypingModel
import ly.anoma.hex.typing.TypingPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Labs › Keyboard › Shift changes a word's case (#3008) and Fix earlier words (#3019), through the keyboard engine as
 * the keys and the app's field drive it. */
class EarlierWordsKeyboardTest {
    private class Prefs : SharedPreferences {
        val map = HashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = map
        override fun getString(key: String, def: String?): String? = map[key] as String? ?: def
        override fun getStringSet(key: String, def: MutableSet<String>?): MutableSet<String>? = def
        override fun getInt(key: String, def: Int): Int = map[key] as Int? ?: def
        override fun getLong(key: String, def: Long): Long = map[key] as Long? ?: def
        override fun getFloat(key: String, def: Float): Float = map[key] as Float? ?: def
        override fun getBoolean(key: String, def: Boolean): Boolean = map[key] as Boolean? ?: def
        override fun contains(key: String): Boolean = map.containsKey(key)
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            override fun putString(key: String, value: String?) = apply { map[key] = value }
            override fun putStringSet(key: String, values: MutableSet<String>?) = apply { map[key] = values }
            override fun putInt(key: String, value: Int) = apply { map[key] = value }
            override fun putLong(key: String, value: Long) = apply { map[key] = value }
            override fun putFloat(key: String, value: Float) = apply { map[key] = value }
            override fun putBoolean(key: String, value: Boolean) = apply { map[key] = value }
            override fun remove(key: String) = apply { map.remove(key) }
            override fun clear() = apply { map.clear() }
            override fun commit() = true
            override fun apply() {}
        }
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    /** The app's field, with a selection, as an EditText keeps one. */
    private class Field(var text: String = "") {
        var start = text.length
        var end = text.length
        val target = object : KeyboardTextTarget {
            override val connected get() = true
            override fun before(length: Int) = text.substring(maxOf(0, start - length), start)
            override fun after(length: Int) = text.substring(end, minOf(text.length, end + length))
            override fun selected(): String? = if (start == end) null else text.substring(start, end)
            override fun capsMode(mask: Int): Int {
                val before = text.substring(0, start)
                return if (before.isEmpty() || before.trimEnd().lastOrNull() in listOf('.', '!', '?') && before.last() == ' ') 1 else 0
            }
            override fun commit(t: String): Boolean {
                text = text.substring(0, start) + t + text.substring(end); start += t.length; end = start; return true
            }
            override fun deleteBefore(length: Int): Boolean {
                text = text.substring(0, start - length) + text.substring(end); start -= length; end = start; return true
            }
            override fun deleteCodePointsBefore(count: Int): Boolean {
                val cut = text.substring(0, start).offsetByCodePoints(start, -count)
                text = text.substring(0, cut) + text.substring(end); start = cut; end = cut; return true
            }
            override fun beginBatch() {}
            override fun endBatch() {}
            override fun setSelection(s: Int, e: Int): Boolean { start = s; end = e; return true }
            override fun performEditorAction(id: Int) = true
            override fun defaultEditorAction() = true
            override fun sendKey(code: Int) {}
        }
    }

    private class Surface : KeyboardSurface {
        var slots: List<Suggestion?> = emptyList()
        override fun showPage(page: KeyboardPage) {}
        override fun shown(slots: List<Suggestion?>) { this.slots = slots }
        override fun undoDictation(shown: Boolean) {}
        val words get() = slots.filterNotNull().map { it.text }
    }

    // The English letters as the keyboard lays them out, with the touch plane the spatial reading uses.
    private val grid: KeyGrid = run {
        val rows = KeyboardLetters.rows("en")
        val cols = rows.maxOf { it.length }
        val centres = LinkedHashMap<Char, KeyPoint>()
        val caps = ArrayList<KeyRect>(); val cells = ArrayList<KeyRect>(); val rowIdx = ArrayList<Int>(); val keys = ArrayList<Char>()
        for ((r, line) in rows.withIndex()) for ((i, c) in line.withIndex()) {
            if (!c.isLetter()) continue
            val cx = ((cols - line.length) / 2.0 + i + 0.5) * 40.0
            val cy = (r + 0.5) * 56.0
            centres[c] = KeyPoint(cx, cy); keys += c
            caps += KeyRect(cx - 17.0, cy - 24.0, cx + 17.0, cy + 24.0)
            cells += KeyRect(cx - 20.0, cy - 28.0, cx + 20.0, cy + 28.0)
            rowIdx += r
        }
        val plane = TouchPlane("38|portrait|", keys.toCharArray(), caps.toTypedArray(), cells.toTypedArray(), rowIdx.toIntArray(), 40.0, 56.0)
        KeyGrid(centres, 40.0, 56.0, KeyRect(64.0, 212.0, 304.0, 257.0), plane)
    }
    private val decoder by lazy { SpatialDecoder(TypingModel.file(File("src/main/assets/typing/en.hextm"), "en")) }

    private inner class Typing(initial: String = "") {
        val prefs = Prefs()
        val feedback = TypingPreferences(prefs)
        val field = Field(initial)
        val surface = Surface()
        private var now = 0L
        val engine = KeyboardEngine(field.target, feedback, { Spoken.English }, { "en" }, { decoder },
            clock = { now.also { now += 80 } }, main = null)
        private var lastStart = field.start
        private var lastEnd = field.end
        init {
            engine.surface = surface
            engine.startInput(EditorInfo().apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                initialSelStart = field.start; initialSelEnd = field.end
            })
            engine.configureTyping()
        }
        /** The app reports where its cursor is now, as onUpdateSelection does after each change. */
        fun report() {
            if (field.start == lastStart && field.end == lastEnd) return
            val (os, oe) = lastStart to lastEnd
            lastStart = field.start; lastEnd = field.end
            engine.updateSelection(os, oe, field.start, field.end)
        }
        /** Letter keys, cased as the keys show them while shift is on. */
        fun type(word: String) {
            for (c in word) {
                val p = grid.centres[c]!!
                engine.letter(if (engine.uppercase) c.uppercase() else c.toString(), p.x, p.y, grid); report()
            }
        }
        fun space() { engine.space(); report() }
        fun delete() { engine.delete(); report() }
        fun shiftTap() { engine.shiftDown(); engine.shiftUp(); report() }
        /** A finger puts the cursor at [at] in the field. */
        fun tapAt(at: Int) { field.start = at; field.end = at; report() }
        fun pick(text: String) { engine.pickSuggestion(text); report() }
    }

    @Test fun shiftAtAWordCyclesItsCase() {
        val t = Typing("in ")
        t.type("sf")
        t.shiftTap(); assertEquals("in Sf", t.field.text)
        t.shiftTap(); assertEquals("in SF", t.field.text)
        t.shiftTap(); assertEquals("in sf", t.field.text)
        t.shiftTap(); t.shiftTap(); assertEquals("in SF", t.field.text)
        // Space keeps the word as it now is.
        t.space(); assertEquals("in SF ", t.field.text)
        // Shift away from a word is shift: the next letter is a capital.
        t.shiftTap(); t.type("x"); assertEquals("in SF X", t.field.text)
    }

    @Test fun shiftInsideAFinishedWordRecasesItAndLeavesTheCursor() {
        val t = Typing("see you in sf tomorrow")
        t.tapAt(12)
        t.shiftTap(); t.shiftTap()
        assertEquals("see you in SF tomorrow", t.field.text)
        assertEquals(12, t.field.start)
    }

    @Test fun aChordStillTypesACapital() {
        val t = Typing("say ")
        t.type("hello")
        t.engine.shiftDown(); val p = grid.centres['w']!!; t.engine.letter("W", p.x, p.y, grid); t.report(); t.engine.shiftUp()
        assertEquals("say helloW", t.field.text)
    }

    @Test fun theLabOffLeavesShiftAsItWas() {
        val t = Typing("in ")
        t.feedback.shiftCyclesCase = false
        t.type("sf"); t.shiftTap(); t.type("o")
        assertEquals("in sfO", t.field.text)
    }

    @Test fun aWordTappedOffersWhatItCouldBeAndATapSwapsIt() {
        val t = Typing("I want to by a car")
        t.tapAt(11)
        assertTrue(t.surface.words.toString(), "buy" in t.surface.words)
        t.pick("buy")
        assertEquals("I want to buy a car", t.field.text)
        assertEquals(13, t.field.start)
    }

    @Test fun goingBackToAnAutocorrectedWordOffersWhatYouTyped() {
        val t = Typing("say ")
        t.type("teh"); t.space(); t.type("cat"); t.space()
        assertEquals("say the cat ", t.field.text)
        t.tapAt(7)
        assertEquals("teh", t.surface.words.firstOrNull())
        t.pick("teh")
        assertEquals("say teh cat ", t.field.text)
        assertEquals(7, t.field.start)
        // Choosing what you typed counts as undoing the fix, as Delete does: twice, and it stops coming back.
        t.tapAt(t.field.text.length); t.type("teh"); t.space()
        assertEquals("say teh cat the ", t.field.text)
        t.tapAt(15); t.pick("teh")
        assertEquals("say teh cat teh ", t.field.text)
        assertTrue(t.feedback.blocked("en", "teh", "the"))
    }

    @Test fun deletingBackToAFinishedWordOffersWhatItCouldBe() {
        val t = Typing("I want to by")
        t.engine.space(); t.report(); t.engine.type("a"); t.report()
        // Delete takes the "a" and then the space, back to the end of "by".
        t.delete(); t.delete()
        assertEquals("I want to by", t.field.text)
        assertTrue(t.surface.words.toString(), "buy" in t.surface.words)
    }

    @Test fun theLabOffOffersNothing() {
        val t = Typing("I want to by a car")
        t.feedback.fixEarlierWords = false
        t.tapAt(11)
        assertEquals(emptyList<String>(), t.surface.words)
    }
}
