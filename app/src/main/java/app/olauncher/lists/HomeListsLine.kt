package app.olauncher.lists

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
     * Heading-only containers are left out. A list with a parent starts at
     * "Parent › Title"; equal labels grow by one more ancestor until they differ.
     * Equal full paths get numbers in picker order, never local ids.
     */
    fun choices(state: ListsState): List<Choice> {
        val ancestors = HashMap<String, List<String>>()
        val containers = HashSet<String>()

        fun walk(node: Lists.ListTree, path: List<String>) {
            ancestors[node.list.id] = path
            if (ListsOverviewPlanner.isContainer(state, node)) containers.add(node.list.id)
            node.children.forEach { walk(it, path + node.list.title) }
        }
        Lists.listTree(state).forEach { walk(it, emptyList()) }

        val pickable = ListsOverviewPlanner.rows(state)
            .filterIsInstance<OverviewRow.ListLine>()
            .map { it.list }
            .filterNot { it.id in containers }

        fun pathLabel(list: TodoList, parentDepth: Int): String {
            val path = ancestors[list.id].orEmpty().takeLast(parentDepth) + list.title
            return path.joinToString(ListsOverviewPlanner.PATH_SEPARATOR)
        }

        // The shortest label no other list shares at the same depth. A list with
        // fewer ancestors compares at its own full path.
        val depths = HashMap<String, Int>()
        for (list in pickable) {
            val max = ancestors[list.id].orEmpty().size
            var depth = if (max == 0) 0 else 1
            while (depth < max && pickable.any { other ->
                other.id != list.id && pathLabel(other, minOf(depth, ancestors[other.id].orEmpty().size))
                    .equals(pathLabel(list, depth), ignoreCase = true)
            }) depth++
            depths[list.id] = depth
        }

        val groups = ArrayList<MutableList<TodoList>>()
        pickable.forEach { list ->
            val label = pathLabel(list, depths.getValue(list.id))
            val group = groups.firstOrNull {
                pathLabel(it[0], depths.getValue(it[0].id)).equals(label, ignoreCase = true)
            }
            if (group == null) groups.add(arrayListOf(list)) else group.add(list)
        }
        // Unchanged labels are reserved first, so a title that already looks
        // like "Name (1)" or "Parent › Title" cannot be stolen by a number.
        val reserved = ArrayList<String>()
        groups.filter { it.size == 1 }.forEach { group ->
            reserved.add(pathLabel(group[0], depths.getValue(group[0].id)))
        }
        val numbered = HashMap<String, String>()
        groups.filter { it.size > 1 }
            .sortedBy { pickable.indexOf(it[0]) }
            .forEach { group ->
                val base = pathLabel(group[0], depths.getValue(group[0].id))
                group.forEach { list ->
                    var number = 1
                    var candidate = "$base ($number)"
                    while (reserved.any { it.equals(candidate, ignoreCase = true) }) {
                        number++
                        candidate = "$base ($number)"
                    }
                    reserved.add(candidate)
                    numbered[list.id] = candidate
                }
            }

        return pickable.map { list ->
            val label = numbered[list.id] ?: pathLabel(list, depths.getValue(list.id))
            Choice(list.id, label)
        }
    }

    /** The picker label of the effective list, for the settings value row. */
    fun label(state: ListsState, line: Line): String {
        val listId = line.listId ?: return line.title
        return choices(state).firstOrNull { it.listId == listId }?.label ?: line.title
    }
}
