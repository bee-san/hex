package ly.anoma.hex.keyboard.japanese

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Mozc's session protocol through the seam [Mozc.open] takes: the replies google/mozc's SessionHandler and
 * mozcjni.cc give (a failed CREATE_SESSION answers id 0 with SESSION_FAILURE), the request values the Android client
 * sends, the wire parsing, and the Diagnostics block's words. */
class JapaneseMozcTest {
    @Before fun forgetWhatAnEarlierTestRecorded() = Mozc.resetForTest()

    @Test fun aFailedCreateSessionIsNotASession() {
        // SessionHandler::EvalCommand answers a failed command with id 0 and error_code SESSION_FAILURE (NOT a session).
        val refused = ProtoWriter().message(2, ProtoWriter().int(1, 0).int(11, 1)).toBytes()
        assertNull(Mozc.open { refused })
        assertEquals(MozcFailure.Refused, Mozc.failure)
    }

    @Test fun aSessionIdOfZeroIsRefusedWithOrWithoutAnErrorCode() {
        val zero = ProtoWriter().message(2, ProtoWriter().int(1, 0)).toBytes()
        assertNull(Mozc.open { zero })
        assertEquals(MozcFailure.NoSession, Mozc.failure)
    }

    @Test fun aCommandThatThrowsOrAnswersNothingIsRecorded() {
        assertNull(Mozc.open { throw UnsatisfiedLinkError("libmozc.so") })
        assertEquals(MozcFailure.EvalThrew, Mozc.failure)
    }

    @Test fun aReplyWithNoOutputIsRecorded() {
        assertNull(Mozc.open { ByteArray(0) })
        assertEquals(MozcFailure.NoOutput, Mozc.failure)
    }

    @Test fun theFirstCauseRecordedSticks() {
        Mozc.open { ByteArray(0) }
        Mozc.open { throw IllegalStateException("a later call") }
        assertEquals(MozcFailure.NoOutput, Mozc.failure)
    }

    @Test fun aSessionSetsTheRequestSendsKeysAndParsesMozcsAnswer() {
        val sent = ArrayList<ByteArray>()
        val mozc = Mozc.open { command ->
            sent += command
            val type = input(command)?.long(1)
            if (type == 1L || type == 17L) ProtoWriter().message(2, ProtoWriter().int(1, 7)).toBytes() else typedReply()
        }!!
        assertEquals(2, sent.size)
        val create = input(sent[0])!!
        assertEquals(1L, create.long(1)) // Input.type = CREATE_SESSION
        val set = input(sent[1])!!
        assertEquals(17L, set.long(1)) // Input.type = SET_REQUEST
        assertEquals(7L, set.long(2)) // Input.id = the new session
        val request = set.message(9)!!
        assertEquals(1L, request.long(1)) // Request.zero_query_suggestion
        assertEquals(1L, request.long(2)) // Request.mixed_conversion
        assertEquals(20L, request.long(4)) // Request.special_romanji_table = QWERTY_MOBILE_TO_HIRAGANA

        val shown = mozc.type('k')!!
        val key = input(sent[2])!!
        assertEquals(3L, key.long(1)) // Input.type = SEND_KEY
        assertEquals(7L, key.long(2)) // session 7
        assertEquals('k'.code.toLong(), key.message(3)!!.long(1)) // KeyEvent.key_code
        assertEquals("か", shown.committed)
        assertEquals("かな", shown.composing)
        assertEquals(2, shown.cursor)
        assertEquals(listOf(JapaneseEngine.Candidate(42, "火"), JapaneseEngine.Candidate(43, "日")), shown.candidates)
        assertTrue(shown.consumed)

        mozc.space()
        assertEquals(4L, input(sent.last())!!.message(3)!!.long(3)) // KeyEvent.special_key = SPACE
        mozc.backspace()
        assertEquals(12L, input(sent.last())!!.message(3)!!.long(3)) // KeyEvent.special_key = BACKSPACE
        mozc.pick(43)
        val pick = input(sent.last())!!.message(4)!!
        assertEquals(7L, pick.long(1)) // SessionCommand.SUBMIT_CANDIDATE
        assertEquals(43L, pick.long(2)) // SessionCommand.id
        mozc.submit()
        assertEquals(2L, input(sent.last())!!.message(4)!!.long(1)) // SessionCommand.SUBMIT
        mozc.undo()
        assertEquals(9L, input(sent.last())!!.message(4)!!.long(1)) // SessionCommand.UNDO
        mozc.resetContext()
        assertEquals(10L, input(sent.last())!!.message(4)!!.long(1)) // SessionCommand.RESET_CONTEXT
    }

