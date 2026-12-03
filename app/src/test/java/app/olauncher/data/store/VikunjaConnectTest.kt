package app.olauncher.data.store

import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Context-free sign-in flow against canned results: no network, no
 * Android, and only the synthetic host todo.example.com and synthetic
 * usernames — nothing real, this is a public repo.
 */
class VikunjaConnectTest {

    private val now = Instant.parse("2026-12-02T23:23:41Z").toEpochMilli()

    // ---- fakes ----

    private class FakeApi(
        var loginResult: LoginResult = LoginResult.Ok("jwt_test_token_0001"),
        var routesResult: VResult = VResult.Ok(200, routesJson()),
        var createTokenResult: VResult = VResult.Ok(201, tokenJson("tk_test_api_token_0001", 2)),
    ) : VikunjaConnectApi {
        val logins = ArrayList<Pair<String, String?>>() // (baseUrl, totp)
        var routesBase: String? = null
        var createTokenCall: Triple<String, String, String>? = null // (baseUrl, title, expiresAt)
        var lastPermissions: JSONObject? = null

        override suspend fun login(baseUrl: String, username: String, password: String, totpPasscode: String?): LoginResult {
            logins += baseUrl to totpPasscode
            return loginResult
        }

        override suspend fun routes(baseUrl: String, jwt: String): VResult {
            routesBase = baseUrl
            return routesResult
        }

        override suspend fun createToken(baseUrl: String, jwt: String, title: String, expiresAt: String, permissions: JSONObject): VResult {
            createTokenCall = Triple(baseUrl, title, expiresAt)
            lastPermissions = permissions
            return createTokenResult
        }
    }

    private class FakeStorage : VikunjaConnectStorage {
        val calls = ArrayList<String>()
        var credential: VikunjaCredential? = null
        var baseUrl: String? = null
        var lapsedCleared = false
        var serverKey: String? = null

        override fun saveCredential(credential: VikunjaCredential) {
            calls += "saveCredential"
            this.credential = credential
        }

        override fun saveBaseUrl(baseUrl: String) {
            calls += "saveBaseUrl"
            this.baseUrl = baseUrl
        }

        override fun clearLapsed() {
            calls += "clearLapsed"
            lapsedCleared = true
        }

        override fun onSignIn(serverKey: String) {
            calls += "onSignIn"
            this.serverKey = serverKey
        }
    }

    // ---- the happy path ----

    @Test
    fun `the flow signs in, picks the scopes and saves a one-year device token`() = runBlocking {
        val api = FakeApi()
        val storage = FakeStorage()
        val result = VikunjaConnect(api, storage).connect(
            serverAddress = "todo.example.com",
            username = " probe-user ",
            password = "probe-pass",
            totpPasscode = null,
            deviceModel = "Test Model",
            now = now,
        )
        val connected = result as ConnectResult.Connected
        assertEquals("probe-user", connected.username)
        assertEquals("todo.example.com", connected.host)
        assertEquals("todo.example.com|probe-user", connected.serverKey)
        // The address was normalised before any call.
        assertEquals("https://todo.example.com", api.logins.single().first)
        assertNull(api.logins.single().second)
        assertEquals("https://todo.example.com", api.routesBase)
        val (base, title, expiresAt) = api.createTokenCall!!
        assertEquals("https://todo.example.com", base)
        assertEquals("Thumbline (Test Model)", title)
        assertEquals(
            Instant.ofEpochMilli(now).plus(java.time.Duration.ofDays(365)).truncatedTo(ChronoUnit.SECONDS).toString(),
            expiresAt,
        )
        // The permissions are exactly what the route table allows.
        assertEquals(setOf("read_all", "read_one", "create", "update"), api.scopes("projects"))
        assertEquals(setOf("read_all", "read_one", "create", "update", "delete"), api.scopes("tasks"))
        assertEquals(setOf("user"), api.scopes("other"))
        // The pairing is complete: credential, base URL, lapsed cleared, key set.
        assertEquals("tk_test_api_token_0001", storage.credential?.token)
        assertEquals("probe-user", storage.credential?.username)
        assertEquals(2L, storage.credential?.tokenId)
        assertEquals("https://todo.example.com", storage.baseUrl)
        assertTrue(storage.lapsedCleared)
        assertEquals("todo.example.com|probe-user", storage.serverKey)
    }

