package app.olauncher.lists

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ListRowsTest {

    private val inbox = TodoList(id = "l-inbox", title = "Inbox", isInbox = true)
    private val list = TodoList(id = "l-1", title = "Groceries", position = 1)

    private fun item(
        id: String,
        title: String,
        done: Boolean = false,
        created: Long = 1L,
        doneAt: Long? = null,
        dueDay: Long? = null,
        dirty: Set<ItemField> = ItemField.ALL,
    ) = TodoItem(
        id = id,
        listId = list.id,
        title = title,
        done = done,
        created = created,
        updated = created,
        doneAt = doneAt,
        dueDay = dueDay,
        dirtyFields = dirty,
    )

    private fun state(vararg items: TodoItem) = ListsState(lists = listOf(inbox, list), items = items.toList())

    @Test
    fun `header always comes first`() {
        val rows = ListRows.build(state(), list.id, today = 10L)
        assertEquals(ListRows.Row.Header, rows.first())
    }

    @Test
    fun `open items come in store order with due state and unsynced marker`() {
        val rows = ListRows.build(
            state(
                item("i-2", "B", created = 2L),
                item("i-1", "A", created = 1L, dueDay = 9L),
                item("i-3", "C", created = 3L, dirty = emptySet()),
            ),
            list.id,
            today = 10L,
        )
        val items = rows.filterIsInstance<ListRows.Row.Item>()
        assertEquals(listOf("A", "B", "C"), items.map { it.item.title })
        assertEquals(ListRows.DueKind.OVERDUE, items[0].dueKind)
        assertEquals(ListRows.DueKind.NONE, items[1].dueKind)
        assertFalse(items[2].unsynced)
        assertTrue(items[0].unsynced)
    }

    @Test
    fun `done items follow a Done header newest first and only show when expanded`() {
        val collapsed = ListRows.build(
            state(
                item("i-open", "Open", created = 1L),
                item("i-d1", "D1", done = true, doneAt = 100L),
                item("i-d2", "D2", done = true, doneAt = 200L),
            ),
            list.id,
            today = 10L,
        )
        assertEquals(
            listOf(ListRows.Row.Header, null, null),
            collapsed.map { when (it) { is ListRows.Row.Header -> ListRows.Row.Header; else -> null } },
        )
        assertTrue(collapsed[2] is ListRows.Row.DoneHeader)
        assertEquals(2, (collapsed[2] as ListRows.Row.DoneHeader).count)
        assertFalse((collapsed[2] as ListRows.Row.DoneHeader).expanded)
        assertEquals(3, collapsed.size)

        val expanded = ListRows.build(
            state(
                item("i-open", "Open", created = 1L),
                item("i-d1", "D1", done = true, doneAt = 100L),
                item("i-d2", "D2", done = true, doneAt = 200L),
            ),
            list.id,
            today = 10L,
            doneExpanded = true,
        )
        val done = expanded.filterIsInstance<ListRows.Row.Item>().filter { it.item.done }
        assertEquals(listOf("D2", "D1"), done.map { it.item.title })
    }

    @Test
    fun `no items shows the nothing-here empty state`() {
        val rows = ListRows.build(state(), list.id, today = 10L)
        assertEquals(2, rows.size)
        assertEquals(ListRows.EmptyKind.NO_ITEMS, (rows[1] as ListRows.Row.Empty).kind)
    }

    @Test
    fun `only done items shows the all-done empty state`() {
        val rows = ListRows.build(state(item("i-d", "D", done = true, doneAt = 1L)), list.id, today = 10L)
        assertEquals(ListRows.EmptyKind.ALL_DONE, (rows[1] as ListRows.Row.Empty).kind)
    }

    @Test
    fun `deleted items are not shown`() {
        val rows = ListRows.build(
            state(item("i-live", "Live", created = 1L), item("i-dead", "Dead", created = 2L).copy(deleted = true)),
            list.id,
            today = 10L,
        )
        assertEquals(listOf("Live"), rows.filterIsInstance<ListRows.Row.Item>().map { it.item.title })
    }

    @Test
    fun `dueKind classifies today overdue and future`() {
        assertEquals(ListRows.DueKind.NONE, ListRows.dueKind(item("i", "x"), 10L))
        assertEquals(ListRows.DueKind.OVERDUE, ListRows.dueKind(item("i", "x", dueDay = 9L), 10L))
        assertEquals(ListRows.DueKind.TODAY, ListRows.dueKind(item("i", "x", dueDay = 10L), 10L))
        assertEquals(ListRows.DueKind.FUTURE, ListRows.dueKind(item("i", "x", dueDay = 11L), 10L))
    }

    @Test
    fun `isUnsynced follows the dirty fields`() {
        assertTrue(ListRows.isUnsynced(item("i", "x")))
        assertFalse(ListRows.isUnsynced(item("i", "x", dirty = emptySet())))
    }
}
