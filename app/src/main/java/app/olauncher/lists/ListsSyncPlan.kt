package app.olauncher.lists

import app.olauncher.data.store.VikunjaProject
import app.olauncher.data.store.VikunjaTask
import app.olauncher.data.store.VikunjaUser
import java.util.UUID

/**
 * Pure planning for the two-way Lists sync (Vikunja, epic A5): what to push,
 * how to apply a pull and what a sign-in resets. Every function takes the
 * current [ListsState] (plus the server's view) and returns a NEW state —
 * nothing is mutated, nothing Android is touched, so all of it is unit
 * tested without a Context.
 *
 * Data-loss rule throughout: when local and server disagree and the local
 * side is dirty, the LOCAL content wins and stays dirty. A remote row never
 * removes a local row that still has unsent local content.
 *
 * Push limits (the client has no list-rename or list-delete calls): a local
 * list rename or delete is never pushed — the local title stays local, and a
 * pulled project must not resurrect a locally deleted list.
 */
object ListsSyncPlan {

    /** At most this many push ops per run; the rest waits for the next run. */
    const val MAX_PUSH_OPS = 100

    /** A remote task created within this window before a local create counts as that create. */
    const val ADOPT_WINDOW_MS = 10L * 60 * 1000

    /** Done items older than this are pruned locally (the server filter drops them too). */
    const val DONE_PRUNE_DAYS = 30L

    /** One push op, carrying the snapshot the op was planned from. */
    sealed class PushOp {
        /** A local list the server has never seen (`PUT /projects`). */
        data class CreateList(val list: TodoList) : PushOp()

        /** A local item the server has never seen, inside a list it knows. */
        data class CreateItem(val item: TodoItem) : PushOp()

        /** A synced item with locally changed fields (`POST /tasks/{id}`). */
        data class UpdateItem(val item: TodoItem) : PushOp()

        /** A tombstone of an item the server knows (`DELETE /tasks/{id}`). */
        data class DeleteItem(val item: TodoItem) : PushOp()
    }

    /**
     * The push ops for [state], ordered: every [PushOp.CreateList] first (a
     * list must exist before its items can), then [PushOp.CreateItem],
     * [PushOp.UpdateItem] and [PushOp.DeleteItem], capped at
     * [MAX_PUSH_OPS] ops. Local list renames and deletes produce no op (the
     * client has no such calls); a deleted item without a server id is not a
     * [PushOp.DeleteItem] — the server cannot be told about a row it never
     * had.
     */
    fun pushOps(state: ListsState): List<PushOp> {
        val ops = ArrayList<PushOp>()
        for (list in state.lists) {
            if (!list.deleted && list.serverId == null) ops.add(PushOp.CreateList(list))
        }
        for (item in state.items) {
            if (item.deleted) {
                if (item.serverId != null) ops.add(PushOp.DeleteItem(item))
                continue
            }
            if (item.serverId == null) {
                val list = state.lists.firstOrNull { it.id == item.listId }
                if (list?.serverId != null) ops.add(PushOp.CreateItem(item))
            } else if (item.dirtyFields.isNotEmpty()) {
                ops.add(PushOp.UpdateItem(item))
            }
        }
        return ops.take(MAX_PUSH_OPS)
    }

