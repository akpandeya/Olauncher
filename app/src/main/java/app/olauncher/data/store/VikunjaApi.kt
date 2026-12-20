package app.olauncher.data.store

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.ZoneId
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Thin client for the user's Vikunja server (lists epic): the password login
 * (JWT or TOTP challenge), the API-token creation and the generic
 * API-token calls the lists sync builds on. Platform APIs only
 * (`HttpURLConnection`, `org.json`); every blocking call runs on
 * `Dispatchers.IO` through `runInterruptible`, with the same 15 s connect /
 * 20 s read timeouts as [GermanWebApi]. Redirects are never followed: a
 * captive portal or a moved host must not silently get the token.
 *
 * The base URL is the user's server address; anything [GermanWebBaseUrl]
 * rejects (non-https, no dot in the host) is rejected here too, before any
 * request is made.
 *
 * Secrets never appear in an error, a result `toString()` or a log: the JWT
 * and the API token are redacted in their results' `toString()`, every error
 * carries only the HTTP status or the exception class name, and response
 * bodies are scrubbed of the sent credential as a last line of defense.
 *
 * Open so tests can override [openConnection] with canned exchanges, no network.
 */
open class VikunjaApi(baseUrl: String, private val zone: ZoneId = ZoneId.systemDefault()) {

    private val base: String = GermanWebBaseUrl.normalize(baseUrl)
        ?: throw IllegalArgumentException("Vikunja base URL must be an https server address")

    // ---- Login (password -> JWT) ----

    /**
     * Signs in with username and password (`POST /api/v1/login`, no auth).
     * 200 returns `{token}` — a JWT used for the one [routes]/[createToken]
     * calls; 403 is wrong credentials, 412 means TOTP is required, 429 the
     * login rate limit. A wrong TOTP passcode is answered with Vikunja's
     * invalid-passcode error, which [decodeLogin] maps to
     * [LoginResult.TotpInvalid] when a passcode was sent and
     * [LoginResult.TotpRequired] otherwise. The password is sent as typed;
     * the username and the optional TOTP passcode are only trimmed.
     */
    suspend fun login(username: String, password: String, totpPasscode: String? = null): LoginResult {
        val body = JSONObject()
            .put("username", username.trim())
            .put("password", password)
            .apply { if (!totpPasscode.isNullOrBlank()) put("totp_passcode", totpPasscode.trim()) }
        return onIo(LoginResult::NetworkError) {
            val raw = callBlocking("POST", LOGIN_PATH, body.toString(), auth = null)
            decodeLogin(raw.status, raw.body, totpPasscode)
        }
    }

    /**
     * Maps one login to a [LoginResult], context-free so tests can drive it
     * directly. A 2xx body counts as [LoginResult.Ok] only with a non-blank
     * `token`; anything else (non-JSON, missing token) is
     * [LoginResult.ServerError] with the actual status. A rejected second
     * factor is [LoginResult.TotpInvalid] when [totpPasscode] was sent and
     * [LoginResult.TotpRequired] only when none was sent.
     */
    fun decodeLogin(status: Int, body: String?, totpPasscode: String? = null): LoginResult {
        val passcodeSent = !totpPasscode.isNullOrBlank()
        return when {
            // Vikunja answers a wrong TOTP passcode with its invalid-passcode
            // error body instead of a dedicated status; the passcode was
            // reached, so the problem is the second factor, not the
            // credentials. This must win over the plain status mappings below.
            status !in 200..299 && body.orEmpty().lowercase().contains(INVALID_PASSCODE_MESSAGE) ->
                if (passcodeSent) LoginResult.TotpInvalid else LoginResult.TotpRequired
            status == 412 -> if (passcodeSent) LoginResult.TotpInvalid else LoginResult.TotpRequired
            status == 403 -> LoginResult.InvalidCredentials
            status == 429 -> LoginResult.RateLimited
            status !in 200..299 -> LoginResult.ServerError(status)
            else -> {
                val token = body?.takeIf { it.isNotBlank() }?.let { jsonOrNull(it) }?.optString("token").orEmpty()
                if (token.isBlank()) LoginResult.ServerError(status) else LoginResult.Ok(token)
            }
        }
    }

    // ---- API-token creation (JWT auth) ----

    /**
     * Fetches the server's route table (`GET /api/v1/routes`, user JWT) so
     * [TokenPermissions.choose] can intersect the requested scopes with what
     * this server actually offers.
     */
    suspend fun routes(jwt: String): VResult =
        onIo(VResult::Network) { decode(callBlocking("GET", ROUTES_PATH, null, jwt)) }

