package app.olauncher.lists

import app.olauncher.data.store.VikunjaProject
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/**
 * One list of the Lists feature (Vikunja-style checklists kept on-device and
 * synced to a Vikunja server; see [Lists]). [id] is local ("l-" + UUID) and
 * stable across sync; [serverId] is the row id on the server, null until the
 * list was created there. [parentServerId] is the server id of the parent
 * project (read-only, null for a top-level list or an unknown parent).
 * [position] orders the lists; [isInbox] marks the
 * single Inbox, which cannot be renamed or deleted. [hexColor] and [ownerName]
 * come from the server. [deleted] items are tombstones kept until the sync
 * pushes them; [dirty] lists have local changes not yet pushed.
 */
data class TodoList(
    val id: String,
    val serverId: Long? = null,
    val parentServerId: Long? = null,
    val title: String,
    val position: Int = 0,
    val isInbox: Boolean = false,
    val hexColor: String = "",
    val ownerName: String = "",
    val deleted: Boolean = false,
    val dirty: Boolean = false,
)

/**
 * Which fields of a [TodoItem] have local changes not yet pushed to the server
 * ([ItemField.ALL] for items that have never been synced, so the first push
 * sends everything).
 */
enum class ItemField {
    TITLE,
    NOTE,
    DONE,
    PICKED,
    DUE,
    LIST,
    ;

    companion object {
        val ALL: Set<ItemField> = setOf(TITLE, NOTE, DONE, PICKED, DUE, LIST)
    }
}

/**
 * One checklist entry inside a [TodoList]. [id] is local ("i-" + UUID);
 * [serverId] is the row id on the server, null until created there.
 * [doneAt] is epoch millis of the last completion, null when open. [picked]
 * is the in-progress state between open and done (a shopper put it in the
 * cart but did not check out yet); it is never true on a done item, and it
 * syncs as the server task's `percent_done`. [dueDay]
 * is a local epoch day. [dirtyFields] lists what changed since the last sync
 * ([ItemField.ALL] while never synced); [createAttempted] says a server create
 * was already tried (so a local delete must become a tombstone, not a silent
 * drop). [createAttemptedTitle] is the title that create actually sent, so an
 * adoption check can recognize the server row even after a local rename.
 * [createAttemptedAt] is when it was sent, which bounds what a delete may match.
 * [serverUpdated] is the server's opaque updated marker for conflict checks.
 * [labels] are the server's label titles (read-only, never pushed or marked
 * dirty).
 */
data class TodoItem(
    val id: String,
    val listId: String,
    val serverId: Long? = null,
    val title: String,
    val note: String = "",
    val labels: List<String> = emptyList(),
    val done: Boolean = false,
    val doneAt: Long? = null,
    val picked: Boolean = false,
    val dueDay: Long? = null,
    val created: Long,
    val updated: Long,
    val dirtyFields: Set<ItemField> = ItemField.ALL,
    val deleted: Boolean = false,
    val createAttempted: Boolean = false,
    val createAttemptedTitle: String = "",
    val createAttemptedAt: Long = 0L,
    val serverUpdated: String = "",
)

/**
 * The whole Lists feature state as stored in `lists.json` and synced. [failed]
 * lists ids of items the last sync could not push (kept to at most
 * [Lists.MAX_FAILED]).
 */
data class ListsState(
    val version: Int = 1,
    val serverKey: String = "",
    val lists: List<TodoList> = emptyList(),
    val items: List<TodoItem> = emptyList(),
    val lastSyncOk: Long? = null,
    val failed: List<String> = emptyList(),
)

/** JSON codec for [ListsState]. */
object ListsCodec {

    /** Full lossless encoding of [state]; every field round trips. */
    fun encode(state: ListsState): String {
        val root = JSONObject()
            .put("version", state.version)
            .put("serverKey", state.serverKey)
        val lists = JSONArray()
        for (l in state.lists) {
            lists.put(
                JSONObject()
                    .put("id", l.id)
                    .put("title", l.title)
                    .put("position", l.position)
                    .put("isInbox", l.isInbox)
                    .put("hexColor", l.hexColor)
                    .put("ownerName", l.ownerName)
                    .put("deleted", l.deleted)
                    .put("dirty", l.dirty)
                    .apply {
                        l.serverId?.let { put("serverId", it) }
                        l.parentServerId?.let { put("parentServerId", it) }
                    }
            )
        }
        val items = JSONArray()
        for (i in state.items) {
            items.put(
                JSONObject()
                    .put("id", i.id)
                    .put("listId", i.listId)
                    .put("title", i.title)
                    .put("note", i.note)
                    .put("done", i.done)
                    .put("created", i.created)
                    .put("updated", i.updated)
                    .put("deleted", i.deleted)
                    .put("createAttempted", i.createAttempted)
                    .put("createAttemptedTitle", i.createAttemptedTitle)
                    .put("createAttemptedAt", i.createAttemptedAt)
                    .put("serverUpdated", i.serverUpdated)
                    .apply {
                        i.serverId?.let { put("serverId", it) }
                        i.doneAt?.let { put("doneAt", it) }
                        if (i.picked) put("picked", true)
                        i.dueDay?.let { put("dueDay", it) }
                        if (i.labels.isNotEmpty()) put("labels", JSONArray(i.labels))
                        put("dirtyFields", JSONArray(i.dirtyFields.map { it.name }))
                    }
            )
        }
        root.put("lists", lists)
        root.put("items", items)
        state.lastSyncOk?.let { root.put("lastSyncOk", it) }
        if (state.failed.isNotEmpty()) root.put("failed", JSONArray(state.failed))
        return root.toString()
    }

