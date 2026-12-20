package app.olauncher.data.store

import app.olauncher.lists.ItemField
import app.olauncher.lists.TodoItem
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VikunjaJsonTest {
    /** Key order independent form of a JSON value (the test org.json has no `similar`). */
    private fun canonical(value: Any?): Any? = when (value) {
        is JSONObject -> value.keys().asSequence().toList().associateWith { canonical(value.get(it)) }
        is JSONArray -> (0 until value.length()).map { canonical(value.get(it)) }
        else -> value
    }


    // ---- projects ----

    @Test
    fun `parseProjects reads the captured project list`() {
        val projects = VikunjaJson.parseProjects(fixtureBody("projects-list.json"))!!
        assertEquals(1, projects.size)
        val inbox = projects.single()
        assertEquals(7L, inbox.id)
        assertEquals("Inbox", inbox.title)
        assertEquals("", inbox.hexColor)
        assertEquals("probe-thumbline", inbox.ownerName)
        assertEquals(458752, inbox.position)
        assertFalse(inbox.isArchived)
    }

    @Test
    fun `parseProjects skips Favorites and saved filters instead of failing`() {
        val body = """
            [
              {"id": -1, "title": "Favorites", "hex_color": "", "owner": {"name": "probe-user"}, "position": 0, "is_archived": false},
              {"id": 0, "title": "Saved filter", "hex_color": "", "owner": {"name": "probe-user"}, "position": 1, "is_archived": false},
              {"id": 7, "title": "Errands", "hex_color": "", "owner": {"name": "probe-user"}, "position": 2, "is_archived": false}
            ]
        """.trimIndent()
        val projects = VikunjaJson.parseProjects(body)!!
        assertEquals(listOf(7L), projects.map { it.id })
        assertEquals("Errands", projects.single().title)
    }

    @Test
    fun `parseProjects reads parent_project_id and nulls the top-level zero`() {
        // Shaped like the captured projects-list.json: parent_project_id 0
        // means no parent.
        val body = """
            [
              {"id": 7, "title": "Inbox", "hex_color": "", "parent_project_id": 0,
               "owner": {"name": "", "username": "probe-user"}, "position": 0, "is_archived": false},
              {"id": 8, "title": "Child", "hex_color": "", "parent_project_id": 7,
               "owner": {"name": "", "username": "probe-user"}, "position": 1, "is_archived": false},
              {"id": 9, "title": "No field", "hex_color": "",
               "owner": {"name": "", "username": "probe-user"}, "position": 2, "is_archived": false}
            ]
        """.trimIndent()
        val byId = VikunjaJson.parseProjects(body)!!.associateBy { it.id }
        assertNull(byId[7L]!!.parentProjectId)
        assertEquals(7L, byId[8L]!!.parentProjectId)
        assertNull("an absent field is no parent either", byId[9L]!!.parentProjectId)
        // The captured fixture is a top-level project.
        assertNull(VikunjaJson.parseProjects(fixtureBody("projects-list.json"))!!.single().parentProjectId)
    }

    @Test
    fun `parseProjects rejects bodies that are not a project array`() {
        assertNull(VikunjaJson.parseProjects(""))
        assertNull(VikunjaJson.parseProjects("Service Unavailable"))
        assertNull(VikunjaJson.parseProjects(fixtureBody("error-401.json")))
        // A single project object parses on its own (create response).
        val created = VikunjaJson.parseProject(fixtureBody("project-create.json"))!!
        assertEquals(8L, created.id)
        assertEquals("Fixture Household", created.title)
        assertNull(VikunjaJson.parseTask(""))
        assertNull(VikunjaJson.parseTask(fixtureBody("error-401.json")))
    }

    // ---- tasks ----

    @Test
    fun `parseTasks reads the captured task list with zero dates as null`() {
        val tasks = VikunjaJson.parseTasks(fixtureBody("tasks-list.json"), ZONE)!!
        assertEquals(listOf(1L, 2L, 3L), tasks.map { it.id })
        val oatMilk = tasks[0]
        assertEquals(8L, oatMilk.projectId)
        assertEquals("Buy oat milk", oatMilk.title)
        assertEquals("", oatMilk.description)
        assertTrue(oatMilk.done)
        assertEquals(
            "done_at with an offset parses to epoch millis",
            Instant.parse("2026-12-02T22:23:57Z").toEpochMilli(),
            oatMilk.doneAtMillis,
        )
        assertNull("the zero date means no due date", oatMilk.dueDay)
        val plants = tasks[1]
        assertFalse(plants.done)
        assertNull("the zero date means no done timestamp", plants.doneAtMillis)
        val recycling = tasks[2]
        assertEquals("<p>blue bin</p>", recycling.description)
        assertEquals(2, recycling.priority)
        assertEquals(LocalDate.of(2026, 12, 11).toEpochDay(), recycling.dueDay)
        assertEquals(
            Instant.parse("2026-12-02T22:23:57Z").toEpochMilli(),
            recycling.updatedMillis,
        )
        assertEquals("2026-12-02T23:23:57+01:00", recycling.updatedRaw)
    }

    @Test
    fun `parseTask reads label titles in server order and drops blanks`() {
        // Shaped like the captured tasks-list.json, whose labels are null.
        assertEquals(emptyList<String>(), VikunjaJson.parseTasks(fixtureBody("tasks-list.json"), ZONE)!!.single { it.id == 1L }.labels)
        val base = JSONObject(fixtureBody("task-read-one.json"))
        base.put(
            "labels",
            JSONArray()
                .put(JSONObject().put("id", 4).put("title", "errands"))
                .put(JSONObject().put("id", 5).put("title", "Town"))
                .put(JSONObject().put("id", 6).put("title", "two  words"))
                .put(JSONObject().put("id", 7).put("title", "   "))
                .put(JSONObject().put("id", 8)),
        )
        assertEquals(
            listOf("errands", "Town", "two  words"),
            VikunjaJson.parseTask(base.toString(), ZONE)!!.labels,
        )
        // Null and absent labels mean none.
        assertEquals(emptyList<String>(), VikunjaJson.parseTask(base.put("labels", JSONObject.NULL).toString(), ZONE)!!.labels)
        base.remove("labels")
        assertEquals(emptyList<String>(), VikunjaJson.parseTask(base.toString(), ZONE)!!.labels)
    }

    @Test
    fun `nanosecond timestamps parse`() {
        val expected = Instant.parse("2026-12-02T22:23:57.498914901Z").toEpochMilli()
        assertEquals(expected, VikunjaJson.parseInstant("2026-12-02T22:23:57.498914901Z"))
        assertEquals(expected, VikunjaJson.parseInstant("2026-12-02T23:23:57.498914901+01:00"))
    }

    @Test
    fun `unset timestamps parse to null`() {
        assertNull(VikunjaJson.parseInstant(null))
        assertNull(VikunjaJson.parseInstant(""))
        assertNull(VikunjaJson.parseInstant("   "))
        assertNull(VikunjaJson.parseInstant(VikunjaJson.ZERO_TIME))
        assertNull(VikunjaJson.parseInstant("not a date"))
        assertNull(VikunjaJson.parseDueDay(VikunjaJson.ZERO_TIME, ZONE))
        assertNull(VikunjaJson.parseDueDay(null, ZONE))
    }

    @Test
    fun `dueDay is the local date in the injected zone`() {
        // Synthetic task: due 2026-12-10T23:00:00Z — a different calendar day in Tokyo than in UTC.
        val taskJson = """{"id":9,"title":"zoned","project_id":8,"due_date":"2026-12-10T23:00:00Z","done":false}"""
        val inUtc = VikunjaJson.parseTask(taskJson, ZoneId.of("UTC"))!!
        assertEquals(LocalDate.of(2026, 12, 10).toEpochDay(), inUtc.dueDay)
        val inTokyo = VikunjaJson.parseTask(taskJson, ZoneId.of("Asia/Tokyo"))!!
        assertEquals(LocalDate.of(2026, 12, 11).toEpochDay(), inTokyo.dueDay)
        // The captured task: 08:30+01:00 is 2026-12-11 in Berlin and in UTC.
        val recycling = VikunjaJson.parseTask(fixtureBody("task-read-after-full-update.json"), ZONE)!!
        assertEquals(LocalDate.of(2026, 12, 11).toEpochDay(), recycling.dueDay)
    }

    @Test
    fun `a due day is written as local midnight with the zone offset`() {
        val day = LocalDate.of(2026, 12, 10).toEpochDay()
        assertEquals("2026-12-10T00:00:00+01:00", VikunjaJson.writeDueDay(day, ZONE))
        assertEquals("2026-12-10T00:00:00Z", VikunjaJson.writeDueDay(day, ZoneId.of("UTC")))
        // Round trip in the same zone.
        assertEquals(day, VikunjaJson.parseDueDay(VikunjaJson.writeDueDay(day, ZONE), ZONE))
        // And the written instant reads back as a different local day in a far-west zone.
        val farWest = ZoneId.of("Etc/GMT+12")
        assertEquals(
            LocalDate.of(2026, 12, 9).toEpochDay(),
            VikunjaJson.parseDueDay(VikunjaJson.writeDueDay(day, ZONE), farWest),
        )
    }

    @Test
    fun `parseUser reads the captured user`() {
        val user = VikunjaJson.parseUser(fixtureBody("user.json"))!!
        assertEquals(3L, user.id)
        assertEquals("probe-thumbline", user.username)
        assertEquals("", user.name)
        assertNull(VikunjaJson.parseUser(""))
        assertNull(VikunjaJson.parseUser("[]"))
        assertNull(VikunjaJson.parseUser("""{"id":0,"username":"x"}"""))
        assertNull(VikunjaJson.parseUser("""{"id":3,"username":" "}"""))
    }

    @Test
    fun `parseTask reads percent_done as picked progress`() {
        val open = VikunjaJson.parseTask(
            """{"id":5,"project_id":7,"title":"Potato","done":false,"due_date":"0001-01-01T00:00:00Z","percent_done":0.5}""",
        )!!
        assertEquals(0.5, open.percentDone, 0.0)
        assertTrue(open.picked)
        val done = VikunjaJson.parseTask(
            """{"id":5,"project_id":7,"title":"Potato","done":true,"due_date":"0001-01-01T00:00:00Z","percent_done":1}""",
        )!!
        assertFalse("a done task is never picked", done.picked)
        val plain = VikunjaJson.parseTask(
            """{"id":5,"project_id":7,"title":"Potato","done":false,"due_date":"0001-01-01T00:00:00Z"}""",
        )!!
        assertEquals(0.0, plain.percentDone, 0.0)
        assertFalse(plain.picked)
    }

    // ---- mergeFields: POST /tasks/{id} is not partial ----

    @Test
    fun `mergeFields replaces only the dirty fields and keeps the full server object`() {
        val server = fixtureBody("task-read-one.json")
        val item = TodoItem(
            id = "i-1",
            listId = "l-1",
            serverId = 1,
            title = "Buy oat milk and bread",
            note = "two cartons, one bread",
            done = true,
            dueDay = LocalDate.of(2026, 12, 12).toEpochDay(),
            created = 1,
            updated = 2,
            dirtyFields = ItemField.ALL,
        )
        val merged = JSONObject(VikunjaJson.mergeFields(server, item, ItemField.ALL, ZONE, projectId = 7L)!!)
        // The changed fields are replaced…
        assertEquals("Buy oat milk and bread", merged.getString("title"))
        assertEquals("two cartons, one bread", merged.getString("description"))
        assertEquals(true, merged.getBoolean("done"))
        assertEquals("2026-12-12T00:00:00+01:00", merged.getString("due_date"))
        assertEquals(7L, merged.getLong("project_id"))
        // …and the rest of the server object survives intact.
        assertEquals(1L, merged.getLong("id"))
        assertEquals(3, merged.getInt("priority"))
        assertEquals("#1", merged.getString("identifier"))
        assertEquals("0001-01-01T00:00:00Z", merged.getString("done_at"))
        assertEquals("2026-12-02T23:23:56+01:00", merged.getString("created"))
        assertTrue(merged.has("subscription"))
    }

    @Test
    fun `mergeFields touches nothing outside the dirty fields`() {
        val server = fixtureBody("task-read-one.json")
        val item = TodoItem(
            id = "i-1",
            listId = "l-1",
            serverId = 1,
            title = "local title",
            note = "local note",
            done = true,
            dueDay = null,
            created = 1,
            updated = 2,
            dirtyFields = ItemField.ALL,
        )
        val onlyTitle = JSONObject(VikunjaJson.mergeFields(server, item, setOf(ItemField.TITLE), ZONE)!!)
        assertEquals("local title", onlyTitle.getString("title"))
        assertEquals("the description stays the server's when NOTE is not dirty", "<p>two cartons</p>", onlyTitle.getString("description"))
        assertFalse("done stays the server's when DONE is not dirty", onlyTitle.getBoolean("done"))
        assertEquals("2026-12-10T10:00:00+01:00", onlyTitle.getString("due_date"))
        assertEquals(8L, onlyTitle.getLong("project_id"))

        val onlyDue = JSONObject(VikunjaJson.mergeFields(server, item, setOf(ItemField.DUE), ZONE)!!)
        assertNull("a null due day is written as the server's zero-date sentinel", VikunjaJson.parseDueDay(onlyDue.getString("due_date"), ZONE))
        assertEquals(VikunjaJson.ZERO_TIME, onlyDue.getString("due_date"))

        val onlyDone = JSONObject(VikunjaJson.mergeFields(server, item, setOf(ItemField.DONE), ZONE)!!)
        assertTrue(onlyDone.getBoolean("done"))
        assertEquals("done_at is the server's business", "0001-01-01T00:00:00Z", onlyDone.getString("done_at"))
        assertEquals("title unchanged", "Buy oat milk", onlyDone.getString("title"))

        val onlyList = JSONObject(VikunjaJson.mergeFields(server, item, setOf(ItemField.LIST), ZONE, projectId = 7L)!!)
        assertEquals(7L, onlyList.getLong("project_id"))
        assertEquals("title unchanged", "Buy oat milk", onlyList.getString("title"))

        // A list move without a resolvable project id must fail, not silently keep the old list.
        assertNull(VikunjaJson.mergeFields(server, item, setOf(ItemField.LIST), ZONE, projectId = null))
    }

    @Test
    fun `mergeFields carries the picked state as percent_done`() {
        val server = fixtureBody("task-read-one.json")
        fun item(picked: Boolean, done: Boolean = false) = TodoItem(
            id = "i-1",
            listId = "l-1",
            serverId = 1,
            title = "Buy oat milk",
            done = done,
            picked = picked,
            created = 1,
            updated = 2,
            dirtyFields = setOf(ItemField.PICKED),
        )
        val picked = JSONObject(VikunjaJson.mergeFields(server, item(picked = true), setOf(ItemField.PICKED), ZONE)!!)
        assertEquals(VikunjaJson.PICKED_PERCENT, picked.getDouble("percent_done"), 0.0)
        val unpicked = JSONObject(VikunjaJson.mergeFields(server, item(picked = false), setOf(ItemField.PICKED), ZONE)!!)
        assertEquals(0.0, unpicked.getDouble("percent_done"), 0.0)
        // A checkout (DONE dirty, no PICKED) also leaves no progress behind.
        val checkedOut = JSONObject(
            VikunjaJson.mergeFields(server, item(picked = false, done = true), setOf(ItemField.DONE), ZONE)!!,
        )
        assertEquals(0.0, checkedOut.getDouble("percent_done"), 0.0)
        // Reopening a done item must clear leftover progress, or the next
        // pull would read it back as picked.
        val reopened = JSONObject(
            VikunjaJson.mergeFields(server, item(picked = false, done = false), setOf(ItemField.DONE), ZONE)!!,
        )
        assertEquals(0.0, reopened.getDouble("percent_done"), 0.0)
        // Any other field edit keeps the server's progress.
        val withProgress = JSONObject(server).put("percent_done", 0.4).toString()
        val titleOnly = JSONObject(
            VikunjaJson.mergeFields(withProgress, item(picked = true), setOf(ItemField.TITLE), ZONE)!!,
        )
        assertEquals(0.4, titleOnly.getDouble("percent_done"), 0.0)
    }

    @Test
    fun `a list move without a positive project id fails instead of silently keeping the old list`() {
        val server = fixtureBody("task-read-one.json")
        val item = TodoItem(id = "i-1", listId = "l-1", serverId = 1, title = "x", created = 1, updated = 2)
        assertNull(VikunjaJson.mergeFields(server, item, setOf(ItemField.LIST), ZONE, projectId = null))
        assertNull(VikunjaJson.mergeFields(server, item, setOf(ItemField.LIST), ZONE, projectId = 0L))
        assertNull(VikunjaJson.mergeFields(server, item, setOf(ItemField.LIST), ZONE, projectId = -3L))
        // With a valid id the move is written.
        val moved = JSONObject(VikunjaJson.mergeFields(server, item, setOf(ItemField.LIST), ZONE, projectId = 7L)!!)
        assertEquals(7L, moved.getLong("project_id"))
        // Other dirty fields are unaffected by the rule.
        assertNotNull(VikunjaJson.mergeFields(server, item, setOf(ItemField.TITLE), ZONE, projectId = null))
    }

    @Test
    fun `mergeFields fails unless the server object is the item's own task with every full-update field`() {
        val server = fixtureBody("task-read-one.json")
        val item = TodoItem(id = "i-1", listId = "l-1", serverId = 1, title = "x", created = 1, updated = 2)
        // A different server row is not the item's task.
        assertNull(VikunjaJson.mergeFields(server, item.copy(serverId = 2), ItemField.ALL, ZONE))
        // Neither is a task that has not been created on the server yet.
        assertNull(VikunjaJson.mergeFields(server, item.copy(serverId = null), ItemField.ALL, ZONE))
        // Missing any field POST /tasks/{id} would clear fails the merge.
        for (field in listOf("title", "description", "done", "due_date", "priority", "project_id")) {
            val broken = JSONObject(server)
            broken.remove(field)
            assertNull("missing $field must fail", VikunjaJson.mergeFields(broken.toString(), item, ItemField.ALL, ZONE))
        }
    }

    @Test
    fun `parseTask fails unless project_id title done and due_date are present`() {
        val base = JSONObject(fixtureBody("task-read-one.json"))
        assertNull(VikunjaJson.parseTask(base.put("project_id", 0).toString(), ZONE))
        assertNull(VikunjaJson.parseTask(base.put("project_id", -8).toString(), ZONE))
        for (field in listOf("title", "done", "due_date")) {
            val broken = JSONObject(fixtureBody("task-read-one.json"))
            broken.remove(field)
            assertNull("missing $field must fail", VikunjaJson.parseTask(broken.toString(), ZONE))
        }
    }

    @Test
    fun `a set date that fails to parse fails the task and the task list, never silently null`() {
        val base = fixtureBody("task-read-one.json")
        assertNull(VikunjaJson.parseTask(JSONObject(base).put("due_date", "not a date").toString(), ZONE))
        assertNull(VikunjaJson.parseTask(JSONObject(base).put("done_at", "2026-13-45").toString(), ZONE))
        assertNull(VikunjaJson.parseTask(JSONObject(base).put("created", "garbage").toString(), ZONE))
        assertNull(VikunjaJson.parseTask(JSONObject(base).put("updated", "2026-99-99").toString(), ZONE))
        // The zero sentinel stays "unset"; the task itself still parses.
        assertNull(VikunjaJson.parseTask(JSONObject(base).put("due_date", VikunjaJson.ZERO_TIME).toString(), ZONE)!!.dueDay)
        // A missing due_date key is not the zero sentinel: the field must be present.
        val absent = JSONObject(base)
        absent.remove("due_date")
        assertNull(VikunjaJson.parseTask(absent.toString(), ZONE))

        // And one broken task fails the whole list — it must not shrink silently.
        val broken = JSONObject(base).put("id", 4).put("due_date", "garbage")
        val list = JSONArray().put(JSONObject(base)).put(broken).toString()
        assertNull(VikunjaJson.parseTasks(list, ZONE))
    }

    @Test
    fun `mergeFields rejects a server body that is not the task object`() {
        val item = TodoItem(id = "i-1", listId = "l-1", title = "x", created = 1, updated = 2)
        assertNull(VikunjaJson.mergeFields("not json", item, ItemField.ALL, ZONE))
        assertNull(VikunjaJson.mergeFields("[]", item, ItemField.ALL, ZONE))
    }

    // ---- TokenPermissions ----

    @Test
    fun `choose intersects the requested scopes with the captured route table`() {
        val chosen = TokenPermissions.choose(fixtureBody("routes.json"))!!
        val captured = JSONObject(fixtureText("token-create.json"))
            .getJSONObject("request")
            .getJSONObject("body")
            .getJSONObject("permissions")
        assertEquals(canonical(captured), canonical(chosen))
    }

    @Test
    fun `choose drops optional scopes the server does not offer`() {
        val routes = JSONObject(fixtureBody("routes.json"))
        routes.getJSONObject("tasks").remove("delete")
        routes.getJSONObject("projects").remove("create")
        val chosen = TokenPermissions.choose(routes.toString())!!
        assertEquals(
            setOf("read_all", "read_one", "update"),
            chosen.getJSONArray("projects").let { a -> (0 until a.length()).map { a.getString(it) } }.toSet(),
        )
        assertEquals(
            setOf("read_all", "read_one", "create", "update"),
            chosen.getJSONArray("tasks").let { a -> (0 until a.length()).map { a.getString(it) } }.toSet(),
        )
        assertEquals(listOf("user"), chosen.getJSONArray("other").let { a -> (0 until a.length()).map { a.getString(it) } })
    }

    @Test
    fun `choose gives null when a required scope is unavailable`() {
        val base = JSONObject(fixtureBody("routes.json"))
        listOf(
            "projects" to "read_all",
            "tasks" to "read_all",
            "tasks" to "create",
            "tasks" to "update",
            "other" to "user",
        ).forEach { (group, scope) ->
            val routes = JSONObject(base.toString())
            routes.getJSONObject(group).remove(scope)
            assertNull("missing $group.$scope must give null", TokenPermissions.choose(routes.toString()))
        }
        assertNull(TokenPermissions.choose("not json"))
        assertNull(TokenPermissions.choose("[]"))
    }

    // ---- fixtures ----

    private fun fixtureText(name: String): String =
        javaClass.classLoader!!.getResourceAsStream("vikunja/$name")!!.bufferedReader().use { it.readText() }

    private fun fixtureBody(name: String): String =
        JSONObject(fixtureText(name)).getJSONObject("response").get("body").toString()

    companion object {
        private val ZONE: ZoneId = ZoneId.of("Europe/Berlin")
    }
}
