package app.olauncher.lists

import app.olauncher.data.store.VikunjaProject
import app.olauncher.data.store.VikunjaTask
import app.olauncher.data.store.VikunjaUser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure planner coverage for push, pull, adoption and sign-in reset (epic A5). */
class ListsSyncPlanTest {

    private val me = VikunjaUser(id = 3, username = "probe-user", name = "Probe User")
    private val now = 1_000_000_000_000L

    // ---- pushOps ----

    @Test
    fun `only someone else's list carries an owner label`() {
        fun project(id: Long, title: String, owner: String, ownerId: Long) = VikunjaProject(
            id = id, title = title, hexColor = "", ownerName = owner, position = 0, isArchived = false,
            ownerId = ownerId,
        )
        val pulled = ListsSyncPlan.applyPull(
            ListsState(),
            listOf(project(1, "Mine", "Probe User", me.id), project(3, "Theirs", "Probe User", me.id + 1)),
            emptyList(), complete = true, me = me, now = now,
        )
        assertEquals(
            mapOf("Mine" to "", "Theirs" to "Probe User"),
            pulled.lists.associate { it.title to it.ownerName },
        )
    }

    @Test
    fun `pushOps plans create list, create item, update and delete in that order`() {
        val localList = list("l-local", "Ideas") // no server id, not deleted -> CreateList
        val synced = list("l-sync", "Errands", serverId = 7)
        val tombstoneList = list("l-gone", "Old", serverId = 9, deleted = true) // list delete is never pushed
        val state = ListsState(
            lists = listOf(localList, synced, tombstoneList),
            items = listOf(
                item("i-new", "l-sync", "Cable", created = 10, updated = 10), // CreateItem
                item("i-dirty", "l-sync", "Soap", serverId = 5, dirty = setOf(ItemField.TITLE)), // UpdateItem
                item("i-clean", "l-sync", "Bread", serverId = 6, dirty = emptySet()), // nothing
                item("i-tomb", "l-sync", "Old bread", serverId = 8, dirty = emptySet(), deleted = true), // DeleteItem
                item("i-unsynced", "l-local", "Spark", created = 11, updated = 11), // list has no server id yet
            ),
        )
        val ops = ListsSyncPlan.pushOps(state)
        assertEquals(
            listOf(
                ListsSyncPlan.PushOp.CreateList(localList),
                ListsSyncPlan.PushOp.CreateItem(state.items[0]),
                ListsSyncPlan.PushOp.UpdateItem(state.items[1]),
                ListsSyncPlan.PushOp.DeleteItem(state.items[3]),
            ),
            ops,
        )
    }

    @Test
    fun `pushOps caps the run at 100 ops, creates first`() {
        val synced = list("l-sync", "Errands", serverId = 7)
        val lists = (0 until 5).map { list("l-new$it", "List $it") }
        val items = (0 until 200).map {
            item("i$it", "l-sync", "Item $it", serverId = 100L + it, dirty = setOf(ItemField.NOTE))
        }
        val ops = ListsSyncPlan.pushOps(ListsState(lists = lists + synced, items = items))
        assertEquals(100, ops.size)
        assertEquals(5, ops.count { it is ListsSyncPlan.PushOp.CreateList })
        assertEquals(95, ops.count { it is ListsSyncPlan.PushOp.UpdateItem })
    }

    // ---- applyPull: lists ----

    @Test
    fun `the seeded Inbox and Shopping merge with the server's projects by title`() {
        val state = Lists.seedIfEmpty(ListsState())
        val inbox = state.lists.first { it.isInbox }
        val shopping = state.lists.first { it.title == "Shopping" }
        val remote = listOf(
            project(7, "Inbox", position = 100),
            project(8, "shopping", position = 200),
            project(9, "Work", position = 300),
        )
        val pulled = ListsSyncPlan.applyPull(state, remote, emptyList(), complete = true, me = me, now = now)
        val inboxAfter = pulled.lists.first { it.id == inbox.id }
        val shoppingAfter = pulled.lists.first { it.id == shopping.id }
        val work = pulled.lists.first { it.title == "Work" }
        assertEquals(7L, inboxAfter.serverId)
        assertEquals(8L, shoppingAfter.serverId)
        // The server's own lists keep their order; the merged ones take the remote position.
        assertEquals(100, inboxAfter.position)
        assertEquals(200, shoppingAfter.position)
        assertEquals(9L, work.serverId)
        assertEquals("Work", work.title)
        // A merged list is clean: its content matches the server's.
        assertFalse(inboxAfter.dirty)
        assertFalse(shoppingAfter.dirty)
    }

