package ly.anoma.hex.speech

/** Clean up what I say for Japanese (#3757): the hesitations and self-corrections a Japanese dictation carries, taken
 * out the way English's "um" and "no wait" are. Japanese has no spaces between words, so these rules read clauses,
 * the text between 、 and 。, rather than words. */
internal object JapaneseCleanup {
    // Where a clause starts: the text's start, after a comma or sentence mark, or after a space or line break.
    private const val START = "(?<=^|[、。！？!?\\s,])"
    // Sounds that are only ever hesitation, wherever a clause starts: えー, えーと, えっと, ええと, あのー, そのー, うーん, んー.
    private val hesitation = Regex("$START(?:えー+っ?と|えっと|ええ+っ?と|えー+|あの[ーう]+|その[ーう]+|うー+ん|うーむ|んー+)[ー〜]*[、,]?\\s*")
    // Words that are hesitation only at a clause's start with a pause after them: "あの、" but "あの人", "その、" but
    // "その件", "まあ、" but "まあまあ".
    private val pauseFillers = Regex("$START(?:あの|その|まあ|まー|なんか|あー|ま)[、,]\\s*")

    /** Takes out the hesitation sounds, in every style but Verbatim, as English's "um" and "uh" go. */
    fun hesitations(text: String): String = tidy(text.replace(hesitation, ""))

    /** Clean up what I say: the hesitations, the fillers said with a pause, then the corrections. */
    fun clean(text: String): String {
        var out = tidy(text.replace(hesitation, "").replace(pauseFillers, ""))
        // Each pass takes out one correction; a dictation with two has the second found on the next pass.
        repeat(4) { val next = corrected(out) ?: return out; out = next }
        return out
    }

    // A self-correction said after a pause: "3時、いや、4時", "明日、じゃなくて明後日", "田中さんに、違う、佐藤さんに".
    // "いや" must stand alone ("いやだ" is a word); "違う" needs its own pause after it.
    private val marker = Regex("、(?:いや(?=[、,]|[^\\p{IsHiragana}])|いえ(?=[、,])|じゃなくて|じゃなく|ではなくて|ではなく|" +
        "違う(?=[、,])|ちがう(?=[、,])|違った(?=[、,])|間違えた(?=[、,])|間違い(?=[、,])|訂正(?=[、,]))[、,]?\\s*")
    private const val PARTICLES = "はがをにでともへの"
    private val number = "[0-9０-９一二三四五六七八九十百千]+"
    private val counted = Regex("$number(?:時半?|分|日|月|年|人|個|円|回|本|枚|件|階|つ|週間|時間|ドル)?$")
    private val countedStart = Regex("^$number(?:時半?|分|日|月|年|人|個|円|回|本|枚|件|階|つ|週間|時間|ドル)?")
    private val day = "(?:今日|明日|明後日|あさって|昨日|おととい|一昨日|今週|来週|先週|今月|来月|先月|今年|来年|去年|[月火水木金土日]曜日?)"
    private val dayEnd = Regex("$day$")
    private val dayStart = Regex("^$day")

    /** The text with its first self-correction taken out, or null when there is none it can read safely. */
    private fun corrected(text: String): String? {
        for (m in marker.findAll(text)) {
            val clauseStart = text.lastIndexOfAny(charArrayOf('、', '。', '！', '？', '!', '?', '\n'), m.range.first - 1) + 1
            val said = text.substring(clauseStart, m.range.first)
            val fix = text.substring(m.range.last + 1)
            if (said.isBlank() || fix.isBlank()) continue
            val kept = kept(said, fix) ?: continue
            return tidy(text.substring(0, clauseStart) + kept + fix)
        }
        return null
    }

    /** What stays of [said] when [fix] corrects it, or null when that can't be read. */
    private fun kept(said: String, fix: String): String? {
        // A time, count or day put right: only that goes ("会議は3時、いや4時から" -> "会議は4時から").
        if (countedStart.containsMatchIn(fix)) counted.find(said)?.let { return said.substring(0, it.range.first) }
        if (dayStart.containsMatchIn(fix)) dayEnd.find(said)?.let { return said.substring(0, it.range.first) }
        val bare = said.dropLastWhile { it in PARTICLES && said.length > 1 }
        val inner = lastParticle(bare)
        // A short phrase with no particle inside it goes whole ("明日、じゃなくて明後日", "田中さんに、いや佐藤さんに").
        if (inner < 0) return ""
        // The fix restates the part after a particle, with the same particle at its end ("会議の場所は、いや時間は"):
        // what came before that particle stays.
        val ending = said.lastOrNull()?.takeIf { it in PARTICLES && said.length > bare.length } ?: return null
        val fixParticle = fix.indices.firstOrNull { fix[it] in PARTICLES && it > 0 && !isHiragana(fix[it - 1]) } ?: return null
        if (fix[fixParticle] != ending) return null
        return bare.substring(0, inner + 1)
    }

    /** Where the last particle inside [text] is, one that follows a kanji, katakana, digit or letter, or -1. */
    private fun lastParticle(text: String): Int {
        for (i in text.length - 1 downTo 1) if (text[i] in PARTICLES && !isHiragana(text[i - 1])) return i
        return -1
    }

    private fun isHiragana(c: Char) = c in 'ぁ'..'ゟ'

    /** The marks a removal can leave doubled or stranded: "、、", "、。", a clause opening with "、". */
    private fun tidy(text: String): String = text
        .replace(Regex("[、,]\\s*(?=[、。！？!?])"), "")
        .replace(Regex("(?<=^|[。！？!?\\n])\\s*[、,]\\s*"), "")
        .replace(Regex("[ \\t]{2,}"), " ")
        .trim()
}
