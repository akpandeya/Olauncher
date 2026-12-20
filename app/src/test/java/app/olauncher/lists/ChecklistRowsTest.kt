package app.olauncher.lists

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A reusable checklist keeps every item in place; other lists keep their rules. */
class ChecklistRowsTest {

    private val parent = TodoList(id = "l-parent", title = " Checklists ")
    private val checklist = TodoList(id = "l-list", title = "Packing", parentServerId = 30)
    private val parentWithId = parent.copy(serverId = 30)

    private fun item(
        id: String,
        title: String,
        created: Long,
        done: Boolean = false,
        doneAt: Long? = null,
        labels: List<String> = emptyList(),
    ) = TodoItem(
        id = id,
        listId = checklist.id,
        title = title,
        created = created,
        updated = created,
        done = done,
        doneAt = doneAt,
        labels = labels,
        dirtyFields = emptySet(),
    )

    private fun state(vararg items: TodoItem) =
        ListsState(lists = listOf(parentWithId, checklist), items = items.toList())

    private fun List<ListRows.Row>.itemTitles() = filterIsInstance<ListRows.Row.Item>().map { it.item.title }

    @Test
    fun `items stay in creation order whether ticked or not with Start over last`() {
        val current = state(
            item("i-e", "Eggs", 50),
            item("i-b", "Boots", 20, done = true, doneAt = 900),
            item("i-a", "Apple", 10),
            item("i-d", "Docs", 40, done = true, doneAt = 100),
            item("i-c", "Coat", 30),
        )
        val rows = ListRows.build(current, checklist.id, today = 80L, doneExpanded = true, doneLimit = 1)
        assertTrue(rows.first() is ListRows.Row.Header)
        assertEquals(listOf("Apple", "Boots", "Coat", "Docs", "Eggs"), rows.itemTitles())
        assertTrue(rows.filterIsInstance<ListRows.Row.Item>()[1].item.done)
        assertTrue(rows.filterIsInstance<ListRows.Row.Item>()[3].item.done)
        assertTrue("the done look is carried by the item itself", rows.none { it is ListRows.Row.DoneHeader })
        assertTrue(rows.none { it is ListRows.Row.ShowMore })
        assertTrue(rows.none { it is ListRows.Row.Empty })
        assertEquals(ListRows.Row.StartOver(2), rows.last())
    }

    @Test
    fun `unticking keeps the same row order and Start over disappears at zero`() {
        val current = state(
            item("i-a", "Apple", 10),
            item("i-b", "Boots", 20, done = true, doneAt = 900),
            item("i-c", "Coat", 30),
        )
        val before = ListRows.build(current, checklist.id, today = 80L).itemTitles()
        val unticked = Lists.toggleDone(current, "i-b", 1000L)
        val after = ListRows.build(unticked, checklist.id, today = 80L)
        assertEquals(before, after.itemTitles())
        assertTrue(after.none { it is ListRows.Row.StartOver })
    }

    @Test
    fun `the header follows the checklist title and done count through start over`() {
        val current = state(
            item("i-a", "Apple", 10, done = true, doneAt = 900),
            item("i-b", "Boots", 20, done = true, doneAt = 800),
            item("i-c", "Coat", 30),
        )
        val before = ListRows.build(current, checklist.id, today = 80L).first() as ListRows.Row.Header
        assertEquals("Packing", before.title)
        assertTrue(before.meta.checklist)
        assertEquals(2, before.meta.done)
        assertEquals(3, before.meta.total)
        assertEquals(before, ListRows.header(current, checklist.id))

        val picked = ListRows.build(
            current.copy(items = current.items.map { if (it.id == "i-c") it.copy(picked = true) else it }),
            checklist.id,
            today = 80L,
        )
        assertEquals(1, picked.filterIsInstance<ListRows.Row.Checkout>().single().picked)
        assertEquals(3, picked.filterIsInstance<ListRows.Row.StartOver>().single().ticked)

        val restarted = ListRows.build(
            Lists.startOver(current, checklist.id, 1000L).state,
            checklist.id,
            today = 80L,
        )
        val after = restarted.first() as ListRows.Row.Header
        assertEquals(before.title, after.title)
        assertEquals(0, after.meta.done)
        assertEquals(3, after.meta.total)
        assertTrue(before.meta != after.meta)

        val renamed = current.copy(
            lists = current.lists.map { if (it.id == checklist.id) it.copy(title = "Trip") else it },
        )
        assertEquals("Trip", ListRows.header(renamed, checklist.id).title)
    }

    @Test
    fun `an empty checklist shows the usual no-items row and no Start over`() {
        val empty = ListRows.build(state(), checklist.id, today = 80L)
        assertEquals(2, empty.size)
        assertEquals(ListRows.EmptyKind.NO_ITEMS, (empty[1] as ListRows.Row.Empty).kind)
        assertTrue(empty.none { it is ListRows.Row.StartOver })
    }

    @Test
    fun `all ticked still shows its items with Start over and never an all-done row`() {
        val current = state(item("i-a", "Apple", 10, done = true, doneAt = 900))
        val rows = ListRows.build(current, checklist.id, today = 80L)
        assertEquals(listOf("Apple"), rows.itemTitles())
        assertTrue(rows.none { it is ListRows.Row.Empty })
        assertEquals(ListRows.Row.StartOver(1), rows.last())
    }

    @Test
    fun `a label filter hides rows but Start over resets the whole list`() {
        val current = state(
            item("i-a", "Apple", 10, labels = listOf("Food")),
            item("i-b", "Boots", 20, done = true, doneAt = 900, labels = listOf("Town")),
            item("i-c", "Coat", 30, done = true, doneAt = 100, labels = listOf("Home")),
        )
        val filtered = ListRows.build(current, checklist.id, today = 80L, selectedLabel = "FOOD")
        assertEquals("Food", filtered.filterIsInstance<ListRows.Row.Filter>().single().selectedLabel)
        assertEquals(listOf("Apple"), filtered.itemTitles())
        assertEquals(ListRows.Row.StartOver(2), filtered.last())

        val townOnly = ListRows.build(current, checklist.id, today = 80L, selectedLabel = "town")
        assertEquals(listOf("Boots"), townOnly.itemTitles())
        assertEquals(ListRows.Row.StartOver(2), townOnly.last())
    }

    @Test
    fun `a non-checklist with the same items keeps the Done section unchanged`() {
        val plain = checklist.copy(id = "l-plain", parentServerId = null)
        val current = ListsState(
            lists = listOf(plain),
            items = listOf(
                item("i-a", "Apple", 10).copy(listId = plain.id),
                item("i-b", "Boots", 20, done = true, doneAt = 900).copy(listId = plain.id),
            ),
        )
        val rows = ListRows.build(current, plain.id, today = 80L, doneExpanded = true)
        assertEquals(listOf("Apple", "Boots"), rows.itemTitles())
        assertEquals(1, rows.filterIsInstance<ListRows.Row.DoneHeader>().single().count)
        assertTrue(rows.none { it is ListRows.Row.StartOver })
    }
}
