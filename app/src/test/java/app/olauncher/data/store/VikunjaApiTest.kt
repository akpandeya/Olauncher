package app.olauncher.data.store

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VikunjaApiTest {

    @Test
    fun `login posts the credentials to the captured route and keeps the jwt out of every string`() = runBlocking {
        val api = canned(Response(200, fixtureBody("login-ok.json"))).api
        val result = api.login(" probe-thumbline ", "s3cret-pass")
        result as LoginResult.Ok
        assertEquals(JSONObject(fixtureBody("login-ok.json")).optString("token"), result.jwt)
        val connection = api.connections.single()
        assertEquals("$BASE/api/v1/login", connection.url.toString())
        assertEquals("POST", connection.requestMethod)
        assertNull("login must not send a token", connection.getRequestProperty("Authorization"))
        assertEquals("application/json", connection.getRequestProperty("Content-Type"))
        assertEquals("application/json", connection.getRequestProperty("Accept"))
        assertEquals(15_000, connection.connectTimeout)
        assertEquals(20_000, connection.readTimeout)
        assertFalse("redirects are never followed", connection.instanceFollowRedirects)
        val sent = JSONObject(connection.writtenBody())
        assertEquals("probe-thumbline", sent.getString("username"))
        assertEquals("s3cret-pass", sent.getString("password"))
        assertEquals(1, connection.disconnects)
        assertTrue(result.toString(), result.toString().contains("[redacted]"))
        assertFalse(result.toString(), result.toString().contains(result.jwt))
    }

    @Test
    fun `login maps the captured statuses to their kinds`() = runBlocking {
        assertEquals(
            LoginResult.InvalidCredentials,
            canned(Response(403, fixtureBody("login-wrong-password.json"))).api.login("probe", "nope"),
        )
        assertEquals(LoginResult.TotpRequired, canned(Response(412, """{"message":"totp"}""")).api.login("probe", "nope"))
        assertEquals(LoginResult.RateLimited, canned(Response(429, "slow down")).api.login("probe", "nope"))
        assertEquals(LoginResult.ServerError(500), canned(Response(500, "boom")).api.login("probe", "nope"))
        assertEquals(
            "a 2xx body without a token is a ServerError, not a half login",
            LoginResult.ServerError(200),
            canned(Response(200, """{"error":"no token"}""")).api.login("probe", "nope"),
        )
        val failed = canned(fail = IOException("unreachable"))
        val result = failed.api.login("probe", "nope")
        result as LoginResult.NetworkError
        assertEquals("IOException", result.exceptionClass)
        // No error result carries a credential.
        listOf<LoginResult>(
            LoginResult.InvalidCredentials,
            LoginResult.TotpRequired,
            LoginResult.RateLimited,
            LoginResult.ServerError(500),
            LoginResult.NetworkError("IOException"),
        ).forEach { error -> assertFalse(error.toString(), error.toString().contains(TEST_TOKEN)) }
    }

    @Test
    fun `a sent passcode the server rejects is TotpInvalid, TotpRequired only when none was sent`() {
        val invalidPasscode = """{"code":4012,"message":"invalid totp passcode"}"""
        assertEquals(LoginResult.TotpInvalid, api().decodeLogin(400, invalidPasscode, totpPasscode = "123456"))
        assertEquals(
            "a 412 after a sent passcode is a rejected second factor too",
            LoginResult.TotpInvalid,
            api().decodeLogin(412, """{"message":"totp"}""", totpPasscode = "123456"),
        )
        // None sent: TotpRequired, as before.
        assertEquals(LoginResult.TotpRequired, api().decodeLogin(412, """{"message":"totp"}"""))
        assertEquals(LoginResult.TotpRequired, api().decodeLogin(400, invalidPasscode))
    }

    @Test
    fun `login with a passcode the server rejects reports TotpInvalid`() = runBlocking {
        assertEquals(
            LoginResult.TotpInvalid,
            canned(Response(400, """{"message":"Invalid TOTP passcode."}""")).api.login("probe", "nope", totpPasscode = "123456"),
        )
        assertEquals(
            LoginResult.TotpRequired,
            canned(Response(412, """{"message":"totp enabled"}""")).api.login("probe", "nope"),
        )
    }

    @Test
    fun `login sends the optional totp passcode as totp_passcode`() = runBlocking {
        val api = canned(Response(200, fixtureBody("login-ok.json"))).api
        val result = api.login("probe", "s3cret-pass", totpPasscode = "  123456  ")
        result as LoginResult.Ok
        val sent = JSONObject(api.connections.single().writtenBody())
        assertEquals("123456", sent.getString("totp_passcode"))

        // A blank passcode is not sent at all.
        val plain = canned(Response(200, fixtureBody("login-ok.json"))).api
        plain.login("probe", "s3cret-pass", totpPasscode = "   ")
        assertFalse(JSONObject(plain.connections.single().writtenBody()).has("totp_passcode"))
    }

    @Test
    fun `the 412 and the invalid-passcode error both map to TotpRequired`() {
        assertEquals(LoginResult.TotpRequired, api().decodeLogin(412, """{"message":"totp enabled"}"""))
        assertEquals(
            "Vikunja answers a wrong passcode with its invalid-passcode error, not the 412",
            LoginResult.TotpRequired,
            api().decodeLogin(400, """{"code":4012,"message":"invalid totp passcode"}"""),
        )
        assertEquals(
            "the mapping is case-insensitive on the body text",
            LoginResult.TotpRequired,
            api().decodeLogin(403, """{"message":"Invalid TOTP passcode."}"""),
        )
        // Without the invalid-passcode body the statuses keep their usual kinds.
        assertEquals(LoginResult.ServerError(400), api().decodeLogin(400, """{"message":"unauthorized"}"""))
        assertEquals(LoginResult.ServerError(400), api().decodeLogin(400, null))
    }

    @Test
    fun `routes fetches the captured table under the user jwt`() = runBlocking {
        val api = canned(Response(200, fixtureBody("routes.json"))).api
        val result = api.routes(TEST_JWT)
        result as VResult.Ok
        assertEquals(200, result.status)
        assertEquals(fixtureBody("routes.json"), result.body)
        val connection = api.connections.single()
        assertEquals("$BASE/api/v1/routes", connection.url.toString())
        assertEquals("GET", connection.requestMethod)
        assertEquals("Bearer $TEST_JWT", connection.getRequestProperty("Authorization"))
        assertEquals("", connection.writtenBody())
        assertEquals(1, connection.disconnects)
    }

    @Test
    fun `createToken sends exactly the captured request shape`() = runBlocking {
        val routes = fixtureBody("routes.json")
        val permissions = TokenPermissions.choose(routes)!!
        val api = canned(Response(201, fixtureBody("token-create.json"))).api
        val result = api.createToken(TEST_JWT, "probe-thumbline", "2026-12-03T22:23:41Z", permissions)
        result as VResult.Ok
        assertEquals(201, result.status)
        val sent = JSONObject(api.connections.single().writtenBody())
        val captured = JSONObject(fixtureText("token-create.json")).getJSONObject("request").getJSONObject("body")
        assertEquals(canonical(captured), canonical(sent))
        assertEquals("Bearer $TEST_JWT", api.connections.single().getRequestProperty("Authorization"))
    }

    @Test
    fun `a token echoed in a response body is scrubbed before it leaves the api`() = runBlocking {
        val api = canned(Response(200, """{"tasks":[],"note":"Invalid token $TEST_TOKEN revoked"}""")).api
        val result = api.user(TEST_TOKEN)
        result as VResult.Ok
        val body = result.body ?: ""
        assertTrue(body, !body.contains(TEST_TOKEN))
        assertTrue(body, body.contains("[redacted]"))
        // And Ok's toString never carries a body that could hold one.
        assertTrue(result.toString(), !result.toString().contains(TEST_TOKEN))
    }

    @Test
    fun `user parses the captured body and maps 401 to Unauthorized`() = runBlocking {
        val api = canned(Response(200, fixtureBody("user.json"))).api
        val result = api.user(TEST_TOKEN)
        result as VResult.Ok
        val user = VikunjaJson.parseUser(result.body!!)!!
        assertEquals(3L, user.id)
        assertEquals("probe-thumbline", user.username)
        assertEquals(
            VResult.Unauthorized,
            canned(Response(401, fixtureBody("user-without-other-user-scope.json"))).api.user(TEST_TOKEN),
        )
    }

    @Test
    fun `projects follow the captured pagination and drop archived projects`() = runBlocking {
        // One archived project rides along on page 1; the server reports two pages.
        val page1 = JSONArray(fixtureBody("projects-list-page1-per1.json"))
        page1.put(JSONObject().put("id", 99).put("title", "Old").put("is_archived", true))
        val api = cannedQueue(
            listOf(
                Response(200, page1.toString(), totalPages = "2"),
                Response(200, fixtureBody("projects-list-page2-per1.json"), totalPages = "2"),
            ),
        )
        val result = api.projects(TEST_TOKEN)
        result as VResult.Ok
        val projects = VikunjaJson.parseProjects(result.body!!)!!
        assertEquals(listOf(7L, 8L), projects.map { it.id })
        assertFalse("the archived project is dropped", projects.any { it.isArchived })
        assertEquals(2, api.connections.size)
        assertTrue(api.connections[0].url.toString().contains("$BASE/api/v1/projects?page=1&per_page=50"))
        assertTrue(api.connections[1].url.toString().contains("$BASE/api/v1/projects?page=2&per_page=50"))
        assertEquals("Bearer $TEST_TOKEN", api.connections[0].getRequestProperty("Authorization"))
    }

    @Test
    fun `tasks use the captured filter and combine all pages`() = runBlocking {
        val api = cannedQueue(
            listOf(
                Response(200, fixtureBody("tasks-list-filtered-page1-per2.json"), totalPages = "2"),
                Response(200, fixtureBody("tasks-list-filtered-page2-per2.json"), totalPages = "2"),
            ),
        )
        val result = api.tasks(TEST_TOKEN)
        result as VResult.Ok
        assertEquals(listOf(1L, 2L, 3L), VikunjaJson.parseTasks(result.body!!, ZONE)!!.map { it.id })
        val url = api.connections[0].url.toString()
        assertTrue(url.startsWith("$BASE/api/v1/tasks?page=1&per_page=50&filter="))
        assertTrue(url, url.contains("filter=done+%3D+false+%7C%7C+done_at+%3E+now-30d"))
        assertTrue(api.connections[1].url.toString().contains("page=2"))
    }

    @Test
    fun `a total-pages claim beyond the cap fails before the second page`() = runBlocking {
        val api = canned(Response(200, """[{"id":1}]""", totalPages = "99")).api
        val result = api.tasks(TEST_TOKEN)
        assertEquals(VResult.Http(200), result)
        assertEquals("no page 2 is fetched for a hopeless claim", 1, api.connections.size)
    }

    @Test
    fun `a claim of exactly the cap pages is followed in full`() = runBlocking {
        val api = canned(Response(200, """[{"id":1}]""", totalPages = "${VikunjaApi.MAX_PAGES}")).api
        val result = api.tasks(TEST_TOKEN)
        result as VResult.Ok
        assertEquals(VikunjaApi.MAX_PAGES, api.connections.size)
    }

    @Test
    fun `paging without a usable total-pages header fails instead of returning partial data`() = runBlocking {
        val missing = canned(Response(200, """[{"id":1}]""")).api
        assertEquals(VResult.Http(200), missing.projects(TEST_TOKEN))
        assertEquals(1, missing.connections.size)
        val unparseable = canned(Response(200, """[{"id":1}]""", totalPages = "soon")).api
        assertEquals(VResult.Http(200), unparseable.projects(TEST_TOKEN))
        assertEquals(1, unparseable.connections.size)
    }

    @Test
    fun `a page entry that is not a json object fails the whole fetch`() = runBlocking {
        val api = canned(Response(200, """[{"id":7,"title":"Inbox"},"garbage"]""", totalPages = "1")).api
        assertEquals(VResult.Http(200), api.projects(TEST_TOKEN))
        assertEquals(1, api.connections.size)
    }

    @Test
    fun `Raw's toString carries the shape but never the body`() {
        val raw = VikunjaApi.Raw(200, "secret body with $TEST_TOKEN", 3)
        val printed = raw.toString()
        assertTrue(printed, printed.contains("status=200"))
        assertTrue(printed, printed.contains("totalPages=3"))
        assertTrue(printed, printed.contains("bodyChars="))
        assertFalse(printed, printed.contains("secret"))
        assertFalse(printed, printed.contains(TEST_TOKEN))
    }

    @Test
    fun `an interrupted paging loop aborts instead of returning partial data`() = runBlocking {
        val api = HookedApi { Thread.currentThread().interrupt() }
        // runInterruptible reports the interrupt as a cancellation: no result at all.
        val thrown = runCatching { api.tasks(TEST_TOKEN) }.exceptionOrNull()
        assertTrue("expected a cancellation, got $thrown", thrown is CancellationException)
        assertEquals("page 3 is never fetched", 2, api.connections.size)
        assertFalse("the interrupt never reaches the caller's thread", Thread.currentThread().isInterrupted)
    }

    @Test
    fun `a network error is not reported once the caller is cancelled`() = runBlocking {
        var caller: Job? = null
        val api = HookedApi {
            caller?.cancel()
            Thread.currentThread().interrupt()
        }
        val outcome = CompletableDeferred<Throwable?>()
        // LAZY: the caller job is captured before the coroutine runs at all,
        // so the hook cannot fire before `caller` is set.
        val child = launch(start = CoroutineStart.LAZY) {
            outcome.complete(runCatching { api.tasks(TEST_TOKEN) }.exceptionOrNull())
        }
        caller = child
        child.start()
        child.join()
        val thrown = outcome.await()
        assertTrue(
            "cancellation must win over a network error, got $thrown",
            thrown is CancellationException,
        )
    }

    @Test
    fun `a server that reports zero total pages is fetched once`() = runBlocking {
        val api = canned(Response(200, fixtureBody("tasks-list-page-past-end.json"), totalPages = "0")).api
        val result = api.tasks(TEST_TOKEN)
        result as VResult.Ok
        assertEquals(1, api.connections.size)
        assertEquals("[]", result.body)
    }

    @Test
    fun `getTask maps the captured 200 and 404 bodies`() = runBlocking {
        val api = canned(Response(200, fixtureBody("task-read-one.json"))).api
        val result = api.getTask(TEST_TOKEN, 1L)
        result as VResult.Ok
        val task = VikunjaJson.parseTask(result.body!!, ZONE)!!
        assertEquals(1L, task.id)
        assertEquals("Buy oat milk", task.title)
        assertEquals(
            VResult.NotFound,
            canned(Response(404, fixtureBody("task-read-deleted.json"))).api.getTask(TEST_TOKEN, 2L),
        )
    }

    @Test
    fun `createTask sends only the set fields, the due day as local midnight`() = runBlocking {
        val api = canned(Response(201, fixtureBody("task-create.json"))).api
        val dueDay = LocalDate.of(2026, 12, 10).toEpochDay()
        api.createTask(TEST_TOKEN, projectId = 8L, title = "Buy oat milk", description = "<p>two cartons</p>", dueDay = dueDay)
        val sent = JSONObject(api.connections.single().writtenBody())
        assertEquals("Buy oat milk", sent.getString("title"))
        assertEquals("<p>two cartons</p>", sent.getString("description"))
        assertEquals("2026-12-10T00:00:00+01:00", sent.getString("due_date"))
        assertEquals("$BASE/api/v1/projects/8/tasks", api.connections.single().url.toString())
        assertEquals("PUT", api.connections.single().requestMethod)

        // A minimal create matches the captured minimal request body exactly.
        val minimal = canned(Response(201, fixtureBody("task-create-minimal.json"))).api
        minimal.createTask(TEST_TOKEN, projectId = 8L, title = "Water plants")
        val minimalSent = JSONObject(minimal.connections.single().writtenBody())
        val captured = JSONObject(fixtureText("task-create-minimal.json")).getJSONObject("request").getJSONObject("body")
        assertEquals(canonical(captured), canonical(minimalSent))
    }

    @Test
    fun `updateTask posts the full body to the captured route`() = runBlocking {
        val api = canned(Response(200, fixtureBody("task-read-after-full-update.json"))).api
        val body = """{"id":3,"title":"Take out recycling","done":true,"project_id":8}"""
        val result = api.updateTask(TEST_TOKEN, 3L, body)
        result as VResult.Ok
        assertEquals("$BASE/api/v1/tasks/3", api.connections.single().url.toString())
        assertEquals("POST", api.connections.single().requestMethod)
        assertEquals(body, api.connections.single().writtenBody())
    }

    @Test
    fun `deleteTask labels its empty request as JSON`() = runBlocking {
        // Android labels an unlabelled DELETE as a form post, which Vikunja answers with 415.
        val api = canned(Response(204)).api
        api.deleteTask(TEST_TOKEN, 2L)
        val connection = api.connections.single()
        assertEquals("DELETE", connection.requestMethod)
        assertEquals("application/json", connection.getRequestProperty("Content-Type"))
        assertEquals("", connection.writtenBody())
    }

    @Test
    fun `deleteTask counts the captured 200 and a 404 as success`() = runBlocking {
        assertEquals(
            VResult.Ok::class,
            canned(Response(200, fixtureBody("task-delete.json"))).api.deleteTask(TEST_TOKEN, 2L)::class,
        )
        assertEquals(
            VResult.Ok::class,
            canned(Response(404, fixtureBody("task-read-deleted.json"))).api.deleteTask(TEST_TOKEN, 2L)::class,
        )
        assertEquals(
            VResult.Unauthorized,
            canned(Response(401, fixtureBody("error-401.json"))).api.deleteTask(TEST_TOKEN, 2L),
        )
        assertEquals(
            VResult.Http(500),
            canned(Response(500, "boom")).api.deleteTask(TEST_TOKEN, 2L),
        )
    }

    @Test
    fun `statuses map to Unauthorized NotFound Http and Network for every api call`() = runBlocking {
        assertEquals(VResult.Unauthorized, canned(Response(401, fixtureBody("error-401.json"))).api.routes(TEST_JWT))
        assertEquals(VResult.NotFound, canned(Response(404, fixtureBody("error-404.json"))).api.getTask(TEST_TOKEN, 9L))
        assertEquals(VResult.Http(503), canned(Response(503, "down")).api.user(TEST_TOKEN))
        val failed = canned(fail = IOException("unreachable"))
        val result = failed.api.tasks(TEST_TOKEN)
        result as VResult.Network
        assertEquals("IOException", result.exceptionClass)
        assertFalse(result.toString(), result.toString().contains(TEST_TOKEN))
        // A redirect is answered, never followed: the token must not ride to another host.
        assertEquals(VResult.Http(302), canned(Response(302, "", totalPages = null)).api.user(TEST_TOKEN))
    }

    @Test
    fun `base URLs get the same normalisation as the German client`() {
        assertThrows(IllegalArgumentException::class.java) { VikunjaApi("http://todo.example.com") }
        assertThrows(IllegalArgumentException::class.java) { VikunjaApi("not a url at all") }
        assertThrows(IllegalArgumentException::class.java) { VikunjaApi("   ") }
        assertEquals("https://todo.example.com", GermanWebBaseUrl.normalize("https://todo.example.com/"))
        assertEquals("https://todo.example.com:8443", GermanWebBaseUrl.normalize("todo.example.com:8443/api"))
    }

    // ---- fakes ----

    /** One canned response, served to every connection the api opens. */
    private data class Response(
        val status: Int = 200,
        val body: String = "",
        val totalPages: String? = null,
    )

    private inner class Canned(
        private val responses: List<Response>,
        private val fail: IOException? = null,
    ) {
        val api: RecordingApi = RecordingApi()

        inner class RecordingApi : VikunjaApi(BASE, ZONE) {
            val connections = mutableListOf<FakeVikunjaConnection>()

            override fun openConnection(url: URL): HttpURLConnection {
                val connection = FakeVikunjaConnection(url)
                connection.index = connections.size
                connections += connection
                val failure = fail
                if (failure != null) {
                    connection.failResponseCodeWith = failure
                } else {
                    val response = responses.getOrElse(connection.index) { responses.last() }
                    connection.status = response.status
                    connection.body = response.body
                    response.totalPages?.let { connection.headers[VikunjaApi.TOTAL_PAGES_HEADER] = it }
                }
                return connection
            }
        }
    }

    private fun canned(response: Response = Response(), fail: IOException? = null): Canned =
        Canned(listOf(response), fail)

    /** A plain api for the context-free decoders ([VikunjaApi.decodeLogin]); no network. */
    private fun api(): VikunjaApi = VikunjaApi(BASE, ZONE)

    /**
     * A two-page server whose second page's connection runs [onSecondPage]
     * when asked for its status — for interrupting or cancelling mid-paging.
     */
    private class HookedApi(private val onSecondPage: () -> Unit) : VikunjaApi(BASE, ZONE) {
        val connections = mutableListOf<FakeVikunjaConnection>()

        override fun openConnection(url: URL): HttpURLConnection = FakeVikunjaConnection(url).apply {
            connections += this
            status = 200
            body = """[{"id":1}]"""
            headers[VikunjaApi.TOTAL_PAGES_HEADER] = "3"
            if (connections.size == 2) onResponseCode = onSecondPage
        }
    }

    private fun cannedQueue(responses: List<Response>) = Canned(responses).api

    /** Key order independent form of a JSON value (the test org.json has no `similar`). */
    private fun canonical(value: Any?): Any? = when (value) {
        is JSONObject -> value.keys().asSequence().toList().associateWith { canonical(value.get(it)) }
        is JSONArray -> (0 until value.length()).map { canonical(value.get(it)) }
        else -> value
    }

    private fun fixtureText(name: String): String =
        javaClass.classLoader!!.getResourceAsStream("vikunja/$name")!!.bufferedReader().use { it.readText() }

    private fun fixtureBody(name: String): String =
        JSONObject(fixtureText(name)).getJSONObject("response").get("body").toString()

    companion object {
        private const val BASE = "https://todo.example.com"
        private val ZONE: ZoneId = ZoneId.of("Europe/Berlin")

        /** Obviously synthetic user-JWT from the login exchange, never a real one. */
        private const val TEST_JWT = "jwt_test_token_0001"

        /** Obviously synthetic `tk_` API token, never a real one. */
        private const val TEST_TOKEN = "tk_test_api_token_0001"
    }
}

