package app.olauncher.lists

import app.olauncher.data.store.VResult
import app.olauncher.data.store.VikunjaApi
import app.olauncher.data.store.VikunjaJson
import app.olauncher.data.store.VikunjaProject
import app.olauncher.data.store.VikunjaTask
import app.olauncher.data.store.VikunjaUser
import java.time.ZoneId

/**
 * The server calls the lists sync needs. The real [VikunjaApi] sits behind
 * [VikunjaApiSync] (in `ListsSyncWorker.kt`); unit tests implement this with
 * canned [VResult]s, no network.
 */
interface ListsSyncApi {
    suspend fun user(token: String): VResult
    suspend fun projects(token: String): VResult
    suspend fun createProject(token: String, title: String): VResult
    suspend fun tasks(token: String): VResult
    suspend fun getTask(token: String, id: Long): VResult
    suspend fun createTask(token: String, projectId: Long, title: String, description: String, dueDay: Long?): VResult
    suspend fun updateTask(token: String, id: Long, bodyJson: String): VResult
    suspend fun deleteTask(token: String, id: Long): VResult
}

/**
 * The durable lists state the sync reads and writes. The real [ListsStore]
 * implements this; each server result is applied through [update] on its
 * own, so the sync never holds a stale state and writes it back whole.
 */
interface ListsSyncStore {
    fun read(): ListsState
    fun update(transform: (ListsState) -> ListsState): ListsState
}

/** The wall clock, injectable so tests freeze time. */
fun interface ListsClock {
    fun now(): Long
}

/**
 * One two-way sync run, Context-free and fully injectable: push first, then
 * pull. Every server result is applied at once through [ListsSyncStore.update]
 * (which re-reads the current state inside the update), so a mutation that
 * lands while a call is in flight is never overwritten — an item's dirty
 * fields are cleared only if the item's `updated` stamp is unchanged since it
 * was read, and `createAttempted` is set before the create call, so a crash
 * between the two can never create a row twice without an adoption check.
 *
 * Errors: unauthorized ends the run ([Outcome.LAPSED], the caller drops the
 * credential); a network failure or 5xx retries the whole run
 * ([Outcome.RETRY]); any other 4xx on one op skips that op, records it in
 * [ListsState.failed] (capped at [Lists.MAX_FAILED]) and continues. A pull
 * that could only read part of the server (the pagination cap was hit — a
 * failed page aborts the whole read, so no half-fetched data is ever
 * applied) applies with `complete=false`, which removes nothing.
 */
