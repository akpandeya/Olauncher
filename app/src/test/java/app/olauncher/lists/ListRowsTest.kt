package app.olauncher.lists

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ListRowsTest {

    private val inbox = TodoList(id = "l-inbox", title = "Inbox", isInbox = true)
    private val list = TodoList(id = "l-1", title = "Groceries", position = 1)

    private fun item(
        id: String,
        title: String,
        done: Boolean = false,
        picked: Boolean = false,
        created: Long = 1L,
        doneAt: Long? = null,
        dueDay: Long? = null,
        dirty: Set<ItemField> = ItemField.ALL,
        labels: List<String> = emptyList(),
    ) = TodoItem(
        id = id,
        listId = list.id,
        title = title,
        labels = labels,
        done = done,
        picked = picked,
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
        assertTrue(rows.first() is ListRows.Row.Header)
    }

    @Test
    fun `header carries the title open count and owner and changes when they do`() {
        val before = state(item("i-1", "A"))
        val header = ListRows.build(before, list.id, today = 10L).first() as ListRows.Row.Header
        assertEquals("Groceries", header.title)
        assertFalse(header.meta.checklist)
        assertEquals(1, header.meta.open)
        assertEquals("", header.meta.ownerName)
        // Rebuilding unchanged rows must not hand DiffUtil a new header value.
        assertEquals(header, ListRows.build(before, list.id, today = 10L).first())

        val added = state(item("i-1", "A"), item("i-2", "B"))
        val moreOpen = ListRows.build(added, list.id, today = 10L).first() as ListRows.Row.Header
        assertEquals(2, moreOpen.meta.open)
        assertTrue(header != moreOpen)

        val renamed = ListsState(
            lists = listOf(inbox, list.copy(title = "Renamed", ownerName = "Alex")),
            items = added.items,
        )
        val changed = ListRows.build(renamed, list.id, today = 10L).first() as ListRows.Row.Header
        assertEquals("Renamed", changed.title)
        assertEquals("Alex", changed.meta.ownerName)
        assertTrue(moreOpen != changed)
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
            listOf(true, false, false),
            collapsed.take(3).map { it is ListRows.Row.Header },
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
    fun `expanded done items come in pages of 20 with a show-more row`() {
        fun stateWith(count: Int) = state(
            *(1..count).map { n -> item("i-$n", "D$n", done = true, doneAt = n.toLong()) }.toTypedArray(),
        )
        fun header(rows: List<ListRows.Row>) =
            rows.filterIsInstance<ListRows.Row.DoneHeader>().single()

        val twenty = ListRows.build(stateWith(20), list.id, today = 10L, doneExpanded = true)
        assertEquals(20, twenty.filterIsInstance<ListRows.Row.Item>().size)
        assertTrue(twenty.none { it is ListRows.Row.ShowMore })
        assertEquals(20, header(twenty).count)

        val twentyOne = ListRows.build(stateWith(21), list.id, today = 10L, doneExpanded = true)
        val page = twentyOne.filterIsInstance<ListRows.Row.Item>()
        assertEquals(20, page.size)
        assertEquals(listOf("D21", "D20"), page.take(2).map { it.item.title })
        assertEquals(1, twentyOne.filterIsInstance<ListRows.Row.ShowMore>().single().remaining)
        assertEquals(21, header(twentyOne).count)

        val fortyOne = stateWith(41)
        val secondPage = ListRows.build(fortyOne, list.id, today = 10L, doneExpanded = true, doneLimit = 40)
        assertEquals(40, secondPage.filterIsInstance<ListRows.Row.Item>().size)
        assertEquals(1, secondPage.filterIsInstance<ListRows.Row.ShowMore>().single().remaining)
        assertEquals(41, header(secondPage).count)

        val all = ListRows.build(fortyOne, list.id, today = 10L, doneExpanded = true, doneLimit = 60)
        assertEquals(41, all.filterIsInstance<ListRows.Row.Item>().size)
        assertTrue(all.none { it is ListRows.Row.ShowMore })
    }

    @Test
    fun `label chips only appear when labels exist and sort ignoring case`() {
        val labelled = state(
            item("i-1", "A", labels = listOf("Town", "Errand")),
            item("i-2", "B", labels = listOf("errand", "Work")),
        )
        assertEquals(listOf("Errand", "Town", "Work"), ListRows.labelChips(labelled, list.id))
        val rows = ListRows.build(labelled, list.id, today = 10L)
        val filter = rows.filterIsInstance<ListRows.Row.Filter>().single()
        assertEquals(listOf("Errand", "Town", "Work"), filter.labels)
        assertNull(filter.selectedLabel)
        assertTrue(rows.indexOf(filter) < rows.indexOfFirst { it is ListRows.Row.Item })

        val plain = state(item("i-3", "Plain"))
        assertTrue(ListRows.labelChips(plain, list.id).isEmpty())
        assertTrue(ListRows.build(plain, list.id, today = 10L).none { it is ListRows.Row.Filter })
    }

    @Test
    fun `label filter shows only labelled items and counts the filtered done items`() {
        val state = state(
            item("i-o1", "Open work", created = 1L, labels = listOf("Work")),
            item("i-o2", "Open town", created = 2L, labels = listOf("Town")),
            item("i-d1", "Done work", done = true, doneAt = 100L, labels = listOf("work")),
            item("i-d2", "Done town", done = true, doneAt = 200L, labels = listOf("Town")),
            item("i-d3", "Done none", done = true, doneAt = 300L),
        )
        val rows = ListRows.build(
            state,
            list.id,
            today = 10L,
            doneExpanded = true,
            selectedLabel = "WORK",
        )
        assertEquals(
            listOf("Open work", "Done work"),
            rows.filterIsInstance<ListRows.Row.Item>().map { it.item.title },
        )
        assertEquals("Work", rows.filterIsInstance<ListRows.Row.Filter>().single().selectedLabel)
        val header = rows.filterIsInstance<ListRows.Row.DoneHeader>().single()
        assertEquals(1, header.count)
        assertFalse(header.clearAllowed)

        val all = ListRows.build(state, list.id, today = 10L, doneExpanded = true)
        assertEquals(5, all.filterIsInstance<ListRows.Row.Item>().size)
        assertEquals(3, all.filterIsInstance<ListRows.Row.DoneHeader>().single().count)
        assertTrue(all.filterIsInstance<ListRows.Row.DoneHeader>().single().clearAllowed)
    }

    @Test
    fun `a selected label that no longer exists falls back to All`() {
        val state = state(
            item("i-1", "A", labels = listOf("Town")),
            item("i-2", "B", done = true, doneAt = 1L, labels = listOf("Work")),
        )
        assertNull(ListRows.selectedLabel(ListRows.labelChips(state, list.id), "gone"))
        val rows = ListRows.build(
            state,
            list.id,
            today = 10L,
            doneExpanded = true,
            selectedLabel = "Gone",
        )
        val filter = rows.filterIsInstance<ListRows.Row.Filter>().single()
        assertNull(filter.selectedLabel)
        assertEquals(listOf("Town", "Work"), filter.labels)
        assertEquals(listOf("A", "B"), rows.filterIsInstance<ListRows.Row.Item>().map { it.item.title })
        assertEquals(1, rows.filterIsInstance<ListRows.Row.DoneHeader>().single().count)
        assertTrue(rows.filterIsInstance<ListRows.Row.DoneHeader>().single().clearAllowed)
    }

    @Test
    fun `picked items come after open ones with a checkout row`() {
        val current = state(
            item("i-picked", "B", picked = true, created = 5L),
            item("i-open", "A", created = 1L),
            item("i-done", "C", done = true, doneAt = 9L),
        )
        val rows = ListRows.build(current, list.id, today = 10L)
        assertEquals(
            listOf("A", "B"),
            rows.filterIsInstance<ListRows.Row.Item>().filter { !it.item.done }.map { it.item.title },
        )
        assertEquals(1, rows.filterIsInstance<ListRows.Row.Checkout>().single().picked)
    }

    @Test
    fun `no checkout row without picked items`() {
        val rows = ListRows.build(state(item("i-1", "A")), list.id, today = 10L)
        assertTrue(rows.filterIsInstance<ListRows.Row.Checkout>().isEmpty())
    }

    @Test
    fun `isUnsynced follows the dirty fields`() {
        assertTrue(ListRows.isUnsynced(item("i", "x")))
        assertFalse(ListRows.isUnsynced(item("i", "x", dirty = emptySet())))
    }
}
