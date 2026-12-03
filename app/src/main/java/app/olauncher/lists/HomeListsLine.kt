package app.olauncher.lists

import java.util.Locale

/**
 * One-shot gate for opening a screen from the home Lists line. The store read
 * is asynchronous, so a fast second tap would otherwise push a second copy
 * of the screen; returning home opens the gate again.
 */
class HomeListsLineLaunchGate {
    private var launched = false

    /** True only for the first tap until [reset]. */
    fun tryLaunch(): Boolean {
        if (launched) return false
        launched = true
        return true
    }

    /** Called when Home is back in front and the line can be used again. */
    fun reset() {
        launched = false
    }
}

/**
 * Context-free rules for the home screen's one Lists line. The line shows the
 * chosen list's own open item count, falling back to Shopping and then to the
 * Lists overview. Neither selection nor formatting touches Android or the
 * clock, so both can be tested directly.
 */
object HomeListsLine {

    /** What the home line shows. [listId] is null only for the "Lists" fallback. */
    data class Line(
        val listId: String?,
        val title: String,
        val openCount: Int,
    ) {
        /** The visible line: "→ Shopping 4", or "→ Shopping" with nothing open. */
        fun text(
            withCount: (title: String, count: Int) -> String,
            plain: (title: String) -> String,
        ): String = if (listId != null && openCount > 0) withCount(title, openCount) else plain(title)

        /** What TalkBack reads: list name and open count, never a bare arrow. */
        fun spoken(
            withCount: (title: String, count: Int) -> String,
            noOpen: (title: String) -> String,
        ): String = when {
            listId == null -> title
            openCount > 0 -> withCount(title, openCount)
            else -> noOpen(title)
        }
    }

    /** One row of the settings picker, labelled so equal titles stay distinguishable. */
    data class Choice(val listId: String, val label: String)

    /**
     * The stored choice wins while it still names a live list; otherwise the
     * first live list titled Shopping, otherwise the overview. A missing choice
     * is never rewritten here: a later sync may bring the chosen list back.
     */
    fun select(state: ListsState, chosenId: String, fallbackTitle: String): Line {
        val chosen = state.lists.firstOrNull { it.id == chosenId && !it.deleted }
            ?: Lists.findListByTitle(state, Lists.SHOPPING_TITLE)
        return if (chosen == null) {
            Line(listId = null, title = fallbackTitle, openCount = 0)
        } else {
            Line(
                listId = chosen.id,
                title = chosen.title,
                openCount = Lists.openCount(state, chosen.id),
            )
        }
    }

    /**
     * Every list that can hold items, in the order the Lists screen draws them.
     * Heading-only containers are left out. A list whose title is shared gets
     * just enough of its parent path to tell the rows apart.
     */
    fun choices(state: ListsState): List<Choice> {
        val trees = Lists.listTree(state)
        val ancestors = HashMap<String, List<String>>()
        val containers = HashSet<String>()

        fun walk(node: Lists.ListTree, path: List<String>) {
            ancestors[node.list.id] = path
            if (ListsOverviewPlanner.isContainer(state, node)) containers.add(node.list.id)
            node.children.forEach { walk(it, path + node.list.title) }
        }
        trees.forEach { walk(it, emptyList()) }

        val pickable = ListsOverviewPlanner.rows(state)
            .filterIsInstance<OverviewRow.ListLine>()
            .map { it.list }
            .filterNot { it.id in containers }

        fun label(list: TodoList, parentDepth: Int): String {
            val path = ancestors[list.id].orEmpty().takeLast(parentDepth) + list.title
            return path.joinToString(ListsOverviewPlanner.PATH_SEPARATOR)
        }
        val sharedTitles = pickable.groupingBy { it.title.lowercase(Locale.ROOT) }
            .eachCount()
            .filterValues { it > 1 }

        return pickable.map { list ->
            val rivals = if (list.title.lowercase(Locale.ROOT) in sharedTitles) {
                pickable.filter { it.title.equals(list.title, ignoreCase = true) }
            } else {
                emptyList()
            }
            var depth = 0
            while (depth < ancestors[list.id].orEmpty().size &&
                rivals.count { label(it, depth) == label(list, depth) } > 1
            ) depth++
            val candidate = label(list, depth)
            // Two different parents with the same title cannot be told apart by
            // names alone; their local ids keep the picker unambiguous.
            val label = if (rivals.count { label(it, depth) == candidate } > 1) {
                "$candidate (${list.id})"
            } else {
                candidate
            }
            Choice(list.id, label)
        }
    }
}
