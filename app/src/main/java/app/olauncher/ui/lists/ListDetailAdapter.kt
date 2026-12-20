package app.olauncher.ui.lists

import android.content.res.ColorStateList
import android.graphics.Paint
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityViewCommand
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import app.olauncher.R
import app.olauncher.databinding.ItemListCheckoutBinding
import app.olauncher.databinding.ItemListDetailHeaderBinding
import app.olauncher.databinding.ItemListDoneHeaderBinding
import app.olauncher.databinding.ItemListEmptyBinding
import app.olauncher.databinding.ItemListFilterChipsBinding
import app.olauncher.databinding.ItemListItemBinding
import app.olauncher.databinding.ItemListShowMoreBinding
import app.olauncher.databinding.ItemListStartOverBinding
import app.olauncher.helper.MotionPolicy
import app.olauncher.helper.SystemMotion
import app.olauncher.helper.getColorFromAttr
import app.olauncher.helper.hapticLongClick
import app.olauncher.lists.ListRows
import app.olauncher.lists.ListsText
import app.olauncher.lists.TodoItem
import app.olauncher.ui.today.TodayChips
import app.olauncher.ui.today.attachPressScale
import java.time.LocalDate

/** What the detail adapter calls back for its header, rows and Done section. */
interface DetailHost {
    fun onBackClick()
    fun onOverflowClick(anchor: View)
    fun onItemClick(item: TodoItem)
    fun onCheckClick(item: TodoItem)
    fun onDoneToggle()
    fun onShowMore()
    fun onStartOver()
    fun onCheckout()
    fun onFilterClick(label: String?)
    fun onClearDone(anchor: View)
}

/** Draws one list: the header, its open items, the empty state and the Done section. */
class ListDetailAdapter(private val host: DetailHost) : ListAdapter<ListRows.Row, RecyclerView.ViewHolder>(Diff) {

