package app.olauncher.lists

/**
 * Pure row planning for the list-detail RecyclerView. [build] turns a
 * [ListsState] into the flat row sequence the adapter draws, so the screen
 * only has to bind views and the ordering can be unit tested.
 */
object ListRows {

    /** How many done items one expanded page shows. */
    const val DONE_PAGE_SIZE = 20

    /** RecyclerView view types, in the order they appear. */
    enum class Kind { HEADER, FILTER, OPEN_ITEM, EMPTY, DONE_HEADER, DONE_ITEM, SHOW_MORE, START_OVER }

    /** Which empty message the EMPTY row shows. */
    enum class EmptyKind { NO_ITEMS, ALL_DONE }

    /** Where an item's date sits relative to today. */
    enum class DueKind { NONE, TODAY, OVERDUE, FUTURE }

    sealed class Row {
        /**
         * The breadcrumb / title / meta header. Always first. It carries
         * what it shows so a title or count change is visible to DiffUtil.
         */
        data class Header(val title: String, val meta: Meta) : Row() {
            /** The counts behind the meta line, kept context-free for the adapter to format. */
            data class Meta(
                val checklist: Boolean,
                val done: Int,
                val total: Int,
                val open: Int,
                val ownerName: String,
            )
        }

        /** The label filter chips, drawn under the header when the list has labels. */
        data class Filter(val labels: List<String>, val selectedLabel: String?) : Row()

        /** One open or done item; [pendingDone] is a tick not written yet. */
        data class Item(
            val item: TodoItem,
            val dueKind: DueKind,
            val unsynced: Boolean,
            val pendingDone: Boolean = false,
        ) : Row()

        /** The empty state, drawn when the list has no open items. */
        data class Empty(val kind: EmptyKind) : Row()

        /** The "Done (n)" toggle, drawn when the list has done items. */
        data class DoneHeader(val count: Int, val expanded: Boolean, val clearAllowed: Boolean = true) : Row()

        /** Reveals the next page of done items while expanded. */
        data class ShowMore(val remaining: Int) : Row()

        /** Resets every ticked item of the whole list, not just a filtered page. */
        data class StartOver(val ticked: Int) : Row()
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
     * The header for [listId]: its title and the values used for the meta line.
     * Ticks still settling count as done on a checklist, matching the rows.
     */
    fun header(state: ListsState, listId: String, pendingDoneIds: Set<String> = emptySet()): Row.Header {
        val list = state.lists.firstOrNull { it.id == listId && !it.deleted }
        val checklist = Lists.isChecklist(state, listId)
        val counts = Lists.itemCounts(state, listId)
        val pendingDone = if (checklist) {
            pendingDoneIds.count { id ->
                state.items.any { it.id == id && it.listId == listId && !it.deleted && !it.done }
            }
        } else 0
        return Row.Header(
            title = list?.title.orEmpty(),
            meta = Row.Header.Meta(
                checklist = checklist,
                done = counts.done + pendingDone,
                total = counts.total,
                open = Lists.openCount(state, listId),
                ownerName = list?.ownerName.orEmpty(),
            ),
        )
    }

    /**
     * The distinct labels of a list's not-deleted items, sorted ignoring case.
     * Blank labels are ignored; labels differing only in case are one chip.
     */
    fun labelChips(state: ListsState, listId: String): List<String> {
        val labels = ArrayList<String>()
        val seen = HashSet<String>()
        for (item in Lists.visibleItems(state, listId)) {
            for (label in item.labels) {
                if (label.isBlank()) continue
                if (seen.add(label.lowercase())) labels.add(label)
            }
        }
        return labels.sortedWith(compareBy { it.lowercase() })
    }

    /**
     * The remembered label when it still exists in [chips], else null (All).
     * Returns the chip's own casing, so callers can compare it back to a chip.
     */
    fun selectedLabel(chips: Collection<String>, selected: String?): String? {
        if (selected.isNullOrBlank()) return null
        return chips.firstOrNull { it.equals(selected, ignoreCase = true) }
    }

    /**
     * The rows for [listId]: header, optional label chips, open items, an empty
     * row when nothing is open, then the Done header and — when [doneExpanded] —
     * the first [doneLimit] done items followed by a "Show more" row if more
     * remain. When [selectedLabel] matches a chip, only items with that label
     * are shown and the Done count follows the filter.
     *
     * A checklist instead shows every item in creation order, done ones in
     * place and struck through: no Done header, no "all done" row and no
     * "Show more". A Start over row follows the items once any item is ticked.
     * The label filter still applies to the item rows, never to Start over.
     * Ticks in [pendingDoneIds] are drawn on their item rows and counted as
     * done in a checklist header, but do not change the stored items.
     */
    fun build(
        state: ListsState,
        listId: String,
        today: Long,
        doneExpanded: Boolean = false,
        doneLimit: Int = DONE_PAGE_SIZE,
        selectedLabel: String? = null,
        pendingDoneIds: Set<String> = emptySet(),
    ): List<Row> {
        val chips = labelChips(state, listId)
        val selected = selectedLabel(chips, selectedLabel)
        if (Lists.isChecklist(state, listId)) {
            val items = Lists.allItems(state, listId)
            val shown = if (selected == null) {
                items
            } else {
                items.filter { item -> item.labels.any { it.equals(selected, ignoreCase = true) } }
            }
            val rows = ArrayList<Row>()
            rows.add(header(state, listId, pendingDoneIds))
            if (chips.isNotEmpty()) rows.add(Row.Filter(chips, selected))
            if (shown.isEmpty()) rows.add(Row.Empty(EmptyKind.NO_ITEMS))
            else shown.forEach { rows.add(itemRow(it, today, pendingDoneIds)) }
            val ticked = items.count { it.done }
            if (ticked > 0) rows.add(Row.StartOver(ticked))
            return rows
        }
        val visible = Lists.visibleItems(state, listId)
        val matching = if (selected == null) {
            visible
        } else {
            visible.filter { item -> item.labels.any { it.equals(selected, ignoreCase = true) } }
        }
        val open = matching.filter { !it.done }
        val done = matching.filter { it.done }
        val rows = ArrayList<Row>()
        rows.add(header(state, listId, pendingDoneIds))
        if (chips.isNotEmpty()) rows.add(Row.Filter(chips, selected))
        if (open.isEmpty()) {
            rows.add(Row.Empty(if (matching.isEmpty()) EmptyKind.NO_ITEMS else EmptyKind.ALL_DONE))
        } else {
            open.forEach { rows.add(itemRow(it, today, pendingDoneIds)) }
        }
        if (done.isNotEmpty()) {
            rows.add(Row.DoneHeader(done.size, doneExpanded, clearAllowed = selected == null))
            if (doneExpanded) {
                val page = done.take(doneLimit.coerceAtLeast(0))
                page.forEach { rows.add(itemRow(it, today, pendingDoneIds)) }
                val remaining = done.size - page.size
                if (remaining > 0) rows.add(Row.ShowMore(remaining))
            }
        }
        return rows
    }

    private fun itemRow(item: TodoItem, today: Long, pendingDoneIds: Set<String>): Row.Item = Row.Item(
        item,
        dueKind(item, today),
        isUnsynced(item),
        item.id in pendingDoneIds,
    )
}