    /**
     * Corrupt top-level input gives an empty state; a single bad list or item
     * is skipped; unknown fields are ignored.
     */
    fun decode(text: String): ListsState {
        if (text.isBlank()) return ListsState()
        return try {
            val root = JSONObject(text)
            val lists = ArrayList<TodoList>()
            val listsArray = root.optJSONArray("lists")
            if (listsArray != null) {
                for (i in 0 until listsArray.length()) {
                    try {
                        val o = listsArray.optJSONObject(i) ?: continue
                        val id = o.optString("id", "")
                        if (id.isEmpty()) continue
                        lists.add(
                            TodoList(
                                id = id,
                                serverId = o.optLongOrNull("serverId"),
                                parentServerId = o.optLongOrNull("parentServerId"),
                                title = o.optString("title", ""),
                                position = o.optInt("position", 0),
                                isInbox = o.optBoolean("isInbox", false),
                                hexColor = o.optString("hexColor", ""),
                                ownerName = o.optString("ownerName", ""),
                                deleted = o.optBoolean("deleted", false),
                                dirty = o.optBoolean("dirty", false),
                            )
                        )
                    } catch (_: Exception) {
                        // A single bad list is skipped.
                    }
                }
            }
            val items = ArrayList<TodoItem>()
            val itemsArray = root.optJSONArray("items")
            if (itemsArray != null) {
                for (i in 0 until itemsArray.length()) {
                    try {
                        val o = itemsArray.optJSONObject(i) ?: continue
                        val id = o.optString("id", "")
                        if (id.isEmpty()) continue
                        items.add(
                            TodoItem(
                                id = id,
                                listId = o.optString("listId", ""),
                                serverId = o.optLongOrNull("serverId"),
                                title = o.optString("title", ""),
                                note = o.optString("note", ""),
                                labels = decodeStrings(o.optJSONArray("labels")),
                                done = o.optBoolean("done", false),
                                doneAt = o.optLongOrNull("doneAt"),
                                picked = o.optBoolean("picked", false),
                                dueDay = o.optLongOrNull("dueDay"),
                                created = o.optLong("created", 0L),
                                updated = o.optLong("updated", 0L),
                                dirtyFields = decodeFields(o.optJSONArray("dirtyFields")),
                                deleted = o.optBoolean("deleted", false),
                                createAttempted = o.optBoolean("createAttempted", false),
                                createAttemptedTitle = o.optString("createAttemptedTitle", ""),
                                createAttemptedAt = o.optLong("createAttemptedAt", 0L),
                                serverUpdated = o.optString("serverUpdated", ""),
                            )
                        )
                    } catch (_: Exception) {
                        // A single bad item is skipped.
                    }
                }
            }
            ListsState(
                version = root.optInt("version", 1),
                serverKey = root.optString("serverKey", ""),
                lists = lists,
                items = items,
                lastSyncOk = root.optLongOrNull("lastSyncOk"),
                failed = decodeStrings(root.optJSONArray("failed")),
            )
        } catch (_: Exception) {
            ListsState()
        }
    }

    private fun JSONObject.optLongOrNull(name: String): Long? =
        if (has(name) && !isNull(name)) optLong(name) else null

    private fun decodeFields(array: JSONArray?): Set<ItemField> {
        if (array == null) return ItemField.ALL
        val fields = HashSet<ItemField>()
        for (i in 0 until array.length()) {
            val name = array.optString(i, "")
            val field = try {
                ItemField.valueOf(name)
            } catch (_: IllegalArgumentException) {
                null
            } ?: continue
            fields.add(field)
        }
        return fields
    }

    private fun decodeStrings(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { array.optString(it, "").takeIf { s -> s.isNotEmpty() } }
    }
}

/**
 * Pure list logic for the Lists feature; every function returns a NEW
 * [ListsState] (or a named result carrying one) and never mutates its input.
 *
 * Dirty-field rule for item mutations: an item whose [TodoItem.serverId] is
 * null has never been synced, so its dirty set stays [ItemField.ALL]; a synced
 * item accumulates only the fields that actually changed. Every applied item
 * mutation also stamps `updated = now`.
 */
