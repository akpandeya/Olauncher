package app.olauncher.ui.lists

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.updateLayoutParams
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import app.olauncher.R
import app.olauncher.databinding.ItemListCardBinding
import app.olauncher.databinding.ItemListSublistBinding
import app.olauncher.databinding.ItemListsHeaderBinding
import app.olauncher.databinding.ItemListsHeadingBinding
import app.olauncher.helper.MotionPolicy
import app.olauncher.helper.SystemMotion
import app.olauncher.lists.GroupPosition
import app.olauncher.lists.ListsOverviewPlanner
import app.olauncher.lists.ListsStatus
import app.olauncher.lists.OverviewRow
import app.olauncher.lists.TodoList
import app.olauncher.ui.today.attachPressScale

/** What the overview adapter calls back for its header and tappable list rows. */
interface OverviewHost {
    fun onOverflowClick(anchor: View)
    fun onStatusClick(kind: ListsStatus.Kind)
    fun onCardClick(list: TodoList)
    fun onCardLongClick(list: TodoList, anchor: View)
}

/** Draws exactly the rows [ListsOverviewPlanner] decided: header, cards, sub-lists and headings. */
class ListsAdapter(private val host: OverviewHost) : ListAdapter<OverviewRow, RecyclerView.ViewHolder>(Diff) {

    override fun getItemViewType(position: Int): Int = when (getItem(position)) {
        is OverviewRow.Header -> VIEW_HEADER
        is OverviewRow.ListLine.Card -> VIEW_CARD
        is OverviewRow.ListLine.Sublist -> VIEW_SUBLIST
        else -> VIEW_HEADING
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            VIEW_HEADER -> HeaderHolder(ItemListsHeaderBinding.inflate(inflater, parent, false), host)
            VIEW_CARD -> {
                val binding = ItemListCardBinding.inflate(inflater, parent, false)
                LineHolder(binding.root, binding.tvListTitle, binding.tvListCount, binding.tvListOwner, host, false)
            }
            VIEW_SUBLIST -> {
                val binding = ItemListSublistBinding.inflate(inflater, parent, false)
                LineHolder(binding.root, binding.tvListTitle, binding.tvListCount, binding.tvListOwner, host, true)
            }
            else -> HeadingHolder(ItemListsHeadingBinding.inflate(inflater, parent, false), host)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = getItem(position)) {
            is OverviewRow.Header -> (holder as HeaderHolder).bind(item)
            is OverviewRow.ListLine -> (holder as LineHolder).bind(item, position)
            is OverviewRow.Heading -> (holder as HeadingHolder).bind(item, position)
        }
    }

    private class HeaderHolder(
        private val binding: ItemListsHeaderBinding,
        private val host: OverviewHost,
    ) : RecyclerView.ViewHolder(binding.root) {

        private var kind: ListsStatus.Kind? = null

        init {
            binding.btnOverflow.setOnClickListener { host.onOverflowClick(binding.btnOverflow) }
            // "Sign in again to sync" opens the sign-in dialog, "Couldn't sync" retries.
            binding.syncRow.setOnClickListener { kind?.let(host::onStatusClick) }
        }

        fun bind(item: OverviewRow.Header) {
            kind = item.statusKind
            binding.ivSyncDot.imageTintList = ColorStateList.valueOf(item.dotColor)
            binding.tvSync.text = item.text
            binding.syncRow.contentDescription = item.text
            binding.btnOverflow.visibility = if (item.showOverflow) View.VISIBLE else View.GONE
        }
    }

    /** Cards and indented sub-list lines carry the same counts, owner and actions. */
    private class LineHolder(
        private val root: View,
        private val titleView: TextView,
        private val countView: TextView,
        private val ownerView: TextView,
        private val host: OverviewHost,
        private val compact: Boolean,
    ) : RecyclerView.ViewHolder(root) {

        fun bind(item: OverviewRow.ListLine, position: Int) {
            val context = root.context
            val list = item.list
            val allDone = context.getString(R.string.lists_all_done)
            titleView.text = if (item.isChecklist) {
                context.getString(R.string.lists_checklist_marker_title, list.title)
            } else {
                list.title
            }
            countView.visibility = if (item.showCount) View.VISIBLE else View.GONE
            countView.text = if (!item.showCount) ""
            else if (item.isChecklist) "${item.doneCount}/${item.totalCount}"
            else if (item.openCount == 0) allDone else item.openCount.toString()
            ownerView.text = list.ownerName.takeIf { it.isNotBlank() }
                ?.let { context.getString(R.string.lists_from_owner, it) }
                .orEmpty()
            ownerView.visibility = if (list.ownerName.isBlank()) View.GONE else View.VISIBLE
            val countCd = if (!item.showCount) ""
            else if (item.isChecklist) {
                context.getString(R.string.lists_checklist_meta, item.doneCount, item.totalCount)
            } else if (item.openCount == 0) allDone
            else context.resources.getQuantityString(R.plurals.lists_open_count, item.openCount, item.openCount)
            val suffix = listOfNotNull(
                context.getString(R.string.lists_checklist_cd).takeIf { item.isChecklist },
                countCd.takeIf { it.isNotBlank() },
                list.ownerName.takeIf { it.isNotBlank() },
            ).joinToString(", ")
            root.contentDescription = if (suffix.isBlank()) list.title
            else context.getString(R.string.lists_card_cd, list.title, suffix)
            root.replaceLongClickAction()
            root.setOnClickListener { host.onCardClick(list) }
            root.setOnLongClickListener {
                host.onCardLongClick(list, root)
                true
            }
            // One full-width panel per card group: only the last line owns the gap below it.
            // Depth indents the content inside the panel, not the panel itself.
            root.setBackgroundResource(backgroundFor(item.groupPosition))
            val horizontal = context.resources.getDimensionPixelSize(R.dimen.list_card_padding_horizontal)
            val indent = if (compact) {
                item.depth * context.resources.getDimensionPixelSize(R.dimen.list_overview_indent)
            } else {
                0
            }
            root.setPaddingRelative(horizontal + indent, root.paddingTop, horizontal, root.paddingBottom)
            root.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                marginStart = 0
                bottomMargin = if (item.groupPosition.endsGroup) {
                    context.resources.getDimensionPixelSize(R.dimen.list_card_gap)
                } else {
                    0
                }
            }
            // Scaling one line of a multi-line panel would tear the group apart.
            root.setLinePressScale(item.groupPosition == GroupPosition.ONLY)
            animateRow(root, item.animate, position)
        }
    }

    /** A heading opens and manages the container its last path segment names. */
    private class HeadingHolder(
        private val binding: ItemListsHeadingBinding,
        private val host: OverviewHost,
    ) : RecyclerView.ViewHolder(binding.root) {

        init {
            ViewCompat.setAccessibilityHeading(binding.root, true)
            binding.root.attachPressScale()
        }

        fun bind(item: OverviewRow.Heading, position: Int) {
            val context = binding.root.context
            binding.tvHeading.text = item.path
            binding.root.contentDescription = item.path
            binding.root.replaceLongClickAction()
            binding.root.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                marginStart = item.depth * context.resources.getDimensionPixelSize(R.dimen.list_overview_indent)
            }
            binding.root.setOnClickListener { host.onCardClick(item.list) }
            binding.root.setOnLongClickListener {
                host.onCardLongClick(item.list, binding.root)
                true
            }
            animateRow(binding.root, item.animate, position)
        }
    }

    private object Diff : DiffUtil.ItemCallback<OverviewRow>() {
        override fun areItemsTheSame(old: OverviewRow, new: OverviewRow): Boolean = when {
            old is OverviewRow.Header && new is OverviewRow.Header -> true
            old is OverviewRow.ListLine.Card && new is OverviewRow.ListLine.Card -> old.list.id == new.list.id
            old is OverviewRow.ListLine.Sublist && new is OverviewRow.ListLine.Sublist -> old.list.id == new.list.id
            old is OverviewRow.Heading && new is OverviewRow.Heading -> old.list.id == new.list.id
            else -> false
        }

        override fun areContentsTheSame(old: OverviewRow, new: OverviewRow): Boolean = old == new
    }

    private companion object {
        const val VIEW_HEADER = 0
        const val VIEW_CARD = 1
        const val VIEW_SUBLIST = 2
        const val VIEW_HEADING = 3
    }
}

