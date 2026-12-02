package app.olauncher.ui.lists

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.RecyclerView
import app.olauncher.R
import app.olauncher.helper.getColorFromAttr
import app.olauncher.lists.ListRows

/**
 * Draws the hairline between consecutive open items, starting at the text
 * column and stopping short of the trailing edge (mirrored for RTL).
 */
class ListDividerDecoration(context: Context, private val adapter: ListDetailAdapter) : RecyclerView.ItemDecoration() {

    private val insetStartPx = dp(context, 52)
    private val insetEndPx = dp(context, 12)
    private val paint = Paint().apply {
        color = context.getColorFromAttr(R.attr.inkMuted)
        alpha = 64
        strokeWidth = dp(context, 1).toFloat()
    }

    override fun onDraw(c: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        val rtl = ViewCompat.getLayoutDirection(parent) == ViewCompat.LAYOUT_DIRECTION_RTL
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            val position = parent.getChildAdapterPosition(child)
            if (position <= 0) continue
            if (!isOpenItem(position) || !isOpenItem(position - 1)) continue
            val top = child.bottom + child.translationY
            val start = (if (rtl) child.right - insetStartPx else child.left + insetStartPx).toFloat()
            val end = (if (rtl) child.left + insetEndPx else child.right - insetEndPx).toFloat()
            if (end > start) c.drawLine(start, top, end, top, paint)
        }
    }

    private fun isOpenItem(position: Int): Boolean {
        val row = adapter.currentList.getOrNull(position) as? ListRows.Row.Item ?: return false
        return !row.item.done
    }

    private fun dp(context: Context, value: Int): Int = (value * context.resources.displayMetrics.density).toInt()
}