    /**
     * Creates an API token (`PUT /api/v1/tokens`, user JWT): `{title,
     * expires_at, permissions}`; 201 returns the full token object whose
     * `token` field is the `tk_…` API token the caller stores via
     * [VikunjaCredentialStore]. The [permissions] object is what
     * [TokenPermissions.choose] returned for this server's routes.
     */
    suspend fun createToken(jwt: String, title: String, expiresAt: String, permissions: JSONObject): VResult {
        val body = JSONObject()
            .put("title", title.trim())
            .put("expires_at", expiresAt)
            .put("permissions", permissions)
        return onIo(VResult::Network) { decode(callBlocking("PUT", TOKENS_PATH, body.toString(), jwt)) }
    }

    // ---- API-token calls ----

    /** The signed-in user (`GET /api/v1/user`, API token). */
    suspend fun user(token: String): VResult =
        onIo(VResult::Network) { decode(callBlocking("GET", USER_PATH, null, token)) }

    /**
     * All projects visible to the token (`GET /api/v1/projects`), following
     * `x-pagination-total-pages` across pages (50 per page, hard cap [MAX_PAGES])
     * and dropping archived projects. The body of the returned [VResult.Ok]
     * is one combined JSON array. A missing or unusable header, a claim beyond
     * [MAX_PAGES] or a corrupt page entry is [VResult.Http], never a silently
     * partial [VResult.Ok].
     */
    suspend fun projects(token: String): VResult = onIo(VResult::Network) { paged(token) { page ->
        "${PROJECTS_PATH}?page=$page&per_page=$PER_PAGE"
    } }

    /** Creates a project (`PUT /api/v1/projects`, body `{title}`). */
    suspend fun createProject(token: String, title: String): VResult =
        onIo(VResult::Network) {
            decode(callBlocking("PUT", PROJECTS_PATH, JSONObject().put("title", title.trim()).toString(), token))
        }

    /**
     * All tasks the token can see, filtered to open tasks plus tasks completed
     * in the last 30 days (`GET /api/v1/tasks?filter=…`), following
     * `x-pagination-total-pages` across pages (50 per page, hard cap [MAX_PAGES]).
     * The body of the returned [VResult.Ok] is one combined JSON array; the
     * same pagination failures as [projects] are [VResult.Http], never a
     * silently partial [VResult.Ok].
     */
    suspend fun tasks(token: String, filter: String = TASK_FILTER): VResult {
        val encoded = URLEncoder.encode(filter, "UTF-8")
        return onIo(VResult::Network) { paged(token) { page -> "${TASKS_PATH}?page=$page&per_page=$PER_PAGE&filter=$encoded" } }
    }

    /** One task (`GET /api/v1/tasks/{id}`); 404 maps to [VResult.NotFound]. */
    suspend fun getTask(token: String, id: Long): VResult =
        onIo(VResult::Network) { decode(callBlocking("GET", "$TASKS_PATH/$id", null, token)) }

    /**
     * Creates a task in a project (`PUT /api/v1/projects/{projectId}/tasks`,
     * body `{title, description?, due_date?, percent_done?}` — the server fills
     * everything else). [dueDay] is a local epoch day, written as local
     * midnight in [zone] via [VikunjaJson.writeDueDay]; [percentDone] is only
     * sent when positive (a picked item).
     */
    suspend fun createTask(
        token: String,
        projectId: Long,
        title: String,
        description: String = "",
        dueDay: Long? = null,
        percentDone: Double = 0.0,
    ): VResult {
        val body = JSONObject().put("title", title)
        if (description.isNotEmpty()) body.put("description", description)
        dueDay?.let { body.put("due_date", VikunjaJson.writeDueDay(it, zone)) }
        if (percentDone > 0.0) body.put("percent_done", percentDone)
        return onIo(VResult::Network) {
            decode(callBlocking("PUT", "$PROJECTS_PATH/$projectId/tasks", body.toString(), token))
        }
    }

    /**
     * Updates one task (`POST /api/v1/tasks/{id}`) with the FULL task object
     * — this endpoint is not partial: anything missing clears description,
     * due_date and priority. [bodyJson] is what
     * [VikunjaJson.mergeFields] produced from the server's task plus the
     * locally changed fields.
     */
    suspend fun updateTask(token: String, id: Long, bodyJson: String): VResult =
        onIo(VResult::Network) { decode(callBlocking("POST", "$TASKS_PATH/$id", bodyJson, token)) }

    /**
     * Deletes one task (`DELETE /api/v1/tasks/{id}`). 404 counts as success:
     * the task is already gone (deleted elsewhere or in the trash), which is
     * exactly the state the sync wanted.
     */
    suspend fun deleteTask(token: String, id: Long): VResult =
        onIo(VResult::Network) { decodeDelete(callBlocking("DELETE", "$TASKS_PATH/$id", null, token)) }