    @Test fun theF6ToF10ConversionsSendMozcsSpecialKeys() {
        val sent = ArrayList<ByteArray>()
        val mozc = Mozc.open { command ->
            sent += command
            val type = input(command)?.long(1)
            if (type == 1L || type == 17L) ProtoWriter().message(2, ProtoWriter().int(1, 7)).toBytes() else typedReply()
        }!!
        sent.clear()
        // Mozc's mobile keymap (src/data/keymap/mobile.tsv) maps F6..F10 (SpecialKey 24..28, commands.proto) to
        // ConvertToHiragana, ConvertToFullKatakana, ConvertToHalfWidth, ConvertToFullAlphanumeric and
        // ConvertToHalfAlphanumeric in the Composition and Conversion states.
        assertEquals(listOf(24, 25, 26, 27, 28), JapaneseConvert.entries.map { it.specialKey })
        for (action in JapaneseConvert.entries) {
            mozc.convert(action)
            val key = input(sent.last())!!.message(3)!!
            assertEquals(3L, input(sent.last())!!.long(1)) // Input.type = SEND_KEY
            assertEquals(action.specialKey.toLong(), key.long(3)) // KeyEvent.special_key
        }
        assertEquals(listOf("Hiragana", "Katakana", "HalfWidthKatakana", "FullWidthLatin", "HalfWidthLatin"),
            JapaneseConvert.entries.map { it.name })
    }

    @Test fun undoReadsTheDeletionRangeAndCancelsAConversionBackToHiragana() {
        val sent = ArrayList<ByteArray>()
        val mozc = Mozc.open { command ->
            sent += command
            val input = input(command)
            when {
                input?.long(1) == 1L || input?.long(1) == 17L -> ProtoWriter().message(2, ProtoWriter().int(1, 7)).toBytes()
                input?.message(4)?.long(1) == 9L -> preeditReply("火", category = 0, deletion = -1 to 1)
                input?.message(3)?.long(3) == 12L -> preeditReply("か", category = 2)
                else -> preeditReply("か", category = 2)
            }
        }!!
        sent.clear()
        val shown = mozc.undo()!!
        // Mozc's UNDO answered with the conversion state (candidate 火, category CONVERSION) and the deletion_range for
        // the committed 火. The client then sends Backspace, which in Conversion is Cancel, so か comes back.
        assertEquals(2, sent.size)
        assertEquals(9L, input(sent[0])!!.message(4)!!.long(1)) // SessionCommand.UNDO
        assertEquals(12L, input(sent[1])!!.message(3)!!.long(3)) // KeyEvent.special_key = BACKSPACE
        assertEquals("か", shown.composing)
        assertEquals(1, shown.deleted)
        assertNull(shown.committed)
        assertEquals(listOf(JapaneseEngine.Candidate(42, "火")), shown.candidates)
    }

    @Test fun undoFromACompositionKeepsItsHiraganaAndSendsNoBackspace() {
        val sent = ArrayList<ByteArray>()
        val mozc = Mozc.open { command ->
            sent += command
            val input = input(command)
            when {
                input?.long(1) == 1L || input?.long(1) == 17L -> ProtoWriter().message(2, ProtoWriter().int(1, 7)).toBytes()
                input?.message(4)?.long(1) == 9L -> preeditReply("か", category = 2, deletion = -1 to 1)
                else -> preeditReply("か", category = 2)
            }
        }!!
        sent.clear()
        val shown = mozc.undo()!!
        assertEquals(1, sent.size)
        assertEquals(9L, input(sent[0])!!.message(4)!!.long(1))
        assertEquals("か", shown.composing)
        assertEquals(1, shown.deleted)
    }