private fun View.replaceLongClickAction() {
    ViewCompat.replaceAccessibilityAction(
        this,
        AccessibilityNodeInfoCompat.AccessibilityActionCompat(
            AccessibilityNodeInfoCompat.ACTION_LONG_CLICK,
            context.getString(R.string.lists_card_actions),
        ),
        null,
        null,
    )
}

/** The panel piece drawn for a line's place in its card group. */
private fun backgroundFor(position: GroupPosition): Int = when (position) {
    GroupPosition.ONLY -> R.drawable.today_panel
    GroupPosition.TOP -> R.drawable.list_panel_top
    GroupPosition.MIDDLE -> R.drawable.list_panel_middle
    GroupPosition.BOTTOM -> R.drawable.list_panel_bottom
}

/** Rebinds reset the listener and any press scale left on a recycled row. */
private fun View.setLinePressScale(enabled: Boolean) {
    animate().cancel()
    scaleX = 1f
    scaleY = 1f
    if (enabled) attachPressScale() else setOnTouchListener(null)
}

/** The first render staggers every list row, headings included. */
private fun animateRow(view: View, animate: Boolean, position: Int) {
    val context = view.context
    val animators = SystemMotion.isAnimationsEnabled(context)
    val duration = MotionPolicy.durationMs(MotionPolicy.TODAY_DURATION_MS, animators)
    if (animate && position <= MAX_STAGGERED && duration > 0L) {
        view.alpha = 0f
        view.translationY = 8f * context.resources.displayMetrics.density
        view.animate()
            .alpha(1f)
            .translationY(0f)
            .setStartDelay(MotionPolicy.staggerDelayMs(position, true))
            .setDuration(duration)
            .setInterpolator(DecelerateInterpolator())
            .start()
    } else {
        view.animate().cancel()
        view.alpha = 1f
        view.translationY = 0f
    }
}

private const val MAX_STAGGERED = 8
