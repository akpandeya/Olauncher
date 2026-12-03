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
import app.olauncher.helper.AppScope
import app.olauncher.helper.Haptics
import app.olauncher.helper.UndoMessage
import app.olauncher.lists.HomeListsLine
import app.olauncher.lists.Lists
import app.olauncher.lists.ListsState
import app.olauncher.lists.ListsStore
import app.olauncher.lists.TodoList
import app.olauncher.lists.applyListsUpdate
import app.olauncher.ui.lists.ListsFragment
import app.olauncher.ui.today.TodayCard
import app.olauncher.ui.today.TodayFragment
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "ListsCard"

/**
 * Pure row selection for the Today Lists card: at most [MAX_ROWS] rows, one per
 * list, filled in this order: the Inbox with open items (as a due row when any
 * are due), other lists with items due (today or overdue), one part-way reusable checklist, then the list chosen for
 * the home Lists line (Shopping by default). Dates are compared against the
 * [LocalDate] passed in, never against the clock. The home screen's one line
 * uses [HomeListsLine] instead. Only the Inbox row names an item that can be
 * ticked.
 */
object ListsCardLines {

    const val MAX_ROWS = 3

    /** One card row; every row opens the list [listId]. */
    sealed class Row {
        abstract val listId: String
        abstract val title: String

        /**
         * The Inbox with the item its box ticks: the oldest due one, else the
         * first open one in list order. [dueCount] is zero when nothing is due.
         */
        data class Inbox(
            override val listId: String,
            override val title: String,
            val itemId: String,
            val itemTitle: String,
            val openCount: Int,
            val dueCount: Int,
            val overdue: Boolean,
        ) : Row()

        /** The chosen list with its open item count. */
        data class Open(
            override val listId: String,
            override val title: String,
            val openCount: Int,
        ) : Row()

        /** A list with due items; [itemTitle] and [overdue] describe the oldest one. */
        data class Due(
            override val listId: String,
            override val title: String,
            val itemId: String,
            val itemTitle: String,
            val dueCount: Int,
            val overdue: Boolean,
        ) : Row()

        /** A reusable checklist with some items ticked and some still open. */
        data class Checklist(
            override val listId: String,
            override val title: String,
            val done: Int,
            val total: Int,
        ) : Row()
    }

    /** [chosenListId] is the stored home Lists line choice; blank means the default. */
    fun select(state: ListsState, today: LocalDate, chosenListId: String): List<Row> {
        val rows = LinkedHashMap<String, Row>()
        fun add(row: Row) {
            if (rows.size < MAX_ROWS && row.listId !in rows) rows[row.listId] = row
        }
        val due = dueRows(state, today.toEpochDay())
        inboxRow(state, due)?.let(::add)
        due.forEach(::add)
        partWayChecklists(state).firstOrNull { it.listId !in rows }?.let(::add)
        val chosen = HomeListsLine.select(state, chosenListId, fallbackTitle = "")
        chosen.listId?.let { id -> openRow(state, id, chosen.title)?.let(::add) }
        return rows.values.toList()
    }

    private fun inboxRow(state: ListsState, due: List<Row.Due>): Row.Inbox? {
        val inbox = Lists.inbox(state) ?: return null
        val open = Lists.visibleItems(state, inbox.id).filterNot { it.done }
        val inboxDue = due.firstOrNull { it.listId == inbox.id }
        val item = open.firstOrNull { it.id == inboxDue?.itemId } ?: open.firstOrNull() ?: return null
        return Row.Inbox(
            listId = inbox.id,
            title = inbox.title,
            itemId = item.id,
            itemTitle = item.title,
            openCount = open.size,
            dueCount = inboxDue?.dueCount ?: 0,
            overdue = inboxDue?.overdue == true,
        )
    }

    private fun openRow(state: ListsState, listId: String, title: String): Row.Open? {
        val open = Lists.openCount(state, listId)
        return if (open > 0) Row.Open(listId, title, open) else null
    }

    /** One row per live list with due items, the list with the oldest due item first. */
    private fun dueRows(state: ListsState, today: Long): List<Row.Due> {
        val lists = liveLists(state).associateBy { it.id }
        return state.items
            .filter { item -> !item.deleted && !item.done && item.dueDay?.let { it <= today } == true }
            .sortedWith(compareBy({ it.dueDay }, { it.created }, { it.id }))
            .groupBy { it.listId }
            .mapNotNull { (listId, items) ->
                val list = lists[listId] ?: return@mapNotNull null
                val oldest = items.first()
                Row.Due(
                    listId = listId,
                    title = list.title,
                    itemId = oldest.id,
                    itemTitle = oldest.title,
                    dueCount = items.size,
                    overdue = oldest.dueDay?.let { it < today } == true,
                )
            }
    }