object Lists {
    const val MAX_TITLE_CHARS = 300
    const val MAX_NOTE_CHARS = 2000
    const val MAX_FAILED = 20
    const val INBOX_TITLE = "Inbox"
    const val SHOPPING_TITLE = "Shopping"
    /** The ancestor title that marks its descendants as reusable checklists. */
    const val CHECKLIST_TITLE = "Checklists"
    private val WHITESPACE = Regex("""\s+""")

    /** [addMany]'s result: the new state, how many items it added and which titles already existed. */
    data class Added(val state: ListsState, val added: Int, val existing: List<String> = emptyList())

    /** Done and total items of one list, for the checklist meta and overview lines. */
    data class ItemCounts(val done: Int, val total: Int)

    /** [startOver]'s result: the new state and the exact items it unticked. */
    data class StartedOver(val state: ListsState, val unticked: List<TodoItem>)

    /** [checkout]'s result: the new state and the exact items it completed. */
    data class CheckedOut(val state: ListsState, val items: List<TodoItem>)

    /** [addList]'s result: the new state and the created list, or null when refused. */
    data class WithList(val state: ListsState, val list: TodoList?)

    /** One-line title: whitespace collapsed, capped at [MAX_TITLE_CHARS]. Empty if blank. */
    fun cleanTitle(text: String): String = text.trim().replace(WHITESPACE, " ").take(MAX_TITLE_CHARS).trim()

    /**
     * Adds an open item. Blank titles and unknown or deleted lists leave the
     * state as it is. A title that already exists in the list is NOT skipped
     * here (that is [addMany]'s job), and an existing done item is never
     * revived: reopening is an explicit action, not a side effect of adding.
     */
    fun addItem(state: ListsState, listId: String, title: String, now: Long, dueDay: Long? = null): ListsState {
        val cleaned = cleanTitle(title)
        if (cleaned.isEmpty()) return state
        val list = state.lists.firstOrNull { it.id == listId } ?: return state
        if (list.deleted) return state
        val item = TodoItem(
            id = "i-" + UUID.randomUUID().toString(),
            listId = listId,
            title = cleaned,
            dueDay = dueDay,
            created = now,
            updated = now,
        )
        return state.copy(items = state.items + item)
    }

    /**
     * Adds several items at once. Blank titles are skipped, as are titles that
     * already exist in the list case-insensitively in ANY state — open, picked
     * or done, including duplicates earlier in the batch; those titles are
     * reported in [Added.existing] so the caller can say why nothing was
     * added. Nothing is revived: a done match stays done until the user
     * explicitly reopens it (the composer's autocomplete offers exactly that).
     * [dueDay] is applied to every added item (used by the `:s`/`:n` capture).
     */
    fun addMany(state: ListsState, listId: String, titles: List<String>, now: Long, dueDay: Long? = null): Added {
        val list = state.lists.firstOrNull { it.id == listId }
        if (list == null || list.deleted) return Added(state, 0)
        val known = state.items
            .filter { it.listId == listId && !it.deleted }
            .mapTo(HashSet()) { it.title.lowercase() }
        val beforeBatch = HashSet(known)
        var updated = state
        var added = 0
        val existing = ArrayList<String>()
        for (raw in titles) {
            val cleaned = cleanTitle(raw)
            if (cleaned.isEmpty()) continue
            val key = cleaned.lowercase()
            if (!known.add(key)) {
                // A duplicate of an item that existed before the batch is
                // reported; a repeat inside the batch is skipped silently.
                if (key in beforeBatch && existing.none { it.equals(cleaned, ignoreCase = true) }) {
                    existing.add(cleaned)
                }
                continue
            }
            updated = addItem(updated, listId, cleaned, now, dueDay)
            added++
        }
        return Added(updated, added, existing)
    }

    /**
     * Marks [itemId] in progress ("picked"): it stays open but is shown apart
     * from the untouched items and can be checked out. A done, deleted,
     * unknown or already picked item is left alone.
     */
    fun pickItem(state: ListsState, itemId: String, now: Long): ListsState =
        setPicked(state, itemId, picked = true, now)

    /**
     * Returns a picked item to plain open. A done, deleted, unknown or not
     * picked item is left alone.
     */
    fun unpickItem(state: ListsState, itemId: String, now: Long): ListsState =
        setPicked(state, itemId, picked = false, now)

    private fun setPicked(state: ListsState, itemId: String, picked: Boolean, now: Long): ListsState {
        val index = state.items.indexOfFirst { it.id == itemId }
        if (index < 0) return state
        val item = state.items[index]
        if (item.deleted || item.done || item.picked == picked) return state
        val updated = item.copy(
            picked = picked,
            updated = now,
            dirtyFields = dirtyFor(item, ItemField.PICKED),
        )
        return state.copy(items = state.items.with(index, updated))
    }

