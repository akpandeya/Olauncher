package app.olauncher.lists

/**
 * Pure row planning for the list-detail RecyclerView. [build] turns a
 * [ListsState] into the flat row sequence the adapter draws, so the screen
 * only has to bind views and the ordering can be unit tested.
 */
object ListRows {

    /** RecyclerView view types, in the order they appear. */
    enum class Kind { HEADER, OPEN_ITEM, EMPTY, DONE_HEADER, DONE_ITEM }

    /** Which empty message the EMPTY row shows. */
    enum class EmptyKind { NO_ITEMS, ALL_DONE }

    /** Where an item's date sits relative to today. */
    enum class DueKind { NONE, TODAY, OVERDUE, FUTURE }

    sealed class Row {
        /** The breadcrumb / title / meta header. Always first. */
        object Header : Row()

        /** One open or done item. */
        data class Item(val item: TodoItem, val dueKind: DueKind, val unsynced: Boolean) : Row()

        /** The empty state, drawn when the list has no open items. */
        data class Empty(val kind: EmptyKind) : Row()

        /** The "Done (n)" toggle, drawn when the list has done items. */
        data class DoneHeader(val count: Int, val expanded: Boolean) : Row()
    }

    /** What a row shows for the due chip of [item] given [today] (epoch day). */
    fun dueKind(item: TodoItem, today: Long): DueKind {
        val due = item.dueDay ?: return DueKind.NONE
        return when {
            due < today -> DueKind.OVERDUE
            due == today -> DueKind.TODAY
            else -> DueKind.FUTURE
        }
    }

    /** True while an item has local changes the server does not know about yet. */
    fun isUnsynced(item: TodoItem): Boolean = item.dirtyFields.isNotEmpty()

    /**
     * The rows for [listId]: header, open items, an empty row when nothing is
     * open, then the Done header and (when [doneExpanded]) the done items.
     */
    fun build(
        state: ListsState,
        listId: String,
        today: Long,
        doneExpanded: Boolean = false,
    ): List<Row> {
        val visible = Lists.visibleItems(state, listId)
        val open = visible.filter { !it.done }
        val done = visible.filter { it.done }
        val rows = ArrayList<Row>()
        rows.add(Row.Header)
        if (open.isEmpty()) {
            rows.add(Row.Empty(if (visible.isEmpty()) EmptyKind.NO_ITEMS else EmptyKind.ALL_DONE))
        } else {
            open.forEach { rows.add(Row.Item(it, dueKind(it, today), isUnsynced(it))) }
        }
        if (done.isNotEmpty()) {
            rows.add(Row.DoneHeader(done.size, doneExpanded))
            if (doneExpanded) done.forEach { rows.add(Row.Item(it, dueKind(it, today), isUnsynced(it))) }
        }
        return rows
    }
}
