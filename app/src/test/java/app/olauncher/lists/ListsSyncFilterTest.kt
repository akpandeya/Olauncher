package app.olauncher.lists

import app.olauncher.data.store.VResult
import app.olauncher.data.store.VikunjaApi
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Every task read of a run uses the same filter, derived from the projects
 * fetched in that run. The canned API never touches the network.
 */
class ListsSyncFilterTest {

    private val zone = ZoneId.of("Europe/Berlin")
    private val now = 2_000_000_000_000L

    private class FakeApi(private val projectsJson: String) : ListsSyncApi {
        val filters = ArrayList<String>()

        override suspend fun user(token: String): VResult =
            VResult.Ok(200, """{"id":3,"username":"probe-user","name":""}""", 1)

        override suspend fun projects(token: String): VResult = VResult.Ok(200, projectsJson, 1)

        override suspend fun createProject(token: String, title: String): VResult =
            VResult.Ok(201, """{"id":999,"title":"$title"}""", 1)

        override suspend fun tasks(token: String, filter: String): VResult {
            filters += filter
            return VResult.Ok(200, "[]", 1)
        }

        override suspend fun getTask(token: String, id: Long): VResult = VResult.NotFound

        override suspend fun createTask(
            token: String,
            projectId: Long,
            title: String,
            description: String,
            dueDay: Long?,
            percentDone: Double,
        ): VResult = VResult.Ok(201, """{"id":901,"project_id":$projectId,"title":"$title"}""", 1)

        override suspend fun updateTask(token: String, id: Long, bodyJson: String): VResult =
            VResult.Ok(200, """{"id":$id}""", 1)

        override suspend fun deleteTask(token: String, id: Long): VResult = VResult.Ok(200, """{"id":$id}""", 1)
    }

    private class FakeStore(initial: ListsState) : ListsSyncStore {
        var state = initial
        override fun read(): ListsState = state
        override fun update(transform: (ListsState) -> ListsState): ListsState {
            state = transform(state)
            return state
        }
    }

    private fun project(id: Long, title: String, parent: Long? = null): String =
        """{"id":$id,"title":"$title","parent_project_id":${parent ?: 0}}"""

    private suspend fun runWith(projects: String, initial: ListsState): List<String> {
        val api = FakeApi(projects)
        val runner = ListsSyncRunner(api, FakeStore(initial), { now }, zone)
        check(runner.sync("tk_test_api_token_0001", {}, {}) == ListsSyncRunner.Outcome.SYNCED)
        return api.filters
    }

    @Test
    fun `adoption read and pull read both fetch every task of this run's checklist projects`() = runBlocking {
        // The old local tree says 88 -> 77; this run's projects say 31 -> 32.
        val oldParent = TodoList(id = "l-parent", serverId = 88, title = "Checklists")
        val oldChild = TodoList(id = "l-child", serverId = 77, parentServerId = 88, title = "Packing")
        val attempted = TodoItem(
            id = "i-attempt", listId = oldChild.id, title = "Try again",
            created = now - 1000, updated = now - 1000, createAttempted = true,
        )
        val initial = ListsState(lists = listOf(oldParent, oldChild), items = listOf(attempted))
        val projects = "[${project(11, "Home")}, ${project(31, " CheckLists ")}, " +
            "${project(32, "Packing", 31)}, ${project(9, "Errands")}]"

        val filters = runWith(projects, initial)
        assertEquals(2, filters.size)
        val expected = "${VikunjaApi.TASK_FILTER} || project in 32"
        assertEquals(expected, filters[0])
        assertEquals(expected, filters[1])
    }

    @Test
    fun `no checklist projects in the fetch keeps both reads on the plain filter`() = runBlocking {
        val oldParent = TodoList(id = "l-parent", serverId = 88, title = "Checklists")
        val oldChild = TodoList(id = "l-child", serverId = 77, parentServerId = 88, title = "Packing")
        val attempted = TodoItem(
            id = "i-attempt", listId = oldChild.id, title = "Try again",
            created = now - 1000, updated = now - 1000, createAttempted = true,
        )
        val initial = ListsState(lists = listOf(oldParent, oldChild), items = listOf(attempted))

        val filters = runWith("[${project(9, "Errands")}]", initial)
        assertEquals(2, filters.size)
        assertEquals(VikunjaApi.TASK_FILTER, filters[0])
        assertEquals(VikunjaApi.TASK_FILTER, filters[1])
    }
}
