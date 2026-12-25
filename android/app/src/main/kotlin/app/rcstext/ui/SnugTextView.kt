package app.rcstext.ui

import android.content.Context
import android.widget.TextView
import kotlin.math.ceil

/** Only as wide as its longest line. Android's own keeps the full width once a text wraps or ends in spaces. */
class SnugTextView(context: Context) : TextView(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val lines = layout ?: return
        if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY || lines.lineCount == 0) return
        val widest = (0 until lines.lineCount).maxOf(lines::getLineMax)
        val snug = ceil(widest).toInt() + 1 + totalPaddingLeft + totalPaddingRight
        if (snug < measuredWidth) super.onMeasure(MeasureSpec.makeMeasureSpec(snug, MeasureSpec.EXACTLY), heightMeasureSpec)
    }
}