    /**
     * Checks out: every picked, not-deleted item of [listId] becomes done at
     * [now]. The inverse of a checkout is reopening the items (or Undo, which
     * restores their snapshots), so nothing is deleted. The returned items
     * are the exact snapshot Undo must put back.
     */
    fun checkout(state: ListsState, listId: String, now: Long): CheckedOut {
        var updated = state
        val picked = state.items.filter { it.listId == listId && it.picked && !it.done && !it.deleted }
        val checkedOut = ArrayList<TodoItem>(picked.size)
        for (item in picked) {
            val index = updated.items.indexOfFirst { it.id == item.id }
            if (index < 0) continue
            val current = updated.items[index]
            if (current.deleted || current.done || !current.picked) continue
            var fields = dirtyFor(current, ItemField.PICKED)
            fields = dirtyFor(current.copy(dirtyFields = fields), ItemField.DONE)
            checkedOut.add(current)
            updated = updated.copy(
                items = updated.items.with(
                    index,
                    current.copy(
                        done = true,
                        doneAt = now,
                        picked = false,
                        updated = now,
                        dirtyFields = fields,
                    ),
                ),
            )
        }
        return CheckedOut(updated, checkedOut)
    }

    /**
     * Title suggestions for the quick-add composer: not-deleted items of
     * [listId] whose title matches [query] (exact first, then prefix, then
     * substring, ignoring case), one per title with an open item preferred over
     * a done one, at most [limit]. Done suggestions let the composer offer
     * "reopen this" instead of silently reviving a duplicate.
     */
    fun suggestions(state: ListsState, listId: String, query: String, limit: Int = 3): List<TodoItem> {
        val cleaned = cleanTitle(query)
        if (cleaned.isEmpty()) return emptyList()
        val q = cleaned.lowercase()
        val best = LinkedHashMap<String, Pair<Int, TodoItem>>()
        for (item in state.items) {
            if (item.listId != listId || item.deleted) continue
            val title = item.title.lowercase()
            val rank = when {
                title == q -> 0
                title.startsWith(q) -> 1
                title.contains(q) -> 2
                else -> continue
            }
            val prior = best[title]
            if (prior == null || rank < prior.first ||
                (rank == prior.first && prior.second.done && !item.done)
            ) {
                best[title] = rank to item
            }
        }
        return best.values
            .sortedWith(compareBy({ it.first }, { if (it.second.done) 1 else 0 }, { it.second.created }))
            .take(limit)
            .map { it.second }
    }

    /**
     * Flips done: sets [TodoItem.doneAt] when completing, clears it when
     * reopening. Completing a picked item clears the pick too (it is checked
     * out); reopening never picks it again.
     */
    fun toggleDone(state: ListsState, itemId: String, now: Long): ListsState {
        val index = state.items.indexOfFirst { it.id == itemId }
        if (index < 0) return state
        val item = state.items[index]
        if (item.deleted) return state
        val done = !item.done
        var fields = dirtyFor(item, ItemField.DONE)
        if (done && item.picked) fields = dirtyFor(item.copy(dirtyFields = fields), ItemField.PICKED)
        val updated = item.copy(
            done = done,
            doneAt = if (done) now else null,
            picked = if (done) false else item.picked,
            updated = now,
            dirtyFields = fields,
        )
        return state.copy(items = state.items.with(index, updated))
    }

    /**
     * Completes [itemId] only when it is currently open, so a repeated tap
     * (double tap) during the UI refresh cannot flip an already-done item back
     * open. A missing or deleted item is left alone.
     */
    fun markDoneOnce(state: ListsState, itemId: String, now: Long): ListsState {
        val open = state.items.any { it.id == itemId && !it.done && !it.deleted }
        return if (open) toggleDone(state, itemId, now) else state
    }

    /**
     * Reopens [itemId] only when it is currently done, so Undo reverses a
     * completion and never a later change (a re-tick or a delete) that landed
     * since the tap. A missing or deleted item is left alone.
     */
    fun undoDoneOnce(state: ListsState, itemId: String, now: Long): ListsState {
        val done = state.items.any { it.id == itemId && it.done && !it.deleted }
        return if (done) toggleDone(state, itemId, now) else state
    }

