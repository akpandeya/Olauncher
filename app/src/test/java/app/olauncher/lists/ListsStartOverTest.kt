package app.olauncher.lists

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Start over reopens without deleting; Undo puts back only what it reopened. */
class ListsStartOverTest {

    private val now = 8_000_000_000_000L
    private val parent = TodoList(id = "l-parent", serverId = 31, title = "Checklists")
    private val list = TodoList(id = "l-list", serverId = 32, parentServerId = 31, title = "Packing")
    private val other = TodoList(id = "l-other", serverId = 9, title = "Errands")

    private fun item(
        id: String,
        listId: String = list.id,
        title: String,
        created: Long,
        done: Boolean = false,
        doneAt: Long? = null,
        picked: Boolean = false,
        serverId: Long = 500L + created,
        deleted: Boolean = false,
        dirty: Set<ItemField> = emptySet(),
    ) = TodoItem(
        id = id,
        listId = listId,
        serverId = serverId,
        title = title,
        created = created,
        updated = created,
        done = done,
        doneAt = doneAt,
        picked = picked,
        deleted = deleted,
        dirtyFields = dirty,
    )

    private val first = item("i-first", title = "First", created = 10L, done = true, doneAt = 777L)
    private val second = item("i-second", title = "Second", created = 20L, done = true, doneAt = 333L)
    private val open = item("i-open", title = "Open", created = 30L)
    private fun state() = ListsState(
        lists = listOf(parent, list, other),
        items = listOf(
            first,
            second,
            open,
            item("i-boned", title = "Tombstone", created = 40L, done = true, doneAt = 111L, deleted = true),
            item("i-elsewhere", listId = other.id, title = "Elsewhere", created = 50L, done = true, doneAt = 555L),
        ),
    )

    @Test
    fun `start over unticks only this list's done items and marks DONE dirty`() {
        val started = Lists.startOver(state(), list.id, now)
        assertEquals(listOf("i-first", "i-second"), started.unticked.map { it.id })
        assertEquals(listOf(777L, 333L), started.unticked.map { it.doneAt })

        val reopened = started.state.items
        assertTrue(reopened.first { it.id == "i-first" }.let { !it.done && it.doneAt == null })
        assertTrue(reopened.first { it.id == "i-second" }.let { !it.done && it.doneAt == null })
        assertEquals(setOf(ItemField.DONE), reopened.first { it.id == "i-first" }.dirtyFields)
        assertEquals(setOf(ItemField.DONE), reopened.first { it.id == "i-second" }.dirtyFields)
        assertEquals(now, reopened.first { it.id == "i-first" }.updated)
        assertEquals(500L + 10L, reopened.first { it.id == "i-first" }.serverId)
        assertEquals("First", reopened.first { it.id == "i-first" }.title)

        assertEquals(5, started.state.items.size) // nothing deleted
        assertEquals(open, reopened.first { it.id == "i-open" })
        assertTrue(reopened.first { it.id == "i-boned" }.deleted)
        assertTrue(reopened.first { it.id == "i-elsewhere" }.done)
    }

    @Test
    fun `undo restores the exact snapshot with original doneAt and syncs the reopen`() {
        val started = Lists.startOver(state(), list.id, now)
        val undone = Lists.undoStartOver(started.state, started.unticked, now + 100)
        val first = undone.items.first { it.id == "i-first" }
        val second = undone.items.first { it.id == "i-second" }
        assertTrue(first.done)
        assertTrue(second.done)
        assertEquals(777L, first.doneAt)
        assertEquals(333L, second.doneAt)
        assertEquals(setOf(ItemField.DONE), first.dirtyFields)
        assertEquals(now + 100, first.updated)
        assertEquals(open, undone.items.first { it.id == "i-open" })
        assertTrue(undone.items.first { it.id == "i-elsewhere" }.done)
    }

    @Test
    fun `undo leaves an item that was ticked again alone`() {
        val started = Lists.startOver(state(), list.id, now)
        val reTicked = Lists.toggleDone(started.state, "i-first", now + 50)
        val undone = Lists.undoStartOver(reTicked, started.unticked, now + 100)
        val first = undone.items.first { it.id == "i-first" }
        assertTrue(first.done)
        assertEquals("the later tick wins", now + 50, first.doneAt)
        assertEquals(now + 50, first.updated)
        assertTrue(undone.items.first { it.id == "i-second" }.let { it.done && it.doneAt == 333L })
    }

    @Test
    fun `undo leaves items deleted after start over alone`() {
        val started = Lists.startOver(state(), list.id, now)
        val deleted = Lists.deleteItem(started.state, "i-second", now + 50)
        val undone = Lists.undoStartOver(deleted, started.unticked, now + 100)
        val tombstone = undone.items.first { it.id == "i-second" }
        assertTrue(tombstone.deleted)
        assertFalse(tombstone.done)
        assertNull(tombstone.doneAt)
        assertTrue(undone.items.first { it.id == "i-first" }.let { it.done && it.doneAt == 777L })
        assertFalse("a never-synced deleted row is not resurrected", undone.items.any { it.id == "i-unsynced" })
    }

    @Test
    fun `start over unpicks picked items too and undo restores the pick`() {
        val picked = item("i-picked", title = "Picked", created = 25L, picked = true, dirty = setOf(ItemField.PICKED))
        val base = state().copy(items = state().items + picked)
        val started = Lists.startOver(base, list.id, now)
        assertTrue(started.unticked.any { it.id == "i-picked" })
        val reset = started.state.items.first { it.id == "i-picked" }
        assertFalse(reset.picked)
        assertEquals(setOf(ItemField.PICKED), reset.dirtyFields)
        val undone = Lists.undoStartOver(started.state, started.unticked, now + 100)
        assertTrue(undone.items.first { it.id == "i-picked" }.picked)
    }

    @Test
    fun `a never-synced unsynced row can be deleted without coming back on undo`() {
        val unsynced = item("i-unsynced", title = "Unsynced", created = 60L, done = true, doneAt = 999L, serverId = 0L)
            .copy(serverId = null)
        val base = state().copy(items = state().items + unsynced)
        val started = Lists.startOver(base, list.id, now)
        val deleted = Lists.deleteItem(started.state, "i-unsynced", now + 50)
        val undone = Lists.undoStartOver(deleted, started.unticked, now + 100)
        assertFalse(undone.items.any { it.id == "i-unsynced" })
        assertTrue(undone.items.first { it.id == "i-first" }.done)
    }
}
