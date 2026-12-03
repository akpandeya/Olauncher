package app.olauncher.ui.today.cards

import android.content.Context
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.os.bundleOf
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import app.olauncher.R
import app.olauncher.data.Prefs
import app.olauncher.databinding.CardListsBinding
import app.olauncher.databinding.ItemTodayListRowBinding
import app.olauncher.databinding.ItemTodayListsHeadingBinding
import app.olauncher.helper.AppScope
import app.olauncher.helper.Haptics
import app.olauncher.helper.UndoMessage
import app.olauncher.lists.Lists
import app.olauncher.lists.ListsStore
import app.olauncher.lists.TodayListsChoice
import app.olauncher.lists.applyListsUpdate
import app.olauncher.ui.lists.ListsFragment
import app.olauncher.ui.today.TodayCard
import app.olauncher.ui.today.TodayFragment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "ListsCard"

/**
 * A glance at the user's chosen lists, each with a heading and its first few
 * open items. Every item has its own tick box; every heading and item opens the
 * list. The card is hidden when none of the chosen lists has an open item.
 */
object ListsCard : TodayCard {

    const val KEY = "lists"

    override val key: String = KEY
    override val titleRes: Int = R.string.lists_card_title
    override val emoji: String = "☑️"
    override val drawsOwnHeader: Boolean = true

    var storeProvider: ((Context) -> ListsStore)? = null

    fun getStore(context: Context): ListsStore = storeProvider?.invoke(context) ?: ListsStore(context)

    /** Reads the local synced store; blocking, so call it off the main thread. */
    fun rows(context: Context): List<ListsCardLines.Block> {
        val choice = TodayListsChoice.decode(Prefs(context).todayListsChoice)
        return ListsCardLines.select(getStore(context).read(), choice)
    }

    override fun hasContent(context: Context): Boolean = rows(context).isNotEmpty()

    override fun createView(inflater: LayoutInflater, parent: ViewGroup, fragment: Fragment): View {
        val binding = CardListsBinding.inflate(inflater, parent, false)
        ViewCompat.setAccessibilityHeading(binding.tvCardTitle, true)
        val cardView = ListsCardView(binding, fragment)
        binding.root.tag = cardView
        // The card body and the title open the Lists overview; a row opens its own list.
        val open = View.OnClickListener {
            Haptics.tick(it)
            openLists(fragment)
        }
        binding.root.setOnClickListener(open)
        binding.tvCardTitle.setOnClickListener(open)
        cardView.render()
        return binding.root
    }

    override fun onResume(view: View) {
        (view.tag as? ListsCardView)?.render()
    }

    /**
     * Opens the Lists screen, which goes straight on to [listId] when given: the
     * same route as the home Lists line, so Back lands on the overview first.
     */
    internal fun openLists(fragment: Fragment, listId: String? = null) {
        val nav = fragment.findNavController()
        // A second tap before the screen changes must not navigate twice.
        if (nav.currentDestination?.id != R.id.todayFragment) return
        val args = listId?.let { bundleOf(ListsFragment.ARG_LIST_ID to it) }
        nav.navigate(R.id.action_todayFragment_to_listsFragment, args)
    }
}

/** Per-view state of the Lists card; lives and dies with the card's root view. */
internal class ListsCardView(
    private val binding: CardListsBinding,
    private val fragment: Fragment,
) {
    private var job: Job? = null
    private val tickGate = ListsCardTickGate()

    /** With [hideIfEmpty], a redraw that finds no rows has Today drop the whole panel. */
    fun render(hideIfEmpty: Boolean = false) {
        val context = binding.root.context ?: return
        val scope = try {
            fragment.viewLifecycleOwner.lifecycleScope
        } catch (_: IllegalStateException) {
            return
        }
        job?.cancel()
        job = scope.launch {
            val store = ListsCard.getStore(context)
            val blocks = withContext(Dispatchers.IO) { ListsCard.rows(context) }
            if (hideIfEmpty && blocks.isEmpty()) {
                refreshToday()
                return@launch
            }
            binding.tvCardTitle.setText(R.string.lists_card_title)
            renderBlocks(context, store, blocks)
        }
    }

    private fun refreshToday() {
        (fragment as? TodayFragment)?.refreshCards()
    }

    private fun renderBlocks(context: Context, store: ListsStore, blocks: List<ListsCardLines.Block>) {
        binding.itemsPanel.removeAllViews()
        val inflater = LayoutInflater.from(context)
        for (block in blocks) {
            val heading = ItemTodayListsHeadingBinding.inflate(inflater, binding.itemsPanel, false)
            val openCount = context.resources.getQuantityString(
                R.plurals.lists_open_count,
                block.openCount,
                block.openCount,
            )
            heading.root.text = context.getString(R.string.lists_card_heading, block.title, openCount)
            heading.root.contentDescription = context.getString(
                R.string.lists_card_open_list_cd,
                context.getString(R.string.lists_card_cd, block.title, openCount),
            )
            ViewCompat.setAccessibilityHeading(heading.root, true)
            heading.root.setOnClickListener {
                Haptics.tick(it)
                ListsCard.openLists(fragment, block.listId)
            }
            binding.itemsPanel.addView(heading.root)

            for (item in block.items) {
                val view = ItemTodayListRowBinding.inflate(inflater, binding.itemsPanel, false)
                view.tvRowName.text = item.title
                view.tvRowMeta.isVisible = false
                view.cbDone.isVisible = true
                view.cbDone.isChecked = false
                view.cbDone.contentDescription = context.getString(R.string.lists_item_check_cd, item.title)
                view.cbDone.setOnClickListener {
                    if (tickGate.tryTick(SystemClock.elapsedRealtime())) {
                        Haptics.tick(it)
                        markDone(context, store, item.id)
                    } else {
                        view.cbDone.isChecked = false
                    }
                }
                view.root.contentDescription =
                    context.getString(R.string.lists_card_open_item_cd, item.title, block.title)
                view.root.setOnClickListener {
                    Haptics.tick(it)
                    ListsCard.openLists(fragment, block.listId)
                }
                binding.itemsPanel.addView(view.root)
            }
        }
    }

    /** Writes the tick through the store off the main thread, then offers the lists-screen Undo. */
    private fun markDone(context: Context, store: ListsStore, itemId: String) {
        val appContext = context.applicationContext
        val scope = try {
            fragment.viewLifecycleOwner.lifecycleScope
        } catch (_: IllegalStateException) {
            return
        }
        scope.launch {
            val ticked = withContext(Dispatchers.IO) {
                applyListsUpdate(store, appContext, TAG) { s ->
                    Lists.markDoneOnce(s, itemId, System.currentTimeMillis())
                }
            }
            // Redraws after a failed write too, which unticks the box.
            render(hideIfEmpty = ticked)
            if (!ticked) return@launch
            UndoMessage.show(fragment.activity, context.getString(R.string.lists_undo_item_done)) {
                AppScope.scope.launch {
                    applyListsUpdate(store, appContext, TAG) { s ->
                        Lists.undoDoneOnce(s, itemId, System.currentTimeMillis())
                    }
                    withContext(Dispatchers.Main) {
                        // A hidden or replaced card needs Today to build it again.
                        if (binding.root.isAttachedToWindow) render() else refreshToday()
                    }
                }
            }
        }
    }
}