    /**
     * Edits title, note and due day in one call; only fields that actually
     * changed are marked dirty. A blank title keeps the old one; the note is
     * capped at [MAX_NOTE_CHARS].
     */
    fun edit(state: ListsState, itemId: String, title: String, note: String, dueDay: Long?, now: Long): ListsState {
        val index = state.items.indexOfFirst { it.id == itemId }
        if (index < 0) return state
        val item = state.items[index]
        if (item.deleted) return state
        val cleanedTitle = cleanTitle(title)
        val newTitle = if (cleanedTitle.isNotEmpty()) cleanedTitle else item.title
        val newNote = note.take(MAX_NOTE_CHARS)
        val newDue = dueDay
        var changed = false
        var fields = item.dirtyFields
        if (item.serverId != null) {
            fields = item.dirtyFields.toMutableSet()
            if (newTitle != item.title) {
                fields.add(ItemField.TITLE)
                changed = true
            }
            if (newNote != item.note) {
                fields.add(ItemField.NOTE)
                changed = true
            }
            if (newDue != item.dueDay) {
                fields.add(ItemField.DUE)
                changed = true
            }
        } else {
            changed = newTitle != item.title || newNote != item.note || newDue != item.dueDay
        }
        if (!changed) return state
        val updated = item.copy(
            title = newTitle,
            note = newNote,
            dueDay = newDue,
            updated = now,
            dirtyFields = fields,
        )
        return state.copy(items = state.items.with(index, updated))
    }

    /**
     * Moves an item to another list; the same list, an unknown list, a deleted
     * target list or a deleted item is unchanged.
     */
    fun moveItem(state: ListsState, itemId: String, listId: String, now: Long): ListsState {
        val index = state.items.indexOfFirst { it.id == itemId }
        if (index < 0) return state
        val item = state.items[index]
        if (item.deleted) return state
        if (item.listId == listId) return state
        val target = state.lists.firstOrNull { it.id == listId } ?: return state
        if (target.deleted) return state
        val updated = item.copy(
            listId = listId,
            updated = now,
            dirtyFields = dirtyFor(item, ItemField.LIST),
        )
        return state.copy(items = state.items.with(index, updated))
    }

    /**
     * Deletes an item. A never-synced local item (no server id and no create
     * attempt yet) is removed outright; anything the server may know about
     * becomes a tombstone the sync still has to push.
     */
    fun deleteItem(state: ListsState, itemId: String, now: Long): ListsState {
        val item = state.items.firstOrNull { it.id == itemId } ?: return state
        return if (item.serverId == null && !item.createAttempted) {
            state.copy(items = state.items.filterNot { it.id == itemId })
        } else {
            val index = state.items.indexOfFirst { it.id == itemId }
            state.copy(items = state.items.with(index, item.copy(deleted = true, updated = now)))
        }
    }

    /**
     * Puts a previous snapshot of an item back: replaces by id or re-adds it.
     * When the item still exists, the snapshot's content replaces the current
     * content but the server identity ([TodoItem.serverId],
     * [TodoItem.createAttempted], [TodoItem.serverUpdated]) stays as it is: the
     * server already knows the item, so a snapshot from before the sync must
     * not resurrect a stale server id. Dirty fields follow the usual rule —
     * [ItemField.ALL] for a never-synced item, otherwise the current dirty
     * set plus every field that differs between snapshot and current.
     *
     * The read-only labels are server-owned: when the item still exists the
     * current ones stay, whatever the snapshot carried.
     *
     * A row the current state no longer has (a sync removed it, or the server
     * deleted it) is re-added as a NEW item: no server id, no create attempt,
     * fully dirty — the snapshot's identity is worthless by now, and the
     * create path will give the item a fresh one.
     */
    fun restoreItem(state: ListsState, item: TodoItem, now: Long): ListsState {
        val index = state.items.indexOfFirst { it.id == item.id }
        if (index < 0) {
            return state.copy(
                items = state.items + item.copy(
                    serverId = null,
                    createAttempted = false,
                    serverUpdated = "",
                    dirtyFields = ItemField.ALL,
                    deleted = false,
                    updated = now,
                )
            )
        }
        val current = state.items[index]
        val diffFields = buildSet {
            if (item.title != current.title) add(ItemField.TITLE)
            if (item.note != current.note) add(ItemField.NOTE)
            if (item.done != current.done) add(ItemField.DONE)
            if (item.picked != current.picked) add(ItemField.PICKED)
            if (item.dueDay != current.dueDay) add(ItemField.DUE)
            if (item.listId != current.listId) add(ItemField.LIST)
        }
        val restored = item.copy(
            serverId = current.serverId,
            labels = current.labels,
            createAttempted = current.createAttempted,
            serverUpdated = current.serverUpdated,
            updated = now,
            dirtyFields = if (current.serverId == null) ItemField.ALL else current.dirtyFields + diffFields,
        )
        return state.copy(items = state.items.with(index, restored))
    }