    @Test
    fun `a full address with scheme and path is normalised to the bare https host`() = runBlocking {
        val api = FakeApi()
        val result = VikunjaConnect(api, FakeStorage()).connect(
            serverAddress = "https://todo.example.com/api/v1",
            username = "probe-user",
            password = "probe-pass",
            totpPasscode = null,
            deviceModel = "Test Model",
            now = now,
        )
        assertTrue(result is ConnectResult.Connected)
        assertEquals("https://todo.example.com", api.logins.single().first)
    }

    // ---- the fixed failures ----

    @Test
    fun `an address the https rule rejects stops before any call`() = runBlocking {
        val api = FakeApi()
        val storage = FakeStorage()
        val result = VikunjaConnect(api, storage).connect(
            "http://todo.example.com", "probe-user", "probe-pass", null, "Test Model", now,
        )
        assertEquals(ConnectResult.InvalidAddress, result)
        assertTrue(api.logins.isEmpty())
        assertNull(storage.credential)
    }

    @Test
    fun `wrong credentials, rate limits, server errors and dead networks map to their own results`() = runBlocking {
        val cases = listOf(
            LoginResult.InvalidCredentials to ConnectResult.InvalidCredentials,
            LoginResult.RateLimited to ConnectResult.RateLimited,
            LoginResult.ServerError(500) to ConnectResult.ServerError(500),
            LoginResult.NetworkError("IOException") to ConnectResult.NetworkError,
        )
        for ((loginResult, expected) in cases) {
            val api = FakeApi(loginResult = loginResult)
            val storage = FakeStorage()
            val result = VikunjaConnect(api, storage).connect(
                "todo.example.com", "probe-user", "probe-pass", null, "Test Model", now,
            )
            assertEquals("login $loginResult", expected, result)
            assertNull("nothing is saved on a failed sign-in", storage.credential)
        }
    }

    @Test
    fun `a totp challenge is answered by a retry that sends the code`() = runBlocking {
        val api = FakeApi(loginResult = LoginResult.TotpRequired)
        val connect = VikunjaConnect(api, FakeStorage())
        val first = connect.connect("todo.example.com", "probe-user", "probe-pass", null, "Test Model", now)
        assertEquals(ConnectResult.TotpRequired, first)
        // The revealed code field: the retry sends it with the credentials.
        api.loginResult = LoginResult.Ok("jwt_test_token_0001")
        val second = connect.connect("todo.example.com", "probe-user", "probe-pass", "123456", "Test Model", now)
        assertTrue(second is ConnectResult.Connected)
        assertEquals("123456", api.logins.last().second)
    }

    @Test
    fun `a rejected passcode re-asks for the second factor like a required one`() = runBlocking {
        val api = FakeApi(loginResult = LoginResult.TotpInvalid)
        val storage = FakeStorage()
        val result = VikunjaConnect(api, storage).connect(
            "todo.example.com", "probe-user", "probe-pass", "123456", "Test Model", now,
        )
        assertEquals(ConnectResult.TotpRequired, result)
        assertNull("nothing is saved on a rejected code", storage.credential)
    }

    @Test
    fun `the server key lowercases the username and the state resets before the pairing is saved`() = runBlocking {
        val api = FakeApi()
        val storage = FakeStorage()
        val result = VikunjaConnect(api, storage).connect(
            "todo.example.com", "Probe-User", "probe-pass", null, "Test Model", now,
        )
        val connected = result as ConnectResult.Connected
        // One key per account, whatever case it was signed in under.
        assertEquals("todo.example.com|probe-user", connected.serverKey)
        assertEquals("Probe-User", storage.credential?.username)
        // The lists state is reset BEFORE the credential, base URL or lapsed
        // flag exist, so no run can sync against the new pairing while the
        // old account's server ids are still set.
        assertEquals(listOf("onSignIn", "saveCredential", "saveBaseUrl", "clearLapsed"), storage.calls)
    }