    @Test fun theDiagnosticsBlockSaysWhetherMozcStartedItsVersionTheFileAndTable() {
        val ok = japaneseLines(JapaneseFacts(started = true, failure = null, dataVersion = "24.11.oss", dictionary = true,
            copiedBytes = 18870586, assetBytes = 18870586, romanjiTable = 20, romanjiTableName = "QWERTY_MOBILE_TO_HIRAGANA"))
        assertEquals("Japanese typing: Mozc started yes, its dictionary loaded; MozcJni.getDataVersion() 24.11.oss; " +
            "romanji table 20 (QWERTY_MOBILE_TO_HIRAGANA)", ok[0])
        assertEquals("  Dictionary file: noBackupFilesDir/mozc/mozc.data 18870586 bytes, same as the APK asset", ok[1])

        val failed = japaneseLines(JapaneseFacts(started = false, failure = MozcFailure.Library, dataVersion = "",
            dictionary = false, copiedBytes = null, assetBytes = 18870586, romanjiTable = 20,
            romanjiTableName = "QWERTY_MOBILE_TO_HIRAGANA"))
        assertEquals("Japanese typing: Mozc didn't start (loading libmozc.so threw); MozcJni.getDataVersion() not read; " +
            "romanji table 20 (QWERTY_MOBILE_TO_HIRAGANA)", failed[0])
        assertEquals("  Dictionary file: noBackupFilesDir/mozc/mozc.data missing", failed[1])

        val minimal = japaneseLines(JapaneseFacts(started = true, failure = null, dataVersion = "0.0.0", dictionary = false,
            copiedBytes = 10, assetBytes = 20, romanjiTable = 20, romanjiTableName = "QWERTY_MOBILE_TO_HIRAGANA"))
        assertEquals("Japanese typing: Mozc started yes without its dictionary (minimal engine); " +
            "MozcJni.getDataVersion() 0.0.0; romanji table 20 (QWERTY_MOBILE_TO_HIRAGANA)", minimal[0])
        assertEquals("  Dictionary file: noBackupFilesDir/mozc/mozc.data 10 bytes, APK asset 20 bytes (different)", minimal[1])
    }

    @Test fun theCandidateListCarriesMozcsCategoryFocusedIndexAndAnnotations() {
        val list = ProtoWriter().int(1, 1) // CandidateList.focused_index = the second candidate
            .message(2, ProtoWriter().int(1, 42).string(4, "日本"))
            .message(2, ProtoWriter().int(1, 43).string(4, "日本")
                .message(5, ProtoWriter().string(3, "カタカナ").string(4, "2"))) // CandidateWord.annotation
            .int(3, 1) // CandidateList.category = PREDICTION
        val reply = ProtoWriter().message(2, ProtoWriter().int(1, 7).int(3, 1).message(14, list)).toBytes()
        val mozc = Mozc.open { command ->
            val type = input(command)?.long(1)
            if (type == 1L || type == 17L) ProtoWriter().message(2, ProtoWriter().int(1, 7)).toBytes() else reply
        }!!
        val shown = mozc.type('k')!!
        assertEquals(CandidateCategory.Prediction, shown.category)
        assertEquals(1, shown.focused)
        assertEquals(listOf(JapaneseEngine.Candidate(42, "日本"),
            JapaneseEngine.Candidate(43, "日本", description = "カタカナ", shortcut = "2")), shown.candidates)
    }