    // ---- Plumbing ----

    /** One raw exchange: status, scrubbed body, pagination header. */
    data class Raw(val status: Int, val body: String?, val totalPages: Int?) {
        /** A body can hold a credential; only its size is ever printed. */
        override fun toString(): String =
            "Raw(status=$status, bodyChars=${body?.length ?: 0}, totalPages=$totalPages)"
    }

    /**
     * Runs one blocking exchange on `Dispatchers.IO` through
     * `runInterruptible` (cancellable), and maps any exception to the
     * caller's network result — the exception text can embed connection
     * details, so only the class name is carried.
     */
    private suspend fun <T> onIo(networkError: (String) -> T, block: () -> T): T = try {
        runInterruptible(Dispatchers.IO) { block() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // A cancelled caller must surface as cancellation, never as a bogus
        // network error — e.g. the interrupt `runInterruptible` delivers.
        currentCoroutineContext().ensureActive()
        networkError(e.javaClass.simpleName)
    }

    private fun paged(token: String, pathFor: (page: Int) -> String): VResult {
        val combined = JSONArray()
        var lastStatus = 0
        var lastTotalPages = 0
        var page = 1
        while (page <= MAX_PAGES) {
            // Cancellation surfaces as the interrupt `runInterruptible`
            // delivered; between blocking calls only this flag is visible.
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val raw = callBlocking("GET", pathFor(page), null, token)
            val result = decode(raw)
            if (result !is VResult.Ok) return result
            // Without a usable header the list would be silently partial:
            // the caller must never mistake it for everything the server has.
            val totalPages = result.totalPages ?: return VResult.Http(result.status)
            if (totalPages > MAX_PAGES) return VResult.Http(result.status)
            lastStatus = result.status
            lastTotalPages = totalPages
            val bodyText = result.body
            if (bodyText == null) return VResult.Http(result.status)
            val array = if (bodyText.isBlank()) JSONArray() else jsonArrayOrNull(bodyText)
                ?: return VResult.Http(result.status)
            for (i in 0 until array.length()) {
                // A non-object entry is corrupt data: dropping it would hide
                // tasks/projects the caller believes were synced.
                val project = array.optJSONObject(i) ?: return VResult.Http(result.status)
                if (!project.optBoolean(IS_ARCHIVED_FIELD, false)) combined.put(project)
            }
            if (page >= lastTotalPages) break
            page++
        }
        return VResult.Ok(lastStatus, combined.toString(), lastTotalPages)
    }

    /** Maps one response to a [VResult], context-free so tests can drive it directly. */
    fun decode(raw: Raw): VResult = when {
        raw.status == 401 -> VResult.Unauthorized
        raw.status == 404 -> VResult.NotFound
        raw.status in 200..299 -> VResult.Ok(raw.status, raw.body, raw.totalPages)
        else -> VResult.Http(raw.status)
    }

    /** Like [decode] but a 404 is success, per [deleteTask]. */
    fun decodeDelete(raw: Raw): VResult = when {
        raw.status == 401 -> VResult.Unauthorized
        raw.status == 404 || raw.status in 200..299 -> VResult.Ok(raw.status, raw.body, raw.totalPages)
        else -> VResult.Http(raw.status)
    }

    private fun callBlocking(method: String, path: String, bodyJson: String?, auth: String?): Raw {
        var connection: HttpURLConnection? = null
        try {
            connection = openConnection(URL(base + path))
            connection.requestMethod = method
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            // Never follow redirects: the token must not land on another host.
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept", "application/json")
            auth?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
            // Android labels an unlabelled DELETE as a form post even with no
            // body, and Vikunja rejects form posts with 415. Always say JSON.
            if (bodyJson != null || method == "DELETE") {
                connection.setRequestProperty("Content-Type", "application/json")
            }
            if (bodyJson != null) {
                connection.doOutput = true
                connection.outputStream.use { it.write(bodyJson.toByteArray(Charsets.UTF_8)) }
            }
            val status = connection.responseCode
            val totalPages = connection.getHeaderField(TOTAL_PAGES_HEADER)?.trim()?.toIntOrNull()
            val body = readBody(connection)?.let { scrub(it, auth) }
            return Raw(status, body, totalPages)
        } finally {
            connection?.disconnect()
        }
    }

    private fun jsonOrNull(text: String): JSONObject? = try {
        JSONObject(text)
    } catch (e: JSONException) {
        null
    }

    private fun jsonArrayOrNull(text: String): JSONArray? = try {
        JSONArray(text)
    } catch (e: JSONException) {
        null
    }

    /** The response body: `inputStream` for 2xx, the error stream otherwise. */
    private fun readBody(connection: HttpURLConnection): String? {
        val stream = try {
            connection.inputStream
        } catch (e: IOException) {
            connection.errorStream ?: return null
        }
        return stream.use { it.readBytes().toString(Charsets.UTF_8) }
    }

    /** Last line of defense: the sent credential must never surface in a body. */
    private fun scrub(body: String, credential: String?): String =
        if (credential.isNullOrBlank()) body else body.replace(credential, REDACTED)

    /** Open for tests: unit tests replace this to serve canned responses, no network. */
    protected open fun openConnection(url: URL): HttpURLConnection =
        url.openConnection() as HttpURLConnection

    companion object {
        const val LOGIN_PATH = "/api/v1/login"
        const val ROUTES_PATH = "/api/v1/routes"
        const val TOKENS_PATH = "/api/v1/tokens"
        const val USER_PATH = "/api/v1/user"
        const val PROJECTS_PATH = "/api/v1/projects"
        const val TASKS_PATH = "/api/v1/tasks"

        /** The filter the lists sync reads tasks with: open or completed in the last 30 days. */
        const val TASK_FILTER = "done = false || done_at > now-30d"

        /**
         * The task filter for one sync run. Checklist projects must bring back
         * every task, however old, so they can be used again; the ids are
         * ascending and deduplicated. With none the filter is exactly
         * [TASK_FILTER], so other lists keep today's rule.
         */
        fun taskFilter(checklistProjectIds: Collection<Long>): String {
            val ids = checklistProjectIds.filter { it > 0 }.distinct().sorted()
            return if (ids.isEmpty()) TASK_FILTER else "$TASK_FILTER || project in ${ids.joinToString(",")}"
        }

        /** Server-side page size both [projects] and [tasks] request (the server's own max). */
        const val PER_PAGE = 50

        /** Hard cap on pages followed in [projects]/[tasks], whatever the server claims. */
        const val MAX_PAGES = 20

        const val TOTAL_PAGES_HEADER = "x-pagination-total-pages"
        const val IS_ARCHIVED_FIELD = "is_archived"

        /** Same 15 s connect / 20 s read budgets as [GermanWebApi]. */
        const val CONNECT_TIMEOUT_MS = 15_000
        const val READ_TIMEOUT_MS = 20_000

        /** Lower-cased fragment of Vikunja's wrong-TOTP-passcode error body. */
        const val INVALID_PASSCODE_MESSAGE = "invalid totp passcode"

        /** API tokens are `tk_…`; anything else is not stored. */
        const val TOKEN_PREFIX = "tk_"

        private const val REDACTED = "[redacted]"
    }
}

/**
 * The outcome of one authenticated [VikunjaApi] call. A 2xx body arrives in
 * [Ok]; the JWT and API token that can ride in such bodies (login and token
 * creation) are redacted from `toString()`, so a stray log line can never
 * carry them.
 */
sealed class VResult {

