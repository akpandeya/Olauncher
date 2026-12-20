package app.olauncher.lists

import app.olauncher.data.store.VResult
import app.olauncher.data.store.VikunjaApi
import app.olauncher.data.store.VikunjaJson
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sync runner against canned [VResult]s and an in-memory store: no
 * network, no Android. Every host and username is synthetic.
 */
class ListsSyncRunnerTest {

    private val zone: ZoneId = ZoneId.of("Europe/Berlin")
    private val now = 1_000_000_000_000L

    // ---- fakes ----

    /** Canned server: scripted results per endpoint, happy defaults otherwise. */
    private inner class FakeApi : ListsSyncApi {
        val calls = ArrayList<String>()
        val bodies = ArrayList<String>()
        val filters = ArrayList<String>()
        val createdPercents = ArrayList<Double>()

        /** Runs before a result is returned, so tests can mutate the store mid-flight. */
        var onCall: ((String) -> Unit)? = null

        var userResult: VResult? = null
        var projectsResult: VResult? = null
        val projectsResults = ArrayDeque<VResult>()
        var tasksResult: VResult? = null
        val createProjectResults = ArrayDeque<VResult>()
        val createTaskResults = ArrayDeque<VResult>()
        val getTaskResults = ArrayDeque<VResult>()
        val updateTaskResults = ArrayDeque<VResult>()
        val deleteTaskResults = ArrayDeque<VResult>()
        var createTaskStanding: VResult? = null
        var updateTaskStanding: VResult? = null

        private var nextProjectId = 10L
        private var nextTaskId = 100L

        override suspend fun user(token: String): VResult {
            calls += "user"
            onCall?.invoke("user")
            return userResult ?: VResult.Ok(200, """{"id":3,"username":"probe-user","name":""}""")
        }

        override suspend fun projects(token: String): VResult {
            calls += "projects"
            onCall?.invoke("projects")
            return projectsResults.removeFirstOrNull() ?: projectsResult ?: VResult.Ok(200, "[]", 1)
        }

        override suspend fun createProject(token: String, title: String): VResult {
            calls += "createProject:$title"
            onCall?.invoke("createProject")
            createProjectResults.removeFirstOrNull()?.let { return it }
            return VResult.Ok(201, projectJson(nextProjectId, title), 1).also { nextProjectId++ }
        }

        override suspend fun tasks(token: String, filter: String): VResult {
            calls += "tasks"
            filters += filter
            onCall?.invoke("tasks")
            return tasksResult ?: VResult.Ok(200, "[]", 1)
        }

        override suspend fun getTask(token: String, id: Long): VResult {
            calls += "getTask:$id"
            onCall?.invoke("getTask")
            return getTaskResults.removeFirstOrNull()
                ?: VResult.Ok(200, taskJson(id, projectId = 7, title = "Remote title", description = "Remote note"))
        }

        override suspend fun createTask(
            token: String,
            projectId: Long,
            title: String,
            description: String,
            dueDay: Long?,
            percentDone: Double,
        ): VResult {
            calls += "createTask"
            createdPercents += percentDone
            onCall?.invoke("createTask")
            createTaskResults.removeFirstOrNull()?.let { return it }
            createTaskStanding?.let { return it }
            return VResult.Ok(201, taskJson(nextTaskId, projectId, title, description), 1).also { nextTaskId++ }
        }

        override suspend fun updateTask(token: String, id: Long, bodyJson: String): VResult {
            calls += "updateTask:$id"
            bodies += bodyJson
            onCall?.invoke("updateTask")
            updateTaskResults.removeFirstOrNull()?.let { return it }
            updateTaskStanding?.let { return it }
            return VResult.Ok(200, taskJson(id, projectId = 7, title = "Remote title", description = "Remote note"))
        }

        override suspend fun deleteTask(token: String, id: Long): VResult {
            calls += "deleteTask:$id"
            onCall?.invoke("deleteTask")
            return deleteTaskResults.removeFirstOrNull() ?: VResult.Ok(200, """{"id":$id}""")
        }
    }

    private class FakeStore(initial: ListsState) : ListsSyncStore {
        var state = initial
        override fun read(): ListsState = state
        override fun update(transform: (ListsState) -> ListsState): ListsState {
            state = transform(state)
            return state
        }
    }

    private fun runner(api: FakeApi, store: FakeStore): ListsSyncRunner =
        ListsSyncRunner(api = api, store = store, clock = { now }, zone = zone)