class ListsSyncRunner(
    private val api: ListsSyncApi,
    private val store: ListsSyncStore,
    private val clock: ListsClock,
    private val zone: ZoneId = ZoneId.systemDefault(),
) {

    /** How one run ended. */
    enum class Outcome {
        /** Push and pull both went through; [onSynced] reported the time. */
        SYNCED,

        /** Network or server trouble; the worker should retry. */
        RETRY,

        /** The token is dead ([onUnauthorized] ran); the worker stops. */
        LAPSED,
    }

    /** How one server call inside a run ended. */
    private enum class Step { CONTINUE, RETRY, UNAUTHORIZED }

    /**
     * Runs one sync. [onUnauthorized] fires once, the moment a call answers
     * 401 (the caller sets the lapsed flag, deletes the credential and
     * cancels the periodic work); [onSynced] fires with the sync's clock time
     * after a pull that read everything it tried (the caller records it as
     * the last successful sync).
     */
    suspend fun sync(token: String, onUnauthorized: () -> Unit, onSynced: (Long) -> Unit): Outcome {
        when (push(token, onUnauthorized)) {
            Step.UNAUTHORIZED -> return Outcome.LAPSED
            Step.RETRY -> return Outcome.RETRY
            Step.CONTINUE -> {}
        }
        when (pull(token, onUnauthorized, onSynced)) {
            Step.UNAUTHORIZED -> return Outcome.LAPSED
            Step.RETRY -> return Outcome.RETRY
            Step.CONTINUE -> {}
        }
        return Outcome.SYNCED
    }

    // ---- push ----

    private suspend fun push(token: String, onUnauthorized: () -> Unit): Step {
        val failures = ArrayList<String>()
        val ops = ListsSyncPlan.pushOps(store.read())

        // A create that was attempted before may already be on the server; a
        // fresh task read feeds the adoption check instead of creating again.
        var adoptionTasks: List<VikunjaTask>? = null
        if (ops.any { it is ListsSyncPlan.PushOp.CreateItem && it.item.createAttempted }) {
            when (val r = api.tasks(token)) {
                is VResult.Ok -> adoptionTasks = VikunjaJson.parseTasks(r.body!!, zone) ?: emptyList()
                VResult.Unauthorized -> {
                    onUnauthorized()
                    return Step.UNAUTHORIZED
                }
                // Without the task read the create cannot be checked for
                // adoption; retry instead of risking a duplicate.
                is VResult.Network -> return Step.RETRY
                is VResult.Http -> if (r.code >= 500) return Step.RETRY
                is VResult.NotFound -> adoptionTasks = emptyList()
            }
        }

        for (op in ops) {
            when (runOp(token, op, adoptionTasks, failures)) {
                Step.CONTINUE -> {}
                Step.RETRY -> return Step.RETRY
                Step.UNAUTHORIZED -> {
                    onUnauthorized()
                    return Step.UNAUTHORIZED
                }
            }
        }
        store.update { it.copy(failed = failures.take(Lists.MAX_FAILED)) }
        return Step.CONTINUE
    }

    private suspend fun runOp(
        token: String,
        op: ListsSyncPlan.PushOp,
        adoptionTasks: List<VikunjaTask>?,
        failures: MutableList<String>,
    ): Step = when (op) {
        is ListsSyncPlan.PushOp.CreateList -> {
            // The plan is a snapshot; skip when the list changed under us.
            val current = store.read().lists.firstOrNull { it.id == op.list.id }
            if (current == null || current.deleted || current.serverId != null) {
                Step.CONTINUE
            } else {
                when (val r = api.createProject(token, current.title)) {
                    is VResult.Ok -> {
                        val project = r.body?.let { VikunjaJson.parseProject(it) }
                        if (project == null || project.id <= 0) {
                            failures.add(op.list.id)
                            Step.CONTINUE
                        } else {
                            store.update { s ->
                                s.copy(lists = s.lists.map { l ->
                                    if (l.id == op.list.id && !l.deleted && l.serverId == null) {
                                        l.copy(serverId = project.id, dirty = l.dirty && l.title != project.title)
                                    } else {
                                        l
                                    }
                                })
                            }
                            Step.CONTINUE
                        }
                    }
                    VResult.Unauthorized -> Step.UNAUTHORIZED
                    is VResult.Http -> if (r.code >= 500) Step.RETRY else {
                        failures.add(op.list.id)
                        Step.CONTINUE
                    }
                    is VResult.NotFound -> {
                        failures.add(op.list.id)
                        Step.CONTINUE
                    }
                    is VResult.Network -> Step.RETRY
                }
            }
        }

        is ListsSyncPlan.PushOp.CreateItem -> createItem(token, op.item, adoptionTasks, failures)

        is ListsSyncPlan.PushOp.UpdateItem -> {
            // A tombstone (or a restore) may have landed while earlier calls
            // were in flight; push the item as it is now, or not at all.
            val current = store.read().items.firstOrNull { it.id == op.item.id }
            if (current == null || current.deleted) {
                Step.CONTINUE
            } else {
                pushUpdate(token, current, failures)
            }
        }

        is ListsSyncPlan.PushOp.DeleteItem -> {
            val current = store.read().items.firstOrNull { it.id == op.item.id }
            if (current == null || !current.deleted || current.serverId == null) {
                Step.CONTINUE
            } else {
                when (val r = api.deleteTask(token, current.serverId)) {
                    // A 404 counts as success: the row is already gone.
                    is VResult.Ok -> {
                        store.update { s ->
                            s.copy(items = s.items.mapNotNull { i ->
                                // Only drop it while it is still a tombstone; a
                                // restore during the call keeps the item.
                                if (i.id == op.item.id && i.deleted) null else i
                            })
                        }
                        Step.CONTINUE
                    }
                    VResult.Unauthorized -> Step.UNAUTHORIZED
                    is VResult.Http -> if (r.code >= 500) Step.RETRY else {
                        failures.add(op.item.id)
                        Step.CONTINUE
                    }
                    is VResult.NotFound -> {
                        failures.add(op.item.id)
                        Step.CONTINUE
                    }
                    is VResult.Network -> Step.RETRY
                }
            }
        }
    }

    /**
     * Creates one item the server has never seen — unless its create was
     * attempted before and already landed, in which case [adoptOrphanCreate]
     * links the existing row and the local content stays dirty for the next
     * run's update.
     */
    private suspend fun createItem(
        token: String,
        item: TodoItem,
        adoptionTasks: List<VikunjaTask>?,
        failures: MutableList<String>,
    ): Step {
        if (item.createAttempted) {
            val adopted = adopt(item, adoptionTasks)
            if (adopted != null) {
                store.update { s ->
                    s.copy(items = s.items.map { i ->
                        if (i.id == item.id && !i.deleted && i.serverId == null) {
                            i.copy(serverId = adopted.id, serverUpdated = adopted.updatedRaw)
                        } else {
                            i
                        }
                    })
                }
                return Step.CONTINUE
            }
        }
        val list = store.read().lists.firstOrNull { it.id == item.listId } ?: return Step.CONTINUE
        if (list.deleted || list.serverId == null) return Step.CONTINUE
        val projectId = list.serverId
        // The list still exists locally: stamp the create attempt BEFORE the
        // call, so a crash after it cannot silently create the row twice.
        val before = store.read().items.firstOrNull { it.id == item.id }
        if (before == null || before.deleted) return Step.CONTINUE
        store.update { s ->
            s.copy(items = s.items.map { i ->
                if (i.id == item.id && !i.deleted) i.copy(createAttempted = true) else i
            })
        }
        return when (val r = api.createTask(token, projectId, item.title, item.note, item.dueDay)) {
            is VResult.Ok -> {
                val task = r.body?.let { VikunjaJson.parseTask(it, zone) }
                if (task == null || task.id <= 0) {
                    failures.add(item.id)
                    return Step.CONTINUE
                }
                store.update { s ->
                    s.copy(items = s.items.map { i ->
                        if (i.id != item.id) {
                            i
                        } else {
                            // The create landed, so the server identity is
                            // recorded whatever happened locally; the dirty
                            // fields clear only when nothing changed since.
                            i.copy(
                                serverId = task.id,
                                serverUpdated = task.updatedRaw,
                                dirtyFields = if (i.updated == item.updated && !i.deleted) emptySet() else i.dirtyFields,
                            )
                        }
                    })
                }
                Step.CONTINUE
            }
            VResult.Unauthorized -> Step.UNAUTHORIZED
            is VResult.Http -> if (r.code >= 500) Step.RETRY else {
                failures.add(item.id)
                Step.CONTINUE
            }
            is VResult.NotFound -> {
                failures.add(item.id)
                Step.CONTINUE
            }
            is VResult.Network -> Step.RETRY
        }
    }

    /** The adoption candidate for an attempted create, from the pull's task read. */
    private fun adopt(item: TodoItem, adoptionTasks: List<VikunjaTask>?): VikunjaTask? {
        val tasks = adoptionTasks ?: return null
        val state = store.read()
        val projectId = state.lists.firstOrNull { it.id == item.listId }?.serverId ?: return null
        val linked = state.items.mapNotNullTo(HashSet()) { it.serverId }
        return ListsSyncPlan.adoptOrphanCreate(item, tasks.filter { it.projectId == projectId && it.id !in linked })
    }

    /**
     * Pushes one item's changed fields. The update endpoint is not partial, so
     * the server's own task is read first ([ListsSyncApi.getTask]) and the
     * merged FULL object is sent ([VikunjaJson.mergeFields]).
     */
    private suspend fun pushUpdate(token: String, item: TodoItem, failures: MutableList<String>): Step {
        val serverId = item.serverId ?: return Step.CONTINUE
        return when (val get = api.getTask(token, serverId)) {
            VResult.Unauthorized -> return Step.UNAUTHORIZED
            is VResult.NotFound -> {
                onUpdateNotFound(item.id)
                return Step.CONTINUE
            }
            is VResult.Http -> return if (get.code >= 500) Step.RETRY else {
                failures.add(item.id)
                Step.CONTINUE
            }
            is VResult.Network -> return Step.RETRY
            is VResult.Ok -> {
                val projectId = store.read().lists.firstOrNull { it.id == item.listId }?.serverId
                val body = get.body?.let { VikunjaJson.mergeFields(it, item, item.dirtyFields, zone, projectId) }
                if (body == null) {
                    failures.add(item.id)
                    return Step.CONTINUE
                }
                when (val r = api.updateTask(token, serverId, body)) {
                    is VResult.Ok -> {
                        val task = r.body?.let { VikunjaJson.parseTask(it, zone) }
                        if (task == null) {
                            failures.add(item.id)
                            return Step.CONTINUE
                        }
                        store.update { s ->
                            s.copy(items = s.items.map { i ->
                                if (i.id != item.id || i.deleted || i.updated != item.updated) {
                                    i
                                } else {
                                    i.copy(serverUpdated = task.updatedRaw, dirtyFields = emptySet())
                                }
                            })
                        }
                        Step.CONTINUE
                    }
                    VResult.Unauthorized -> Step.UNAUTHORIZED
                    is VResult.NotFound -> {
                        onUpdateNotFound(item.id)
                        Step.CONTINUE
                    }
                    is VResult.Http -> if (r.code >= 500) Step.RETRY else {
                        failures.add(item.id)
                        Step.CONTINUE
                    }
                    is VResult.Network -> Step.RETRY
                }
            }
        }
    }

    /**
     * The server no longer has the task an update was aimed at. The local
     * item is kept; its server identity is cleared so the next run re-creates
     * it — but only when the title is locally dirty (a local edit worth
     * keeping). An item whose only local changes are, say, a done flip is not
     * worth resurrecting a deleted server row: it is removed.
     */
    private fun onUpdateNotFound(itemId: String) {
        store.update { s ->
            s.copy(items = s.items.mapNotNull { i ->
                when {
                    i.id != itemId -> i
                    i.deleted -> i
                    ItemField.TITLE in i.dirtyFields -> i.copy(
                        serverId = null,
                        createAttempted = false,
                        serverUpdated = "",
                        dirtyFields = ItemField.ALL,
                    )
                    else -> null
                }
            })
        }
    }

    // ---- pull ----

    private suspend fun pull(token: String, onUnauthorized: () -> Unit, onSynced: (Long) -> Unit): Step {
        var me = VikunjaUser(id = 0, username = "", name = "")
        when (val u = api.user(token)) {
            is VResult.Ok -> me = VikunjaJson.parseUser(u.body!!) ?: me
            VResult.Unauthorized -> {
                onUnauthorized()
                return Step.UNAUTHORIZED
            }
            is VResult.Http -> if (u.code >= 500) return Step.RETRY
            is VResult.NotFound -> {}
            is VResult.Network -> return Step.RETRY
        }
        val projectsResult = api.projects(token)
        if (projectsResult is VResult.Unauthorized) {
            onUnauthorized()
            return Step.UNAUTHORIZED
        }
        if (projectsResult !is VResult.Ok) return readFailure(projectsResult)
        val projects: List<VikunjaProject> =
            VikunjaJson.parseProjects(projectsResult.body!!) ?: return Step.RETRY

        val tasksResult = api.tasks(token)
        if (tasksResult is VResult.Unauthorized) {
            onUnauthorized()
            return Step.UNAUTHORIZED
        }
        if (tasksResult !is VResult.Ok) return readFailure(tasksResult)
        val tasks: List<VikunjaTask> =
            VikunjaJson.parseTasks(tasksResult.body!!, zone) ?: return Step.RETRY

        // Only a pull that saw every page may remove anything. A failed page
        // aborts the whole read above, so the truncation case is the page cap.
        val complete = pagesComplete(projectsResult.totalPages) && pagesComplete(tasksResult.totalPages)

        val now = clock.now()
        store.update { s ->
            ListsSyncPlan.applyPull(s, projects, tasks, complete, me, now).copy(lastSyncOk = now)
        }
        onSynced(now)
        return Step.CONTINUE
    }

    private fun pagesComplete(totalPages: Int?): Boolean =
        (totalPages ?: Int.MAX_VALUE) <= VikunjaApi.MAX_PAGES

    /** A read that failed without a body: retry the transient kinds, skip the rest. */
    private fun readFailure(result: VResult): Step = when (result) {
        is VResult.Network -> Step.RETRY
        is VResult.Http -> if (result.code >= 500) Step.RETRY else Step.CONTINUE
        is VResult.NotFound -> Step.CONTINUE
        is VResult.Ok, VResult.Unauthorized -> Step.CONTINUE
    }
}