    override fun getItemViewType(position: Int): Int = when (val row = getItem(position)) {
        is ListRows.Row.Header -> VIEW_HEADER
        is ListRows.Row.Filter -> VIEW_FILTER
        is ListRows.Row.Empty -> VIEW_EMPTY
        is ListRows.Row.DoneHeader -> VIEW_DONE_HEADER
        is ListRows.Row.Item -> if (row.item.done) VIEW_DONE_ITEM else VIEW_OPEN_ITEM
        is ListRows.Row.ShowMore -> VIEW_SHOW_MORE
        is ListRows.Row.StartOver -> VIEW_START_OVER
        is ListRows.Row.Checkout -> VIEW_CHECKOUT
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            VIEW_HEADER -> HeaderHolder(ItemListDetailHeaderBinding.inflate(inflater, parent, false), host)
            VIEW_FILTER -> FilterHolder(ItemListFilterChipsBinding.inflate(inflater, parent, false), host)
            VIEW_EMPTY -> EmptyHolder(ItemListEmptyBinding.inflate(inflater, parent, false))
            VIEW_DONE_HEADER -> DoneHeaderHolder(ItemListDoneHeaderBinding.inflate(inflater, parent, false), host)
            VIEW_SHOW_MORE -> ShowMoreHolder(ItemListShowMoreBinding.inflate(inflater, parent, false), host)
            VIEW_START_OVER -> StartOverHolder(ItemListStartOverBinding.inflate(inflater, parent, false), host)
            VIEW_CHECKOUT -> CheckoutHolder(ItemListCheckoutBinding.inflate(inflater, parent, false), host)
            else -> ItemHolder(ItemListItemBinding.inflate(inflater, parent, false), host)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = getItem(position)) {
            is ListRows.Row.Header -> (holder as HeaderHolder).bind(row)
            is ListRows.Row.Filter -> (holder as FilterHolder).bind(row)
            is ListRows.Row.Empty -> (holder as EmptyHolder).bind(row.kind)
            is ListRows.Row.DoneHeader -> (holder as DoneHeaderHolder).bind(row)
            is ListRows.Row.Item -> (holder as ItemHolder).bind(row)
            is ListRows.Row.ShowMore -> Unit // the button is wired once in the holder
            is ListRows.Row.StartOver -> Unit // the button is wired once in the holder
            is ListRows.Row.Checkout -> (holder as CheckoutHolder).bind(row)
        }
    }

    private class HeaderHolder(
        private val binding: ItemListDetailHeaderBinding,
        private val host: DetailHost,
    ) : RecyclerView.ViewHolder(binding.root) {

        init {
            binding.btnOverflow.setOnClickListener { host.onOverflowClick(binding.btnOverflow) }
        }

        fun bind(row: ListRows.Row.Header) {
            val context = binding.root.context
            binding.tvListTitle.text = row.title
            val meta = row.meta
            val text = if (meta.checklist) {
                context.getString(R.string.lists_checklist_meta, meta.done, meta.total)
            } else {
                context.resources.getQuantityString(R.plurals.lists_open_count, meta.open, meta.open)
            }
            binding.tvListMeta.text = if (meta.ownerName.isBlank()) text else {
                "$text · " + context.getString(R.string.lists_from_owner, meta.ownerName)
            }
        }
    }

    private class FilterHolder(
        private val binding: ItemListFilterChipsBinding,
        private val host: DetailHost,
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(row: ListRows.Row.Filter) {
            val context = binding.root.context
            binding.chipRow.removeAllViews()
            val gap = context.resources.getDimensionPixelSize(R.dimen.list_text_gap)
            val chips = ArrayList<Pair<String?, String>>()
            chips.add(null to context.getString(R.string.lists_filter_all))
            row.labels.forEach { chips.add(it to it) }
            for ((label, text) in chips) {
                val chip = TodayChips.newSelectableChip(context, text)
                chip.maxLines = 1
                chip.isSelected = if (label == null) row.selectedLabel == null else {
                    label.equals(row.selectedLabel, ignoreCase = true)
                }
                chip.setOnClickListener { host.onFilterClick(label) }
                binding.chipRow.addView(
                    chip,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { marginEnd = gap },
                )
            }
        }
    }

    private class EmptyHolder(private val binding: ItemListEmptyBinding) : RecyclerView.ViewHolder(binding.root) {

        fun bind(kind: ListRows.EmptyKind) {
            val context = binding.root.context
            when (kind) {
                ListRows.EmptyKind.NO_ITEMS -> {
                    binding.tvEmptyTitle.setText(R.string.lists_empty_title)
                    binding.tvEmptySub.setText(R.string.lists_empty_sub)
                }
                ListRows.EmptyKind.ALL_DONE -> {
                    binding.tvEmptyTitle.setText(R.string.lists_all_done_title)
                    binding.tvEmptySub.setText(R.string.lists_all_done_sub)
                }
            }
            binding.tvEmptySub.visibility = View.VISIBLE
        }
    }

    private class DoneHeaderHolder(
        private val binding: ItemListDoneHeaderBinding,
        private val host: DetailHost,
    ) : RecyclerView.ViewHolder(binding.root) {

        init {
            binding.doneToggle.setOnClickListener { host.onDoneToggle() }
            binding.btnClearDone.setOnClickListener { host.onClearDone(it) }
        }

        fun bind(row: ListRows.Row.DoneHeader) {
            val context = binding.root.context
            binding.tvDoneHeader.text = context.getString(R.string.lists_done_header, row.count)
            binding.btnClearDone.visibility = if (row.clearAllowed) View.VISIBLE else View.GONE
            val target = if (row.expanded) 180f else 0f
            val enabled = SystemMotion.isAnimationsEnabled(context)
            val duration = MotionPolicy.durationMs(MotionPolicy.TODAY_DURATION_MS, enabled)
            if (duration > 0L) {
                binding.ivChevron.animate().rotation(target).setDuration(duration)
                    .setInterpolator(DecelerateInterpolator()).start()
            } else {
                binding.ivChevron.rotation = target
            }
        }
    }

    private class ShowMoreHolder(
        binding: ItemListShowMoreBinding,
        host: DetailHost,
    ) : RecyclerView.ViewHolder(binding.root) {

        init {
            binding.btnShowMore.setOnClickListener { host.onShowMore() }
        }
    }

    private class StartOverHolder(
        binding: ItemListStartOverBinding,
        host: DetailHost,
    ) : RecyclerView.ViewHolder(binding.root) {

        init {
            binding.btnStartOver.setOnClickListener { host.onStartOver() }
        }
    }

    private class CheckoutHolder(
        private val binding: ItemListCheckoutBinding,
        host: DetailHost,
    ) : RecyclerView.ViewHolder(binding.root) {

        init {
            binding.btnCheckout.setOnClickListener { host.onCheckout() }
        }

        fun bind(row: ListRows.Row.Checkout) {
            binding.btnCheckout.text = binding.root.context.getString(R.string.lists_checkout, row.picked)
        }
    }

    private class ItemHolder(
        private val binding: ItemListItemBinding,
        private val host: DetailHost,
    ) : RecyclerView.ViewHolder(binding.root) {

        private var boundItem: TodoItem? = null

        init {
            binding.itemRow.attachPressScale()
            binding.itemRow.setOnClickListener {
                val item = boundItem ?: return@setOnClickListener
                if (item.done) host.onCheckClick(item) else host.onItemClick(item)
            }
            binding.itemRow.hapticLongClick { host.onItemClick(boundItem ?: return@hapticLongClick) }
        }

        fun bind(row: ListRows.Row.Item) {
            val context = binding.root.context
            val item = row.item
            val done = item.done
            boundItem = item
            binding.tvItemTitle.text = item.title
            binding.tvItemNote.text = item.note
            binding.tvItemNote.visibility = if (item.note.isBlank()) View.GONE else View.VISIBLE
            val labels = item.labels.filter { it.isNotBlank() }
            if (labels.isEmpty()) {
                binding.tvItemLabels.visibility = View.GONE
            } else {
                binding.tvItemLabels.visibility = View.VISIBLE
                binding.tvItemLabels.text = labels.joinToString(" · ")
            }
            binding.cbDone.isChecked = done
            binding.cbDone.setBackgroundResource(
                if (item.picked && !done) R.drawable.list_check_picked else R.drawable.list_check,
            )
            binding.cbDone.contentDescription = context.getString(
                when {
                    done -> R.string.lists_item_check_cd
                    item.picked -> R.string.lists_item_unpick_cd
                    else -> R.string.lists_item_pick_cd
                },
                item.title,
            )
            binding.cbDone.setOnClickListener { host.onCheckClick(item) }
            binding.tvItemTitle.paintFlags = if (done) {
                binding.tvItemTitle.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
            } else {
                binding.tvItemTitle.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv()
            }
            binding.textCol.alpha = if (done) DONE_ALPHA else 1f
            if (!SystemMotion.isAnimationsEnabled(context)) binding.cbDone.jumpDrawablesToCurrentState()
            binding.ivUnsynced.visibility = if (row.unsynced) View.VISIBLE else View.GONE
            bindDue(row)
            bindAccessibility(row)
        }

        private fun bindDue(row: ListRows.Row.Item) {
            val context = binding.root.context
            val dueDay = row.item.dueDay
            if (dueDay == null) {
                binding.tvDue.visibility = View.GONE
                return
            }
            binding.tvDue.visibility = View.VISIBLE
            val date = LocalDate.ofEpochDay(dueDay)
            when (row.dueKind) {
                ListRows.DueKind.TODAY -> {
                    binding.tvDue.text = context.getString(R.string.lists_due_today)
                    selectChip(context, selected = true, overdue = false)
                }
                ListRows.DueKind.OVERDUE -> {
                    binding.tvDue.text = context.getString(R.string.lists_due_overdue, ListsText.dateLabel(date).substringAfter(" "))
                    selectChip(context, selected = false, overdue = true)
                }
                ListRows.DueKind.FUTURE -> {
                    binding.tvDue.text = if (dueDay == LocalDate.now().toEpochDay() + 1) {
                        context.getString(R.string.lists_due_tomorrow)
                    } else {
                        ListsText.dateLabel(date)
                    }
                    selectChip(context, selected = false, overdue = false)
                }
                ListRows.DueKind.NONE -> binding.tvDue.visibility = View.GONE
            }
        }

        @android.annotation.SuppressLint("ResourceType") // text_colors_chip is a colour selector kept in drawable/
        private fun selectChip(context: android.content.Context, selected: Boolean, overdue: Boolean) {
            binding.tvDue.isSelected = selected
            binding.tvDue.setBackgroundResource(if (overdue) R.drawable.list_chip_overdue else R.drawable.today_chip)
            binding.tvDue.setTextColor(
                if (overdue) ColorStateList.valueOf(context.getColorFromAttr(R.attr.dangerColor))
                else AppCompatResources.getColorStateList(context, R.drawable.text_colors_chip),
            )
        }

        private fun bindAccessibility(row: ListRows.Row.Item) {
            val context = binding.root.context
            val item = row.item
            val parts = ArrayList<String>()
            parts.add(item.title)
            if (item.note.isNotBlank()) parts.add(item.note)
            if (item.picked && !item.done) parts.add(context.getString(R.string.lists_item_cd_picked))
            when (row.dueKind) {
                ListRows.DueKind.TODAY -> parts.add(context.getString(R.string.lists_item_cd_due, context.getString(R.string.lists_due_today)))
                ListRows.DueKind.OVERDUE -> {
                    val date = item.dueDay?.let { ListsText.dateLabel(LocalDate.ofEpochDay(it)).substringAfter(" ") }.orEmpty()
                    parts.add(context.getString(R.string.lists_item_cd_overdue, date))
                }
                ListRows.DueKind.FUTURE -> {
                    val date = item.dueDay?.let { ListsText.dateLabel(LocalDate.ofEpochDay(it)) }.orEmpty()
                    parts.add(context.getString(R.string.lists_item_cd_due, date))
                }
                ListRows.DueKind.NONE -> Unit
            }
            if (row.unsynced) parts.add(context.getString(R.string.lists_item_cd_unsynced))
            item.labels.filter { it.isNotBlank() }.forEach { label ->
                parts.add(context.getString(R.string.lists_item_cd_label, label))
            }
            binding.itemRow.contentDescription = parts.joinToString(", ")
            val label = context.getString(
                when {
                    item.done -> R.string.lists_item_mark_open
                    item.picked -> R.string.lists_item_mark_unpicked
                    else -> R.string.lists_item_mark_picked
                },
            )
            ViewCompat.replaceAccessibilityAction(
                binding.itemRow,
                AccessibilityNodeInfoCompat.AccessibilityActionCompat(R.id.lists_action_mark_done, label),
                null,
                AccessibilityViewCommand { _, _ ->
                    host.onCheckClick(item)
                    true
                },
            )
            // A done row reopens on tap; give screen readers a separate action
            // so the item sheet stays reachable. Open rows keep their usual
            // tap-to-open behaviour and the extra action is removed.
            ViewCompat.replaceAccessibilityAction(
                binding.itemRow,
                AccessibilityNodeInfoCompat.AccessibilityActionCompat(
                    R.id.lists_action_open_item,
                    context.getString(R.string.lists_item_open),
                ),
                null,
                if (item.done) AccessibilityViewCommand { _, _ ->
                    host.onItemClick(item)
                    true
                } else null,
            )
        }

        private companion object {
            const val DONE_ALPHA = 0.6f
        }
    }

    private object Diff : DiffUtil.ItemCallback<ListRows.Row>() {
        override fun areItemsTheSame(old: ListRows.Row, new: ListRows.Row): Boolean = when {
            old is ListRows.Row.Header && new is ListRows.Row.Header -> true
            old is ListRows.Row.Filter && new is ListRows.Row.Filter -> true
            old is ListRows.Row.Empty && new is ListRows.Row.Empty -> old.kind == new.kind
            old is ListRows.Row.DoneHeader && new is ListRows.Row.DoneHeader -> true
            old is ListRows.Row.Item && new is ListRows.Row.Item -> old.item.id == new.item.id
            old is ListRows.Row.ShowMore && new is ListRows.Row.ShowMore -> true
            old is ListRows.Row.StartOver && new is ListRows.Row.StartOver -> true
            old is ListRows.Row.Checkout && new is ListRows.Row.Checkout -> true
            else -> false
        }

        override fun areContentsTheSame(old: ListRows.Row, new: ListRows.Row): Boolean = old == new
    }

    private companion object {
        const val VIEW_HEADER = 0
        const val VIEW_OPEN_ITEM = 1
        const val VIEW_EMPTY = 2
        const val VIEW_DONE_HEADER = 3
        const val VIEW_DONE_ITEM = 4
        const val VIEW_FILTER = 5
        const val VIEW_SHOW_MORE = 6
        const val VIEW_START_OVER = 7
        const val VIEW_CHECKOUT = 8
    }
}
