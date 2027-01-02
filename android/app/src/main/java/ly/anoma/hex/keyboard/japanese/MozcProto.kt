package ly.anoma.hex.keyboard.japanese

import java.io.ByteArrayOutputStream

/** The few protobuf messages Japanese typing sends Mozc and reads back (google/mozc src/protocol/commands.proto and
 * candidate_window.proto), written and read by hand: only their field numbers matter on the wire. */
internal class ProtoWriter {
    private val out = ByteArrayOutputStream()
    private fun varint(value: Long) {
        var v = value
        while (v and 0x7FL.inv() != 0L) { out.write(((v and 0x7F) or 0x80).toInt()); v = v ushr 7 }
        out.write(v.toInt())
    }
    fun int(field: Int, value: Long) = apply { varint((field shl 3).toLong()); varint(value) }
    fun bool(field: Int, value: Boolean) = int(field, if (value) 1 else 0)
    fun bytes(field: Int, value: ByteArray) = apply { varint(((field shl 3) or 2).toLong()); varint(value.size.toLong()); out.write(value) }
    fun string(field: Int, value: String) = bytes(field, value.toByteArray())
    fun message(field: Int, value: ProtoWriter) = bytes(field, value.toBytes())
    fun toBytes(): ByteArray = out.toByteArray()
}

/** One message's fields: each number's values, a varint as Long, a length-delimited field or group as [Proto]-ready
 * bytes. Groups (Preedit.Segment, CandidateWindow.Candidate) are read as if they were nested messages. */
internal class Proto(bytes: ByteArray, from: Int = 0, to: Int = bytes.size) {
    private val values = HashMap<Int, MutableList<Any>>()

    init {
        var at = from
        fun varint(): Long {
            var result = 0L; var shift = 0
            while (true) {
                val b = bytes[at++].toInt() and 0xFF
                result = result or ((b and 0x7F).toLong() shl shift)
                if (b and 0x80 == 0) return result
                shift += 7
            }
        }
        while (at < to) {
            val key = varint()
            val field = (key ushr 3).toInt()
            when ((key and 7).toInt()) {
                0 -> values.getOrPut(field, ::mutableListOf).add(varint())
                1 -> at += 8
                2 -> { val n = varint().toInt(); values.getOrPut(field, ::mutableListOf).add(bytes.copyOfRange(at, at + n)); at += n }
                3 -> {
                    // A group runs to its end tag: the same field number, wire type 4, at the same depth.
                    val start = at
                    var depth = 1
                    var end = at
                    while (depth > 0) {
                        end = at
                        val inner = varint()
                        when ((inner and 7).toInt()) {
                            0 -> varint()
                            1 -> at += 8
                            2 -> { val n = varint().toInt(); at += n }
                            3 -> depth++
                            4 -> depth--
                            5 -> at += 4
                        }
                    }
                    values.getOrPut(field, ::mutableListOf).add(bytes.copyOfRange(start, end))
                }
                5 -> at += 4
                else -> break
            }
        }
    }

    fun long(field: Int): Long? = values[field]?.lastOrNull() as? Long
    fun string(field: Int): String? = (values[field]?.lastOrNull() as? ByteArray)?.decodeToString()
    fun message(field: Int): Proto? = (values[field]?.lastOrNull() as? ByteArray)?.let { Proto(it) }
    fun messages(field: Int): List<Proto> = values[field].orEmpty().mapNotNull { (it as? ByteArray)?.let(::Proto) }
}
