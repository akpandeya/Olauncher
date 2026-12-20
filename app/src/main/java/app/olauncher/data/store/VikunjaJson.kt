package app.olauncher.data.store

import app.olauncher.lists.ItemField
import app.olauncher.lists.TodoItem
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * One project of the user's Vikunja server, the fields the Lists feature
 * shows. [position] orders the projects; [isArchived] projects are dropped
 * by [VikunjaApi.projects]. [parentProjectId] is the server id of the parent
 * project, null when `parent_project_id` is 0 or absent (a top-level project);
 * it may name a project that is archived or otherwise not in the same read.
 */
data class VikunjaProject(
    val id: Long,
    val title: String,
    val hexColor: String,
    val ownerName: String,
    val position: Int,
    val isArchived: Boolean,
    val ownerId: Long = 0L,
    val parentProjectId: Long? = null,
)

/**
 * One task of the user's Vikunja server, the fields the Lists feature shows.
 * [doneAtMillis] and [dueDay] are null when unset — the server marks unset
 * timestamps with the zero date `"0001-01-01T00:00:00Z"`, which [VikunjaJson]
 * maps to null. [dueDay] is a local epoch day ([TodoItem.dueDay] matches);
 * [labels] are the label titles in server order ([TodoItem.labels] matches);
 * [createdMillis] and [updatedMillis] are epoch millis, [updatedRaw] the
 * server's opaque `updated` string for conflict checks. [percentDone] is the
 * server's progress fraction (0–1); a positive value on an open task is the
 * "picked" (in progress) state.
 */
data class VikunjaTask(
    val id: Long,
    val projectId: Long,
    val title: String,
    val description: String,
    val labels: List<String> = emptyList(),
    val done: Boolean,
    val doneAtMillis: Long?,
    val dueDay: Long?,
    val priority: Int,
    val createdMillis: Long?,
    val updatedMillis: Long?,
    val updatedRaw: String,
    val percentDone: Double = 0.0,
) {
    /** The in-progress state: some progress recorded but not done. */
    val picked: Boolean get() = !done && percentDone > 0.0
}

/** The signed-in user (`GET /api/v1/user`). */
data class VikunjaUser(
    val id: Long,
    val username: String,
    val name: String,
)

/**
 * Pure JSON codec for the Vikunja server's responses (captured fixtures in
 * `app/src/test/resources/vikunja/` are the truth), context-free and
 * unit-tested; the HTTP layer is [VikunjaApi]'s job.
 *
 * Time handling, per the server's conventions: the zero date
 * `"0001-01-01T00:00:00Z"` means "unset" and parses to null; every other
 * timestamp is RFC 3339 with an offset and optional nanoseconds. A due date
 * becomes the local date in the caller's [ZoneId] (an epoch day, exactly what
 * [TodoItem.dueDay] is), and writing a due day produces local midnight with
 * the zone's offset.
 */
object VikunjaJson {

    /** The server's sentinel for "no timestamp". */
    const val ZERO_TIME = "0001-01-01T00:00:00Z"

    /** The `percent_done` written for a picked (in progress) item. */
    const val PICKED_PERCENT = 0.5

    /**
     * Parses a project list body; null when the body is not a project array.
     * Entries with an id <= 0 (Favorites, saved filters) are pseudo projects:
     * they are skipped, not failed — one of them must not brick the read.
     */
    fun parseProjects(body: String): List<VikunjaProject>? {
        val array = jsonArrayOrNull(body) ?: return null
        val projects = ArrayList<VikunjaProject>(array.length())
        for (i in 0 until array.length()) {
            val project = array.optJSONObject(i)?.let { parseProject(it) } ?: continue
            projects.add(project)
        }
        return projects
    }

    /** Parses one project object (e.g. a create response); null when it is not a project. */
    fun parseProject(body: String): VikunjaProject? =
        jsonObjectOrNull(body)?.let { parseProject(it) }

    private fun parseProject(obj: JSONObject): VikunjaProject? {
        val id = obj.optLong("id")
        if (id <= 0) return null
        return VikunjaProject(
            id = id,
            title = obj.optString("title"),
            hexColor = obj.optString("hex_color"),
            ownerName = obj.optJSONObject("owner")?.let { owner ->
                val name = owner.optString("name")
                if (name.isNotBlank()) name else owner.optString("username")
            }.orEmpty(),
            position = obj.optInt("position"),
            isArchived = obj.optBoolean("is_archived", false),
            ownerId = obj.optJSONObject("owner")?.optLong("id") ?: 0L,
            parentProjectId = obj.optLong("parent_project_id").takeIf { it > 0L },
        )
    }