    /**
     * Applies one pull to [state]. [complete] says the remote sets cover the
     * whole account (every page fetched): only then may a local row be
     * removed for being missing remotely, and only then does a list whose
     * project is gone count as vanished.
     *
     * Lists match by [VikunjaProject.id] against [TodoList.serverId] first;
     * a remote project with no such local list then merges with the local
     * list of the same title (case-insensitive) among lists without a server
     * id, so the locally seeded Inbox/Shopping become the server's — a
     * remote "Inbox" always maps to the local inbox. A project whose local
     * list is locally deleted is skipped entirely: the list is not
     * resurrected and its tasks are not re-created.
     *
     * For every matched item, locally dirty fields win over the remote task;
     * every other field takes the remote. The read-only fields the phone never
     * pushes — a list's [TodoList.parentServerId] and an item's
     * [TodoItem.labels] — always take the remote value, dirty record or not.
     * Items missing remotely are removed
     * only when [complete] is true, they have a server id and they are not
     * dirty. A list that vanished remotely (not user-deleted) is tombstoned
     * without its server id, so the project can return; its items that are
     * dirty or unsynced keep their content and are re-created in the Inbox.
     * Done items older than [DONE_PRUNE_DAYS] that are not dirty are pruned,
     * except in a checklist (judged on the tree after this pull), whose done
     * items must survive another round. Items without a server id are never
     * removed or pruned.
     */
    fun applyPull(
        state: ListsState,
        remoteProjects: List<VikunjaProject>,
        remoteTasks: List<VikunjaTask>,
        complete: Boolean,
        me: VikunjaUser,
        now: Long,
    ): ListsState {
        val deletedProjectIds = state.lists
            .filter { it.deleted && it.serverId != null }
            .mapNotNull { it.serverId }
            .toSet()

        // ---- lists: match, merge, create ----
        val newListById = LinkedHashMap<String, TodoList>()
        val localIdByServerId = HashMap<Long, String>()
        val matchedLocalIds = HashSet<String>()
        for (project in remoteProjects) {
            // Favorites and saved filters ride along with an id <= 0: they are
            // not real projects, so nothing links to or follows them.
            if (project.id <= 0) continue
            if (project.id in deletedProjectIds) continue
            val local = state.lists.firstOrNull { it.serverId == project.id }
                ?: titleMatch(state, project, matchedLocalIds)
            if (local == null) {
                val id = "l-" + UUID.randomUUID().toString()
                newListById[id] = TodoList(
                    id = id,
                    serverId = project.id,
                    title = project.title,
                    position = project.position,
                    isInbox = false,
                    hexColor = project.hexColor,
                    ownerName = owner(project, me, current = ""),
                    parentServerId = project.parentProjectId,
                )
                localIdByServerId[project.id] = id
                continue
            }
            matchedLocalIds.add(local.id)
            newListById[local.id] = local.copy(
                serverId = project.id,
                // A local rename is never pushed, so a dirty list keeps its
                // local title; the flag clears once the titles agree again.
                title = if (local.dirty) local.title else project.title,
                position = project.position,
                // The parent is read-only: even a dirty list follows the
                // server's parent, including its removal (id 0).
                parentServerId = project.parentProjectId,
                hexColor = project.hexColor,
                ownerName = owner(project, me, current = local.ownerName),
                dirty = local.dirty && !local.title.equals(project.title, ignoreCase = true),
            )
            localIdByServerId[project.id] = local.id
        }

        // Local lists no remote project matched: local-only lists stay as they
        // are; a synced list missing from a COMPLETE pull vanished remotely
        // (not user-deleted) and becomes a local tombstone WITHOUT its server
        // id, so it is never confused with a user delete and the project can
        // come back.
        val inbox = state.lists.firstOrNull { !it.deleted && it.isInbox }
            ?: state.lists.firstOrNull { !it.deleted && it.title.equals(Lists.INBOX_TITLE, ignoreCase = true) }
        val vanishedListIds = state.lists
            .filter { list ->
                complete && inbox != null && !list.deleted && list.serverId != null &&
                    remoteProjects.none { it.id == list.serverId }
            }
            .map { it.id }
            .toSet()
        for (list in state.lists) {
            if (newListById.containsKey(list.id)) continue
            newListById[list.id] =
                if (list.id in vanishedListIds) list.copy(deleted = true, serverId = null) else list
        }
        val orderedLists = state.lists.mapNotNull { newListById.remove(it.id) } + newListById.values

        // ---- items ----
        val remoteById = HashMap<Long, VikunjaTask>()
        for (task in remoteTasks) remoteById[task.id] = task
        // A tombstoned task still present remotely must not come back as a
        // second local item; its delete is still pending.
        val tombstonedIds = state.items
            .filter { it.deleted && it.serverId != null }
            .mapNotNull { it.serverId }
            .toSet()

        val newItems = ArrayList<TodoItem>(state.items.size)
        val seenServerIds = HashSet<Long>()
        for (item in state.items) {
            if (item.deleted) {
                newItems.add(item)
                continue
            }
            val remote = item.serverId?.let { remoteById[it] }
            if (remote == null) {
                if (item.serverId != null && complete && item.dirtyFields.isEmpty()) continue // removed remotely
                if (complete && item.listId in vanishedListIds) {
                    newItems.add(moveToInbox(item, inbox!!.id, now))
                } else {
                    newItems.add(item)
                }
                continue
            }
            seenServerIds.add(remote.id)
            newItems.add(merge(item, remote, localIdByServerId))
        }
        for (task in remoteTasks) {
            if (task.id in seenServerIds || task.id in tombstonedIds) continue
            // Never resurrect the content of a locally deleted list.
            if (task.projectId in deletedProjectIds) continue
            val listId = localIdByServerId[task.projectId] ?: inbox?.id ?: continue
            newItems.add(
                TodoItem(
                    id = "i-" + UUID.randomUUID().toString(),
                    listId = listId,
                    serverId = task.id,
                    title = task.title,
                    note = task.description,
                    labels = task.labels,
                    done = task.done,
                    doneAt = task.doneAtMillis,
                    picked = task.picked,
                    dueDay = task.dueDay,
                    created = task.createdMillis ?: now,
                    updated = now,
                    dirtyFields = emptySet(),
                    // The server already knows this row, so a local delete of
                    // it must become a tombstone.
                    createAttempted = true,
                    serverUpdated = task.updatedRaw,
                )
            )
        }

        // ---- prune ----
        // Judge on the tree THIS pull produced: a list that just moved under
        // Checklists (or a project just pulled under it) keeps every old done
        // item, because a reusable checklist must survive another round.
        val pulled = state.copy(lists = orderedLists, items = newItems)
        val checklistIds = pulled.lists.filter { Lists.isChecklist(pulled, it.id) }
            .mapTo(HashSet()) { it.id }
        val pruneBefore = now - DONE_PRUNE_DAYS * 24L * 60 * 60 * 1000
        val prunedItems = pulled.items.filterNot { item ->
            item.listId !in checklistIds &&
                item.serverId != null && !item.deleted && item.done &&
                item.dirtyFields.isEmpty() && (item.doneAt ?: item.updated) < pruneBefore
        }

        return pulled.copy(items = prunedItems)
    }

