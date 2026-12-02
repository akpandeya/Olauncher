package app.olauncher.lists

import app.olauncher.data.AppModel
import app.olauncher.helper.Notes

/**
 * The `:s` and `:n` drawer capture into Lists, as a pure function of the
 * stored state. It is separated from the drawer so it can be unit tested:
 * [apply] takes the current [ListsState], the drawer [AppModel.Result.Action]
 * and the wall clock, and returns a new state together with the toast the
 * caller should show. No Android APIs are touched.
 */
object ListsCapture {

    /** What [apply] did, and the state after it. */
    sealed class Outcome {
        abstract val state: ListsState

        /** Items landed in a named list; the caller toasts "Added to <list>". */
        data class Added(override val state: ListsState, val listTitle: String, val added: Int) : Outcome()

        /** One plain note landed in the Inbox; the caller toasts "Add to Inbox: <text>". */
        data class Inbox(override val state: ListsState, val text: String, val added: Int) : Outcome()

        /** Nothing changed. */
        data class Unchanged(override val state: ListsState) : Outcome()
    }

    /**
     * Applies one capture action. The state is seeded first, so the Inbox and
     * Shopping always exist. Actions other than [AppModel.Result.Action.AddShopping]
     * and [AppModel.Result.Action.SaveNote] are returned unchanged.
     */
    fun apply(state: ListsState, action: AppModel.Result.Action, now: Long): Outcome {
        val seeded = Lists.seedIfEmpty(state)
        return when (action) {
            is AppModel.Result.Action.AddShopping -> addShopping(seeded, action.items, now)
            is AppModel.Result.Action.SaveNote -> saveNote(seeded, action.text, action.showFrom?.toEpochDay(), now)
            else -> Outcome.Unchanged(seeded)
        }
    }

    /**
     * Adds [items] to the list titled "Shopping", creating it when missing.
     * Blank and open duplicates are skipped by [Lists.addMany].
     */
    fun addShopping(state: ListsState, items: List<String>, now: Long): Outcome {
        val (withList, shopping) = listFor(state, Lists.SHOPPING_TITLE)
        if (shopping == null) return Outcome.Unchanged(state)
        val result = Lists.addMany(withList, shopping.id, items, now)
        if (result.added == 0) return Outcome.Unchanged(state)
        return Outcome.Added(result.state, shopping.title, result.added)
    }

    /**
     * A note starting with `[]` is a checklist: its parsed title picks or
     * creates the list (a blank title means the Inbox) and its items are added.
     * Every other note is one Inbox item. Both take their due day from the
     * note's `showFrom`.
     */
    fun saveNote(state: ListsState, text: String, dueDay: Long?, now: Long): Outcome {
        val checklist = if (text.startsWith("[]")) Notes.parseChecklist(text) else null
        if (checklist != null) {
            val (title, items) = checklist
            val (withList, target) = if (title.isBlank()) state to Lists.inbox(state) else listFor(state, title)
            if (target == null) return Outcome.Unchanged(state)
            val result = Lists.addMany(withList, target.id, items.map { it.text }, now, dueDay)
            if (result.added == 0) return Outcome.Unchanged(state)
            return Outcome.Added(result.state, target.title, result.added)
        }
        val inbox = Lists.inbox(state) ?: return Outcome.Unchanged(state)
        val added = Lists.addItem(state, inbox.id, text, now, dueDay)
        if (added == state) return Outcome.Unchanged(state)
        return Outcome.Inbox(added, text.trim(), 1)
    }

    /**
     * The list titled [title] in [state], created when missing. Returns the
     * (possibly new) state and the list; the list is null only when [state]
     * has no Inbox to fall back to.
     */
    private fun listFor(state: ListsState, title: String): Pair<ListsState, TodoList?> {
        Lists.findListByTitle(state, title)?.let { return state to it }
        val added = Lists.addList(state, title)
        return added.state to (added.list ?: Lists.inbox(added.state))
    }
}