    /**
     * Parses a task list body; null when the body is not a task array or any
     * entry fails to parse — one broken task never silently shrinks the list.
     */
    fun parseTasks(body: String, zone: ZoneId = ZoneId.systemDefault()): List<VikunjaTask>? {
        val array = jsonArrayOrNull(body) ?: return null
        val tasks = ArrayList<VikunjaTask>(array.length())
        for (i in 0 until array.length()) {
            val task = array.optJSONObject(i)?.let { parseTask(it, zone) } ?: return null
            tasks.add(task)
        }
        return tasks
    }

    /** Parses one task object (a read, a create or an update response); null when it is not a task. */
    fun parseTask(body: String, zone: ZoneId = ZoneId.systemDefault()): VikunjaTask? =
        jsonObjectOrNull(body)?.let { parseTask(it, zone) }

    private fun parseTask(obj: JSONObject, zone: ZoneId): VikunjaTask? {
        val id = obj.optLong("id")
        if (id <= 0) return null
        val projectId = obj.optLong("project_id")
        if (projectId <= 0) return null
        if (!obj.has("title") || !obj.has("done") || !obj.has("due_date")) return null
        val doneRaw = obj.optString("done_at", ZERO_TIME)
        val doneAtMillis = parseInstant(doneRaw)
        if (doneAtMillis == null && isTimestampSet(doneRaw)) return null
        val dueRaw = obj.optString("due_date", ZERO_TIME)
        val dueDay = parseDueDay(dueRaw, zone)
        if (dueDay == null && isTimestampSet(dueRaw)) return null
        val createdRaw = obj.optString("created", ZERO_TIME)
        val createdMillis = parseInstant(createdRaw)
        if (createdMillis == null && isTimestampSet(createdRaw)) return null
        val updatedRaw = obj.optString("updated")
        val updatedMillis = parseInstant(updatedRaw)
        if (updatedMillis == null && isTimestampSet(updatedRaw)) return null
        return VikunjaTask(
            id = id,
            projectId = projectId,
            title = obj.optString("title"),
            description = obj.optString("description"),
            labels = parseLabels(obj),
            done = obj.optBoolean("done", false),
            doneAtMillis = doneAtMillis,
            dueDay = dueDay,
            priority = obj.optInt("priority"),
            createdMillis = createdMillis,
            updatedMillis = updatedMillis,
            updatedRaw = updatedRaw,
            percentDone = obj.optDouble("percent_done", 0.0),
        )
    }

    /** True when the text is a real timestamp, not absent/blank/the zero sentinel — a parse failure on it must fail. */
    private fun isTimestampSet(raw: String): Boolean = !raw.isNullOrBlank() && raw != ZERO_TIME

    /**
     * The task's label titles in server order: `labels` is null, absent, or a
     * list of objects with a `title`; blank titles and entries without a
     * usable object are dropped.
     */
    private fun parseLabels(obj: JSONObject): List<String> {
        val array = obj.optJSONArray("labels") ?: return emptyList()
        val labels = ArrayList<String>(array.length())
        for (i in 0 until array.length()) {
            val title = array.optJSONObject(i)?.optString("title").orEmpty()
            if (title.isNotBlank()) labels.add(title)
        }
        return labels
    }

    /** Parses the signed-in user; null when the body is not the user object. */
    fun parseUser(body: String): VikunjaUser? {
        val obj = jsonObjectOrNull(body) ?: return null
        val id = obj.optLong("id")
        val username = obj.optString("username")
        if (id == 0L || username.isBlank()) return null
        return VikunjaUser(id = id, username = username, name = obj.optString("name"))
    }

