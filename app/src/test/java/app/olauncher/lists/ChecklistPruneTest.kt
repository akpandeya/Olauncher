package app.olauncher.lists

import app.olauncher.data.store.VikunjaProject
import app.olauncher.data.store.VikunjaTask
import app.olauncher.data.store.VikunjaUser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pruning follows the list tree after the pull, not the stale local one. */
class ChecklistPruneTest {

    private val now = 5_000_000_000_000L
    private val day = 24L * 60 * 60 * 1000
    private val me = VikunjaUser(id = 3, username = "probe-user", name = "Probe User")

    private fun project(id: Long, title: String, parent: Long? = null) = VikunjaProject(
        id = id,
        title = title,
        hexColor = "",
        ownerName = "",
        position = 0,
        isArchived = false,
        parentProjectId = parent,
    )

    private fun task(id: Long, projectId: Long, doneAt: Long) = VikunjaTask(
        id = id,
        projectId = projectId,
        title = "Old item $id",
        description = "",
        done = true,
        doneAtMillis = doneAt,
        dueDay = null,
        priority = 0,
        createdMillis = doneAt - day,
        updatedMillis = doneAt,
        updatedRaw = "u$id",
    )

    private fun oldItem(id: String, listId: String, serverId: Long, doneAt: Long) = TodoItem(
        id = id,
        listId = listId,
        serverId = serverId,
        title = "Old $id",
        created = doneAt - day,
        updated = doneAt - day,
        done = true,
        doneAt = doneAt,
        dirtyFields = emptySet(),
    )

    @Test
    fun `a list pulled under Checklists keeps its old done items while other lists still prune`() {
        val parent = TodoList(id = "l-parent", serverId = 31, title = "Checklists")
        // Locally this list has no parent: only the pulled project puts it under Checklists.
        val joining = TodoList(id = "l-joining", serverId = 32, title = "Packing")
        val leaving = TodoList(id = "l-leaving", serverId = 33, parentServerId = 31, title = "Leaving")
        val plain = TodoList(id = "l-plain", serverId = 9, title = "Errands")
        val state = ListsState(
            lists = listOf(parent, joining, leaving, plain),
            items = listOf(
                oldItem("i-keep", joining.id, 502, now - 40 * day),
                oldItem("i-prune-leaving", leaving.id, 504, now - 35 * day),
                oldItem("i-prune-plain", plain.id, 503, now - 41 * day),
            ),
        )
        val projects = listOf(
            project(31, "Checklists"),
            project(32, "Packing", 31),
            // The old local parent is gone, so Leaving is no longer a checklist.
            project(33, "Leaving"),
            project(9, "Errands"),
        )
        val remote = listOf(
            task(502, 32, now - 40 * day),
            task(504, 33, now - 35 * day),
            task(503, 9, now - 41 * day),
        )

        val pulled = ListsSyncPlan.applyPull(state, projects, remote, true, me, now)
        assertTrue(pulled.items.any { it.id == "i-keep" })
        assertTrue("judged on the pulled tree", Lists.isChecklist(pulled, joining.id))
        assertFalse(pulled.items.any { it.id == "i-prune-leaving" })
        assertFalse(pulled.items.any { it.id == "i-prune-plain" })
        assertEquals(1, pulled.items.size)
    }
}