    private fun errandsList(serverId: Long? = 7) = TodoList(id = "l-1", serverId = serverId, title = "Errands")

    // ---- scenarios ----

    @Test
    fun `push then pull creates the local lists and items and records their server ids`() = runBlocking {
        val seeded = Lists.seedIfEmpty(ListsState())
        val inbox = seeded.lists.first { it.isInbox }
        val state = Lists.addItem(seeded, inbox.id, "Buy oat milk", now)
        val store = FakeStore(state)
        val api = FakeApi()
        val runner = runner(api, store)
        // Run 1: the server starts EMPTY, so the pre-pull link step has
        // nothing to link and the push creates the lists; the pull then
        // echoes them (the item's list only got its server id mid-run, so
        // the item itself goes out on run 2).
        api.projectsResults.add(VResult.Ok(200, "[]", 1))
        api.projectsResults.add(VResult.Ok(200, "[${projectJson(10, "Inbox")}, ${projectJson(11, "Shopping")}]", 1))
        api.tasksResult = VResult.Ok(200, "[]", 1)
        assertEquals(ListsSyncRunner.Outcome.SYNCED, runner.sync("tk_test_api_token_0001", {}, {}))
        assertEquals(listOf(10L, 11L), store.state.lists.mapNotNull { it.serverId }.sorted())
        assertTrue(store.state.lists.none { it.dirty })
        assertEquals("the plain run reads tasks with the plain filter", listOf(VikunjaApi.TASK_FILTER), api.filters)
        // Run 2: the item is created and the pull echoes it back.
        api.projectsResult = VResult.Ok(200, "[${projectJson(10, "Inbox")}, ${projectJson(11, "Shopping")}]", 1)
        api.tasksResult = VResult.Ok(200, "[${taskJson(100, 10, "Buy oat milk")}]", 1)
        var syncedAt: Long? = null
        assertEquals(ListsSyncRunner.Outcome.SYNCED, runner.sync("tk_test_api_token_0001", {}, { syncedAt = it }))
        assertEquals(now, syncedAt)
        assertEquals("both plain reads use the plain filter", listOf(VikunjaApi.TASK_FILTER, VikunjaApi.TASK_FILTER), api.filters)
        val item = store.state.items.single()
        assertEquals(100L, item.serverId)
        assertTrue("the created item is clean", item.dirtyFields.isEmpty())
        assertTrue(item.createAttempted)
        assertTrue(store.state.failed.isEmpty())
        // Push first, pull second.
        assertTrue(api.calls.indexOfFirst { it.startsWith("createProject") } < api.calls.indexOf("user"))
    }

    @Test
    fun `a never-synced picked item is created with half progress`() = runBlocking {
        val seeded = Lists.seedIfEmpty(ListsState())
        val inbox = seeded.lists.first { it.isInbox }
        val added = Lists.addItem(seeded, inbox.id, "Potato", now)
        val state = Lists.pickItem(added, added.items.single().id, now)
        val store = FakeStore(state)
        val api = FakeApi()
        api.projectsResult = VResult.Ok(200, "[${projectJson(10, "Inbox")}, ${projectJson(11, "Shopping")}]", 1)
        api.tasksResult =
            VResult.Ok(200, "[${taskJson(100, 10, "Potato", percentDone = VikunjaJson.PICKED_PERCENT)}]", 1)
        assertEquals(ListsSyncRunner.Outcome.SYNCED, runner(api, store).sync("tk_test_api_token_0001", {}, {}))
        assertEquals(listOf(VikunjaJson.PICKED_PERCENT), api.createdPercents)
        assertTrue("the echoed pull keeps it picked", store.state.items.single().picked)
    }

    @Test
    fun `local edits win over remote edits on the fields that changed`() = runBlocking {
        val state = ListsState(
            lists = listOf(errandsList()),
            items = listOf(
                TodoItem(
                    id = "i-1", listId = "l-1", serverId = 5,
                    title = "Local title", created = 1, updated = 2,
                    dirtyFields = setOf(ItemField.TITLE),
                ),
            ),
        )
        val store = FakeStore(state)
        val api = FakeApi()
        api.projectsResult = VResult.Ok(200, "[${projectJson(7, "Errands")}]", 1)
        // The pull reflects the update the push just landed.
        api.tasksResult = VResult.Ok(200, "[${taskJson(5, 7, "Local title", "Remote note")}]", 1)
        val outcome = runner(api, store).sync("tk_test_api_token_0001", {}, {})
        assertEquals(ListsSyncRunner.Outcome.SYNCED, outcome)
        val sent = JSONObject(api.bodies.single())
        assertEquals("Local title", sent.getString("title"))
        assertEquals("the unchanged note rides along from the server body", "Remote note", sent.getString("description"))
        val item = store.state.items.single()
        assertTrue(item.dirtyFields.isEmpty())
        assertEquals("Local title", item.title)
        assertEquals("the pull took the remote note", "Remote note", item.note)
    }