    /**
     * Resets every done or picked, not-deleted item of [listId] to plain open
     * and marks the changed fields dirty so each reset reaches the server.
     * Nothing is deleted. The returned items are the exact snapshot Undo must
     * put back.
     */
    fun startOver(state: ListsState, listId: String, now: Long): StartedOver {
        val unticked = allItems(state, listId).filter { it.done || it.picked }
        var updated = state
        for (item in unticked) {
            val index = updated.items.indexOfFirst { it.id == item.id }
            if (index < 0) continue
            val current = updated.items[index]
            if (current.deleted || (!current.done && !current.picked)) continue
            var fields = current.dirtyFields
            if (current.done) fields = dirtyFor(current.copy(dirtyFields = fields), ItemField.DONE)
            if (current.picked) fields = dirtyFor(current.copy(dirtyFields = fields), ItemField.PICKED)
            updated = updated.copy(
                items = updated.items.with(
                    index,
                    current.copy(
                        done = false,
                        doneAt = null,
                        picked = false,
                        updated = now,
                        dirtyFields = fields,
                    ),
                ),
            )
        }
        return StartedOver(updated, unticked)
    }

    /**
     * Puts back exactly the items [unticked] from [startOver], each with its
     * ORIGINAL doneAt and pick. An item since ticked, picked, deleted or moved
     * out of its list is left alone. The changed fields are marked dirty so
     * Undo syncs too.
     */
    fun undoStartOver(state: ListsState, unticked: List<TodoItem>, now: Long): ListsState {
        val originals = unticked.associateBy { it.id }
        return state.copy(
            items = state.items.map { current ->
                val original = originals[current.id] ?: return@map current
                if (current.deleted || current.done || current.picked || current.listId != original.listId) {
                    return@map current
                }
                var fields = current.dirtyFields
                if (current.done != original.done) fields = dirtyFor(current.copy(dirtyFields = fields), ItemField.DONE)
                if (current.picked != original.picked) {
                    fields = dirtyFor(current.copy(dirtyFields = fields), ItemField.PICKED)
                }
                current.copy(
                    done = original.done,
                    doneAt = original.doneAt,
                    picked = original.picked,
                    updated = now,
                    dirtyFields = fields,
                )
            },
        )
    }

    /** Runs [deleteItem] on every done item of the list. */
    fun clearDone(state: ListsState, listId: String, now: Long): ListsState {
        val done = state.items.filter { it.listId == listId && it.done && !it.deleted }
        var updated = state
        for (item in done) {
            updated = deleteItem(updated, item.id, now)
        }
        return updated
    }

    /**
     * Adds a new local list. Refused (null list) when the title is blank or a
     * non-deleted list already has that title case-insensitively. The new list
     * goes last (`position = max + 1`) and is dirty, since only the local
     * device knows it.
     */
    fun addList(state: ListsState, title: String): WithList {
        val cleaned = cleanTitle(title)
        if (cleaned.isEmpty()) return WithList(state, null)
        if (state.lists.any { !it.deleted && it.title.equals(cleaned, ignoreCase = true) }) {
            return WithList(state, null)
        }
        val position = (state.lists.maxOfOrNull { it.position } ?: -1) + 1
        val list = TodoList(
            id = "l-" + UUID.randomUUID().toString(),
            title = cleaned,
            position = position,
            dirty = true,
        )
        return WithList(state.copy(lists = state.lists + list), list)
    }

    /**
     * Renames a list: same uniqueness rule as [addList]; marks it dirty. The
     * Inbox cannot be renamed.
     */
    fun renameList(state: ListsState, listId: String, title: String): ListsState {
        val cleaned = cleanTitle(title)
        if (cleaned.isEmpty()) return state
        val index = state.lists.indexOfFirst { it.id == listId }
        if (index < 0) return state
        val list = state.lists[index]
        if (list.isInbox) return state
        if (state.lists.any { !it.deleted && it.id != listId && it.title.equals(cleaned, ignoreCase = true) }) {
            return state
        }
        if (cleaned == list.title) return state
        val updated = list.copy(title = cleaned, dirty = true)
        return state.copy(lists = state.lists.with(index, updated))
    }

    /**
     * Deletes a list; refused for the Inbox. A local list (no server id) is
     * removed together with its never-synced items; its items the server may
     * already know (a server id or a create attempt) become tombstones the
     * sync still has to push. A synced list and its items all become
     * tombstones.
     */
    fun deleteList(state: ListsState, listId: String, now: Long): ListsState {
        val list = state.lists.firstOrNull { it.id == listId } ?: return state
        if (list.isInbox) return state
        return if (list.serverId == null) {
            state.copy(
                lists = state.lists.filterNot { it.id == listId },
                items = state.items.mapNotNull { item ->
                    when {
                        item.listId != listId -> item
                        item.serverId == null && !item.createAttempted -> null
                        else -> item.copy(deleted = true, updated = now)
                    }
                },
            )
        } else {
            state.copy(
                lists = state.lists.map { if (it.id == listId) it.copy(deleted = true) else it },
                items = state.items.map {
                    if (it.listId == listId && !it.deleted) it.copy(deleted = true, updated = now) else it
                },
            )
        }
    }

