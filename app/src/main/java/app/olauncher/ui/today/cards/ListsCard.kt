package app.olauncher.ui.today.cards

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.os.bundleOf
import androidx.core.view.ViewCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import app.olauncher.R
import app.olauncher.data.Prefs
import app.olauncher.databinding.CardListsBinding
import app.olauncher.databinding.ItemTodayListRowBinding
import app.olauncher.helper.Haptics
import app.olauncher.lists.HomeListsLine
import app.olauncher.lists.Lists
import app.olauncher.lists.ListsState
import app.olauncher.lists.ListsStore
import app.olauncher.lists.TodoList
import app.olauncher.ui.lists.ListsFragment
import app.olauncher.ui.today.TodayCard
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Pure row selection for the Today Lists card: at most [MAX_ROWS] rows, one per
 * list, filled in this order: the Inbox with open items (as a due row when any
 * are due), other lists with items due (today or overdue), one part-way reusable checklist, then the list chosen for
 * the home Lists line (Shopping by default). Dates are compared against the
 * [LocalDate] passed in, never against the clock. The home screen's one line
 * uses [HomeListsLine] instead.
 */
object ListsCardLines {

    const val MAX_ROWS = 3

    /** One card row; every row opens the list [listId]. */
    sealed class Row {
        abstract val listId: String
        abstract val title: String

        /** A list with its open item count: the Inbox or the chosen list. */
        data class Open(
            override val listId: String,
            override val title: String,
            val openCount: Int,
        ) : Row()

        /** A list with due items; [itemTitle] and [overdue] describe the oldest one. */
        data class Due(
            override val listId: String,
            override val title: String,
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
        Lists.inbox(state)?.let { inbox ->
            val row = due.firstOrNull { it.listId == inbox.id } ?: openRow(state, inbox.id, inbox.title)
            row?.let(::add)
        }
        due.forEach(::add)
        partWayChecklists(state).firstOrNull { it.listId !in rows }?.let(::add)
        val chosen = HomeListsLine.select(state, chosenListId, fallbackTitle = "")
        chosen.listId?.let { id -> openRow(state, id, chosen.title)?.let(::add) }
        return rows.values.toList()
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

/** A read-only glance at up to three lists; hidden when there is nothing to show. */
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

    fun render() {
        val context = binding.root.context ?: return
        val scope = try {
            fragment.viewLifecycleOwner.lifecycleScope
        } catch (_: IllegalStateException) {
            return
        }
        job?.cancel()
        job = scope.launch {
            val rows = withContext(Dispatchers.IO) { ListsCard.rows(context) }
            binding.tvCardTitle.setText(R.string.lists_card_title)
            renderRows(context, rows)
        }
    }

    private fun renderRows(context: Context, rows: List<ListsCardLines.Row>) {
        binding.itemsPanel.removeAllViews()
        val inflater = LayoutInflater.from(context)
        for (row in rows) {
            val view = ItemTodayListRowBinding.inflate(inflater, binding.itemsPanel, false)
            val name: String
            val meta: String
            when (row) {
                is ListsCardLines.Row.Open -> {
                    name = row.title
                    meta = context.resources.getQuantityString(R.plurals.lists_open_count, row.openCount, row.openCount)
                }
                is ListsCardLines.Row.Due -> {
                    name = context.getString(R.string.lists_card_due_name, row.title, row.itemTitle)
                    meta = when {
                        row.dueCount > 1 ->
                            context.resources.getQuantityString(R.plurals.lists_card_due_count, row.dueCount, row.dueCount)
                        row.overdue -> context.getString(R.string.lists_card_overdue)
                        else -> context.getString(R.string.lists_due_today)
                    }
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
}
