package ly.anoma.hex.keyboard.japanese

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import ly.anoma.hex.R
import ly.anoma.hex.keyboard.HexKeyboard
import ly.anoma.hex.useInter
import kotlin.math.abs
import kotlin.math.roundToInt

/** The 日本語 candidate window over the letter rows while composing: Mozc's candidates ([CandidateWindow.pageItems]) in
 * [CandidateWindow.COLUMNS] columns with the focused one marked, the page's category label from Mozc
 * (CandidateList.category: 変換 or 予測), a page counter with ◀ ▶ keys and a sideways swipe that turn pages, and ✕ to
 * close without ending the composition. A tap commits that candidate by its Mozc id (SUBMIT_CANDIDATE). The bottom
 * row stays visible under it, so Space and 変換 keep converting; Back closes it too (HexKeyboard). */
internal class CandidateWindowView(context: Context, private val ime: HexKeyboard) : LinearLayout(context) {
    private val density = resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).roundToInt()
    private val ink = context.getColor(R.color.ink)
    private val quiet = context.getColor(R.color.quiet)
    private val key = context.getColor(R.color.key)
    private val rows = LinearLayout(context)
    private val label = TextView(context)
    private val previous: View
    private val next: View
    private val pageText = TextView(context)
    private val close: View
    private var page = 0
    private var pages = 0

    /** Whether the window is over the keys. */
    var shown = false
        private set

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onFling(first: MotionEvent?, second: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
            if (first == null) return false
            val dx = second.x - first.x
            val dy = second.y - first.y
            if (abs(dx) < dp(48) || abs(dx) < abs(dy) * 1.5f) return false
            // A swipe left turns to the next page, as the content would slide left.
            ime.engine.pageJapaneseCandidates(if (dx < 0) 1 else -1)
            return true
        }
    })

    init {
        orientation = VERTICAL
        background = GradientDrawable().apply { setColor(context.getColor(R.color.sheet)) }
        rows.orientation = VERTICAL
        addView(rows, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        val bar = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL; orientation = HORIZONTAL }
        label.apply { useInter(600); setTextColor(quiet); setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f); gravity = Gravity.CENTER_VERTICAL }
        bar.addView(label, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { marginStart = dp(12) })
        previous = button(R.drawable.ic_candidates_prev, R.string.keyboard_candidates_previous) { ime.engine.pageJapaneseCandidates(-1) }
        next = button(R.drawable.ic_candidates_next, R.string.keyboard_candidates_next) { ime.engine.pageJapaneseCandidates(1) }
        pageText.apply { useInter(500); setTextColor(quiet); setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f); gravity = Gravity.CENTER }
        close = button(R.drawable.ic_cancel, R.string.keyboard_candidates_close) { ime.engine.closeJapaneseCandidates() }
        bar.addView(previous, LayoutParams(dp(40), LayoutParams.MATCH_PARENT))
        bar.addView(pageText, LayoutParams(dp(44), LayoutParams.MATCH_PARENT))
        bar.addView(next, LayoutParams(dp(40), LayoutParams.MATCH_PARENT))
        bar.addView(close, LayoutParams(dp(40), LayoutParams.MATCH_PARENT))
        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, dp(36)))
        visibility = GONE
    }

    private fun button(icon: Int, description: Int, action: () -> Unit) = FrameLayout(context).apply {
        isFocusable = true; contentDescription = context.getString(description)
        addView(ImageView(context).apply { setImageResource(icon); imageTintList = android.content.res.ColorStateList.valueOf(ink) },
            FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
        setOnClickListener { action() }
    }

    /** Shows [window], or hides the window with null. */
    fun show(window: CandidateWindow?) {
        if (window == null || window.candidates.isEmpty()) {
            shown = false
            if (visibility != GONE) visibility = GONE
            return
        }
        shown = true
        if (visibility != VISIBLE) visibility = VISIBLE
        page = window.page
        pages = window.pageCount
        label.text = categoryLabel(window.category)
        label.visibility = if (label.text.isEmpty()) GONE else VISIBLE
        pageText.text = context.getString(R.string.keyboard_candidates_page, page + 1, pages)
        previous.isEnabled = page > 0
        previous.alpha = if (page > 0) 1f else 0.35f
        next.isEnabled = page < pages - 1
        next.alpha = if (page < pages - 1) 1f else 0.35f
        fill(window)
    }

    /** 変換 / 予測 from Mozc's CandidateList.category: CONVERSION is 変換, PREDICTION and SUGGESTION are 予測 (Gboard's
     * words for both); TRANSLITERATION and USAGE, which Mozc's engine sends no candidate list of, have none. */
    private fun categoryLabel(category: CandidateCategory?) = when (category) {
        CandidateCategory.Conversion -> context.getString(R.string.keyboard_category_conversion)
        CandidateCategory.Prediction, CandidateCategory.Suggestion -> context.getString(R.string.keyboard_category_prediction)
        else -> ""
    }

    private fun fill(window: CandidateWindow) {
        rows.removeAllViews()
        val items = window.pageItems
        val perRow = CandidateWindow.COLUMNS
        for (row in 0 until (CandidateWindow.PAGE_SIZE + perRow - 1) / perRow) {
            val line = LinearLayout(context).apply { orientation = HORIZONTAL }
            for (column in 0 until perRow) {
                val item = items.getOrNull(row * perRow + column)
                if (item == null) {
                    line.addView(View(context), LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
                    continue
                }
                val candidate = item.value
                val focused = item.index == window.focused
                val cell = LinearLayout(context).apply {
                    orientation = VERTICAL; gravity = Gravity.CENTER
                    isFocusable = true; isSelected = focused
                    setPadding(dp(6), 0, dp(6), 0)
                    if (focused) background = GradientDrawable().apply { setColor(key); cornerRadius = dp(14).toFloat() }
                    contentDescription = if (candidate.description.isNullOrEmpty()) candidate.text
                        else context.getString(R.string.keyboard_candidates_cell, candidate.text, candidate.description)
                    setOnClickListener { ime.engine.pickJapaneseCandidate(candidate.id) }
                }
                val word = TextView(context).apply {
                    text = candidate.text; useInter(if (focused) 600 else 400); setTextColor(ink)
                    setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16f); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                    gravity = Gravity.CENTER; includeFontPadding = false
                }
                cell.addView(word, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                if (!candidate.description.isNullOrEmpty()) {
                    val note = TextView(context).apply {
                        text = candidate.description; useInter(400); setTextColor(if (focused) ink else quiet)
                        setTextSize(TypedValue.COMPLEX_UNIT_DIP, 9f); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                        gravity = Gravity.CENTER; includeFontPadding = false
                    }
                    cell.addView(note, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                }
                line.addView(cell, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
            }
            rows.addView(line, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (shown) gestures.onTouchEvent(event)
        return super.dispatchTouchEvent(event)
    }
}