    @Test
    fun `a remote Inbox maps to the local inbox even next to another inbox-titled list`() {
        val inbox = list("l-inbox", "Inbox", isInbox = true, dirty = true)
        val other = list("l-other", "inbox") // same title, but not THE inbox
        val pulled = ListsSyncPlan.applyPull(
            ListsState(lists = listOf(inbox, other)),
            listOf(project(7, "Inbox")),
            emptyList(),
            complete = true,
            me = me,
            now = now,
        )
        assertEquals(7L, pulled.lists.first { it.id == "l-inbox" }.serverId)
        assertNull("the title match must not eat the second inbox", pulled.lists.first { it.id == "l-other" }.serverId)
    }

    @Test
    fun `a locally deleted list is not resurrected and its tasks are not re-created`() {
        val gone = list("l-gone", "Old", serverId = 7, deleted = true)
        val state = ListsState(lists = listOf(gone, list("l-inbox", "Inbox", isInbox = true)))
        val remote = listOf(project(7, "Old (renamed remotely)"))
        val tasks = listOf(task(55, projectId = 7, title = "Still there"))
        val pulled = ListsSyncPlan.applyPull(state, remote, tasks, complete = true, me = me, now = now)
        val list = pulled.lists.first { it.id == "l-gone" }
        assertTrue(list.deleted)
        assertEquals(7L, list.serverId)
        assertEquals("the local row keeps its own title", "Old", list.title)
        assertTrue("no new local item for the deleted list's task", pulled.items.none { it.serverId == 55L })
    }

    @Test
    fun `a dirty list keeps its local title and its pending flag`() {
        val renamed = list("l-renamed", "My Errands", serverId = 7, dirty = true)
        val pulled = ListsSyncPlan.applyPull(
            ListsState(lists = listOf(renamed)),
            listOf(project(7, "Errands")),
            emptyList(),
            complete = true,
            me = me,
            now = now,
        )
        val list = pulled.lists.first()
        assertEquals("My Errands", list.title)
        assertTrue("the rename is still waiting and must not be clobbered later", list.dirty)
    }

    // ---- applyPull: items ----

    @Test
    fun `local dirty fields win and clean fields take the remote`() {
        val listLocal = list("l-errands", "Errands", serverId = 7)
        val state = ListsState(
            lists = listOf(listLocal, list("l-inbox", "Inbox", isInbox = true)),
            items = listOf(
                item(
                    "i-1", "l-errands", "Local title", serverId = 5,
                    note = "local note", done = false, dirty = setOf(ItemField.TITLE, ItemField.NOTE),
                    created = 100, updated = 200,
                ),
            ),
        )
        val remote = listOf(task(5, 7, "Remote title", description = "remote note", done = true, doneAtMillis = 900))
        val pulled = ListsSyncPlan.applyPull(state, listOf(project(7, "Errands")), remote, true, me, now)
        val item = pulled.items.single()
        assertEquals("Local title", item.title)
        assertEquals("local note", item.note)
        assertTrue("the done flip was not locally dirty, so the remote wins", item.done)
        assertEquals(900L, item.doneAt)
        assertEquals("u5", item.serverUpdated)
    }