    @Test
    fun `a create timeout adopts the already-created task instead of creating again`() = runBlocking {
        val item = TodoItem(
            id = "i-1", listId = "l-1", title = "Buy oat milk",
            created = now - 60_000, updated = now - 60_000,
            createAttempted = true,
        )
        val state = ListsState(lists = listOf(errandsList()), items = listOf(item))
        val store = FakeStore(state)
        val api = FakeApi()
        // The task read finds the row the lost create response left behind.
        api.tasksResult = VResult.Ok(200, "[${taskJson(55, 7, "Buy oat milk", createdMillis = now - 120_000)}]", 1)
        api.projectsResult = VResult.Ok(200, "[${projectJson(7, "Errands")}]", 1)
        val outcome = runner(api, store).sync("tk_test_api_token_0001", {}, {})
        assertEquals(ListsSyncRunner.Outcome.SYNCED, outcome)
        assertFalse("no second create was sent", api.calls.any { it == "createTask" })
        val linked = store.state.items.single()
        assertEquals(55L, linked.serverId)
        assertTrue("the local content stays dirty for the next run's update", linked.dirtyFields.isNotEmpty())
    }

    @Test
    fun `a tombstone is pushed and removed once the server confirms the delete`() = runBlocking {
        val state = ListsState(
            lists = listOf(errandsList()),
            items = listOf(
                TodoItem(
                    id = "i-1", listId = "l-1", serverId = 5, title = "Old",
                    created = 1, updated = 2, dirtyFields = emptySet(), deleted = true,
                ),
            ),
        )
        val store = FakeStore(state)
        val api = FakeApi()
        api.projectsResult = VResult.Ok(200, "[${projectJson(7, "Errands")}]", 1)
        val outcome = runner(api, store).sync("tk_test_api_token_0001", {}, {})
        assertEquals(ListsSyncRunner.Outcome.SYNCED, outcome)
        assertTrue("the tombstone is gone", store.state.items.isEmpty())
    }

    @Test
    fun `a 4xx on the delete keeps the tombstone and records it`() = runBlocking {
        val state = ListsState(
            lists = listOf(errandsList()),
            items = listOf(
                TodoItem(
                    id = "i-1", listId = "l-1", serverId = 5, title = "Old",
                    created = 1, updated = 2, dirtyFields = emptySet(), deleted = true,
                ),
            ),
        )
        val store = FakeStore(state)
        val api = FakeApi()
        api.deleteTaskResults.add(VResult.Http(400))
        api.projectsResult = VResult.Ok(200, "[${projectJson(7, "Errands")}]", 1)
        api.tasksResult = VResult.Ok(200, "[${taskJson(5, 7, "Old")}]", 1)
        val outcome = runner(api, store).sync("tk_test_api_token_0001", {}, {})
        assertEquals(ListsSyncRunner.Outcome.SYNCED, outcome)
        assertEquals(listOf("i-1"), store.state.failed)
        assertTrue("the tombstone waits for the next run", store.state.items.any { it.id == "i-1" && it.deleted })
    }

    @Test
    fun `unauthorized during the push stops the run and keeps the local state`() = runBlocking {
        val store = FakeStore(
            ListsState(
                lists = listOf(errandsList()),
                items = listOf(
                    TodoItem(id = "i-1", listId = "l-1", serverId = 5, title = "Soap", created = 1, updated = 2, dirtyFields = setOf(ItemField.TITLE)),
                ),
            ),
        )
        val api = FakeApi()
        api.updateTaskStanding = VResult.Unauthorized
        var lapsed = false
        var syncedAt: Long? = null
        val outcome = runner(api, store).sync("tk_test_api_token_0001", { lapsed = true }, { syncedAt = it })
        assertEquals(ListsSyncRunner.Outcome.LAPSED, outcome)
        assertTrue(lapsed)
        assertNull(syncedAt)
        assertEquals("the pull never ran", listOf("getTask:5", "updateTask:5"), api.calls)
        assertTrue("a lapsed run changes nothing locally", store.state.items.single().dirtyFields.isNotEmpty())
    }

