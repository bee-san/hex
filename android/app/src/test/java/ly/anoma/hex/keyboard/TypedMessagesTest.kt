package ly.anoma.hex.keyboard

import org.junit.Assert.assertEquals
import org.junit.Test

class TypedMessagesTest {
    private class Field(var text: String = "") : KeyboardTextTarget {
        override val connected = true
        override fun before(length: Int) = text.takeLast(length)
        override fun after(length: Int) = ""
        override fun selected() = ""
        override fun capsMode(mask: Int) = 0
        override fun commit(text: String): Boolean { this.text += text; return true }
        override fun deleteBefore(length: Int): Boolean { text = text.dropLast(length); return true }
        override fun deleteCodePointsBefore(count: Int) = deleteBefore(count)
        override fun beginBatch() {}
        override fun endBatch() {}
        override fun setSelection(start: Int, end: Int) = true
        override fun performEditorAction(id: Int) = true
        override fun defaultEditorAction() = true
        override fun sendKey(code: Int) {}
    }

    private var now = 10_000L
    private val field = Field()
    private val kept = ArrayList<String>()
    private val messages = TypedMessages(field, { kept += it }, { now }, null)

    private fun type(text: String) { field.commit(text); messages.typed(); messages.changed(field.text.length, field.text.length) }
    private fun appClears() { now += 5_000; field.text = ""; messages.changed(0, 0) }

    @Test fun aMessageSentWithEnterIsKept() {
        messages.field(learns = true)
        type("nah i cant make it tonight")
        messages.sending(); messages.sent()
        assertEquals(listOf("nah i cant make it tonight"), kept)
    }

    @Test fun aMessageTheAppClearsAfterItsSendButtonIsKeptOnce() {
        messages.field(learns = true)
        type("see u at 6 then")
        appClears()
        type("lol")
        appClears()
        assertEquals(listOf("see u at 6 then", "lol"), kept)
    }

    @Test fun aMessageYouDeletedIsNotKept() {
        messages.field(learns = true)
        type("never mind this")
        messages.deleted(); field.text = ""; messages.changed(0, 0)
        messages.left()
        assertEquals(emptyList<String>(), kept)
    }

    @Test fun aMessageWithDictationInItIsNotKept() {
        messages.field(learns = true)
        type("so ")
        messages.dictated(); field.commit("Meeting at half three in the big room."); messages.changed(40, 40)
        messages.sending(); messages.sent()
        assertEquals(emptyList<String>(), kept)
    }

    @Test fun aFieldThatMustNotLearnIsNeverRead() {
        messages.field(learns = false)
        type("my secret search")
        messages.sending(); messages.sent(); messages.left()
        assertEquals(emptyList<String>(), kept)
    }

    @Test fun leavingAFieldKeepsWhatYouTypedThereButNotTextYouOnlyLookedAt() {
        messages.field(learns = true)
        field.text = "an old note"; messages.changed(11, 11)
        messages.left()
        assertEquals(emptyList<String>(), kept)
        messages.field(learns = true)
        type("hey can u send me the slides")
        messages.left()
        assertEquals(listOf("an old notehey can u send me the slides"), kept)
    }
}