    @Test
    fun `a pull takes the remote picked state unless PICKED is locally dirty`() {
        val errands = list("l-errands", "Errands", serverId = 7)
        val state = ListsState(
            lists = listOf(errands, list("l-inbox", "Inbox", isInbox = true)),
            items = listOf(
                item("i-clean", "l-errands", "Potato", serverId = 5, dirty = emptySet(), created = 100, updated = 100),
                item(
                    "i-dirty", "l-errands", "Onion", serverId = 6, picked = true,
                    dirty = setOf(ItemField.PICKED), created = 100, updated = 200,
                ),
            ),
        )
        val remote = listOf(
            task(5, 7, "Potato", percentDone = 0.5),
            task(6, 7, "Onion", percentDone = 0.0),
            task(8, 7, "Carrots", percentDone = 0.5),
        )
        val pulled = ListsSyncPlan.applyPull(state, listOf(project(7, "Errands")), remote, true, me, now)
        assertTrue(pulled.items.first { it.id == "i-clean" }.picked)
        assertTrue("the local pick was not pushed yet, so it stays", pulled.items.first { it.id == "i-dirty" }.picked)
        assertTrue("a new remote task arrives picked", pulled.items.first { it.title == "Carrots" }.picked)
    }

    @Test
    fun `a remote completion clears a locally picked item`() {
        val errands = list("l-errands", "Errands", serverId = 7)
        val state = ListsState(
            lists = listOf(errands, list("l-inbox", "Inbox", isInbox = true)),
            items = listOf(
                item(
                    "i-1", "l-errands", "Potato", serverId = 5, picked = true,
                    dirty = setOf(ItemField.PICKED), created = 100, updated = 200,
                ),
            ),
        )
        val remote = listOf(task(5, 7, "Potato", done = true, doneAtMillis = 900))
        val pulled = ListsSyncPlan.applyPull(state, listOf(project(7, "Errands")), remote, true, me, now)
        val item = pulled.items.single()
        assertTrue(item.done)
        assertFalse("picked and done never coexist", item.picked)
    }

    @Test
    fun `a local reopen is not turned back into picked by the pull`() {
        val errands = list("l-errands", "Errands", serverId = 7)
        val state = ListsState(
            lists = listOf(errands, list("l-inbox", "Inbox", isInbox = true)),
            items = listOf(
                item(
                    "i-1", "l-errands", "Potato", serverId = 5, done = false, picked = false,
                    dirty = setOf(ItemField.DONE), created = 100, updated = 200,
                ),
            ),
        )
        val remote = listOf(task(5, 7, "Potato", percentDone = 0.5))
        val pulled = ListsSyncPlan.applyPull(state, listOf(project(7, "Errands")), remote, true, me, now)
        assertFalse("a local reopen wins over the remote pick", pulled.items.single().picked)
    }

    @Test
    fun `a clean item follows its remote task into the mapped local list`() {
        val errands = list("l-errands", "Errands", serverId = 7)
        val work = list("l-work", "Work", serverId = 8)
        val state = ListsState(
            lists = listOf(errands, work, list("l-inbox", "Inbox", isInbox = true)),
            items = listOf(
                item("i-1", "l-errands", "Report", serverId = 5, dirty = emptySet(), created = 100, updated = 100),
            ),
        )
        val remote = listOf(project(7, "Errands"), project(8, "Work"))
        val tasks = listOf(task(5, 8, "Report"))
        val pulled = ListsSyncPlan.applyPull(state, remote, tasks, true, me, now)
        assertEquals("l-work", pulled.items.single().listId)
    }

    @Test
    fun `a new remote task becomes a clean local item in the mapped list`() {
        val errands = list("l-errands", "Errands", serverId = 7)
        val inbox = list("l-inbox", "Inbox", isInbox = true)
        val state = ListsState(lists = listOf(errands, inbox))
        val remote = listOf(project(7, "Errands"))
        val tasks = listOf(
            task(5, 7, "Buy oat milk", description = "two cartons", dueDay = 20_000, createdMillis = now - 100),
            task(6, 1234, "Mystery project", createdMillis = now - 100),
        )
        val pulled = ListsSyncPlan.applyPull(state, remote, tasks, true, me, now)
        val oatMilk = pulled.items.first { it.title == "Buy oat milk" }
        assertEquals(5L, oatMilk.serverId)
        assertEquals("l-errands", oatMilk.listId)
        assertEquals("two cartons", oatMilk.note)
        assertEquals(20_000L, oatMilk.dueDay)
        assertTrue(oatMilk.createAttempted) // the server knows it; a local delete becomes a tombstone
        assertTrue(oatMilk.dirtyFields.isEmpty())
        assertEquals("a task whose project is unknown lands in the Inbox", "l-inbox", pulled.items.first { it.title == "Mystery project" }.listId)
    }