    @Test
    fun `unauthorized during the pull stops the run after a clean push`() = runBlocking {
        val store = FakeStore(
            ListsState(
                lists = listOf(errandsList()),
                items = listOf(
                    TodoItem(id = "i-1", listId = "l-1", serverId = 5, title = "Soap", created = 1, updated = 1, dirtyFields = emptySet()),
                ),
            ),
        )
        val api = FakeApi()
        api.userResult = VResult.Unauthorized
        var lapsed = false
        val outcome = runner(api, store).sync("tk_test_api_token_0001", { lapsed = true }, {})
        assertEquals(ListsSyncRunner.Outcome.LAPSED, outcome)
        assertTrue(lapsed)
        assertEquals("nothing was pushed, so the user call is the only one", listOf("user"), api.calls)
    }

    @Test
    fun `a 4xx on one op is recorded and the rest of the run continues`() = runBlocking {
        val state = ListsState(
            lists = listOf(errandsList()),
            items = listOf(
                TodoItem(id = "i-1", listId = "l-1", serverId = 5, title = "One", created = 1, updated = 1, dirtyFields = setOf(ItemField.TITLE)),
                TodoItem(id = "i-2", listId = "l-1", serverId = 6, title = "Two", created = 2, updated = 2, dirtyFields = setOf(ItemField.TITLE)),
            ),
        )
        val store = FakeStore(state)
        val api = FakeApi()
        api.updateTaskResults.add(VResult.Http(400))
        api.projectsResult = VResult.Ok(200, "[${projectJson(7, "Errands")}]", 1)
        api.tasksResult = VResult.Ok(200, "[${taskJson(5, 7, "One")}, ${taskJson(6, 7, "Two")}]", 1)
        val outcome = runner(api, store).sync("tk_test_api_token_0001", {}, {})
        assertEquals(ListsSyncRunner.Outcome.SYNCED, outcome)
        assertEquals(listOf("i-1"), store.state.failed)
        assertTrue("the second item's update went through", store.state.items.first { it.id == "i-2" }.dirtyFields.isEmpty())
        assertTrue(store.state.items.first { it.id == "i-1" }.dirtyFields.isNotEmpty())
    }

    @Test
    fun `a network failure or a 5xx retries the run`() = runBlocking {
        for (failure in listOf<VResult>(VResult.Network("IOException"), VResult.Http(503))) {
            val store = FakeStore(
                ListsState(
                    lists = listOf(errandsList()),
                    items = listOf(
                        TodoItem(id = "i-1", listId = "l-1", serverId = 5, title = "Soap", created = 1, updated = 2, dirtyFields = setOf(ItemField.TITLE)),
                    ),
                ),
            )
            val api = FakeApi()
            api.getTaskResults.add(failure)
            assertEquals(ListsSyncRunner.Outcome.RETRY, runner(api, store).sync("tk_test_api_token_0001", {}, {}))
        }
    }

    @Test
    fun `a remote 404 on update recreates a dirty-titled item and drops the rest`() = runBlocking {
        val state = ListsState(
            lists = listOf(errandsList()),
            items = listOf(
                TodoItem(id = "i-title", listId = "l-1", serverId = 5, title = "Renamed here", created = 1, updated = 1, dirtyFields = setOf(ItemField.TITLE)),
                TodoItem(id = "i-done", listId = "l-1", serverId = 6, title = "Ticked here", created = 2, updated = 2, dirtyFields = setOf(ItemField.DONE)),
            ),
        )
        val store = FakeStore(state)
        val api = FakeApi()
        api.getTaskResults.add(VResult.NotFound)
        api.getTaskResults.add(VResult.NotFound)
        api.projectsResult = VResult.Ok(200, "[${projectJson(7, "Errands")}]", 1)
        val outcome = runner(api, store).sync("tk_test_api_token_0001", {}, {})
        assertEquals(ListsSyncRunner.Outcome.SYNCED, outcome)
        val kept = store.state.items.single()
        assertEquals("i-title", kept.id)
        assertNull(kept.serverId)
        assertFalse(kept.createAttempted)
        assertEquals(ItemField.ALL, kept.dirtyFields)
    }