    /** Part-way checklists, the most recently ticked first. */
    private fun partWayChecklists(state: ListsState): List<Row.Checklist> =
        liveLists(state)
            .filter { Lists.isChecklist(state, it.id) }
            .mapNotNull { list ->
                val counts = Lists.itemCounts(state, list.id)
                if (counts.done == 0 || counts.done == counts.total) return@mapNotNull null
                val lastTick = Lists.allItems(state, list.id).filter { it.done }.maxOf { it.doneAt ?: 0L }
                lastTick to Row.Checklist(list.id, list.title, counts.done, counts.total)
            }
            .sortedByDescending { (lastTick, _) -> lastTick }
            .map { (_, row) -> row }

    private fun liveLists(state: ListsState): List<TodoList> =
        state.lists.filterNot { it.deleted }.sortedBy { it.position }
}

/**
 * Lets one tick through per [COOLDOWN_MS]: after a tick the next item's box
 * appears in the same place, so the second tap of a double tap must not hit it.
 */
class ListsCardTickGate {
    private var lastTick: Long? = null

    /** [now] is a monotonic clock in milliseconds. */
    fun tryTick(now: Long): Boolean {
        val last = lastTick
        if (last != null && now - last < COOLDOWN_MS) return false
        lastTick = now
        return true
    }

    companion object {
        const val COOLDOWN_MS = 800L
    }
}

/**
 * A glance at up to three lists, hidden when there is nothing to show. Only the
 * Inbox row can tick its item; every row opens its list.
 */
object ListsCard : TodayCard {

    const val KEY = "lists"

    override val key: String = KEY
    override val titleRes: Int = R.string.lists_card_title
    override val emoji: String = "☑️"
    override val drawsOwnHeader: Boolean = true

    var storeProvider: ((Context) -> ListsStore)? = null
    var todaySupplier: () -> LocalDate = { LocalDate.now() }

    fun getStore(context: Context): ListsStore = storeProvider?.invoke(context) ?: ListsStore(context)

    /** Reads the local synced store; blocking, so call it off the main thread. */
    fun rows(context: Context): List<ListsCardLines.Row> =
        ListsCardLines.select(getStore(context).read(), todaySupplier(), Prefs(context).homeListsId)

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
            val rows = withContext(Dispatchers.IO) { ListsCard.rows(context) }
            if (hideIfEmpty && rows.isEmpty()) {
                refreshToday()
                return@launch
            }
            binding.tvCardTitle.setText(R.string.lists_card_title)
            renderRows(context, store, rows)
        }
    }

    private fun refreshToday() {
        (fragment as? TodayFragment)?.refreshCards()
    }

    private fun renderRows(context: Context, store: ListsStore, rows: List<ListsCardLines.Row>) {
        binding.itemsPanel.removeAllViews()
        val inflater = LayoutInflater.from(context)
        for (row in rows) {
            val view = ItemTodayListRowBinding.inflate(inflater, binding.itemsPanel, false)
            val name: String
            val meta: String
            when (row) {
                is ListsCardLines.Row.Inbox -> {
                    name = context.getString(R.string.lists_card_due_name, row.title, row.itemTitle)
                    meta = if (row.dueCount > 0) {
                        dueMeta(context, row.dueCount, row.overdue)
                    } else {
                        context.resources.getQuantityString(R.plurals.lists_open_count, row.openCount, row.openCount)
                    }
                    view.cbDone.isVisible = true
                    view.cbDone.contentDescription = context.getString(R.string.lists_item_check_cd, row.itemTitle)
                    view.cbDone.setOnClickListener {
                        if (tickGate.tryTick(SystemClock.elapsedRealtime())) {
                            Haptics.tick(it)
                            markDone(context, store, row.itemId)
                        } else {
                            view.cbDone.isChecked = false
                        }
                    }
                }
                is ListsCardLines.Row.Open -> {
                    name = row.title
                    meta = context.resources.getQuantityString(R.plurals.lists_open_count, row.openCount, row.openCount)
                }
                is ListsCardLines.Row.Due -> {
                    name = context.getString(R.string.lists_card_due_name, row.title, row.itemTitle)
                    meta = dueMeta(context, row.dueCount, row.overdue)
                }
                is ListsCardLines.Row.Checklist -> {
                    name = row.title
                    meta = context.getString(R.string.lists_checklist_meta, row.done, row.total)
                }
            }
            view.tvRowName.text = name
            view.tvRowMeta.text = meta
            view.root.contentDescription = context.getString(R.string.lists_card_cd, name, meta)
            view.root.setOnClickListener {
                Haptics.tick(it)
                ListsCard.openLists(fragment, row.listId)
            }
            binding.itemsPanel.addView(view.root)
        }
    }

    private fun dueMeta(context: Context, dueCount: Int, overdue: Boolean): String = when {
        dueCount > 1 -> context.resources.getQuantityString(R.plurals.lists_card_due_count, dueCount, dueCount)
        overdue -> context.getString(R.string.lists_card_overdue)
        else -> context.getString(R.string.lists_due_today)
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
