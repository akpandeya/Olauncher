package app.olauncher.data.store

import java.net.URL
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import org.json.JSONObject

/**
 * The server calls the sign-in flow needs; every method takes the already
 * normalised base URL. The real [VikunjaApi] sits behind [VikunjaApiConnect];
 * unit tests implement this with canned results, no network.
 */
interface VikunjaConnectApi {
    suspend fun login(baseUrl: String, username: String, password: String, totpPasscode: String?): LoginResult
    suspend fun routes(baseUrl: String, jwt: String): VResult
    suspend fun createToken(
        baseUrl: String,
        jwt: String,
        title: String,
        expiresAt: String,
        permissions: JSONObject,
    ): VResult
}

/**
 * Where a finished sign-in is recorded. The Android-side implementation
 * resets the lists state's server key FIRST (the account switch clears every
 * server id before anything can sync against the new pairing), then writes
 * the encrypted credential file, the base-URL pref and the cleared lapsed
 * flag; unit tests capture the calls.
 */
interface VikunjaConnectStorage {
    fun saveCredential(credential: VikunjaCredential)
    fun saveBaseUrl(baseUrl: String)
    fun clearLapsed()
    fun onSignIn(serverKey: String)
}

/**
 * How one sign-in attempt ended. Every failure maps to one fixed user-facing
 * string; none of them carries the password, the JWT or the token.
 */
sealed class ConnectResult {

    /** Signed in: the credential is saved and the sync can start. */
    data class Connected(val username: String, val host: String, val serverKey: String) : ConnectResult()

    /** The address is not an https server address. */
    object InvalidAddress : ConnectResult()

    /** Wrong username or password (login answered 403). */
    object InvalidCredentials : ConnectResult()

    /** A two-factor code is required, or the one sent was wrong. */
    object TotpRequired : ConnectResult()

    /** The login rate limit was hit. */
    object RateLimited : ConnectResult()

    /** The server's route table lacks a scope the sync needs. */
    object NoPermissions : ConnectResult()

    /** Any other server-side failure, carrying the status (never a body). */
    data class ServerError(val status: Int) : ConnectResult()

    /** No network connection. */
    object NetworkError : ConnectResult()
}

/**
 * Context-free sign-in flow for the Lists sync (epic A6): normalise the
 * https server address, sign in with username and password (plus an optional
 * TOTP passcode), read the server's route table, intersect it with the
 * scopes the sync needs ([TokenPermissions.choose]), create an API token
 * named for this device that expires in a year, and record the pairing:
 * credential, base URL, lapsed flag cleared and the lists state's server
 * key (`host|lowercased username`) reset before the pairing is saved — so a different account starts clean while
 * the same account again keeps every server id.
 *
 * The password exists only inside this call, on its way to [VikunjaConnectApi.login];
 * it is never stored, logged or carried in a result. The JWT lives in memory
 * between login and token creation and is dropped afterwards.
 */