    /** A 2xx exchange. [totalPages] is the `x-pagination-total-pages` header, if sent. */
    data class Ok(val status: Int, val body: String?, val totalPages: Int? = null) : VResult() {
        override fun toString(): String =
            "Ok(status=$status, bodyChars=${body?.length ?: 0}, totalPages=$totalPages)"
    }

    /** The token is missing, malformed or expired (HTTP 401). */
    object Unauthorized : VResult()

    /** The task does not exist (HTTP 404). */
    object NotFound : VResult()

    /** Any other HTTP failure, carrying the status code. */
    data class Http(val code: Int) : VResult()

    /** Exception text can embed connection details; only the class name is carried. */
    data class Network(val exceptionClass: String) : VResult()
}

/**
 * The outcome of one [VikunjaApi.login]. The JWT appears exactly once, in
 * [Ok] — and even there it is redacted from `toString()`. The caller keeps it
 * in memory only, spends it on [VikunjaApi.routes]/[VikunjaApi.createToken]
 * and drops it.
 */
sealed class LoginResult {

    data class Ok(val jwt: String) : LoginResult() {
        override fun toString(): String = "Ok(jwt=$REDACTED)"
    }

    /** The username or password is wrong (HTTP 403). */
    object InvalidCredentials : LoginResult()

    /** The account requires a TOTP second factor and none was sent (HTTP 412). */
    object TotpRequired : LoginResult()

    /** A TOTP passcode was sent and the server rejected it. */
    object TotpInvalid : LoginResult()

    /** The login rate limit was hit (HTTP 429). */
    object RateLimited : LoginResult()

    /** Any other failure, including a 2xx body without a usable token. */
    data class ServerError(val status: Int) : LoginResult()

    /** Exception text can embed connection details; only the class name is carried. */
    data class NetworkError(val exceptionClass: String) : LoginResult()

    private companion object {
        const val REDACTED = "[redacted]"
    }
}
