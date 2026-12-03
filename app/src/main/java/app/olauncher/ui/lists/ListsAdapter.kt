package app.olauncher.ui.lists

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import app.olauncher.R
import app.olauncher.databinding.ItemListCardBinding
import app.olauncher.databinding.ItemListsHeaderBinding
import app.olauncher.helper.MotionPolicy
import app.olauncher.helper.SystemMotion
import app.olauncher.lists.ListsStatus
import app.olauncher.lists.TodoList
import app.olauncher.ui.today.attachPressScale

/** One row of the Lists overview: the scrolling header, then one card per list. */
sealed class OverviewItem {
    data class Header(
        val statusKind: ListsStatus.Kind,
        val text: String,
        val dotColor: Int,
        val showOverflow: Boolean,
    ) : OverviewItem()

    data class Card(val list: TodoList, val openCount: Int, val animate: Boolean = false) : OverviewItem()
}

/** What the overview adapter calls back for its header and cards. */
interface OverviewHost {
    fun onOverflowClick(anchor: View)
    fun onStatusClick(kind: ListsStatus.Kind)
    fun onCardClick(list: TodoList)
    fun onCardLongClick(list: TodoList, anchor: View)
}

/** Draws the Lists overview: [OverviewItem.Header] then the list cards. */
class ListsAdapter(private val host: OverviewHost) : ListAdapter<OverviewItem, RecyclerView.ViewHolder>(Diff) {

    override fun getItemViewType(position: Int): Int = when (getItem(position)) {
        is OverviewItem.Header -> VIEW_HEADER
        is OverviewItem.Card -> VIEW_CARD
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            VIEW_HEADER -> HeaderHolder(ItemListsHeaderBinding.inflate(inflater, parent, false), host)
            else -> CardHolder(ItemListCardBinding.inflate(inflater, parent, false), host)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = getItem(position)) {
            is OverviewItem.Header -> (holder as HeaderHolder).bind(item)
            is OverviewItem.Card -> (holder as CardHolder).bind(item, position)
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

        fun bind(item: OverviewItem.Header) {
            kind = item.statusKind
            binding.ivSyncDot.imageTintList = ColorStateList.valueOf(item.dotColor)
            binding.tvSync.text = item.text
            binding.syncRow.contentDescription = item.text
            binding.btnOverflow.visibility = if (item.showOverflow) View.VISIBLE else View.GONE
        }
    }

    private class CardHolder(
        private val binding: ItemListCardBinding,
        private val host: OverviewHost,
    ) : RecyclerView.ViewHolder(binding.root) {

        init {
            binding.root.attachPressScale()
        }

        fun bind(item: OverviewItem.Card, position: Int) {
            val context = binding.root.context
            val list = item.list
            val allDone = context.getString(R.string.lists_all_done)
            binding.tvListTitle.text = list.title
            binding.tvListCount.text = if (item.openCount == 0) allDone else item.openCount.toString()
            binding.tvListOwner.text = list.ownerName.takeIf { it.isNotBlank() }
                ?.let { context.getString(R.string.lists_from_owner, it) }
                .orEmpty()
            binding.tvListOwner.visibility = if (list.ownerName.isBlank()) View.GONE else View.VISIBLE
            val countCd = if (item.openCount == 0) allDone
            else context.resources.getQuantityString(R.plurals.lists_open_count, item.openCount, item.openCount)
            val suffix = listOfNotNull(countCd.takeIf { it.isNotBlank() }, list.ownerName.takeIf { it.isNotBlank() })
                .joinToString(", ")
            binding.root.contentDescription = context.getString(R.string.lists_card_cd, list.title, suffix)
            ViewCompat.replaceAccessibilityAction(
                binding.root,
                AccessibilityNodeInfoCompat.AccessibilityActionCompat(
                    AccessibilityNodeInfoCompat.ACTION_LONG_CLICK,
                    context.getString(R.string.lists_card_actions),
                ),
                null,
                null,
            )
            binding.root.setOnClickListener { host.onCardClick(list) }
            binding.root.setOnLongClickListener {
                host.onCardLongClick(list, binding.root)
                true
            }
            val animators = SystemMotion.isAnimationsEnabled(context)
            val duration = MotionPolicy.durationMs(MotionPolicy.TODAY_DURATION_MS, animators)
            if (item.animate && position <= MAX_STAGGERED && duration > 0L) {
                binding.root.alpha = 0f
                binding.root.translationY = 8f * context.resources.displayMetrics.density
                binding.root.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setStartDelay(MotionPolicy.staggerDelayMs(position, true))
                    .setDuration(duration)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            } else {
                binding.root.animate().cancel()
                binding.root.alpha = 1f
                binding.root.translationY = 0f
            }
        }
    }

    private object Diff : DiffUtil.ItemCallback<OverviewItem>() {
        override fun areItemsTheSame(old: OverviewItem, new: OverviewItem): Boolean = when {
            old is OverviewItem.Header && new is OverviewItem.Header -> true
            old is OverviewItem.Card && new is OverviewItem.Card -> old.list.id == new.list.id
            else -> false
        }

        override fun areContentsTheSame(old: OverviewItem, new: OverviewItem): Boolean = old == new
    }

    private companion object {
        const val VIEW_HEADER = 0
        const val VIEW_CARD = 1
        const val MAX_STAGGERED = 8
    }
}