    /**
     * Puts a deleted list and its items back onto [state] by id, without
     * touching anything else. A list that still exists keeps the server
     * identity it has now ([TodoList.serverId], [TodoList.parentServerId] —
     * the parent is server-owned) and is marked dirty when its restored
     * content differs from the current one, ignoring the parent: a parent the
     * pull changed since the snapshot must not dirty the list. A list the
     * current state no longer has (a sync removed it, or the server deleted
     * it) is re-added as a NEW local list: no stale server id, not deleted,
     * dirty — the create path gives it a fresh identity. Every item goes through
     * [restoreItem], so items are re-added or un-tombstoned and synced items
     * keep their current server identity instead of a stale one from [items].
     */
    fun restoreList(state: ListsState, list: TodoList, items: List<TodoItem>, now: Long): ListsState {
        val index = state.lists.indexOfFirst { it.id == list.id }
        var updated = if (index < 0) {
            state.copy(lists = state.lists + list.copy(serverId = null, deleted = false, dirty = true))
        } else {
            val current = state.lists[index]
            val restored = list.copy(
                serverId = current.serverId,
                parentServerId = current.parentServerId,
                dirty = current.dirty || list.copy(parentServerId = current.parentServerId) != current,
            )
            state.copy(lists = state.lists.toMutableList().also { it[index] = restored })
        }
        for (item in items) {
            updated = restoreItem(updated, item, now)
        }
        return updated
    }

    /** The first non-deleted list titled [title] (case-insensitive), or null. */
    fun findListByTitle(state: ListsState, title: String): TodoList? {
        val cleaned = title.trim()
        if (cleaned.isEmpty()) return null
        return state.lists.firstOrNull { !it.deleted && it.title.equals(cleaned, ignoreCase = true) }
    }

    /** The Inbox: the non-deleted list marked isInbox, else one titled "Inbox". */
    fun inbox(state: ListsState): TodoList? {
        return state.lists.firstOrNull { !it.deleted && it.isInbox }
            ?: state.lists.firstOrNull { !it.deleted && it.title.equals(INBOX_TITLE, ignoreCase = true) }
    }

    /**
     * Creates the starting lists ("Inbox", "Shopping") — but only when the
     * state has no lists at all, so it runs exactly once.
     */
    fun seedIfEmpty(state: ListsState): ListsState {
        if (state.lists.isNotEmpty()) return state
        return state.copy(
            lists = listOf(
                TodoList(
                    id = "l-" + UUID.randomUUID().toString(),
                    title = INBOX_TITLE,
                    position = 0,
                    isInbox = true,
                    dirty = true,
                ),
                TodoList(
                    id = "l-" + UUID.randomUUID().toString(),
                    title = SHOPPING_TITLE,
                    position = 1,
                    dirty = true,
                ),
            )
        )
    }

    /**
     * The items a list screen shows: not deleted, untouched open items first
     * by creation time ascending, then picked (in-progress) items by creation
     * time ascending, then done items by completion time descending.
     */
    fun visibleItems(state: ListsState, listId: String): List<TodoItem> {
        val items = state.items.filter { it.listId == listId && !it.deleted }
        val open = items.filter { !it.done && !it.picked }.sortedBy { it.created }
        val picked = items.filter { !it.done && it.picked }.sortedBy { it.created }
        val done = items.filter { it.done }.sortedByDescending { it.doneAt ?: Long.MIN_VALUE }
        return open + picked + done
    }

    /** How many not-deleted items of the list are still open. */
    fun openCount(state: ListsState, listId: String): Int {
        return state.items.count { it.listId == listId && !it.deleted && !it.done }
    }

    /** How many not-deleted items of the list are picked (in progress). */
    fun pickedCount(state: ListsState, listId: String): Int {
        return state.items.count { it.listId == listId && !it.deleted && !it.done && it.picked }
    }

    /** Every not-deleted item of a list, in creation order regardless of done. */
    fun allItems(state: ListsState, listId: String): List<TodoItem> =
        state.items.filter { it.listId == listId && !it.deleted }.sortedBy { it.created }

    /** Done and total counts for the whole list, including done items. */
    fun itemCounts(state: ListsState, listId: String): ItemCounts {
        val items = allItems(state, listId)
        return ItemCounts(items.count { it.done }, items.size)
    }

    /**
     * True when [listId] has an ANCESTOR titled [CHECKLIST_TITLE] (trimmed,
     * ignoring case). The Checklists list itself and the Inbox are not
     * checklists; deleted lists are invisible, and the loop-safe [listTree]
     * keeps a broken parent chain from hanging.
     */
    fun isChecklist(state: ListsState, listId: String): Boolean {
        val list = state.lists.firstOrNull { it.id == listId && !it.deleted } ?: return false
        if (list.isInbox || inbox(state)?.id == list.id) return false
        fun under(node: ListTree, ancestors: List<TodoList>): Boolean {
            if (node.list.id == listId) {
                return ancestors.any { it.title.trim().equals(CHECKLIST_TITLE, ignoreCase = true) }
            }
            return node.children.any { under(it, ancestors + node.list) }
        }
        return listTree(state).any { under(it, emptyList()) }
    }