    @Test fun aCandidateListWithoutAFocusedIndexOrCategoryIsAConversionFocusedOnTheFirst() {
        val list = ProtoWriter().message(2, ProtoWriter().int(1, 42).string(4, "火"))
        val reply = ProtoWriter().message(2, ProtoWriter().int(1, 7).int(3, 1).message(14, list)).toBytes()
        val mozc = Mozc.open { command ->
            val type = input(command)?.long(1)
            if (type == 1L || type == 17L) ProtoWriter().message(2, ProtoWriter().int(1, 7)).toBytes() else reply
        }!!
        val shown = mozc.type('k')!!
        assertEquals(CandidateCategory.Conversion, shown.category)
        assertEquals(0, shown.focused)
        assertEquals(listOf(JapaneseEngine.Candidate(42, "火")), shown.candidates)
    }

    @Test fun switchingToKanaResendsTheRequestWithMozcsFiftyKeysTableAndSendsKanaAsKeyCodes() {
        val sent = ArrayList<ByteArray>()
        val mozc = Mozc.open { command ->
            sent += command
            val type = input(command)?.long(1)
            if (type == 1L || type == 17L) ProtoWriter().message(2, ProtoWriter().int(1, 7)).toBytes() else typedReply()
        }!!
        sent.clear()
        // The mode key asks for Request.SpecialRomanjiTable.FIFTY_KEYS_TO_HIRAGANA (46) by sending SET_REQUEST again:
        // SessionHandler::SetRequest -> UpdateSessions hands the new table to the open session (Session::SetTable).
        mozc.useTable(JapaneseInputMode.Kana.romanjiTable)
        assertEquals(1, sent.size)
        val set = input(sent[0])!!
        assertEquals(17L, set.long(1)) // Input.type = SET_REQUEST
        assertEquals(7L, set.long(2)) // Input.id = the session
        val request = set.message(9)!!
        assertEquals(1L, request.long(1)) // Request.zero_query_suggestion
        assertEquals(1L, request.long(2)) // Request.mixed_conversion
        assertEquals(46L, request.long(4)) // Request.special_romanji_table = FIFTY_KEYS_TO_HIRAGANA
        assertEquals(listOf(20 to "QWERTY_MOBILE_TO_HIRAGANA", 46 to "FIFTY_KEYS_TO_HIRAGANA"),
            JapaneseInputMode.entries.map { it.romanjiTable to it.tableName })
        // A kana goes as its code point (CompositionInput::Init -> Util::CodepointToUtf8), looked up in
        // 50keys-hiragana.tsv: た (U+305F) is there as た -> た.
        mozc.type('た')
        val key = input(sent.last())!!.message(3)!!
        assertEquals(3L, input(sent.last())!!.long(1)) // Input.type = SEND_KEY
        assertEquals('た'.code.toLong(), key.long(1)) // KeyEvent.key_code
        // Back to ローマ字 asks for the QWERTY table again.
        mozc.useTable(JapaneseInputMode.Romaji.romanjiTable)
        assertEquals(20L, input(sent.last())!!.message(9)!!.long(4))
        assertEquals(17L, input(sent.last())!!.long(1))
    }