    @Test
    fun `clean synced items missing remotely are removed only on a complete pull`() {
        val errands = list("l-errands", "Errands", serverId = 7)
        val state = ListsState(
            lists = listOf(errands),
            items = listOf(
                item("i-gone", "l-errands", "Deleted on the web", serverId = 5, dirty = emptySet(), created = 1, updated = 1),
                item("i-unsynced", "l-errands", "Never sent", created = 2, updated = 2),
                item(
                    "i-dirty", "l-errands", "Edited offline", serverId = 6,
                    dirty = setOf(ItemField.TITLE), created = 3, updated = 3,
                ),
            ),
        )
        val remoteProjects = listOf(project(7, "Errands"))
        val complete = ListsSyncPlan.applyPull(state, remoteProjects, emptyList(), true, me, now)
        assertTrue(complete.items.none { it.id == "i-gone" })
        assertTrue("unsynced items are never removed", complete.items.any { it.id == "i-unsynced" })
        assertTrue("dirty items are never removed", complete.items.any { it.id == "i-dirty" })
        val incomplete = ListsSyncPlan.applyPull(state, remoteProjects, emptyList(), false, me, now)
        assertEquals("an incomplete pull removes nothing", 3, incomplete.items.size)
    }

    @Test
    fun `a tombstoned task still on the server is not re-created locally`() {
        val errands = list("l-errands", "Errands", serverId = 7)
        val state = ListsState(
            lists = listOf(errands),
            items = listOf(
                item("i-tomb", "l-errands", "Deleted here", serverId = 5, dirty = emptySet(), deleted = true, created = 1, updated = 2),
            ),
        )
        val tasks = listOf(task(5, 7, "Deleted here"))
        val pulled = ListsSyncPlan.applyPull(state, listOf(project(7, "Errands")), tasks, true, me, now)
        val tombstone = pulled.items.single()
        assertTrue(tombstone.deleted)
        assertEquals(5L, tombstone.serverId)
    }

    @Test
    fun `a vanished list is deleted locally and its dirty and unsynced items move to the Inbox`() {
        val inbox = list("l-inbox", "Inbox", isInbox = true)
        val errands = list("l-errands", "Errands", serverId = 7)
        val state = ListsState(
            lists = listOf(inbox, errands),
            items = listOf(
                item("i-clean", "l-errands", "Also gone remotely", serverId = 50, dirty = emptySet(), created = 1, updated = 1),
                item("i-dirty", "l-errands", "Edited offline", serverId = 51, dirty = setOf(ItemField.TITLE), created = 2, updated = 2),
                item("i-unsynced", "l-errands", "Never sent", created = 3, updated = 3),
                item("i-tomb", "l-errands", "Deleted here", serverId = 52, dirty = emptySet(), deleted = true, created = 4, updated = 5),
            ),
        )
        // The server has no project 7 any more; the Inbox stays.
        val remote = listOf(project(8, "Inbox"))
        val pulled = ListsSyncPlan.applyPull(state, remote, emptyList(), true, me, now)
        assertTrue("the vanished list is gone locally", pulled.lists.first { it.id == "l-errands" }.deleted)
        assertTrue("its clean synced item was removed with it", pulled.items.none { it.id == "i-clean" })
        val dirty = pulled.items.first { it.id == "i-dirty" }
        assertEquals("l-inbox", dirty.listId)
        // The server deleted the project, so the task is gone with it: the
        // item is re-created in the Inbox, not pointed at a dead row.
        assertNull("no stale server id", dirty.serverId)
        assertFalse(dirty.createAttempted)
        assertEquals("", dirty.serverUpdated)
        assertEquals(ItemField.ALL, dirty.dirtyFields)
        assertEquals(now, dirty.updated)
        assertTrue("the local edit survives the move", ItemField.TITLE in dirty.dirtyFields)
        val unsynced = pulled.items.first { it.id == "i-unsynced" }
        assertEquals("l-inbox", unsynced.listId)
        assertTrue(ItemField.LIST in unsynced.dirtyFields)
        assertEquals("the tombstone is left for its push", "l-errands", pulled.items.first { it.id == "i-tomb" }.listId)
    }