    /**
     * The server ids of the checklists among [projects], ascending. Only the
     * projects fetched for the current run are read: the title and parent that
     * decide membership come from this fetch, never from stale local state.
     */
    fun checklistProjectIds(projects: Collection<VikunjaProject>): List<Long> {
        val live = projects.filter { it.id > 0 }.distinctBy { it.id }
        val serverState = ListsState(
            lists = live.map { project ->
                TodoList(
                    id = "server-${project.id}",
                    serverId = project.id,
                    parentServerId = project.parentProjectId?.takeIf { it > 0 },
                    title = project.title,
                    position = project.position,
                )
            },
        )
        return live.filter { isChecklist(serverState, "server-${it.id}") }.map { it.id }.sorted()
    }

    /**
     * Local changes the server has not accepted yet: dirty or tombstoned lists,
     * and items with unsynced fields or a pending tombstone. Used for the
     * "N changes waiting" sync line.
     */
    fun pendingChanges(state: ListsState): Int {
        return state.lists.count { it.dirty || it.deleted } +
            state.items.count { it.dirtyFields.isNotEmpty() || it.deleted }
    }

    /**
     * One node of [listTree]: a non-deleted list and its non-deleted children.
     */
    data class ListTree(val list: TodoList, val children: List<ListTree>)

    /**
     * The tree of non-deleted lists: top-level lists in the display order (the
     * Inbox first, then by [TodoList.position], as the overview shows them),
     * each with its children at any depth, also in that order. A child is a
     * list whose [TodoList.parentServerId] equals another list's
     * [TodoList.serverId]; a list whose parent is unknown or deleted is
     * top-level, and so is every member of a parent cycle — the cycle unrolls
     * into a chain starting at its first list, so nothing loops and nothing
     * is lost.
     */
    fun listTree(state: ListsState): List<ListTree> {
        val lists = displayOrdered(state.lists.filterNot { it.deleted })
        val byServerId = HashMap<Long, TodoList>()
        for (l in lists) l.serverId?.let { byServerId[it] = l }
        val childrenOf = HashMap<Long, MutableList<TodoList>>()
        val roots = ArrayList<TodoList>()
        for (l in lists) {
            val parent = l.parentServerId?.let { byServerId[it] }
            if (parent != null) childrenOf.getOrPut(parent.serverId!!) { ArrayList() }.add(l)
            if (parent == null || parentChainLoopsTo(l, byServerId)) roots.add(l)
        }
        val emitted = HashSet<String>()
        fun node(list: TodoList): ListTree {
            emitted.add(list.id)
            val children = (childrenOf[list.serverId] ?: emptyList())
                .filterNot { it.id in emitted }
                .map { node(it) }
            return ListTree(list, children)
        }
        // Built one root at a time: a cycle member is also the child of the
        // previous root, so it may already be emitted when its turn comes.
        val built = ArrayList<ListTree>()
        for (root in roots) {
            if (root.id !in emitted) built.add(node(root))
        }
        return built
    }

    /** The overview's order: the Inbox first, then every other list by position. */
    private fun displayOrdered(lists: List<TodoList>): List<TodoList> {
        val inbox = lists.firstOrNull { it.isInbox }
            ?: lists.firstOrNull { it.title.equals(INBOX_TITLE, ignoreCase = true) }
        return listOfNotNull(inbox) + lists.filter { it.id != inbox?.id }.sortedBy { it.position }
    }

    /**
     * True when the parent chain from [list] loops back to it (a cycle
     * member). Ancestors that loop among themselves do not count: they become
     * roots themselves, and the chain reaches [list] through their children.
     */
    private fun parentChainLoopsTo(list: TodoList, byServerId: Map<Long, TodoList>): Boolean {
        val startId = list.serverId ?: return false
        var current: Long? = list.parentServerId
        val seen = HashSet<Long>()
        while (current != null) {
            if (current == startId) return true
            if (!seen.add(current)) return false
            current = byServerId[current]?.parentServerId
        }
        return false
    }

    /** Never-synced items keep the full dirty set; synced items add just [field]. */
    private fun dirtyFor(item: TodoItem, field: ItemField): Set<ItemField> {
        if (item.serverId == null) return ItemField.ALL
        return item.dirtyFields + field
    }

    private fun <T> List<T>.with(index: Int, value: T): List<T> {
        val result = toMutableList()
        result[index] = value
        return result
    }
}
