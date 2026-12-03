package app.olauncher.lists

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Full ordered-row coverage for the Context-free overview layout rules. */
class ListsOverviewPlannerTest {

    private fun list(
        id: String,
        title: String,
        serverId: Long? = null,
        parent: Long? = null,
        position: Int = 0,
        isInbox: Boolean = false,
        deleted: Boolean = false,
    ) = TodoList(
        id = id,
        serverId = serverId,
        parentServerId = parent,
        title = title,
        position = position,
        isInbox = isInbox,
        deleted = deleted,
    )

    /** [count] distinct open items; [done] done ones and [deleted] tombstones. */
    private fun items(listId: String, count: Int, prefix: String, done: Int = 0, deleted: Int = 0): List<TodoItem> =
        (0 until count).map {
            TodoItem(
                id = "i-$prefix-open-$it",
                listId = listId,
                title = "$prefix open $it",
                created = 100L + it,
                updated = 200L + it,
            )
        } + (0 until done).map {
            TodoItem(
                id = "i-$prefix-done-$it",
                listId = listId,
                title = "$prefix done $it",
                done = true,
                doneAt = 300L + it,
                created = 100L + it,
                updated = 200L + it,
            )
        } + (0 until deleted).map {
            TodoItem(
                id = "i-$prefix-deleted-$it",
                listId = listId,
                title = "$prefix deleted $it",
                deleted = true,
                created = 100L + it,
                updated = 200L + it,
            )
        }

    private fun state(lists: List<TodoList>, items: List<TodoItem>) = ListsState(lists = lists, items = items)

    /** A compact but complete description of every row, in draw order. */
    private fun describe(rows: List<OverviewRow>): List<String> = rows.map { row ->
        when (row) {
            is OverviewRow.Header -> "header:${row.text}"
            is OverviewRow.ListLine.Card -> "card:${row.list.title}:${row.openCount}"
            is OverviewRow.ListLine.Sublist ->
                "sub${row.depth}:${row.list.title}:${if (row.showCount) row.openCount.toString() else "-"}"
            is OverviewRow.Heading -> "heading:${row.path}"
            else -> error("unknown row $row")
        }
    }

    /** Heading/list ids in draw order; a cycle must not repeat any of them. */
    private fun ids(rows: List<OverviewRow>): List<String> = rows.mapNotNull { row ->
        when (row) {
            is OverviewRow.ListLine -> row.list.id
            is OverviewRow.Heading -> row.list.id
            else -> null
        }
    }

    @Test
    fun `a card carries every descendant as an indented line with its own count`() {
        val inbox = list("l-inbox", "Inbox", serverId = 1, isInbox = true)
        val groceries = list("l-groceries", "Groceries", serverId = 2, parent = 1, position = 1)
        val produce = list("l-produce", "Produce", serverId = 3, parent = 2, position = 2)
        val fruit = list("l-fruit", "Fruit", serverId = 4, parent = 3, position = 3)
        val current = state(
            listOf(inbox, groceries, produce, fruit),
            items("l-inbox", 5, "inbox") +
                items("l-groceries", 3, "grocery") +
                items("l-produce", 2, "produce") +
                items("l-fruit", 1, "fruit"),
        )

        assertEquals(
            listOf(
                "card:Inbox:5",
                "sub1:Groceries:3",
                "sub2:Produce:2",
                "sub3:Fruit:1",
            ),
            describe(ListsOverviewPlanner.rows(current)),
        )
        assertEquals(
            listOf(
                OverviewRow.ListLine.Card(inbox, 5, groupPosition = GroupPosition.TOP),
                OverviewRow.ListLine.Sublist(groceries, 3, 1, groupPosition = GroupPosition.MIDDLE),
                OverviewRow.ListLine.Sublist(produce, 2, 2, groupPosition = GroupPosition.MIDDLE),
                OverviewRow.ListLine.Sublist(fruit, 1, 3, groupPosition = GroupPosition.BOTTOM),
            ),
            ListsOverviewPlanner.rows(current),
        )
    }

    @Test
    fun `a two-level container chain has one heading naming its last container`() {
        val errands = list("l-errands", "Errands", serverId = 10, position = 0)
        val home = list("l-home", "Home", serverId = 11, position = 1)
        val checklists = list("l-checklists", "Checklists", serverId = 12, parent = 11, position = 2)
        val packing = list("l-packing", "Packing", serverId = 13, parent = 12, position = 3)
        val current = state(
            listOf(errands, home, checklists, packing),
            items("l-errands", 2, "errand") + items("l-packing", 4, "pack"),
        )

        val rows = ListsOverviewPlanner.rows(current)
        assertEquals(
            listOf("card:Errands:2", "heading:Home › Checklists", "card:Packing:4"),
            describe(rows),
        )
        // The heading's tap/long-press target is the last path segment's list.
        assertEquals("l-checklists", (rows[1] as OverviewRow.Heading).list.id)
        assertTrue(ListsOverviewPlanner.isContainer(current, Lists.listTree(current)[1]))
        assertFalse(ListsOverviewPlanner.isContainer(current, Lists.listTree(current)[0]))
    }

