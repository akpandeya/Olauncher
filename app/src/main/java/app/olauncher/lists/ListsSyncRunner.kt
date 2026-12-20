package app.olauncher.lists

import app.olauncher.data.store.VResult
import app.olauncher.data.store.VikunjaApi
import app.olauncher.data.store.VikunjaJson
import app.olauncher.data.store.VikunjaProject
import app.olauncher.data.store.VikunjaTask
import app.olauncher.data.store.VikunjaUser
import java.time.ZoneId
import kotlin.math.abs

/**
 * The server calls the lists sync needs. The real [VikunjaApi] sits behind
 * [VikunjaApiSync] (in `ListsSyncWorker.kt`); unit tests implement this with
 * canned [VResult]s, no network.
 */
interface ListsSyncApi {
    suspend fun user(token: String): VResult
    suspend fun projects(token: String): VResult
    suspend fun createProject(token: String, title: String): VResult

    /** The task read with the filter for this run. */
    suspend fun tasks(token: String, filter: String): VResult

    suspend fun getTask(token: String, id: Long): VResult
    suspend fun createTask(
        token: String,
        projectId: Long,
        title: String,
        description: String,
        dueDay: Long?,
        percentDone: Double = 0.0,
    ): VResult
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
 * pull. The push starts with a link step: when a non-deleted local list has
 * no server id yet, the server's projects are read first and matched by
 * title, so the very first run after a connect adopts the server's own
 * Inbox/Shopping instead of creating them a second time. Every server
 * result is applied at once through [ListsSyncStore.update]
 * (which re-reads the current state inside the update), so a mutation that
 * lands while a call is in flight is never overwritten — an item's dirty
 * fields are cleared only if the item's `updated` stamp is unchanged since it
 * was read, and `createAttempted` is set before the create call, so a crash
 * between the two can never create a row twice without an adoption check.
 *
 * Errors: unauthorized ends the run ([Outcome.LAPSED], the caller drops the
 * credential); a network failure, a 5xx or any failed read retries the whole
 * run ([Outcome.RETRY]) - a read the run could not make must never end as a
 * success; any other 4xx on one WRITE op skips that op, records it in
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
        var state = store.read()
        // Projects read in THIS run, reused for the adoption task filter so
        // the pull and every task read agree on which lists are checklists.
        var pushProjects: List<VikunjaProject>? = null

        // First sync after a connect: a non-deleted list without a server id
        // (the seeded Inbox/Shopping) may already exist on the server under
        // the same title. Link the local lists to the server's projects
        // BEFORE planning the push, so nothing the server already has is
        // created — and created again. `complete = false`, so this apply
        // removes nothing; a pull that could only read part of the server
        // never does.
        if (state.lists.any { !it.deleted && it.serverId == null }) {
            when (val r = api.projects(token)) {
                is VResult.Ok -> {
                    val projects = r.body?.let { VikunjaJson.parseProjects(it) } ?: return Step.RETRY
                    pushProjects = projects
                    state = store.update { s ->
                        ListsSyncPlan.applyPull(
                            s,
                            projects,
                            emptyList(),
                            complete = false,
                            me = VikunjaUser(id = 0, username = "", name = ""),
                            now = clock.now(),
                        )
                    }
                }
                VResult.Unauthorized -> {
                    onUnauthorized()
                    return Step.UNAUTHORIZED
                }
                // A read the run could not make must never push blind and
                // look like a success afterwards: retry the whole run.
                is VResult.Network, is VResult.Http, is VResult.NotFound -> return Step.RETRY
            }
        }

        val ops = ListsSyncPlan.pushOps(state)

