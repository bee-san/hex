package ly.anoma.hex.keyboard

import android.view.MotionEvent
import android.view.ViewConfiguration

/** The 変換 key on the 日本語 layout's bottom row, beside the space bar: a tap converts or steps to the next
 * candidate while something is being written (as Space does), and types nothing with nothing composing; a hold of
 * [KeyboardMetrics.TALK_HOLD_MS] cancels the composition (Mozc's REVERT, which drops it without typing it). The tap
 * goes through the key's own click listener; the hold calls [cancel]. */
internal object HenkanKey {
    fun install(key: KeyCap, cancel: () -> Unit) {
        val slop = ViewConfiguration.get(key.context).scaledTouchSlop
        var pointer = MotionEvent.INVALID_POINTER_ID
        var holding = false
        var cancelled = false
        val hold = Runnable {
            if (holding) {
                holding = false; cancelled = true
                key.isPressed = false
                cancel()
            }
        }
        key.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    pointer = e.getPointerId(0); cancelled = false; holding = true
                    key.isPressed = true
                    key.postDelayed(hold, KeyboardMetrics.TALK_HOLD_MS)
                }
                MotionEvent.ACTION_MOVE -> if (holding) {
                    val at = e.findPointerIndex(pointer)
                    if (at >= 0 && (e.getX(at) < -slop || e.getX(at) > key.width + slop ||
                            e.getY(at) < -slop || e.getY(at) > key.height + slop)) {
                        key.removeCallbacks(hold); holding = false; key.isPressed = false
                    }
                }
                MotionEvent.ACTION_UP -> if (pointer != MotionEvent.INVALID_POINTER_ID) {
                    key.removeCallbacks(hold)
                    val tapped = holding && !cancelled && key.isPressed
                    holding = false; pointer = MotionEvent.INVALID_POINTER_ID; key.isPressed = false
                    if (tapped) { key.performClick(); key.typedOnLift() }
                }
                MotionEvent.ACTION_CANCEL -> {
                    key.removeCallbacks(hold)
                    holding = false; pointer = MotionEvent.INVALID_POINTER_ID; key.isPressed = false
                }
            }
            true
        }
    }
}