    @Test
    fun `a vanished list keeps no server id so the project can come back`() {
        val inbox = list("l-inbox", "Inbox", isInbox = true)
        val errands = list("l-errands", "Errands", serverId = 7)
        val state = ListsState(lists = listOf(inbox, errands))
        // The server has no project 7 any more.
        val vanished = ListsSyncPlan.applyPull(state, listOf(project(8, "Inbox")), emptyList(), true, me, now)
        val gone = vanished.lists.first { it.id == "l-errands" }
        assertTrue(gone.deleted)
        assertNull("a vanished (not user-deleted) list keeps no server id", gone.serverId)
        // The project returns: nothing blocks it as a user delete, so the
        // list exists again, linked to the project.
        val back = ListsSyncPlan.applyPull(vanished, listOf(project(7, "Errands"), project(8, "Inbox")), emptyList(), true, me, now)
        assertTrue(back.lists.any { it.serverId == 7L && !it.deleted && it.title == "Errands" })
    }

    @Test
    fun `pseudo projects with a non-positive id are skipped`() {
        val favorites = list("l-fav", "Favorites") // local list, no server id
        val inbox = list("l-inbox", "Inbox", isInbox = true)
        val state = ListsState(lists = listOf(favorites, inbox))
        val remote = listOf(
            project(-1, "Favorites"),
            project(0, "Saved filter"),
            project(7, "Errands"),
        )
        val pulled = ListsSyncPlan.applyPull(state, remote, emptyList(), true, me, now)
        assertNull("the Favorites pseudo project links nothing", pulled.lists.first { it.id == "l-fav" }.serverId)
        assertTrue(pulled.lists.none { it.serverId == -1L || it.serverId == 0L })
        assertTrue(pulled.lists.any { it.serverId == 7L })
    }

    @Test
    fun `a vanished list survives an incomplete pull untouched`() {
        val inbox = list("l-inbox", "Inbox", isInbox = true)
        val errands = list("l-errands", "Errands", serverId = 7)
        val state = ListsState(
            lists = listOf(inbox, errands),
            items = listOf(
                item("i-dirty", "l-errands", "Edited offline", serverId = 51, dirty = setOf(ItemField.TITLE), created = 2, updated = 2),
            ),
        )
        val pulled = ListsSyncPlan.applyPull(state, emptyList(), emptyList(), false, me, now)
        assertFalse(pulled.lists.first { it.id == "l-errands" }.deleted)
        assertEquals("l-errands", pulled.items.single().listId)
    }

    @Test
    fun `done items older than 30 days are pruned when clean and synced`() {
        val errands = list("l-errands", "Errands", serverId = 7)
        val day = 24L * 60 * 60 * 1000
        val state = ListsState(
            lists = listOf(errands),
            items = listOf(
                item("i-old", "l-errands", "Old done", serverId = 5, done = true, doneAt = now - 31 * day, dirty = emptySet(), created = 1, updated = 1),
                item("i-old-dirty", "l-errands", "Old done, edited", serverId = 6, done = true, doneAt = now - 31 * day, dirty = setOf(ItemField.NOTE), created = 2, updated = 2),
                item("i-old-unsynced", "l-errands", "Old done, local", done = true, doneAt = now - 31 * day, created = 3, updated = 3),
                item("i-recent", "l-errands", "Freshly done", serverId = 7, done = true, doneAt = now - 29 * day, dirty = emptySet(), created = 4, updated = 4),
                item("i-open", "l-errands", "Still open", serverId = 8, dirty = emptySet(), created = now - 40 * day, updated = now - 40 * day),
            ),
        )
        val pulled = ListsSyncPlan.applyPull(state, listOf(project(7, "Errands")), emptyList(), false, me, now)
        assertTrue(pulled.items.none { it.id == "i-old" })
        assertTrue(pulled.items.any { it.id == "i-old-dirty" })
        assertTrue(pulled.items.any { it.id == "i-old-unsynced" })
        assertTrue(pulled.items.any { it.id == "i-recent" })
        assertTrue(pulled.items.any { it.id == "i-open" })
    }