    @Test
    fun `a container shows its cards first and its container children as later headings`() {
        val plans = list("l-plans", "Plans", serverId = 21)
        val today = list("l-today", "Today", serverId = 22, parent = 21, position = 1)
        val work = list("l-work", "Work", serverId = 23, parent = 21, position = 2)
        val reports = list("l-reports", "Reports", serverId = 24, parent = 23, position = 3)
        val later = list("l-later", "Later", serverId = 25, parent = 21, position = 4)
        val chores = list("l-chores", "Chores", serverId = 26, parent = 21, position = 5)
        val cleaning = list("l-cleaning", "Cleaning", serverId = 27, parent = 26, position = 6)
        val current = state(
            listOf(plans, today, work, reports, later, chores, cleaning),
            items("l-today", 2, "today") +
                items("l-reports", 5, "report") +
                items("l-later", 1, "later") +
                items("l-cleaning", 3, "clean"),
        )

        val rows = ListsOverviewPlanner.rows(current)
        assertEquals(
            listOf(
                "heading:Plans",
                "card:Today:2",
                "card:Later:1",
                "heading:Plans › Work",
                "card:Reports:5",
                "heading:Plans › Chores",
                "card:Cleaning:3",
            ),
            describe(rows),
        )
        assertEquals("l-work", (rows[3] as OverviewRow.Heading).list.id)
        assertEquals("l-chores", (rows[5] as OverviewRow.Heading).list.id)
    }

    @Test
    fun `a card under a heading keeps its container descendants as sub-lines in order`() {
        val section = list("l-section", "Section", serverId = 70)
        val a = list("l-a", "A", serverId = 71, parent = 70, position = 1)
        val x = list("l-x", "X", serverId = 72, parent = 71, position = 1)
        val x1 = list("l-x1", "X1", serverId = 73, parent = 72, position = 1)
        val b = list("l-b", "B", serverId = 74, parent = 70, position = 2)
        val current = state(
            listOf(section, a, x, x1, b),
            items("l-a", 2, "a") + items("l-x1", 1, "x1"),
        )

        val rows = ListsOverviewPlanner.rows(current)
        assertEquals(
            listOf("heading:Section", "card:A:2", "sub1:X:-", "sub2:X1:1", "card:B:0"),
            describe(rows),
        )
        assertEquals(
            listOf(
                OverviewRow.Heading("Section", section),
                OverviewRow.ListLine.Card(a, 2, groupPosition = GroupPosition.TOP),
                OverviewRow.ListLine.Sublist(
                    x, 0, 1, groupPosition = GroupPosition.MIDDLE, showCount = false,
                ),
                OverviewRow.ListLine.Sublist(x1, 1, 2, groupPosition = GroupPosition.BOTTOM),
                OverviewRow.ListLine.Card(b, 0),
            ),
            rows,
        )
        // The pure panel position of each line, and which lines own the gap.
        assertEquals(
            listOf(
                GroupPosition.TOP,
                GroupPosition.MIDDLE,
                GroupPosition.BOTTOM,
                GroupPosition.ONLY,
            ),
            rows.filterIsInstance<OverviewRow.ListLine>().map { it.groupPosition },
        )
        assertEquals(
            listOf(false, false, true, true),
            rows.filterIsInstance<OverviewRow.ListLine>().map { it.groupPosition.endsGroup },
        )
        assertTrue(rows.none { it is OverviewRow.Heading && it.path.contains(ListsOverviewPlanner.PATH_SEPARATOR) })
    }

    @Test
    fun `a parent cycle visits every list exactly once`() {
        val a = list("l-a", "A", serverId = 80, parent = 82)
        val b = list("l-b", "B", serverId = 81, parent = 80, position = 1)
        val c = list("l-c", "C", serverId = 82, parent = 81, position = 2)
        val current = state(
            listOf(a, b, c),
            items("l-b", 2, "b") + items("l-c", 1, "c"),
        )

        val rows = ListsOverviewPlanner.rows(current)
        assertEquals(listOf("heading:A", "card:B:2", "sub1:C:1"), describe(rows))
        assertEquals(listOf("l-a", "l-b", "l-c"), ids(rows))
        assertEquals(3, ids(rows).toSet().size)
    }

    @Test
    fun `an empty Inbox stays the first card even with a child`() {
        val inbox = list("l-inbox", "Inbox", serverId = 90, isInbox = true)
        val child = list("l-child", "Child", serverId = 91, parent = 90, position = 1)
        val current = state(
            listOf(inbox, child),
            items("l-child", 3, "child"),
        )

        val rows = ListsOverviewPlanner.rows(current)
        assertEquals(listOf("card:Inbox:0", "sub1:Child:3"), describe(rows))
        assertEquals(listOf("l-inbox", "l-child"), ids(rows))
        assertFalse(ListsOverviewPlanner.isContainer(current, Lists.listTree(current).single()))
        assertEquals(GroupPosition.TOP, (rows[0] as OverviewRow.ListLine.Card).groupPosition)
        assertEquals(GroupPosition.BOTTOM, (rows[1] as OverviewRow.ListLine.Sublist).groupPosition)
    }