    @Test
    fun `a server without the needed scopes is refused before a token is created`() = runBlocking {
        val routes = JSONObject()
            .put("projects", JSONObject().put("read_all", JSONObject()))
            .put("tasks", JSONObject().put("read_all", JSONObject()).put("create", JSONObject()))
            .put("other", JSONObject().put("user", JSONObject()))
        // tasks.update is missing: no point in a half-privileged token.
        val api = FakeApi(routesResult = VResult.Ok(200, routes.toString()))
        val storage = FakeStorage()
        val result = VikunjaConnect(api, storage).connect(
            "todo.example.com", "probe-user", "probe-pass", null, "Test Model", now,
        )
        assertEquals(ConnectResult.NoPermissions, result)
        assertNull(api.createTokenCall)
        assertNull(storage.credential)
    }

    @Test
    fun `route and token failures map to server or network errors`() = runBlocking {
        for ((result, expected) in listOf(
            VResult.Http(500) to ConnectResult.ServerError(500),
            VResult.Network("IOException") to ConnectResult.NetworkError,
            VResult.Unauthorized to ConnectResult.ServerError(401),
        )) {
            val api = FakeApi(routesResult = result)
            val outcome = VikunjaConnect(api, FakeStorage()).connect(
                "todo.example.com", "probe-user", "probe-pass", null, "Test Model", now,
            )
            assertEquals("routes $result", expected, outcome)
        }
        for ((result, expected) in listOf(
            VResult.Http(503) to ConnectResult.ServerError(503),
            VResult.Network("IOException") to ConnectResult.NetworkError,
        )) {
            val api = FakeApi(createTokenResult = result)
            val storage = FakeStorage()
            val outcome = VikunjaConnect(api, storage).connect(
                "todo.example.com", "probe-user", "probe-pass", null, "Test Model", now,
            )
            assertEquals("createToken $result", expected, outcome)
            assertNull(storage.credential)
        }
    }

    @Test
    fun `a token body without the tk_ prefix is rejected, not half-saved`() = runBlocking {
        val api = FakeApi(createTokenResult = VResult.Ok(201, tokenJson("not_a_vikunja_token", 2)))
        val storage = FakeStorage()
        val result = VikunjaConnect(api, storage).connect(
            "todo.example.com", "probe-user", "probe-pass", null, "Test Model", now,
        )
        assertEquals(ConnectResult.ServerError(201), result)
        assertNull(storage.credential)
        assertNull(storage.serverKey)
    }

    @Test
    fun `no result or storage carries the password`() {
        // The flow's results are all fixed values or simple ids; nothing
        // embeds the password. This is structural: the password only ever
        // appears as an argument of VikunjaConnectApi.login.
        val result = ConnectResult.Connected("probe-user", "todo.example.com", "todo.example.com|probe-user")
        assertFalse(result.toString().contains("probe-pass"))
        val errors = listOf<ConnectResult>(
            ConnectResult.InvalidAddress,
            ConnectResult.InvalidCredentials,
            ConnectResult.TotpRequired,
            ConnectResult.RateLimited,
            ConnectResult.NoPermissions,
            ConnectResult.ServerError(500),
            ConnectResult.NetworkError,
        )
        errors.forEach { assertFalse(it.toString().contains("probe-pass")) }
        val credential = VikunjaCredential("tk_test_api_token_0001", "probe-user", 2)
        assertFalse(credential.toString().contains("probe-pass"))
    }

    // ---- canned bodies ----

    private fun FakeApi.scopes(group: String): Set<String> {
        val array = lastPermissions?.optJSONArray(group) ?: return emptySet()
        return (0 until array.length()).mapTo(HashSet()) { array.optString(it) }
    }
}

// Top level so the nested fake can build its default bodies.
private fun tokenJson(token: String, id: Long): String =
    JSONObject().put("id", id).put("title", "probe-thumbline").put("token", token).toString()

private fun routesJson(): String = JSONObject()
    .put(
        "projects",
        JSONObject()
            .put("read_all", JSONObject())
            .put("read_one", JSONObject())
            .put("create", JSONObject())
            .put("update", JSONObject())
            .put("delete", JSONObject()),
    )
    .put(
        "tasks",
        JSONObject()
            .put("read_all", JSONObject())
            .put("read_one", JSONObject())
            .put("create", JSONObject())
            .put("update", JSONObject())
            .put("delete", JSONObject()),
    )
    .put("other", JSONObject().put("user", JSONObject()))
    .toString()