        // A create that was attempted before may already be on the server; a
        // fresh task read feeds the adoption check instead of creating again.
        // The same read settles tombstones of unconfirmed creates (deleted,
        // no server id, create attempted): the create may have landed, so the
        // server row is looked for and deleted, never left to be re-imported
        // as a second local item.
        var adoptionTasks: List<VikunjaTask>? = null
        val unconfirmedDeletes = state.items.filter { it.deleted && it.serverId == null && it.createAttempted }
        if (ops.any { it is ListsSyncPlan.PushOp.CreateItem && it.item.createAttempted } ||
            unconfirmedDeletes.isNotEmpty()
        ) {
            // The filter needs this run's projects; when the link step did not
            // read them, fetch them now, still before any task read.
            if (pushProjects == null) {
                when (val p = api.projects(token)) {
                    is VResult.Ok -> pushProjects = p.body?.let { VikunjaJson.parseProjects(it) } ?: return Step.RETRY
                    VResult.Unauthorized -> {
                        onUnauthorized()
                        return Step.UNAUTHORIZED
                    }
                    is VResult.Network, is VResult.Http, is VResult.NotFound -> return Step.RETRY
                }
            }
            val filter = VikunjaApi.taskFilter(Lists.checklistProjectIds(pushProjects.orEmpty()))
            when (val r = api.tasks(token, filter)) {
                is VResult.Ok -> {
                    adoptionTasks = r.body?.let { VikunjaJson.parseTasks(it, zone) } ?: return Step.RETRY
                }
                VResult.Unauthorized -> {
                    onUnauthorized()
                    return Step.UNAUTHORIZED
                }
                // Without the task read the create cannot be checked for
                // adoption; retry instead of risking a duplicate.
                is VResult.Network -> return Step.RETRY
                is VResult.Http -> return Step.RETRY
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
        for (tombstone in unconfirmedDeletes) {
            when (resolveUnconfirmedDelete(token, tombstone, adoptionTasks, failures)) {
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

    /**
     * A tombstone of a create that was attempted but never confirmed. The
     * create may have landed on the server anyway, and the tombstone's
     * delete cannot be pushed (the server was never told about the row).
     * The adoption read says which tasks exist: a match IS the lost create,
     * so it is deleted on the server. Either way the tombstone drops - the
     * task was deleted, or it never existed - so the pull can never
     * re-import it as a second local row.
     */
    private suspend fun resolveUnconfirmedDelete(
        token: String,
        tombstone: TodoItem,
        adoptionTasks: List<VikunjaTask>?,
        failures: MutableList<String>,
    ): Step {
        // The plan is a snapshot; a restore during the run keeps the item.
        val current = store.read().items.firstOrNull { it.id == tombstone.id }
        if (current == null || !current.deleted || current.serverId != null) return Step.CONTINUE
        if (adoptionTasks == null) {
            // The task read failed; the tombstone waits for the next run.
            failures.add(tombstone.id)
            return Step.CONTINUE
        }
        val state = store.read()
        val linked = state.items.mapNotNullTo(HashSet()) { it.serverId }
        val projectId = state.lists.firstOrNull { it.id == current.listId }?.serverId
        // This match leads to a server delete and the list may be shared, so only
        // a task created in that list around the moment of the attempt counts.
        // Anything less certain is left on the server.
        val sentAt = current.createAttemptedAt
        val candidates = adoptionTasks.filter { task ->
            val created = task.createdMillis
            task.id !in linked && projectId != null && task.projectId == projectId &&
                sentAt > 0 && created != null &&
                abs(created - sentAt) <= ListsSyncPlan.ADOPT_WINDOW_MS
        }
        val found = ListsSyncPlan.adoptOrphanCreate(current, candidates)
        if (found == null) {
            store.update { s -> s.copy(items = s.items.filterNot { it.id == tombstone.id && it.deleted }) }
            return Step.CONTINUE
        }
        return when (val r = api.deleteTask(token, found.id)) {
            // A 404 counts as success: the row is already gone.
            is VResult.Ok, is VResult.NotFound -> {
                store.update { s -> s.copy(items = s.items.filterNot { it.id == tombstone.id && it.deleted }) }
                Step.CONTINUE
            }
            VResult.Unauthorized -> Step.UNAUTHORIZED
            is VResult.Http -> if (r.code >= 500) Step.RETRY else {
                failures.add(tombstone.id)
                Step.CONTINUE
            }
            is VResult.Network -> Step.RETRY
        }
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
                                when {
                                    i.id != op.item.id -> i
                                    i.deleted -> null
                                    // Restored while the delete was in flight: the
                                    // server row is gone, so create it again.
                                    i.serverId == current.serverId -> i.copy(
                                        serverId = null,
                                        createAttempted = false,
                                        serverUpdated = "",
                                        dirtyFields = ItemField.ALL,
                                    )
                                    else -> i
                                }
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
            if (adoptionTasks == null) {
                // The server's tasks were not read, so the create cannot be
                // checked for adoption: skip it rather than risk a duplicate.
                failures.add(item.id)
                return Step.CONTINUE
            }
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
        // call, so a crash after it cannot silently create the row twice. The
        // title being sent is stored too, so a later adoption can recognize
        // the row even if the local title was edited in between.
        val before = store.read().items.firstOrNull { it.id == item.id }
        if (before == null || before.deleted || before.serverId != null) return Step.CONTINUE
        store.update { s ->
            s.copy(items = s.items.map { i ->
                if (i.id == item.id && !i.deleted) {
                    i.copy(createAttempted = true, createAttemptedTitle = item.title, createAttemptedAt = clock.now())
                } else {
                    i
                }
            })
        }
        return when (
            val r = api.createTask(
                token,
                projectId,
                item.title,
                item.note,
                item.dueDay,
                if (item.picked) VikunjaJson.PICKED_PERCENT else 0.0,
            )
        ) {
            is VResult.Ok -> {
                val task = r.body?.let { VikunjaJson.parseTask(it, zone) }
                if (task == null || task.id <= 0) {
                    failures.add(item.id)
                    return Step.CONTINUE
                }
                // Another run may have linked the item while this create was
                // in flight: the identity the item already owns stays, and
                // the task this call created is a duplicate - deleted again,
                // so the server never holds the row twice.
                var duplicateId: Long? = null
                store.update { s ->
                    s.copy(items = s.items.map { i ->
                        if (i.id != item.id) {
                            i
                        } else if (i.serverId == null) {
                            // The create landed, so the server identity is
                            // recorded whatever happened locally; the dirty
                            // fields clear only when nothing changed since.
                            i.copy(
                                serverId = task.id,
                                serverUpdated = task.updatedRaw,
                                dirtyFields = if (i.updated == item.updated && !i.deleted) emptySet() else i.dirtyFields,
                            )
                        } else {
                            if (i.serverId != task.id) duplicateId = task.id
                            i
                        }
                    })
                }
                val duplicate = duplicateId
                if (duplicate != null) {
                    when (val d = api.deleteTask(token, duplicate)) {
                        // A 404 counts as success: the row is already gone.
                        is VResult.Ok, is VResult.NotFound -> {}
                        VResult.Unauthorized -> return Step.UNAUTHORIZED
                        is VResult.Http -> if (d.code >= 500) return Step.RETRY
                        is VResult.Network -> return Step.RETRY
                    }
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
                if (ItemField.LIST in item.dirtyFields && projectId == null) {
                    // The target list has no server id yet (its create is
                    // still pending): the move cannot be pushed now. Skip it;
                    // the item stays dirty and follows its list once that
                    // list exists on the server.
                    return Step.CONTINUE
                }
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
            is VResult.Ok -> me = u.body?.let { VikunjaJson.parseUser(it) } ?: me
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
        val projectsBody = projectsResult.body ?: return Step.RETRY
        val projects: List<VikunjaProject> =
            VikunjaJson.parseProjects(projectsBody) ?: return Step.RETRY

        val taskFilter = VikunjaApi.taskFilter(Lists.checklistProjectIds(projects))
        val tasksResult = api.tasks(token, taskFilter)
        if (tasksResult is VResult.Unauthorized) {
            onUnauthorized()
            return Step.UNAUTHORIZED
        }
        if (tasksResult !is VResult.Ok) return readFailure(tasksResult)
        val tasksBody = tasksResult.body ?: return Step.RETRY
        val tasks: List<VikunjaTask> =
            VikunjaJson.parseTasks(tasksBody, zone) ?: return Step.RETRY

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

    /**
     * A read that failed. The run cannot know what the server holds, so it
     * must never go on to report a successful sync: everything but a 401
     * (handled by the caller) retries, a 4xx included - a failed read is not
     * "nothing changed on the server".
     */
    private fun readFailure(result: VResult): Step = when (result) {
        is VResult.Network, is VResult.Http, is VResult.NotFound -> Step.RETRY
        is VResult.Ok, VResult.Unauthorized -> Step.CONTINUE
    }
}