    @Test
    fun `a list with only done items and children is a card not a container`() {
        val archive = list("l-archive", "Archive", serverId = 31)
        val keepsakes = list("l-keepsakes", "Keepsakes", serverId = 32, parent = 31, position = 1)
        val current = state(
            listOf(archive, keepsakes),
            items("l-archive", 0, "archive", done = 1) + items("l-keepsakes", 2, "keepsake"),
        )

        val rows = ListsOverviewPlanner.rows(current)
        assertEquals(
            listOf("card:Archive:0", "sub1:Keepsakes:2"),
            describe(rows),
        )
        assertFalse(ListsOverviewPlanner.isContainer(current, Lists.listTree(current).single()))
        assertEquals(0, (rows[0] as OverviewRow.ListLine.Card).openCount)
    }

    @Test
    fun `a deleted child and deleted items never become rows or make their parent a container`() {
        val trip = list("l-trip", "Trip", serverId = 41)
        val oldHotel = list("l-hotel", "Canceled hotel", serverId = 42, parent = 41, deleted = true)
        val packing = list("l-packing", "Packing", serverId = 43, parent = 41, position = 1)
        val shelf = list("l-shelf", "Shelf", serverId = 44, position = 2)
        val box = list("l-box", "Box", serverId = 45, parent = 44, position = 3)
        val current = state(
            listOf(trip, oldHotel, packing, shelf, box),
            items("l-trip", 6, "trip") +
                items("l-packing", 3, "pack", deleted = 2) +
                items("l-shelf", 0, "shelf", deleted = 1) +
                items("l-box", 7, "box"),
        )

        assertEquals(
            listOf("card:Trip:6", "sub1:Packing:3", "heading:Shelf", "card:Box:7"),
            describe(ListsOverviewPlanner.rows(current)),
        )
        assertTrue(describe(ListsOverviewPlanner.rows(current)).none { "Canceled" in it })
    }

    @Test
    fun `without parent relationships the rows are the old flat card list, inbox first`() {
        val inbox = list("l-inbox", "Inbox", serverId = 51, position = 9, isInbox = true)
        val errands = list("l-errands", "Errands", serverId = 52, position = 1)
        val shopping = list("l-shopping", "Shopping", serverId = 53, position = 2)
        val current = state(
            listOf(inbox, errands, shopping),
            items("l-inbox", 2, "inbox") + items("l-errands", 1, "errand"),
        )

        val rows = ListsOverviewPlanner.rows(current)
        assertEquals(
            listOf("card:Inbox:2", "card:Errands:1", "card:Shopping:0"),
            describe(rows),
        )
        assertEquals(
            listOf(
                OverviewRow.ListLine.Card(inbox, 2),
                OverviewRow.ListLine.Card(errands, 1),
                OverviewRow.ListLine.Card(shopping, 0),
            ),
            rows,
        )
        assertTrue(rows.all { it is OverviewRow.ListLine.Card && it.depth == 0 })
    }

    @Test
    fun `top-level cards and their sub-lines come before top-level container sections`() {
        val inbox = list("l-inbox", "Inbox", serverId = 100, position = 0, isInbox = true)
        val home = list("l-home", "Home", serverId = 101, position = 1)
        val cleaning = list("l-cleaning", "Cleaning", serverId = 102, parent = 101, position = 2)
        val errands = list("l-errands", "Errands", serverId = 103, position = 2)
        val reminders = list("l-reminders", "Reminders", serverId = 104, parent = 103, position = 3)
        val current = state(
            listOf(errands, inbox, home, reminders, cleaning),
            items("l-inbox", 3, "inbox") +
                items("l-cleaning", 4, "clean") +
                items("l-errands", 2, "errand") +
                items("l-reminders", 1, "reminder"),
        )

        assertEquals(
            listOf(
                "card:Inbox:3",
                "card:Errands:2",
                "sub1:Reminders:1",
                "heading:Home",
                "card:Cleaning:4",
            ),
            describe(ListsOverviewPlanner.rows(current)),
        )
    }

    @Test
    fun `the optional sync header is the first row and the stagger flag reaches list rows`() {
        val errands = list("l-errands", "Errands", serverId = 61)
        val current = state(listOf(errands), items("l-errands", 4, "errand"))
        val header = OverviewRow.Header(ListsStatus.Kind.SYNCED, "Synced", 7, true)

        val rows = ListsOverviewPlanner.rows(current, header, animate = true)
        assertEquals("header:Synced", describe(rows).first())
        assertEquals(listOf(header, OverviewRow.ListLine.Card(errands, 4, animate = true)), rows)
    }
}
