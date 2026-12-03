package app.olauncher.ui.today.cards

import app.olauncher.lists.Lists
import app.olauncher.lists.ListsState
import app.olauncher.lists.TodoItem
import app.olauncher.lists.TodoList
import app.olauncher.ui.today.cards.ListsCardLines.Row
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ListsCardLinesTest {

    private val today = LocalDate.of(2024, 10, 24)

    private val inbox = TodoList(id = "l-inbox", title = "Inbox", position = 0, isInbox = true)
    private val shopping = TodoList(id = "l-shopping", title = "Shopping", position = 1)
    private val errands = TodoList(id = "l-errands", title = "Errands", position = 2)
    private val garden = TodoList(id = "l-garden", title = "Garden", position = 3)
    private val parent = TodoList(id = "l-checklists", serverId = 70, title = "Checklists", position = 4)
    private val packing = TodoList(id = "l-packing", serverId = 71, parentServerId = 70, title = "Packing", position = 5)
    private val closing = TodoList(id = "l-closing", serverId = 72, parentServerId = 70, title = "Closing up", position = 6)
    private val all = listOf(inbox, shopping, errands, garden, parent, packing, closing)

    private fun item(
        id: String,
        list: TodoList,
        dueDay: Long? = null,
        doneAt: Long? = null,
        deleted: Boolean = false,
        created: Long = 1_000L,
    ) = TodoItem(
        id = id,
        listId = list.id,
        title = "title of $id",
        done = doneAt != null,
        doneAt = doneAt,
        dueDay = dueDay,
        created = created,
        updated = created,
        deleted = deleted,
    )

    private fun day(offset: Long): Long = today.toEpochDay() + offset

    private fun select(items: List<TodoItem>, lists: List<TodoList> = all, chosen: String = "") =
        ListsCardLines.select(ListsState(lists = lists, items = items), today, chosen)

    private fun partWay(list: TodoList, tickedAt: Long) = listOf(
        item("${list.id}-ticked", list, doneAt = tickedAt),
        item("${list.id}-open", list),
    )

    @Test
    fun `rows follow inbox, due, checklist order and stop at three`() {
        val rows = select(
            listOf(item("s1", shopping), item("e1", errands, dueDay = day(0)), item("i1", inbox)) +
                partWay(packing, 5L),
        )
        assertEquals(listOf(inbox.id, errands.id, packing.id), rows.map { it.listId })
    }

    @Test
    fun `the chosen list fills a free row after the others`() {
        val rows = select(
            partWay(packing, 5L) + listOf(item("s1", shopping), item("s2", shopping)),
        )
        assertEquals(
            listOf(
                Row.Checklist(packing.id, "Packing", done = 1, total = 2),
                Row.Open(shopping.id, "Shopping", openCount = 2),
            ),
            rows,
        )
    }

    @Test
    fun `the home line choice replaces shopping`() {
        val rows = select(listOf(item("s1", shopping), item("g1", garden)), chosen = garden.id)
        assertEquals(listOf(Row.Open(garden.id, "Garden", openCount = 1)), rows)
    }

    @Test
    fun `an inbox without open items has no row`() {
        val rows = select(listOf(item("done", inbox, doneAt = 3L), item("gone", inbox, deleted = true)))
        assertEquals(emptyList<Row>(), rows)
    }

    @Test
    fun `one list never gets two rows`() {
        val rows = select(
            listOf(item("i1", inbox, dueDay = day(-1)), item("s1", shopping, dueDay = day(0))),
        )
        assertEquals(listOf(inbox.id, shopping.id), rows.map { it.listId })
        assertEquals(
            Row.Inbox(inbox.id, "Inbox", "i1", "title of i1", openCount = 1, dueCount = 1, overdue = true),
            rows[0],
        )
    }

    @Test
    fun `an inbox with due items stays first and shows them as a due row`() {
        val rows = select(
            listOf(
                item("e-older", errands, dueDay = day(-9)),
                item("i-undated", inbox),
                item("i-today", inbox, dueDay = day(0), created = 1),
                item("i-late", inbox, dueDay = day(-3), created = 2),
                item("i-future", inbox, dueDay = day(5)),
            ),
        )
        assertEquals(listOf(inbox.id, errands.id), rows.map { it.listId })
        assertEquals(
            Row.Inbox(inbox.id, "Inbox", "i-late", "title of i-late", openCount = 4, dueCount = 2, overdue = true),
            rows[0],
        )
    }

    @Test
    fun `an inbox with nothing due names its first open item`() {
        val rows = select(
            listOf(
                item("i-newer", inbox, created = 30),
                item("i-first", inbox, created = 20),
                item("i-done", inbox, doneAt = 4L, created = 10),
                item("i-gone", inbox, deleted = true, created = 5),
                item("i-future", inbox, dueDay = day(2), created = 40),
            ),
        )
        assertEquals(
            listOf(Row.Inbox(inbox.id, "Inbox", "i-first", "title of i-first", openCount = 3, dueCount = 0, overdue = false)),
            rows,
        )
    }

    @Test
    fun `ticking the inbox item moves on to the next one and then frees the row`() {
        val before = ListsState(
            lists = all,
            items = listOf(
                item("i-later", inbox, dueDay = day(0), created = 1),
                item("i-sooner", inbox, dueDay = day(-2), created = 2),
                item("s1", shopping),
            ),
        )
        fun inboxItem(state: ListsState) =
            (ListsCardLines.select(state, today, "").first() as? Row.Inbox)?.itemId

        assertEquals("i-sooner", inboxItem(before))
        val once = Lists.markDoneOnce(before, "i-sooner", 50L)
        assertEquals("i-later", inboxItem(once))
        val twice = Lists.markDoneOnce(once, "i-later", 60L)
        assertEquals(listOf(shopping.id), ListsCardLines.select(twice, today, "").map { it.listId })
        assertEquals("i-later", inboxItem(Lists.undoDoneOnce(twice, "i-later", 70L)))
    }

    @Test
    fun `ticking the only item empties the card and undo brings it back`() {
        val before = ListsState(lists = all, items = listOf(item("i-only", inbox, created = 8)))
        val ticked = Lists.markDoneOnce(before, "i-only", 90L)
        assertEquals(emptyList<Row>(), ListsCardLines.select(ticked, today, ""))
        val undone = Lists.undoDoneOnce(ticked, "i-only", 95L)
        assertEquals(listOf(inbox.id), ListsCardLines.select(undone, today, "").map { it.listId })
    }

    @Test
    fun `a second tick inside the cooldown is refused`() {
        val gate = ListsCardTickGate()
        val cooldown = ListsCardTickGate.COOLDOWN_MS
        assertTrue(gate.tryTick(37L))
        assertFalse(gate.tryTick(37L + cooldown - 1))
        assertTrue(gate.tryTick(37L + cooldown))
        assertFalse(gate.tryTick(38L + cooldown))
    }

    @Test
    fun `due rows group by list, oldest first, and describe the oldest item`() {
        val rows = select(
            listOf(
                item("g-today", garden, dueDay = day(0)),
                item("e-late", errands, dueDay = day(-1), created = 1),
                item("e-oldest", errands, dueDay = day(-4), created = 2),
            ),
        )
        assertEquals(
            listOf(
                Row.Due(errands.id, "Errands", "e-oldest", "title of e-oldest", dueCount = 2, overdue = true),
                Row.Due(garden.id, "Garden", "g-today", "title of g-today", dueCount = 1, overdue = false),
            ),
            rows,
        )
    }

    @Test
    fun `future, undated, done, deleted and orphaned items are not due`() {
        val removed = errands.copy(deleted = true)
        val rows = select(
            listOf(
                item("tomorrow", garden, dueDay = day(1)),
                item("undated", garden),
                item("done", garden, dueDay = day(0), doneAt = 3L),
                item("deleted", garden, dueDay = day(0), deleted = true),
                item("orphan", removed, dueDay = day(0)),
            ),
            lists = listOf(garden, removed),
        )
        assertEquals(emptyList<Row>(), rows)
    }

    @Test
    fun `only the most recently ticked part-way checklist is shown`() {
        val rows = select(partWay(packing, 10L) + partWay(closing, 20L))
        assertEquals(listOf(closing.id), rows.map { it.listId })
    }

    @Test
    fun `a checklist already shown as due leaves the slot to the next one`() {
        val rows = select(
            partWay(packing, 10L) + partWay(closing, 20L) + item("c-due", closing, dueDay = day(0)),
        )
        assertEquals(listOf(closing.id, packing.id), rows.map { it.listId })
    }

    @Test
    fun `untouched and finished checklists and ordinary lists are not part-way`() {
        val rows = select(
            listOf(item("untouched", packing), item("finished", closing, doneAt = 4L)) +
                partWay(errands, 5L),
        )
        assertEquals(emptyList<Row>(), rows)
    }

    @Test
    fun `no lists means nothing to show`() {
        assertEquals(emptyList<Row>(), select(items = emptyList(), lists = emptyList()))
    }
}