    // ---- applyPull: read-only parent and labels ----

    @Test
    fun `pull sets the parent of new and merged lists from the server`() {
        val existing = list("l-child", "Child", serverId = 8)
        val state = ListsState(
            lists = listOf(existing, list("l-inbox", "Inbox", isInbox = true)),
        )
        val remote = listOf(
            project(7, "Parent"),
            project(8, "Child", parentProjectId = 7L),
            project(9, "New kid", parentProjectId = 7L),
        )
        val pulled = ListsSyncPlan.applyPull(state, remote, emptyList(), true, me, now)
        assertEquals(7L, pulled.lists.first { it.id == "l-child" }.parentServerId)
        assertEquals(7L, pulled.lists.first { it.title == "New kid" }.parentServerId)
        assertNull("a top-level project has no parent", pulled.lists.first { it.title == "Parent" }.parentServerId)
    }

    @Test
    fun `pull removes a parent even from a dirty list`() {
        val child = list("l-child", "Child renamed here", serverId = 8, parentServerId = 7L, dirty = true)
        val pulled = ListsSyncPlan.applyPull(
            ListsState(lists = listOf(child)),
            listOf(project(8, "Child")), // parent_project_id 0 now
            emptyList(), true, me, now,
        )
        val list = pulled.lists.single()
        assertNull("the server removed the parent, so it is gone locally", list.parentServerId)
        assertTrue("the local rename is still pending", list.dirty)
        assertEquals("Child renamed here", list.title)
    }

    @Test
    fun `pull moves a dirty list to a new parent too`() {
        val child = list("l-child", "Child", serverId = 8, parentServerId = 7L, dirty = true)
        val pulled = ListsSyncPlan.applyPull(
            ListsState(lists = listOf(child)),
            listOf(project(8, "Child", parentProjectId = 12L)),
            emptyList(), true, me, now,
        )
        assertEquals(12L, pulled.lists.single().parentServerId)
    }

    @Test
    fun `pull gives new tasks their labels and follows the server on known items`() {
        val errands = list("l-errands", "Errands", serverId = 7)
        val state = ListsState(
            lists = listOf(errands, list("l-inbox", "Inbox", isInbox = true)),
            items = listOf(
                item("i-clean", "l-errands", "Clean", serverId = 5, dirty = emptySet(), created = 1, updated = 1)
                    .copy(labels = listOf("stale", "old")),
                item(
                    "i-dirty", "l-errands", "Dirty", serverId = 6,
                    dirty = setOf(ItemField.TITLE), created = 2, updated = 2,
                ).copy(labels = listOf("stale")),
                item("i-none", "l-errands", "No labels", serverId = 9, dirty = emptySet(), created = 3, updated = 3),
            ),
        )
        val tasks = listOf(
            task(5, 7, "Clean", labels = listOf("a", "b")),
            task(6, 7, "Dirty", labels = listOf("c")),
            task(9, 7, "No labels"),
            task(11, 7, "Fresh arrival", labels = listOf("new", "two words")),
        )
        val pulled = ListsSyncPlan.applyPull(state, listOf(project(7, "Errands")), tasks, true, me, now)
        assertEquals(listOf("a", "b"), pulled.items.first { it.id == "i-clean" }.labels)
        assertEquals("labels follow the server even on an item with unpushed edits", listOf("c"), pulled.items.first { it.id == "i-dirty" }.labels)
        assertEquals("no remote labels means none", emptyList<String>(), pulled.items.first { it.id == "i-none" }.labels)
        assertEquals(listOf("new", "two words"), pulled.items.first { it.serverId == 11L }.labels)
    }