    /**
     * A create that was already attempted may have landed on the server even
     * though the answer never came back. If [remoteTasks] — the tasks of the
     * item's project, already excluding tasks linked to other local items —
     * contain one whose title matches (case-insensitive) the title the create
     * actually sent ([TodoItem.createAttemptedTitle]) or the item's current
     * title, and it was created within [ADOPT_WINDOW_MS] before the local
     * item, that task IS the local item: the caller links its id instead of
     * creating a duplicate. Returns null when [item] was never attempted, is
     * already linked, or nothing matches.
     */
    fun adoptOrphanCreate(item: TodoItem, remoteTasks: List<VikunjaTask>): VikunjaTask? {
        if (!item.createAttempted || item.serverId != null) return null
        val earliest = item.created - ADOPT_WINDOW_MS
        val sent = item.createAttemptedTitle
        return remoteTasks.firstOrNull { task ->
            val created = task.createdMillis ?: return@firstOrNull false
            created >= earliest && (
                (sent.isNotEmpty() && task.title.equals(sent, ignoreCase = true)) ||
                    task.title.equals(item.title, ignoreCase = true)
                )
        }
    }

    /**
     * A sign-in to a different account ([serverKey] differs from
     * [ListsState.serverKey]): every server id is worthless on the new
     * server, so all of them are cleared, every item becomes fully dirty
     * (it will be created there), create attempts reset and item tombstones
     * drop (the new server never had those rows). The server-owned read-only
     * fields — a list's [TodoList.parentServerId] and an item's
     * [TodoItem.labels] — belong to the old account and are cleared too.
     * The same account again changes nothing — the server still knows the rows.
     */
    fun onSignIn(state: ListsState, serverKey: String): ListsState {
        if (serverKey == state.serverKey) return state
        return state.copy(
            serverKey = serverKey,
            lists = state.lists.map { it.copy(serverId = null, parentServerId = null) },
            items = state.items.mapNotNull { item ->
                if (item.deleted) null
                else item.copy(
                    serverId = null,
                    labels = emptyList(),
                    dirtyFields = ItemField.ALL,
                    createAttempted = false,
                    serverUpdated = "",
                )
            },
            lastSyncOk = null,
            failed = emptyList(),
        )
    }