    /**
     * Parses an RFC 3339 timestamp (offset, optional nanoseconds) to epoch
     * millis; null for null/blank input, the zero date or an unparsable value.
     */
    fun parseInstant(text: String?): Long? {
        if (text.isNullOrBlank() || text == ZERO_TIME) return null
        return try {
            OffsetDateTime.parse(text).toInstant().toEpochMilli()
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Parses a due date to the local date in [zone], as an epoch day — the
     * type [TodoItem.dueDay] uses. Null for the zero date or unparsable input.
     */
    fun parseDueDay(text: String?, zone: ZoneId): Long? {
        if (text.isNullOrBlank() || text == ZERO_TIME) return null
        return try {
            OffsetDateTime.parse(text).toInstant().atZone(zone).toLocalDate().toEpochDay()
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Writes a due day as local midnight in [zone] with the zone's offset,
     * e.g. `2026-12-10T00:00:00+01:00` for Europe/Berlin — the server stores
     * an instant and the local date must survive the round trip.
     */
    fun writeDueDay(dueDay: Long, zone: ZoneId): String =
        LocalDate.ofEpochDay(dueDay).atStartOfDay(zone).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)

    /**
     * Builds the FULL task body `POST /api/v1/tasks/{id}` requires — that
     * endpoint is not partial: a missing field clears description, due_date
     * and priority — by starting from the server's task JSON and replacing
     * only the fields the local item changed. [dirtyFields] says what changed
     * since the last sync; a list move needs the new project's [projectId]
     * (the server row id of the item's list), passed by the caller.
     *
     * The server's `done_at`, `priority` and everything else stay untouched:
     * the server sets `done_at` itself when `done` flips. `percent_done` is
     * the exception that follows the local state: a dirty [ItemField.PICKED]
     * or [ItemField.DONE] writes it (half when picked, 0 otherwise, so a
     * reopen clears leftover progress). A null due day is written as the
     * server's zero-date sentinel. Returns null — never a
     * silently wrong update — when the server body is not the item's own task
     * object (`id` must match [TodoItem.serverId]) with all of
     * [MERGE_REQUIRED_FIELDS] present, or when a dirty [ItemField.LIST] move
     * has no positive [projectId] to move the task to.
     */
    fun mergeFields(
        serverTaskJson: String,
        item: TodoItem,
        dirtyFields: Set<ItemField>,
        zone: ZoneId = ZoneId.systemDefault(),
        projectId: Long? = null,
    ): String? {
        val server = jsonObjectOrNull(serverTaskJson) ?: return null
        val serverId = item.serverId ?: return null
        if (server.optLong("id") != serverId) return null
        MERGE_REQUIRED_FIELDS.forEach { if (!server.has(it)) return null }
        if (ItemField.TITLE in dirtyFields) server.put("title", item.title)
        if (ItemField.NOTE in dirtyFields) server.put("description", item.note)
        if (ItemField.DONE in dirtyFields) server.put("done", item.done)
        // The picked state is carried by the server's progress fraction: a
        // pick writes half, an unpick, a completion AND a reopen all write 0
        // (a reopen must clear leftover progress, or the next pull would read
        // it back as picked). Any other field edit keeps the server's value.
        if (ItemField.PICKED in dirtyFields || ItemField.DONE in dirtyFields) {
            server.put("percent_done", if (item.picked) PICKED_PERCENT else 0.0)
        }
        if (ItemField.DUE in dirtyFields) {
            server.put("due_date", item.dueDay?.let { writeDueDay(it, zone) } ?: ZERO_TIME)
        }
        if (ItemField.LIST in dirtyFields) {
            val target = projectId ?: return null
            if (target <= 0) return null
            server.put("project_id", target)
        }
        return server.toString()
    }

    /** The fields `POST /api/v1/tasks/{id}` clears when they are missing. */
    private val MERGE_REQUIRED_FIELDS = listOf("title", "description", "done", "due_date", "priority", "project_id")

    private fun jsonObjectOrNull(text: String): JSONObject? = try {
        JSONObject(text)
    } catch (e: JSONException) {
        null
    }

    private fun jsonArrayOrNull(text: String): JSONArray? = try {
        JSONArray(text)
    } catch (e: JSONException) {
        null
    }
}

/**
 * The API-token scopes the Lists feature asks the server for, intersected
 * with what the server's `/routes` table actually offers. [choose] returns
 * the permissions object for [VikunjaApi.createToken] — or null when a
 * hard-required scope is unavailable, in which case there is no point in
 * creating a half-privileged token:
 * `projects.read_all`, `tasks.read_all`, `tasks.create`, `tasks.update` and
 * `other.user`. Everything else (read_one, projects.create, tasks.delete) is
 * nice to have and silently dropped.
 *
 * [routesJson] is the raw body of `GET /api/v1/routes`: one object whose
 * groups (`projects`, `tasks`, `other`, …) map scope names to path/method
 * objects, as the captured fixture shows.
 */
object TokenPermissions {

    /** What the Lists feature asks for, per group. */
    private val REQUESTED = mapOf(
        "projects" to setOf("read_all", "read_one", "create", "update"),
        "tasks" to setOf("read_all", "read_one", "create", "update", "delete"),
        "other" to setOf("user"),
    )

    /** A token without any of these is useless to the Lists feature. */
    private val REQUIRED = listOf(
        "projects" to "read_all",
        "tasks" to "read_all",
        "tasks" to "create",
        "tasks" to "update",
        "other" to "user",
    )

    fun choose(routesJson: String): JSONObject? {
        val root = try {
            JSONObject(routesJson)
        } catch (e: JSONException) {
            return null
        }
        for ((group, name) in REQUIRED) {
            if (name !in offered(root, group)) return null
        }
        val permissions = JSONObject()
        for ((group, requested) in REQUESTED) {
            val available = offered(root, group)
            permissions.put(group, JSONArray(requested.filter { it in available }))
        }
        return permissions
    }

    /** The scope names the server's route table offers for one group. */
    private fun offered(root: JSONObject, group: String): Set<String> {
        val obj = root.optJSONObject(group) ?: return emptySet()
        val names = obj.names() ?: return emptySet()
        return (0 until names.length()).mapTo(HashSet()) { names.optString(it) }
    }
}
