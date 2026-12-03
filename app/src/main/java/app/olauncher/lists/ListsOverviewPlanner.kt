package app.olauncher.lists

/**
 * Where a line sits in its card panel. A card and its sub-lines are one
 * continuous panel: [ONLY] is a card with no sub-lines, [TOP] its first line,
 * [MIDDLE] an inner sub-line and [BOTTOM] the last line of the group.
 */
enum class GroupPosition {
    ONLY,
    TOP,
    MIDDLE,
    BOTTOM,
    ;

    /** True when the panel ends here, so the card gap belongs after this row. */
    val endsGroup: Boolean get() = this == ONLY || this == BOTTOM
}

/**
 * One row of the Lists overview, in draw order. The planner decides which
 * rows exist; the fragment supplies the sync header's resolved strings and
 * colour, and the adapter only binds these rows to views.
 */
sealed class OverviewRow {

    /** The sync status line and its overflow button. */
    data class Header(
        val statusKind: ListsStatus.Kind,
        val text: String,
        val dotColor: Int,
        val showOverflow: Boolean,
    ) : OverviewRow()

    /** A tappable list line. [depth] is the indentation level below its card. */
    sealed class ListLine : OverviewRow() {
        abstract val list: TodoList
        abstract val openCount: Int
        abstract val depth: Int
        abstract val animate: Boolean
        abstract val showCount: Boolean
        abstract val groupPosition: GroupPosition

        /** True for a descendant of a Checklists list; its count is done/total. */
        abstract val isChecklist: Boolean

        /** The whole-list tick and item counts, used when [isChecklist] is true. */
        abstract val doneCount: Int
        abstract val totalCount: Int

        /** A stand-alone card, or the first line of a card panel with sub-lines. */
        data class Card(
            override val list: TodoList,
            override val openCount: Int,
            override val depth: Int = 0,
            override val animate: Boolean = false,
            override val groupPosition: GroupPosition = GroupPosition.ONLY,
            override val isChecklist: Boolean = false,
            override val doneCount: Int = 0,
            override val totalCount: Int = 0,
        ) : ListLine() {
            override val showCount: Boolean get() = true
        }

        /** A descendant shown on its own line inside the card above it. */
        data class Sublist(
            override val list: TodoList,
            override val openCount: Int,
            override val depth: Int,
            override val animate: Boolean = false,
            override val groupPosition: GroupPosition = GroupPosition.BOTTOM,
            override val showCount: Boolean = true,
            override val isChecklist: Boolean = false,
            override val doneCount: Int = 0,
            override val totalCount: Int = 0,
        ) : ListLine()
    }

    /**
     * A small heading for a container. [list] is the last path segment's list,
     * so tapping or long-pressing the heading acts on that container.
     */
    data class Heading(
        val path: String,
        val list: TodoList,
        val depth: Int = 0,
        val animate: Boolean = false,
    ) : OverviewRow()
}

/**
 * Context-free layout rules for the Lists overview. [rows] is driven only by
 * [ListsState], so the hierarchy, the card/heading split and the order can be
 * tested without an Android Context. The grouping, counts and indentation are
 * decided here; the UI never reorders or reclassifies lists.
 */
object ListsOverviewPlanner {

    /** Path of container titles, from the outermost container inwards. */
    const val PATH_SEPARATOR = " › "

    /** One section of the hierarchy waiting to become headings and cards. */
    private data class Section(val node: Lists.ListTree, val containerPath: List<String>)

    /**
     * The rows for [state], with [header] prepended when supplied (the
     * fragment passes the sync line it resolved from prefs and the clock).
     * With [animate] the first render's list rows carry the stagger flag.
     *
     * Headings come only from top-level containers and containers whose
     * parents are all containers. Every list below a card — a container
     * included — is a sub-line inside that card at its own depth; it never
     * becomes a heading or pulls a card out into a later section. A container
     * heading shows its own cards first, then headings for its container
     * children. The Inbox is always a card, never a container.
     */
    fun rows(
        state: ListsState,
        header: OverviewRow.Header? = null,
        animate: Boolean = false,
    ): List<OverviewRow> {
        val rows = ArrayList<OverviewRow>()
        header?.let { rows.add(it) }

        val roots = Lists.listTree(state)
        for (node in roots.filterNot { isContainer(state, it) }) {
            appendCard(state, node, rows, animate)
        }
        for (node in roots.filter { isContainer(state, it) }) {
            appendSection(state, Section(node, emptyList()), rows, animate)
        }
        return rows
    }