    @Test
    fun `labels and parents never dirty a record and never get pushed`() {
        val child = list("l-child", "Child", serverId = 8, parentServerId = 7L)
        // The Inbox already exists on the server, so its absence from the
        // remote set cannot look like a create the pull should push.
        val inbox = list("l-inbox", "Inbox", serverId = 1, isInbox = true)
        val state = ListsState(
            lists = listOf(child, inbox),
            items = listOf(
                item("i-1", "l-child", "Soap", serverId = 5, dirty = emptySet(), created = 1, updated = 1),
            ),
        )
        val pulled = ListsSyncPlan.applyPull(
            state,
            listOf(project(1, "Inbox"), project(8, "Child", parentProjectId = 9L)),
            listOf(task(5, 8, "Soap", labels = listOf("errand"))),
            true, me, now,
        )
        assertFalse(pulled.lists.single { it.id == "l-child" }.dirty)
        assertTrue(pulled.items.single().dirtyFields.isEmpty())
        assertTrue(pulled.items.single().labels.isNotEmpty())
        // The pull changed nothing the phone could push: no ops arise.
        assertTrue(ListsSyncPlan.pushOps(pulled).isEmpty())
    }

    // ---- adoptOrphanCreate ----

    @Test
    fun `an attempted create adopts the same-titled task created within ten minutes`() {
        val created = now
        val orphan = item("i-orphan", "l-sync", "Buy oat milk", created = created, updated = created, createAttempted = true)
        val match = task(55, 7, "buy OAT milk", createdMillis = created - 5 * 60 * 1000)
        assertEquals(match, ListsSyncPlan.adoptOrphanCreate(orphan, listOf(match)))
    }

    @Test
    fun `adoption matches the title the create actually sent, even after a rename`() {
        val orphan = item("i-orphan", "l-sync", "Buy TWO oat milk", created = now, updated = now, createAttempted = true)
            .copy(createAttemptedTitle = "Buy oat milk")
        val sent = task(55, 7, "buy OAT milk", createdMillis = now - 60_000)
        assertEquals(sent, ListsSyncPlan.adoptOrphanCreate(orphan, listOf(sent)))
        // Rows titled like neither the sent nor the current title do not match.
        assertNull(ListsSyncPlan.adoptOrphanCreate(orphan, listOf(task(56, 7, "Buy bread", createdMillis = now - 60_000))))
        // An old file without the field falls back to the current title.
        val legacy = orphan.copy(createAttemptedTitle = "")
        val legacyMatch = task(57, 7, "Buy TWO oat milk", createdMillis = now - 60_000)
        assertEquals(legacyMatch, ListsSyncPlan.adoptOrphanCreate(legacy, listOf(legacyMatch)))
    }

    @Test
    fun `adoption rejects older tasks, other titles, linked rows and unattempted creates`() {
        val orphan = item("i-orphan", "l-sync", "Buy oat milk", created = now, updated = now, createAttempted = true)
        val tooOld = task(55, 7, "Buy oat milk", createdMillis = now - 11 * 60 * 1000)
        assertNull(ListsSyncPlan.adoptOrphanCreate(orphan, listOf(tooOld)))
        val otherTitle = task(56, 7, "Buy bread", createdMillis = now)
        assertNull(ListsSyncPlan.adoptOrphanCreate(orphan, listOf(otherTitle)))
        val unknownCreated = task(57, 7, "Buy oat milk", createdMillis = null)
        assertNull("a task without a creation time cannot be identified", ListsSyncPlan.adoptOrphanCreate(orphan, listOf(unknownCreated)))
        assertNull("a linked item is not re-created at all", ListsSyncPlan.adoptOrphanCreate(orphan.copy(serverId = 55L), listOf(task(55, 7, "Buy oat milk", createdMillis = now))))
        assertNull("a first create has nothing to adopt", ListsSyncPlan.adoptOrphanCreate(orphan.copy(createAttempted = false), listOf(task(55, 7, "Buy oat milk", createdMillis = now))))
    }

    // ---- onSignIn ----