    @Test
    fun `an edit landing mid-create keeps the item dirty and still records the server id`() = runBlocking {
        val state = ListsState(
            lists = listOf(errandsList()),
            items = listOf(TodoItem(id = "i-1", listId = "l-1", title = "Buy oat milk", created = 1, updated = 1)),
        )
        val store = FakeStore(state)
        val api = FakeApi()
        api.onCall = { call ->
            if (call == "createTask") {
                store.update { s ->
                    s.copy(items = s.items.map { it.copy(title = "Buy TWO oat milk", updated = now) })
                }
            }
        }
        api.projectsResult = VResult.Ok(200, "[${projectJson(7, "Errands")}]", 1)
        api.tasksResult = VResult.Ok(200, "[${taskJson(100, 7, "Buy TWO oat milk")}]", 1)
        val outcome = runner(api, store).sync("tk_test_api_token_0001", {}, {})
        assertEquals(ListsSyncRunner.Outcome.SYNCED, outcome)
        val item = store.state.items.single()
        assertEquals("Buy TWO oat milk", item.title)
        assertEquals(100L, item.serverId)
        assertTrue("the newer edit is still waiting for its push", item.dirtyFields.isNotEmpty())
    }

    @Test
    fun `createAttempted is stamped before the create call leaves`() = runBlocking {
        val state = ListsState(
            lists = listOf(errandsList()),
            items = listOf(TodoItem(id = "i-1", listId = "l-1", title = "Buy oat milk", created = 1, updated = 1)),
        )
        val store = FakeStore(state)
        val api = FakeApi()
        var attemptedWhenCalled = false
        api.onCall = { call ->
            if (call == "createTask") {
                attemptedWhenCalled = store.read().items.single().createAttempted
            }
        }
        api.projectsResult = VResult.Ok(200, "[${projectJson(7, "Errands")}]", 1)
        api.tasksResult = VResult.Ok(200, "[${taskJson(100, 7, "Buy oat milk")}]", 1)
        runner(api, store).sync("tk_test_api_token_0001", {}, {})
        assertTrue(attemptedWhenCalled)
    }

    @Test
    fun `an incomplete pull removes nothing locally`() = runBlocking {
        val store = FakeStore(
            ListsState(
                lists = listOf(errandsList()),
                items = listOf(
                    TodoItem(id = "i-1", listId = "l-1", serverId = 5, title = "Deleted on the web", created = 1, updated = 1, dirtyFields = emptySet()),
                ),
            ),
        )
        val api = FakeApi()
        // The server claims 25 pages; the read is capped well below that.
        api.projectsResult = VResult.Ok(200, "[]", 25)
        api.tasksResult = VResult.Ok(200, "[]", 25)
        val outcome = runner(api, store).sync("tk_test_api_token_0001", {}, {})
        assertEquals(ListsSyncRunner.Outcome.SYNCED, outcome)
        assertTrue("a truncated pull keeps the local item", store.state.items.isNotEmpty())
    }

    @Test
    fun `a pull applies a vanished list and records the last sync`() = runBlocking {
        val state = ListsState(
            lists = listOf(
                TodoList(id = "l-inbox", title = "Inbox", isInbox = true),
                TodoList(id = "l-errands", serverId = 7, title = "Errands"),
            ),
            items = listOf(
                TodoItem(id = "i-1", listId = "l-errands", serverId = 5, title = "Edited offline", created = 1, updated = 1, dirtyFields = setOf(ItemField.TITLE)),
            ),
        )
        val store = FakeStore(state)
        val api = FakeApi()
        // The update cannot land (the task is gone), so the item keeps its
        // local edit; the vanished list then takes it in. The push also
        // created the local Inbox as project 10, which the pull echoes.
        api.getTaskResults.add(VResult.NotFound)
        api.projectsResult = VResult.Ok(200, "[${projectJson(10, "Inbox")}]", 1)
        api.tasksResult = VResult.Ok(200, "[]", 1)
        var syncedAt: Long? = null
        val outcome = runner(api, store).sync("tk_test_api_token_0001", {}, { syncedAt = it })
        assertEquals(ListsSyncRunner.Outcome.SYNCED, outcome)
        assertEquals(now, syncedAt)
        assertEquals(now, store.state.lastSyncOk)
        assertTrue(store.state.lists.first { it.id == "l-errands" }.deleted)
        val item = store.state.items.single()
        assertEquals("l-inbox", item.listId)
        assertTrue("the local edit survives the move", ItemField.TITLE in item.dirtyFields)
    }