    @Test fun requestingZeroQueryPredictionsSendsRequestNwpWithThePrecedingText() {
        val sent = ArrayList<ByteArray>()
        // The reply to REQUEST_NWP: no result, no preedit, Mozc's suggestions in all_candidate_words (Output field 14)
        // with their ids and category (CandidateList.category = 1, PREDICTION).
        val list = ProtoWriter().int(3, 1)
            .message(2, ProtoWriter().int(1, 501).string(4, "おめでとうございます"))
            .message(2, ProtoWriter().int(1, 502).string(4, "おめでとう"))
        val reply = ProtoWriter().message(2, ProtoWriter().int(1, 7).int(3, 1).message(14, list)).toBytes()
        val mozc = Mozc.open { command ->
            sent += command
            val type = input(command)?.long(1)
            if (type == 1L || type == 17L) ProtoWriter().message(2, ProtoWriter().int(1, 7)).toBytes() else reply
        }!!
        sent.clear()
        val shown = mozc.predict("あけまして")!!
        // SessionCommand.REQUEST_NWP (27, google/mozc src/protocol/commands.proto) resets the converter and asks
        // Suggest with Input.context (field 6): Context.preceding_text (field 1) is the text before the cursor, and
        // Input.request_suggestion (field 14) must be true or REQUEST_NWP answers no candidates (SessionTest.
        // RequestNWP, src/session/session_test.cc; Session::SwitchSessionCommand, src/session/session.cc:390).
        assertEquals(1, sent.size)
        val request = input(sent[0])!!
        assertEquals(5L, request.long(1)) // Input.type = SEND_COMMAND
        assertEquals(7L, request.long(2)) // Input.id = the session
        assertEquals(27L, request.message(4)!!.long(1)) // SessionCommand.type = REQUEST_NWP
        assertEquals("あけまして", request.message(6)!!.string(1)) // Context.preceding_text
        assertEquals(1L, request.long(14)) // Input.request_suggestion
        assertEquals(listOf(JapaneseEngine.Candidate(501, "おめでとうございます"),
            JapaneseEngine.Candidate(502, "おめでとう")), shown.candidates)
        assertEquals(CandidateCategory.Prediction, shown.category)
        assertNull(shown.committed)
        assertEquals("", shown.composing)
    }

    private fun input(command: ByteArray): Proto? = Proto(command).message(1) // Command.input

    /** An Output with a committed result, a two-letter composition (as a group, as Mozc sends Preedit.Segment) and two
     * candidates. */
    private fun typedReply(): ByteArray {
        val segment = fieldVarint(3, 1) + fieldBytes(4, "かな".toByteArray()) + fieldVarint(5, 2)
        val preedit = fieldVarint(1, 2) + group(2, segment)
        val output = ProtoWriter().int(1, 7).int(3, 1)
            .message(4, ProtoWriter().string(2, "か")) // Output.result.value
            .bytes(5, preedit)
            .message(14, ProtoWriter()
                .message(2, ProtoWriter().int(1, 42).string(4, "火"))
                .message(2, ProtoWriter().int(1, 43).string(4, "日")))
        return ProtoWriter().message(2, output).toBytes()
    }

    /** An Output with a composition [text], a candidate window of [category] (0 CONVERSION, 2 SUGGESTION), and an
     * optional deletion_range ([offset] to [length]) as Session::Undo sends. */
    private fun preeditReply(text: String, category: Int?, deletion: Pair<Int, Int>? = null): ByteArray {
        val segment = fieldVarint(3, 1) + fieldBytes(4, text.toByteArray()) + fieldVarint(5, text.length.toLong())
        val preedit = fieldVarint(1, text.length.toLong()) + group(2, segment)
        val output = ProtoWriter().int(1, 7).int(3, 1).bytes(5, preedit)
            .message(14, ProtoWriter().message(2, ProtoWriter().int(1, 42).string(4, "火")))
        if (category != null) output.message(6, ProtoWriter().int(11, category.toLong()))
        if (deletion != null) output.message(16, ProtoWriter().int(1, deletion.first.toLong()).int(2, deletion.second.toLong()))
        return ProtoWriter().message(2, output).toBytes()
    }

    private fun varint(value: Long): ByteArray {
        val out = ByteArrayOutputStream()
        var v = value
        while (v and 0x7FL.inv() != 0L) { out.write(((v and 0x7F) or 0x80).toInt()); v = v ushr 7 }
        out.write(v.toInt())
        return out.toByteArray()
    }
    private fun fieldVarint(field: Int, value: Long) = varint((field shl 3).toLong()) + varint(value)
    private fun fieldBytes(field: Int, value: ByteArray) =
        varint(((field shl 3) or 2).toLong()) + varint(value.size.toLong()) + value
    private fun group(field: Int, body: ByteArray) =
        varint(((field shl 3) or 3).toLong()) + body + varint(((field shl 3) or 4).toLong())
}