    /** The local list a remote project merges with by title, inbox first for an Inbox project. */
    private fun titleMatch(state: ListsState, project: VikunjaProject, matched: Set<String>): TodoList? {
        val candidates = state.lists.filter {
            it.serverId == null && !it.deleted && it.id !in matched
        }
        if (project.title.equals(Lists.INBOX_TITLE, ignoreCase = true)) {
            return candidates.firstOrNull { it.isInbox }
                ?: candidates.firstOrNull { it.title.equals(project.title, ignoreCase = true) }
        }
        return candidates.firstOrNull { it.title.equals(project.title, ignoreCase = true) }
    }

    /** Who else owns the project; blank for the signed-in user's own lists. */
    private fun owner(project: VikunjaProject, me: VikunjaUser, current: String): String = when {
        // A run that could not read the user must not relabel anything.
        me.id == 0L -> current
        project.ownerId == me.id -> ""
        else -> project.ownerName
    }

    /** Local dirty fields win; every other field takes the remote task. */
    private fun merge(item: TodoItem, remote: VikunjaTask, localIdByServerId: Map<Long, String>): TodoItem {
        val targetListId = localIdByServerId[remote.projectId]
        val done = if (ItemField.DONE in item.dirtyFields) item.done else remote.done
        return item.copy(
            title = if (ItemField.TITLE in item.dirtyFields) item.title else remote.title,
            note = if (ItemField.NOTE in item.dirtyFields) item.note else remote.description,
            // Labels are read-only: they always follow the server (never
            // pushed, never dirty), even on an item with unpushed changes.
            labels = remote.labels,
            done = done,
            doneAt = if (ItemField.DONE in item.dirtyFields) item.doneAt else remote.doneAtMillis,
            // Picked and done never coexist. A local DONE/PICKED change wins
            // over the remote pick (a local reopen must not adopt it back),
            // and a remote completion always clears the pick.
            picked = !done && if (ItemField.DONE in item.dirtyFields || ItemField.PICKED in item.dirtyFields) {
                item.picked
            } else {
                remote.picked
            },
            dueDay = if (ItemField.DUE in item.dirtyFields) item.dueDay else remote.dueDay,
            listId = if (ItemField.LIST in item.dirtyFields || targetListId == null) item.listId else targetListId,
            created = remote.createdMillis ?: item.created,
            serverUpdated = remote.updatedRaw,
        )
    }

    /**
     * An item of a vanished list keeps its content and moves to the Inbox.
     * The server deleted the project, so the task is gone with it: the item
     * is re-created there (no server id, no create attempt, fully dirty)
     * instead of pointing at a task that no longer exists.
     */
    private fun moveToInbox(item: TodoItem, inboxId: String, now: Long): TodoItem =
        item.copy(
            listId = inboxId,
            serverId = null,
            createAttempted = false,
            serverUpdated = "",
            dirtyFields = ItemField.ALL,
            updated = now,
        )
}
