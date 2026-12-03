package app.olauncher.ui.today.cards

import app.olauncher.lists.ListsState
import app.olauncher.lists.TodoItem
import app.olauncher.lists.TodoList
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ListsCardLinesTest {

    private val today = LocalDate.of(2024, 10, 24)

    private val inbox = TodoList(id = "l-inbox", title = "Inbox", position = 0, isInbox = true)
    private val shopping = TodoList(id = "l-shopping", title = "Shopping", position = 1)
    private val errands = TodoList(id = "l-errands", title = "Errands", position = 2)

    private fun item(
        id: String,
        listId: String = inbox.id,
        title: String = id,
        dueDay: Long? = null,
        done: Boolean = false,
        deleted: Boolean = false,
        created: Long = 1_000L,
    ) = TodoItem(
        id = id,
        listId = listId,
        title = title,
        done = done,
        dueDay = dueDay,
        created = created,
        updated = created,
        deleted = deleted,
    )

    private fun state(
        items: List<TodoItem>,
        lists: List<TodoList> = listOf(inbox, shopping, errands),
    ) = ListsState(lists = lists, items = items)

    private fun day(offset: Long): Long = today.toEpochDay() + offset

    @Test
    fun `overdue items are kept and sorted first`() {
        val lines = ListsCardLines.select(
            state(
                listOf(
                    item("today", dueDay = day(0), created = 1),
                    item("overdue", dueDay = day(-2), created = 2),
                    item("older", dueDay = day(-5), created = 3),
                )
            ),
            today,
        )
        assertEquals(listOf("older", "overdue", "today"), lines.due.map { it.id })
        assertEquals("older", lines.home?.id)
    }

    @Test
    fun `items due today are selected`() {
        val lines = ListsCardLines.select(state(listOf(item("today", dueDay = day(0)))), today)
        assertEquals(listOf("today"), lines.due.map { it.id })
        assertEquals("today", lines.home?.id)
    }

    @Test
    fun `future items are excluded from the card and the home line`() {
        val lines = ListsCardLines.select(state(listOf(item("tomorrow", dueDay = day(1)))), today)
        assertTrue(lines.due.isEmpty())
        assertNull(lines.home)
        assertFalse(lines.hasContent)
    }

    @Test
    fun `an undated item is the home line only when nothing is due`() {
        val lines = ListsCardLines.select(
            state(
                listOf(
                    item("undated", created = 5),
                    item("today", dueDay = day(0), created = 6),
                )
            ),
            today,
        )
        assertEquals("today", lines.home?.id)
        assertEquals(listOf("today"), lines.due.map { it.id })
    }

    @Test
    fun `the earliest undated item is the home line when nothing is due`() {
        val lines = ListsCardLines.select(
            state(
                listOf(
                    item("later", created = 20),
                    item("earlier", created = 10),
                )
            ),
            today,
        )
        assertTrue(lines.due.isEmpty())
        assertEquals("earlier", lines.home?.id)
    }

    @Test
    fun `done items are excluded everywhere`() {
        val lines = ListsCardLines.select(
            state(
                listOf(
                    item("done-due", dueDay = day(0), done = true),
                    item("done-undated", done = true),
                )
            ),
            today,
        )
        assertTrue(lines.due.isEmpty())
        assertNull(lines.home)
        assertEquals(0, lines.inboxOpenCount)
        assertFalse(lines.hasContent)
    }

    @Test
    fun `deleted items are excluded everywhere`() {
        val lines = ListsCardLines.select(
            state(
                listOf(
                    item("deleted-due", dueDay = day(0), deleted = true),
                    item("deleted-undated", deleted = true),
                )
            ),
            today,
        )
        assertTrue(lines.due.isEmpty())
        assertNull(lines.home)
        assertEquals(0, lines.inboxOpenCount)
    }

    @Test
    fun `items of other lists are not inbox rows`() {
        val lines = ListsCardLines.select(
            state(listOf(item("errand", listId = errands.id, dueDay = day(0)))),
            today,
        )
        assertTrue(lines.due.isEmpty())
        assertNull(lines.home)
    }

    @Test
    fun `only the first three due items are listed`() {
        val items = (1..4).map { item("i$it", dueDay = day(0), created = it.toLong()) }
        val lines = ListsCardLines.select(state(items), today)
        assertEquals(listOf("i1", "i2", "i3"), lines.due.map { it.id })
        assertEquals("i1", lines.home?.id)
        assertEquals(4, lines.inboxOpenCount)
    }

    @Test
    fun `shopping counts only its open items`() {
        val lines = ListsCardLines.select(
            state(
                listOf(
                    item("s1", listId = shopping.id),
                    item("s2", listId = shopping.id),
                    item("s-done", listId = shopping.id, done = true),
                    item("s-deleted", listId = shopping.id, deleted = true),
                    item("inbox-open", listId = inbox.id),
                )
            ),
            today,
        )
        assertEquals(2, lines.shoppingCount)
        assertTrue(lines.hasContent)
    }

    @Test
    fun `no inbox and no shopping means nothing to show`() {
        val lines = ListsCardLines.select(state(items = emptyList(), lists = listOf(errands)), today)
        assertNull(lines.home)
        assertEquals(0, lines.shoppingCount)
        assertFalse(lines.hasContent)
    }

    @Test
    fun `shopping keeps the card visible even without inbox rows`() {
        val lines = ListsCardLines.select(
            state(listOf(item("s1", listId = shopping.id))),
            today,
        )
        assertTrue(lines.due.isEmpty())
        assertNull(lines.home)
        assertEquals(1, lines.shoppingCount)
        assertTrue(lines.hasContent)
    }

    @Test
    fun `home line more suffix shows the hidden count or nothing`() {
        assertEquals("+2 more", ListsCardLines.moreText(2, "+%d more"))
        assertNull(ListsCardLines.moreText(0, "+%d more"))
    }
}
