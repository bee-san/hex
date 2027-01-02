package ly.anoma.hex.keyboard

import android.content.Context
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.LinearLayout
import ly.anoma.hex.keyboard.japanese.Flick
import ly.anoma.hex.keyboard.japanese.JapaneseTwelveKey
import ly.anoma.hex.keyboard.japanese.TwelveKey

/** 日本語 12キー's keys (Labs › Keyboard › Japanese 12-key layout): Gboard's 12 キー flick board, drawn in place of the
 * letter rows. Four rows of three keys ([JapaneseTwelveKey.rows]); a key types its tap kana as the finger lifts, or
 * the kana the flick pointed at, the direction read from where the finger went down ([JapaneseTwelveKey.flick]). There
 * is no shift key and no swipe typing on this board. Holding a key shows the kana aimed at in the key's pop-up, as the
 * finger drags, and nothing else: Gboard's own hold list and flick threshold were not measured on a phone here. */
internal class TwelveKeyPad(
    private val context: Context,
    private val ime: HexKeyboard,
    private val feedback: LetterFeedback,
    private val caps: KeyCaps,
    private val roll: Rollover,
    private val side: Float,
    private val gap: Float,
    private val reach: Int,
) {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

    /** Draws the board into [rows] at [bands], one band a row, top first. */
    fun show(rows: LinearLayout, bands: List<KeyPlaneView.Band>) {
        for ((index, keys) in JapaneseTwelveKey.rows.withIndex()) {
            val band = bands.getOrElse(index) { bands.last() }
            val top = if (index == 0) reach else 0
            val row = KeyRowLayout(context, KEYS_PER_ROW, side, gap, band.top + top, band.under)
            rows.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, band.pitch + top))
            for ((at, key) in keys.withIndex()) row.add(cap(key), at.toFloat(), 1f)
        }
    }

    private fun cap(key: TwelveKey): KeyCap =
        caps.cap(key.label, key.label, caps.key, labelSize(key)) { type(key, Flick.Tap) }.also { install(it, key) }

    /** A kana key's kana is Gboard's letter size; 、。 and 大⇔小 read as their marks. */
    private fun labelSize(key: TwelveKey) = when (key.label.length) {
        1 -> 26f
        2 -> 23f
        else -> 16f
    }

    private fun type(key: TwelveKey, flick: Flick) {
        val outcome = key.outcome(flick) ?: return
        ime.engine.type(outcome.code.toString())
    }

    /** Reads the touch: the kana aimed at in the key's pop-up as it goes down and as the finger moves to another
     * flick, and that kana typed as the finger lifts. Rollover: a second finger going down types this key first, as
     * on every other key. */
    private fun install(k: KeyCap, key: TwelveKey) {
        var pointer = MotionEvent.INVALID_POINTER_ID
        var downX = 0f
        var downY = 0f
        var aimed = Flick.Tap
        fun preview(flick: Flick) {
            val outcome = key.outcome(flick)
            if (outcome != null && ime.feedback.popups && ime.previewAllowed) feedback.present(k.face, listOf(outcome.label))
            else feedback.clear()
        }
        fun aim(flick: Flick) {
            if (flick == aimed) return
            aimed = flick
            preview(aimed)
        }
        fun lift() {
            val pressed = k.isPressed
            k.isPressed = false; feedback.clear()
            if (pressed) type(key, aimed)
        }
        k.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                    if (e.actionMasked == MotionEvent.ACTION_POINTER_DOWN && roll.up(k)) lift()
                    val idx = e.actionIndex
                    pointer = e.getPointerId(idx)
                    downX = e.getX(idx); downY = e.getY(idx)
                    aimed = Flick.Tap
                    roll.down(k) { lift() }
                    v.isPressed = true
                    preview(aimed)
                }
                MotionEvent.ACTION_MOVE -> {
                    val idx = e.findPointerIndex(pointer)
                    if (idx >= 0 && k.isPressed) aim(JapaneseTwelveKey.flick(e.getX(idx) - downX, e.getY(idx) - downY, slop))
                }
                MotionEvent.ACTION_POINTER_UP -> if (e.getPointerId(e.actionIndex) == pointer) {
                    pointer = MotionEvent.INVALID_POINTER_ID
                    if (roll.up(k)) { lift(); k.typedOnLift() }
                }
                MotionEvent.ACTION_UP -> if (pointer != MotionEvent.INVALID_POINTER_ID) {
                    pointer = MotionEvent.INVALID_POINTER_ID
                    if (roll.up(k)) { lift(); k.typedOnLift() }
                }
                MotionEvent.ACTION_CANCEL -> {
                    pointer = MotionEvent.INVALID_POINTER_ID
                    roll.up(k); k.isPressed = false; feedback.clear()
                }
            }
            true
        }
    }

    private companion object {
        /** The keys across a row: あ か さ / た な は / ま や ら / 大⇔小 わ 、。 */
        const val KEYS_PER_ROW = 3f
    }
}