    @Test
    fun `failed ids are capped at the state's limit`() = runBlocking {
        val items = (0 until 25).map {
            TodoItem(id = "i$it", listId = "l-1", serverId = 100L + it, title = "Item $it", created = 1, updated = 1, dirtyFields = setOf(ItemField.TITLE))
        }
        val store = FakeStore(ListsState(lists = listOf(errandsList()), items = items))
        val api = FakeApi()
        api.updateTaskStanding = VResult.Http(400)
        val outcome = runner(api, store).sync("tk_test_api_token_0001", {}, {})
        assertEquals(ListsSyncRunner.Outcome.SYNCED, outcome)
        assertEquals(Lists.MAX_FAILED, store.state.failed.size)
    }

    // ---- the integration fixes ----

    @Test
    fun `the first sync after a connect links the seeded lists by title instead of creating them again`() = runBlocking {
        val seeded = Lists.seedIfEmpty(ListsState())
        val store = FakeStore(seeded)
        val api = FakeApi()
        // The server already holds projects with the same titles.
        api.projectsResult = VResult.Ok(200, "[${projectJson(10, "Inbox")}, ${projectJson(11, "Shopping")}]", 1)
        api.tasksResult = VResult.Ok(200, "[]", 1)
        val outcome = runner(api, store).sync("tk_test_api_token_0001", {}, {})
        assertEquals(ListsSyncRunner.Outcome.SYNCED, outcome)
        assertTrue("no project was created", api.calls.none { it.startsWith("createProject") })
        assertEquals(setOf(10L, 11L), store.state.lists.mapNotNull { it.serverId }.toSet())
        assertEquals("no list was duplicated", 2, store.state.lists.size)
        assertTrue(store.state.lists.none { it.deleted })
    }

    @Test
    fun `a create is skipped when the item got its server id before the create step`() = runBlocking {
        val state = ListsState(
            lists = listOf(errandsList()),
            items = listOf(
                TodoItem(id = "i-first", listId = "l-1", serverId = 5, title = "One", created = 1, updated = 1, dirtyFields = setOf(ItemField.TITLE)),
                TodoItem(id = "i-second", listId = "l-1", title = "Two", created = 2, updated = 2),
            ),
        )
        val store = FakeStore(state)
        val api = FakeApi()
        // While the first item's update is in flight, a concurrent run links
        // the second item to task 55.
        api.onCall = { call ->
            if (call == "updateTask") {
                store.update { s ->
                    s.copy(items = s.items.map { if (it.id == "i-second") it.copy(serverId = 55L) else it })
                }
            }
        }
        api.projectsResult = VResult.Ok(200, "[${projectJson(7, "Errands")}]", 1)
        api.tasksResult = VResult.Ok(200, "[]", 1)
        val outcome = runner(api, store).sync("tk_test_api_token_0001", {}, {})
        assertEquals(ListsSyncRunner.Outcome.SYNCED, outcome)
        assertFalse("the create was never sent", api.calls.any { it == "createTask" })
        assertEquals("the identity the item already owns stays", 55L, store.state.items.first { it.id == "i-second" }.serverId)
    }

    @Test
    fun `a create whose item was linked mid-flight keeps that id and deletes the duplicate`() = runBlocking {
        val state = ListsState(
            lists = listOf(errandsList()),
            items = listOf(TodoItem(id = "i-1", listId = "l-1", title = "Buy oat milk", created = 1, updated = 1)),
        )
        val store = FakeStore(state)
        val api = FakeApi()
        // The create lands as task 100, but a concurrent run linked the item
        // to task 55 while the call was in flight.
        api.onCall = { call ->
            if (call == "createTask") {
                store.update { s ->
                    s.copy(items = s.items.map { if (it.id == "i-1") it.copy(serverId = 55L) else it })
                }
            }
        }
        api.projectsResult = VResult.Ok(200, "[${projectJson(7, "Errands")}]", 1)
        api.tasksResult = VResult.Ok(200, "[]", 1)
        val outcome = runner(api, store).sync("tk_test_api_token_0001", {}, {})
        assertEquals(ListsSyncRunner.Outcome.SYNCED, outcome)
        assertEquals(55L, store.state.items.single().serverId)
        assertTrue("the duplicate the create left behind was deleted", api.calls.contains("deleteTask:100"))
    }