/** Canned exchange standing in for the network: no sockets in unit tests. */
private class FakeVikunjaConnection(url: URL) : HttpURLConnection(url) {

    /** Counts connections so a queue of canned responses can be served in order. */
    var index: Int = 0

    var status: Int = 200
    var body: String = ""
    val headers = mutableMapOf<String, String>()

    /** Makes [getResponseCode] fail like an unreachable server. */
    var failResponseCodeWith: IOException? = null

    /** Runs when [getResponseCode] is asked, before the canned answer. */
    var onResponseCode: (() -> Unit)? = null

    var disconnects: Int = 0
        private set

    private val out = ByteArrayOutputStream()

    override fun connect() {}

    private var fakeMethod: String = "GET"

    override fun setRequestMethod(method: String?) {
        fakeMethod = method ?: "GET"
    }

    override fun getRequestMethod(): String = fakeMethod

    override fun disconnect() {
        disconnects++
    }

    override fun usingProxy(): Boolean = false

    override fun getOutputStream(): OutputStream = out

    override fun getResponseCode(): Int {
        onResponseCode?.invoke()
        failResponseCodeWith?.let { throw it }
        return status
    }

    override fun getHeaderField(name: String?): String? = name?.lowercase()?.let { headers[it] }

    override fun getInputStream(): InputStream {
        if (status !in 200..399) throw IOException("HTTP $status")
        return ByteArrayInputStream(body.toByteArray(Charsets.UTF_8))
    }

    override fun getErrorStream(): InputStream? =
        if (status in 200..399) null else ByteArrayInputStream(body.toByteArray(Charsets.UTF_8))

    fun writtenBody(): String = out.toString("UTF-8")
}