class VikunjaConnect(
    private val api: VikunjaConnectApi,
    private val storage: VikunjaConnectStorage,
) {

    /**
     * Runs the whole flow. [totpPasscode] is sent only when the account
     * asked for it (a [ConnectResult.TotpRequired] first attempt) — the
     * caller then reveals the code field and retries with it.
     */
    suspend fun connect(
        serverAddress: String,
        username: String,
        password: String,
        totpPasscode: String? = null,
        deviceModel: String,
        now: Long,
    ): ConnectResult {
        val base = GermanWebBaseUrl.normalize(serverAddress) ?: return ConnectResult.InvalidAddress
        val host = try {
            URL(base).host
        } catch (_: Exception) {
            return ConnectResult.InvalidAddress
        }
        val jwt = when (val login = api.login(base, username.trim(), password, totpPasscode)) {
            is LoginResult.Ok -> login.jwt
            LoginResult.InvalidCredentials -> return ConnectResult.InvalidCredentials
            // A required or a rejected second factor both re-ask for the
            // code: the credentials reached the server, only the passcode
            // was wrong.
            LoginResult.TotpRequired, LoginResult.TotpInvalid -> return ConnectResult.TotpRequired
            LoginResult.RateLimited -> return ConnectResult.RateLimited
            is LoginResult.ServerError -> return ConnectResult.ServerError(login.status)
            is LoginResult.NetworkError -> return ConnectResult.NetworkError
        }
        val routesBody = when (val r = api.routes(base, jwt)) {
            is VResult.Ok -> r.body ?: return ConnectResult.ServerError(r.status)
            VResult.Unauthorized -> return ConnectResult.ServerError(401)
            is VResult.NotFound -> return ConnectResult.ServerError(404)
            is VResult.Http -> return ConnectResult.ServerError(r.code)
            is VResult.Network -> return ConnectResult.NetworkError
        }
        val permissions = TokenPermissions.choose(routesBody) ?: return ConnectResult.NoPermissions
        val expiresAt = Instant.ofEpochMilli(now)
            .plus(Duration.ofDays(TOKEN_DAYS))
            .truncatedTo(ChronoUnit.SECONDS)
            .toString()
        val created = when (val r = api.createToken(base, jwt, tokenTitle(deviceModel), expiresAt, permissions)) {
            is VResult.Ok -> parseCreatedToken(r.body) ?: return ConnectResult.ServerError(r.status)
            VResult.Unauthorized -> return ConnectResult.ServerError(401)
            is VResult.NotFound -> return ConnectResult.ServerError(404)
            is VResult.Http -> return ConnectResult.ServerError(r.code)
            is VResult.Network -> return ConnectResult.NetworkError
        }
        val credential = VikunjaCredential(
            token = created.first,
            username = username.trim(),
            tokenId = created.second,
        )
        // The account switch resets the lists state (every server id cleared)
        // BEFORE the pairing is saved, so no sync run can start against the
        // new credential while the old account's server ids are still set.
        // The username is lower-cased in the key, so the same account signed
        // in under any case maps to one key.
        val serverKey = host + "|" + credential.username.lowercase()
        storage.onSignIn(serverKey)
        storage.saveCredential(credential)
        storage.saveBaseUrl(base)
        storage.clearLapsed()
        return ConnectResult.Connected(credential.username, host, serverKey)
    }

    /** The API-token title shown in the server's token list. */
    fun tokenTitle(deviceModel: String): String = "Thumbline ($deviceModel)"

    /**
     * The created token's `tk_…` value and its server-side id; null when the
     * body is not a usable token object (never a half-parsed credential).
     */
    private fun parseCreatedToken(body: String?): Pair<String, Long>? {
        if (body.isNullOrBlank()) return null
        val root = try {
            JSONObject(body)
        } catch (_: Exception) {
            return null
        }
        val token = root.optString("token")
        val id = root.optLong("id")
        if (!token.startsWith(VikunjaApi.TOKEN_PREFIX) || id <= 0) return null
        return token to id
    }

    companion object {
        /** The created API token expires after one year. */
        const val TOKEN_DAYS = 365L
    }
}

/**
 * The [VikunjaConnectApi] over the real [VikunjaApi]. The base URL is
 * already normalised when it arrives, so the client is built per call —
 * redirects are never followed, so a token never rides to another host.
 */
class VikunjaApiConnect(private val zone: ZoneId = ZoneId.systemDefault()) : VikunjaConnectApi {

    private fun api(baseUrl: String): VikunjaApi = VikunjaApi(baseUrl, zone)

    override suspend fun login(baseUrl: String, username: String, password: String, totpPasscode: String?): LoginResult =
        api(baseUrl).login(username, password, totpPasscode)

    override suspend fun routes(baseUrl: String, jwt: String): VResult = api(baseUrl).routes(jwt)

    override suspend fun createToken(
        baseUrl: String,
        jwt: String,
        title: String,
        expiresAt: String,
        permissions: JSONObject,
    ): VResult = api(baseUrl).createToken(jwt, title, expiresAt, permissions)
}