    @Test
    fun `a tombstone of an unconfirmed create is deleted on the server and dropped`() = runBlocking {
        val state = ListsState(
            lists = listOf(errandsList()),
            items = listOf(
                TodoItem(
                    id = "i-1", listId = "l-1", title = "Buy oat milk",
                    created = now - 60_000, updated = now - 60_000,
                    deleted = true, createAttempted = true, createAttemptedAt = now - 120_000,
                ),
            ),
        )
        val store = FakeStore(state)
        val api = FakeApi()
        // The lost create is still on the server; once it is deleted there,
        // the pull's own read no longer sees it.
        api.tasksResult = VResult.Ok(200, "[${taskJson(55, 7, "Buy oat milk", createdMillis = now - 120_000)}]", 1)
        api.onCall = { call ->
            if (call == "deleteTask") api.tasksResult = VResult.Ok(200, "[]", 1)
        }
        api.projectsResult = VResult.Ok(200, "[${projectJson(7, "Errands")}]", 1)
        val outcome = runner(api, store).sync("tk_test_api_token_0001", {}, {})
        assertEquals(ListsSyncRunner.Outcome.SYNCED, outcome)
        assertTrue("the server row was deleted", api.calls.contains("deleteTask:55"))
        assertTrue("the tombstone is gone and nothing was pulled back", store.state.items.isEmpty())
    }

    @Test
    fun `a same-titled task added long after the attempt is never deleted`() = runBlocking {
        val sentAt = now - 3L * 24 * 60 * 60 * 1000
        val state = ListsState(
            lists = listOf(errandsList()),
            items = listOf(
                TodoItem(
                    id = "i-1", listId = "l-1", title = "Buy oat milk",
                    created = sentAt, updated = sentAt,
                    deleted = true, createAttempted = true, createAttemptedAt = sentAt,
                ),
            ),
        )
        val store = FakeStore(state)
        val api = FakeApi()
        api.tasksResult = VResult.Ok(200, "[${taskJson(55, 7, "Buy oat milk", createdMillis = now - 1000)}]", 1)
        api.projectsResult = VResult.Ok(200, "[${projectJson(7, "Errands")}]", 1)
        runner(api, store).sync("tk_test_api_token_0001", {}, {})
        assertFalse("someone else's task stays", api.calls.any { it.startsWith("deleteTask") })
    }

    @Test
    fun `an undo while the delete is in flight creates the item again`() = runBlocking {
        val state = ListsState(
            lists = listOf(errandsList()),
            items = listOf(
                TodoItem(
                    id = "i-1", listId = "l-1", serverId = 55, title = "Buy oat milk",
                    created = now - 60_000, updated = now - 60_000,
                    deleted = true, dirtyFields = emptySet(),
                ),
            ),
        )
        val store = FakeStore(state)
        val api = FakeApi()
        api.tasksResult = VResult.Ok(200, "[]", 1)
        api.projectsResult = VResult.Ok(200, "[${projectJson(7, "Errands")}]", 1)
        api.onCall = { call ->
            if (call == "deleteTask") {
                store.update { s -> s.copy(items = s.items.map { it.copy(deleted = false) }) }
            }
        }
        runner(api, store).sync("tk_test_api_token_0001", {}, {})
        val restored = store.state.items.single()
        assertFalse(restored.deleted)
        assertEquals(null, restored.serverId)
        assertEquals(ItemField.ALL, restored.dirtyFields)
    }

    @Test
    fun `a tombstone of an unconfirmed create that never landed is just dropped`() = runBlocking {
        val state = ListsState(
            lists = listOf(errandsList()),
            items = listOf(
                TodoItem(
                    id = "i-1", listId = "l-1", title = "Buy oat milk",
                    created = now - 60_000, updated = now - 60_000,
                    deleted = true, createAttempted = true,
                ),
            ),
        )
        val store = FakeStore(state)
        val api = FakeApi()
        api.tasksResult = VResult.Ok(200, "[]", 1)
        api.projectsResult = VResult.Ok(200, "[${projectJson(7, "Errands")}]", 1)
        val outcome = runner(api, store).sync("tk_test_api_token_0001", {}, {})
        assertEquals(ListsSyncRunner.Outcome.SYNCED, outcome)
        assertFalse("nothing was deleted on a server that never had the row", api.calls.any { it.startsWith("deleteTask") })
        assertTrue(store.state.items.isEmpty())
    }

