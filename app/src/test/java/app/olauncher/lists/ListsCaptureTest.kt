package app.olauncher.lists

import app.olauncher.data.AppModel
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ListsCaptureTest {

    private fun seeded(): ListsState = Lists.seedIfEmpty(ListsState())

    private fun shoppingId(state: ListsState): String = state.lists.first { it.title == "Shopping" }.id
    private fun inboxId(state: ListsState): String = Lists.inbox(state)!!.id

    private fun capture(state: ListsState, action: AppModel.Result.Action) =
        ListsCapture.apply(state, action, NOW)

    @Test
    fun `add shopping finds the seeded Shopping list`() {
        val outcome = capture(seeded(), AppModel.Result.Action.AddShopping(listOf("Milk", "Eggs")))
        assertTrue(outcome is ListsCapture.Outcome.Added)
        val added = outcome as ListsCapture.Outcome.Added
        assertEquals("Shopping", added.listTitle)
        assertEquals(2, added.added)
        val items = added.state.items.filter { it.listId == shoppingId(added.state) }
        assertEquals(listOf("Milk", "Eggs"), items.map { it.title })
    }

    @Test
    fun `add shopping creates Shopping when it is missing`() {
        val state = ListsState(lists = listOf(TodoList(id = "l-i", title = "Inbox", isInbox = true)))
        val added = capture(state, AppModel.Result.Action.AddShopping(listOf("Tea")))
        assertTrue(added is ListsCapture.Outcome.Added)
        assertEquals("Shopping", (added as ListsCapture.Outcome.Added).listTitle)
        assertTrue(added.state.lists.any { it.title == "Shopping" })
    }

    @Test
    fun `add shopping skips open duplicates but re-adds none twice in the batch`() {
        val base = seeded()
        val withMilk = Lists.addItem(base, shoppingId(base), "Milk", NOW)
        val added = capture(withMilk, AppModel.Result.Action.AddShopping(listOf("MILK", "eggs", "EGGS")))
        assertEquals(1, (added as ListsCapture.Outcome.Added).added)
        assertEquals(2, added.state.items.size)
    }

    @Test
    fun `shopping capture revives a done match instead of adding a second item`() {
        val base = seeded()
        val created = Lists.addItem(base, shoppingId(base), "Milk", NOW - 10_000L)
        val doneId = created.items.single().id
        val done = Lists.toggleDone(created, doneId, NOW - 5_000L)
        val outcome = capture(done, AppModel.Result.Action.AddShopping(listOf("milk"))) as ListsCapture.Outcome.Added
        assertEquals(1, outcome.added)
        assertEquals("Shopping", outcome.listTitle)
        val item = outcome.state.items.single()
        assertEquals(doneId, item.id)
        assertFalse(item.done)
        assertNull(item.doneAt)
    }

    @Test
    fun `a plain save note lands in the Inbox`() {
        val outcome = capture(seeded(), AppModel.Result.Action.SaveNote("Call Mama"))
        assertTrue(outcome is ListsCapture.Outcome.Inbox)
        val inbox = outcome as ListsCapture.Outcome.Inbox
        assertEquals("Call Mama", inbox.text)
        val item = inbox.state.items.single()
        assertEquals(inboxId(inbox.state), item.listId)
        assertEquals("Call Mama", item.title)
    }

    @Test
    fun `a save note takes its due day from showFrom`() {
        val day = LocalDate.of(2024, 3, 4)
        val outcome = capture(seeded(), AppModel.Result.Action.SaveNote("Pay rent", day)) as ListsCapture.Outcome.Inbox
        assertEquals(day.toEpochDay(), outcome.state.items.single().dueDay)
    }

    @Test
    fun `plain note capture revives a done inbox item with its due day`() {
        val base = seeded()
        val created = Lists.addItem(base, inboxId(base), "Pay rent", NOW - 10_000L)
        val doneId = created.items.single().id
        val done = Lists.toggleDone(created, doneId, NOW - 5_000L)
        val day = LocalDate.of(2024, 3, 4)
        val outcome = capture(done, AppModel.Result.Action.SaveNote("  PAY   RENT ", day)) as ListsCapture.Outcome.Inbox
        assertEquals(1, outcome.added)
        val item = outcome.state.items.single()
        assertEquals(doneId, item.id)
        assertEquals("Pay rent", item.title)
        assertFalse(item.done)
        assertNull(item.doneAt)
        assertEquals(day.toEpochDay(), item.dueDay)
    }

    @Test
    fun `a checklist picks an existing list`() {
        val base = seeded()
        val groceries = Lists.addList(base, "Groceries")
        val outcome = capture(groceries.state, AppModel.Result.Action.SaveNote("[] Groceries: milk, eggs"))
        val added = outcome as ListsCapture.Outcome.Added
        assertEquals("Groceries", added.listTitle)
        assertEquals(2, added.added)
        assertEquals(2, added.state.items.count { it.listId == groceries.list!!.id })
    }

    @Test
    fun `a checklist creates a missing list`() {
        val outcome = capture(seeded(), AppModel.Result.Action.SaveNote("[] Trip: passport, charger")) as ListsCapture.Outcome.Added
        assertEquals("Trip", outcome.listTitle)
        assertTrue(outcome.state.lists.any { it.title == "Trip" })
        val listId = outcome.state.lists.first { it.title == "Trip" }.id
        assertEquals(listOf("passport", "charger"), outcome.state.items.filter { it.listId == listId }.map { it.title })
    }

    @Test
    fun `a checklist with a blank title uses the Inbox`() {
        val outcome = capture(seeded(), AppModel.Result.Action.SaveNote("[] milk, eggs")) as ListsCapture.Outcome.Added
        assertEquals("Inbox", outcome.listTitle)
        assertTrue(outcome.state.items.all { it.listId == inboxId(outcome.state) })
    }

    @Test
    fun `checklist items take the note's due day`() {
        val day = LocalDate.of(2024, 5, 1)
        val outcome = capture(seeded(), AppModel.Result.Action.SaveNote("[] Groceries: milk", day)) as ListsCapture.Outcome.Added
        assertEquals(day.toEpochDay(), outcome.state.items.single().dueDay)
    }

    @Test
    fun `checklist capture revives done items and keeps open duplicates skipped`() {
        val base = seeded()
        val created = Lists.addList(base, "Groceries")
        val listId = created.list!!.id
        var state = Lists.addItem(created.state, listId, "Milk", NOW - 10_000L)
        val doneId = state.items.last().id
        state = Lists.toggleDone(state, doneId, NOW - 5_000L)
        state = Lists.addItem(state, listId, "Eggs", NOW - 4_000L)
        val day = LocalDate.of(2024, 5, 1)
        val outcome = capture(
            state,
            AppModel.Result.Action.SaveNote("[] Groceries: milk, eggs, bread", day),
        ) as ListsCapture.Outcome.Added
        assertEquals(2, outcome.added)
        val items = outcome.state.items.filter { it.listId == listId }
        assertEquals(3, items.size)
        val revived = items.first { it.id == doneId }
        assertFalse(revived.done)
        assertNull(revived.doneAt)
        assertEquals(day.toEpochDay(), revived.dueDay)
        assertEquals(listOf("Eggs", "bread"), items.filter { it.id != doneId }.map { it.title })
    }

    @Test
    fun `a blank save note changes nothing`() {
        val state = seeded()
        val outcome = capture(state, AppModel.Result.Action.SaveNote("   "))
        assertTrue(outcome is ListsCapture.Outcome.Unchanged)
        assertEquals(state, outcome.state)
    }

    @Test
    fun `other actions are untouched`() {
        val state = seeded()
        val outcome = capture(state, AppModel.Result.Action.Copy("42"))
        assertTrue(outcome is ListsCapture.Outcome.Unchanged)
        assertEquals(state, outcome.state)
    }

    private companion object {
        const val NOW = 1_700_000_000_000L
    }
}
