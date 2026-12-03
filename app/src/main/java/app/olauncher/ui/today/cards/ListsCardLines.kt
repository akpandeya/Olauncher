package app.olauncher.ui.today.cards

import app.olauncher.lists.Lists
import app.olauncher.lists.ListsState
import app.olauncher.lists.TodayListsChoice

/**
 * Context-free selection for the Today Lists card. The choice is resolved in
 * order against live lists, then each list contributes its first N open items
 * in the order the list screen shows them. A choice whose lists are all gone
 * falls back to Shopping with the default count; missing individual lists are
 * simply skipped. Nothing here writes the fallback back to prefs.
 */
object ListsCardLines {

    /** One resolved list, with the per-list item count the card will show. */
    data class ChosenList(val listId: String, val title: String, val count: Int)

    /** One tappable item under a heading. */
    data class Item(val id: String, val title: String)

    /** A heading plus its visible items; hidden entirely when it has no open items. */
    data class Block(
        val listId: String,
        val title: String,
        val openCount: Int,
        val items: List<Item>,
    )

    /**
     * The effective choice, even for lists with no open items (Settings uses it
     * for the row value). A blank choice, or one with no surviving lists, uses
     * Shopping when it exists; otherwise there is nothing to show.
     */
    fun effectiveLists(state: ListsState, choice: TodayListsChoice): List<ChosenList> {
        val live = state.lists.filterNot { it.deleted }.associateBy { it.id }
        val seen = HashSet<String>()
        val chosen = choice.entries.mapNotNull { entry ->
            if (!seen.add(entry.listId)) return@mapNotNull null
            live[entry.listId]?.let { list ->
                ChosenList(
                    listId = list.id,
                    title = list.title,
                    count = entry.count.coerceIn(TodayListsChoice.MIN_COUNT, TodayListsChoice.MAX_COUNT),
                )
            }
        }.take(TodayListsChoice.MAX_LISTS)
        if (chosen.isNotEmpty()) return chosen
        val shopping = Lists.findListByTitle(state, Lists.SHOPPING_TITLE) ?: return emptyList()
        return listOf(
            ChosenList(shopping.id, shopping.title, TodayListsChoice.DEFAULT_COUNT)
        )
    }

    /** The card's content: live chosen lists with open items, in the chosen order. */
    fun select(state: ListsState, choice: TodayListsChoice): List<Block> =
        effectiveLists(state, choice).mapNotNull { chosen ->
            val open = Lists.visibleItems(state, chosen.listId).filterNot { it.done }
            if (open.isEmpty()) return@mapNotNull null
            Block(
                listId = chosen.listId,
                title = chosen.title,
                openCount = open.size,
                items = open.take(chosen.count).map { Item(it.id, it.title) },
            )
        }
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