    @Test
    fun `an attempted create is adopted by the title that was actually sent`() = runBlocking {
        val item = TodoItem(
            id = "i-1", listId = "l-1", title = "Buy TWO oat milk",
            created = now - 60_000, updated = now - 60_000,
            createAttempted = true, createAttemptedTitle = "Buy oat milk",
        )
        val store = FakeStore(ListsState(lists = listOf(errandsList()), items = listOf(item)))
        val api = FakeApi()
        // The server row still carries the title the create sent, not the
        // newer local rename.
        api.tasksResult = VResult.Ok(200, "[${taskJson(55, 7, "Buy oat milk", createdMillis = now - 120_000)}]", 1)
        api.projectsResult = VResult.Ok(200, "[${projectJson(7, "Errands")}]", 1)
        val outcome = runner(api, store).sync("tk_test_api_token_0001", {}, {})
        assertEquals(ListsSyncRunner.Outcome.SYNCED, outcome)
        assertFalse("no second create was sent", api.calls.any { it == "createTask" })
        assertEquals(55L, store.state.items.single().serverId)
    }

    @Test
    fun `a list move waits for its target list to exist on the server`() = runBlocking {
        val state = ListsState(
            lists = listOf(errandsList(), TodoList(id = "l-new", title = "New list")),
            items = listOf(
                TodoItem(
                    id = "i-1", listId = "l-new", serverId = 5, title = "Moved",
                    created = 1, updated = 1, dirtyFields = setOf(ItemField.LIST),
                ),
            ),
        )
        val store = FakeStore(state)
        val api = FakeApi()
        // The list's create fails, so the move has nowhere to go yet.
        api.createProjectResults.add(VResult.Http(400))
        api.projectsResult = VResult.Ok(200, "[${projectJson(7, "Errands")}]", 1)
        api.tasksResult = VResult.Ok(200, "[]", 1)
        val outcome = runner(api, store).sync("tk_test_api_token_0001", {}, {})
        assertEquals(ListsSyncRunner.Outcome.SYNCED, outcome)
        assertFalse("the move was not pushed", api.calls.any { it.startsWith("updateTask") })
        val item = store.state.items.single()
        assertTrue("the item stays dirty for a later run", ItemField.LIST in item.dirtyFields)
        assertFalse("a skipped move is not a failed push", store.state.failed.contains("i-1"))
    }

    @Test
    fun `a 4xx on the projects read is a retry, never a successful sync`() = runBlocking {
        val store = FakeStore(
            ListsState(
                lists = listOf(errandsList()),
                items = listOf(
                    TodoItem(id = "i-1", listId = "l-1", serverId = 5, title = "Soap", created = 1, updated = 1, dirtyFields = emptySet()),
                ),
            ),
        )
        val api = FakeApi()
        api.projectsResult = VResult.Http(400)
        var syncedAt: Long? = null
        val outcome = runner(api, store).sync("tk_test_api_token_0001", {}, { syncedAt = it })
        assertEquals(ListsSyncRunner.Outcome.RETRY, outcome)
        assertNull("a failed read is not a successful sync", syncedAt)
        assertNull(store.state.lastSyncOk)
    }

    @Test
    fun `a 2xx without a body on a read retries instead of crashing`() = runBlocking {
        val store = FakeStore(
            ListsState(
                lists = listOf(errandsList()),
                items = listOf(
                    TodoItem(id = "i-1", listId = "l-1", serverId = 5, title = "Soap", created = 1, updated = 1, dirtyFields = emptySet()),
                ),
            ),
        )
        val api = FakeApi()
        api.projectsResult = VResult.Ok(204, null)
        assertEquals(ListsSyncRunner.Outcome.RETRY, runner(api, store).sync("tk_test_api_token_0001", {}, {}))
    }

    // ---- canned bodies ----

    private fun projectJson(id: Long, title: String): String =
        """{"id":$id,"title":"$title","hex_color":"","owner":{"name":"probe-user"},"position":$id,"is_archived":false}"""

    private fun taskJson(
        id: Long,
        projectId: Long,
        title: String,
        description: String = "",
        done: Boolean = false,
        createdMillis: Long? = now - 1000,
        percentDone: Double = 0.0,
    ): String {
        val json = JSONObject()
            .put("id", id)
            .put("title", title)
            .put("description", description)
            .put("project_id", projectId)
            .put("done", done)
            .put("done_at", "0001-01-01T00:00:00Z")
            .put("due_date", "0001-01-01T00:00:00Z")
            .put("priority", 0)
            .put("percent_done", percentDone)
            .put("created", isoMillis(createdMillis ?: now - 1000))
            .put("updated", "2026-12-03T10:00:00+01:00")
        return json.toString()
    }

    private fun isoMillis(millis: Long): String =
        Instant.ofEpochMilli(millis).atZone(zone).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
}
