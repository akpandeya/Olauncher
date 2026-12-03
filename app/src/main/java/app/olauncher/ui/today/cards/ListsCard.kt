package app.olauncher.ui.today.cards

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import app.olauncher.R
import app.olauncher.databinding.CardListsBinding
import app.olauncher.helper.AppScope
import app.olauncher.helper.Haptics
import app.olauncher.helper.UndoMessage
import app.olauncher.lists.Lists
import app.olauncher.lists.ListsState
import app.olauncher.lists.ListsStore
import app.olauncher.lists.TodoItem
import app.olauncher.lists.applyListsUpdate
import app.olauncher.ui.today.TodayCard
import java.time.LocalDate
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "ListsCard"

/**
 * Pure selection for the Today Lists card and the home Lists line. The Inbox
 * supplies the soonest open items (overdue or due today, then undated); a
 * separate open count comes from the Shopping list. All dates are compared
 * against the [LocalDate] passed in, never against the clock, so this is unit
 * testable.
 */
object ListsCardLines {

    /** How many Inbox items the card lists. */
    const val MAX_DUE = 3

    /** [due] are the card rows; [home] is the one item the home line shows; [inboxOpenCount] is every open Inbox item. */
    data class Lines(
        val due: List<TodoItem>,
        val home: TodoItem?,
        val shoppingCount: Int,
        val inboxOpenCount: Int,
    ) {
        val hasContent: Boolean get() = due.isNotEmpty() || shoppingCount > 0
    }

    fun select(state: ListsState, today: LocalDate): Lines {
        val inbox = Lists.inbox(state)
        val day = today.toEpochDay()
        val open = if (inbox == null) {
            emptyList()
        } else {
            state.items.filter { !it.deleted && !it.done && it.listId == inbox.id }
        }
        val due = open
            .filter { it.dueDay?.let { due -> due <= day } == true }
            .sortedWith(compareBy({ it.dueDay }, { it.created }, { it.id }))
        val undated = open
            .filter { it.dueDay == null }
            .sortedWith(compareBy({ it.created }, { it.id }))
        val shopping = Lists.findListByTitle(state, Lists.SHOPPING_TITLE)
        val shoppingCount = if (shopping == null) 0 else Lists.openCount(state, shopping.id)
        return Lines(
            due = due.take(MAX_DUE),
            home = due.firstOrNull() ?: undated.firstOrNull(),
            shoppingCount = shoppingCount,
            inboxOpenCount = open.size,
        )
    }

    /** Same as [select]; lets callers read `ListsCardLines(state, today)`. */
    operator fun invoke(state: ListsState, today: LocalDate): Lines = select(state, today)

    /** "+2 more" for the home line, built from [format]; null when nothing is hidden. */
    fun moreText(count: Int, format: String): String? =
        if (count > 0) String.format(Locale.ROOT, format, count) else null
}

/** The open Inbox items due now and the Shopping open count; hidden when it has neither. */
object ListsCard : TodayCard {

    const val KEY = "lists"

    override val key: String = KEY
    override val titleRes: Int = R.string.lists_card_title
    override val emoji: String = "☑️"
    override val drawsOwnHeader: Boolean = true

    var storeProvider: ((Context) -> ListsStore)? = null
    var todaySupplier: () -> LocalDate = { LocalDate.now() }

    fun getStore(context: Context): ListsStore = storeProvider?.invoke(context) ?: ListsStore(context)

    override fun hasContent(context: Context): Boolean =
        ListsCardLines.select(getStore(context).read(), todaySupplier()).hasContent

    override fun createView(inflater: LayoutInflater, parent: ViewGroup, fragment: Fragment): View {
        val binding = CardListsBinding.inflate(inflater, parent, false)
        ViewCompat.setAccessibilityHeading(binding.tvCardTitle, true)
        val cardView = ListsCardView(binding, fragment)
        binding.root.tag = cardView
        // The card body and the title open the Lists screen; only a tap on an item's box ticks.
        val open = View.OnClickListener {
            Haptics.tick(it)
            val nav = fragment.findNavController()
            if (nav.currentDestination?.id == R.id.todayFragment) nav.navigate(R.id.action_todayFragment_to_listsFragment)
        }
        binding.root.setOnClickListener(open)
        binding.tvCardTitle.setOnClickListener(open)
        cardView.render()
        return binding.root
    }

    override fun onResume(view: View) {
        (view.tag as? ListsCardView)?.render()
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
            val store = ListsCard.getStore(context)
            val state = withContext(Dispatchers.IO) { store.read() }
            val lines = ListsCardLines.select(state, ListsCard.todaySupplier())
            binding.tvCardTitle.setText(R.string.lists_card_title)
            renderItems(context, store, lines.due)
            binding.tvShopping.isVisible = lines.shoppingCount > 0
            if (lines.shoppingCount > 0) {
                binding.tvShopping.text = context.getString(R.string.lists_card_shopping, lines.shoppingCount)
            }
        }
    }

    private fun renderItems(context: Context, store: ListsStore, items: List<TodoItem>) {
        binding.itemsPanel.removeAllViews()
        val inflater = LayoutInflater.from(context)
        for (item in items) {
            val box = inflater.inflate(R.layout.item_list_checkbox, binding.itemsPanel, false) as CheckBox
            box.text = item.title
            box.isChecked = false
            box.setOnClickListener {
                Haptics.tick(it)
                markDone(context, store, item)
            }
            binding.itemsPanel.addView(box)
        }
    }

    /** Writes the tick through the store off the main thread, then offers the lists-screen Undo. */
    private fun markDone(context: Context, store: ListsStore, item: TodoItem) {
        val appContext = context.applicationContext
        val scope = try {
            fragment.viewLifecycleOwner.lifecycleScope
        } catch (_: IllegalStateException) {
            return
        }
        scope.launch {
            val ticked = withContext(Dispatchers.IO) {
                applyListsUpdate(store, appContext, TAG) { s ->
                    Lists.markDoneOnce(s, item.id, System.currentTimeMillis())
                }
            }
            if (!ticked) return@launch
            render()
            UndoMessage.show(fragment.activity, context.getString(R.string.lists_undo_item_done)) {
                AppScope.scope.launch {
                    applyListsUpdate(store, appContext, TAG) { s ->
                        Lists.undoDoneOnce(s, item.id, System.currentTimeMillis())
                    }
                    withContext(Dispatchers.Main) {
                        if (binding.root.isAttachedToWindow) render()
                    }
                }
            }
        }
    }
}