    @Test
    fun `a different account clears every server id, marks everything dirty and drops tombstones`() {
        val state = ListsState(
            serverKey = "old.example.com|probe-user",
            lists = listOf(
                list("l-1", "Errands", serverId = 7, parentServerId = 3, dirty = false),
                list("l-gone", "Old", serverId = 9, deleted = true),
            ),
            items = listOf(
                item("i-1", "l-1", "Soap", serverId = 5, dirty = emptySet(), created = 1, updated = 1)
                    .copy(labels = listOf("errand")),
                item("i-2", "l-1", "Deleted", serverId = 6, dirty = emptySet(), deleted = true, created = 2, updated = 2),
                item("i-3", "l-1", "Local", created = 3, updated = 3, createAttempted = true),
            ),
            lastSyncOk = 123L,
            failed = listOf("i-x"),
        )
        val signedIn = ListsSyncPlan.onSignIn(state, "todo.example.com|other-user")
        assertEquals("todo.example.com|other-user", signedIn.serverKey)
        val errands = signedIn.lists.first { it.id == "l-1" }
        assertNull(errands.serverId)
        assertNull("the old account's parent is gone too", errands.parentServerId)
        val gone = signedIn.lists.first { it.id == "l-gone" }
        assertNull(gone.serverId)
        assertTrue(gone.deleted)
        assertEquals(2, signedIn.items.size) // the tombstone dropped
        for (item in signedIn.items) {
            assertNull(item.serverId)
            assertEquals("the old account's labels are gone too", emptyList<String>(), item.labels)
            assertEquals(ItemField.ALL, item.dirtyFields)
            assertFalse(item.createAttempted)
            assertEquals("", item.serverUpdated)
        }
        assertNull(signedIn.lastSyncOk)
        assertTrue(signedIn.failed.isEmpty())
    }

    @Test
    fun `the same account again changes nothing`() {
        val state = ListsState(
            serverKey = "todo.example.com|probe-user",
            lists = listOf(list("l-1", "Errands", serverId = 7)),
            items = listOf(item("i-1", "l-1", "Soap", serverId = 5, dirty = setOf(ItemField.TITLE), created = 1, updated = 1)),
        )
        assertEquals(state, ListsSyncPlan.onSignIn(state, "todo.example.com|probe-user"))
    }

    // ---- builders ----

    private fun list(
        id: String,
        title: String,
        serverId: Long? = null,
        parentServerId: Long? = null,
        position: Int = 0,
        isInbox: Boolean = false,
        deleted: Boolean = false,
        dirty: Boolean = false,
    ) = TodoList(
        id = id,
        serverId = serverId,
        parentServerId = parentServerId,
        title = title,
        position = position,
        isInbox = isInbox,
        deleted = deleted,
        dirty = dirty,
    )

    private fun item(
        id: String,
        listId: String,
        title: String,
        serverId: Long? = null,
        note: String = "",
        done: Boolean = false,
        doneAt: Long? = null,
        picked: Boolean = false,
        dueDay: Long? = null,
        created: Long = 0L,
        updated: Long = 0L,
        dirty: Set<ItemField> = ItemField.ALL,
        deleted: Boolean = false,
        createAttempted: Boolean = false,
    ) = TodoItem(
        id = id,
        listId = listId,
        serverId = serverId,
        title = title,
        note = note,
        done = done,
        doneAt = doneAt,
        picked = picked,
        dueDay = dueDay,
        created = created,
        updated = updated,
        dirtyFields = dirty,
        deleted = deleted,
        createAttempted = createAttempted,
    )

    private fun project(
        id: Long,
        title: String,
        position: Int = id.toInt(),
        parentProjectId: Long? = null,
    ) = VikunjaProject(
        id = id, title = title, hexColor = "", ownerName = "probe-user", position = position,
        isArchived = false, parentProjectId = parentProjectId,
    )

    private fun task(
        id: Long,
        projectId: Long,
        title: String,
        description: String = "",
        labels: List<String> = emptyList(),
        done: Boolean = false,
        doneAtMillis: Long? = null,
        dueDay: Long? = null,
        createdMillis: Long? = 100L,
        updatedRaw: String = "u$id",
        percentDone: Double = 0.0,
    ) = VikunjaTask(
        id = id,
        projectId = projectId,
        title = title,
        description = description,
        labels = labels,
        done = done,
        doneAtMillis = doneAtMillis,
        dueDay = dueDay,
        priority = 0,
        createdMillis = createdMillis,
        updatedMillis = 100L,
        updatedRaw = updatedRaw,
        percentDone = percentDone,
    )
}