    /**
     * A container has children and no live items of its own: done items still
     * make it a card, deleted items do not count. The Inbox is never one.
     */
    fun isContainer(state: ListsState, node: Lists.ListTree): Boolean =
        !node.list.deleted && !isInbox(state, node.list) && node.children.isNotEmpty() &&
            state.items.none { it.listId == node.list.id && !it.deleted }

    private fun isInbox(state: ListsState, list: TodoList): Boolean =
        list.isInbox || Lists.inbox(state)?.id == list.id

    private fun openCount(state: ListsState, list: TodoList): Int = Lists.openCount(state, list.id)

    /** The checklist marker and whole-list counts of a line, or the defaults. */
    private data class LineMeta(val isChecklist: Boolean, val doneCount: Int, val totalCount: Int)

    private fun lineMeta(state: ListsState, list: TodoList): LineMeta {
        if (!Lists.isChecklist(state, list.id)) return LineMeta(false, 0, 0)
        val counts = Lists.itemCounts(state, list.id)
        return LineMeta(true, counts.done, counts.total)
    }

    /** One card row followed by all its descendants as sub-lines. */
    private fun appendCard(
        state: ListsState,
        node: Lists.ListTree,
        rows: MutableList<OverviewRow>,
        animate: Boolean,
    ) {
        val sublines = ArrayList<OverviewRow.ListLine.Sublist>()
        appendDescendants(state, node.children, 1, sublines, animate)
        val meta = lineMeta(state, node.list)
        rows.add(
            OverviewRow.ListLine.Card(
                list = node.list,
                openCount = openCount(state, node.list),
                animate = animate,
                groupPosition = if (sublines.isEmpty()) GroupPosition.ONLY else GroupPosition.TOP,
                isChecklist = meta.isChecklist,
                doneCount = meta.doneCount,
                totalCount = meta.totalCount,
            )
        )
        val last = sublines.lastIndex
        sublines.forEachIndexed { index, line ->
            rows.add(line.copy(groupPosition = if (index == last) GroupPosition.BOTTOM else GroupPosition.MIDDLE))
        }
    }

    /** Every descendant of a card is a sub-line, container or not. */
    private fun appendDescendants(
        state: ListsState,
        children: List<Lists.ListTree>,
        depth: Int,
        rows: MutableList<OverviewRow.ListLine.Sublist>,
        animate: Boolean,
    ) {
        for (child in children) {
            val container = isContainer(state, child)
            val meta = lineMeta(state, child.list)
            rows.add(
                OverviewRow.ListLine.Sublist(
                    list = child.list,
                    openCount = if (container) 0 else openCount(state, child.list),
                    depth = depth,
                    animate = animate,
                    showCount = !container,
                    isChecklist = meta.isChecklist,
                    doneCount = meta.doneCount,
                    totalCount = meta.totalCount,
                )
            )
            appendDescendants(state, child.children, depth + 1, rows, animate)
        }
    }

    /** Cards of a container come first; its container children follow as headings. */
    private fun appendSection(
        state: ListsState,
        section: Section,
        rows: MutableList<OverviewRow>,
        animate: Boolean,
    ) {
        val path = section.containerPath + section.node.list.title
        val containerChildren = section.node.children.filter { isContainer(state, it) }
        val cards = section.node.children.filterNot { isContainer(state, it) }
        if (cards.isNotEmpty()) {
            rows.add(
                OverviewRow.Heading(
                    path = path.joinToString(PATH_SEPARATOR),
                    list = section.node.list,
                    depth = section.containerPath.size,
                    animate = animate,
                )
            )
            for (card in cards) appendCard(state, card, rows, animate)
        }
        for (containerChild in containerChildren) {
            appendSection(state, Section(containerChild, path), rows, animate)
        }
    }
}
