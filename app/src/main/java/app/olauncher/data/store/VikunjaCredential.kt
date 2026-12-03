package app.olauncher.data.store

import android.content.Context
import org.json.JSONException
import org.json.JSONObject

/**
 * The Vikunja credential the lists pairing produced: the API token (`tk_…`),
 * the username it belongs to and the server-side token id (so the token can
 * be revoked by id). The token is a secret: it lives only in the encrypted
 * payload behind [VikunjaCredentialStore], never in prefs, never in a backup,
 * never in code.
 */
data class VikunjaCredential(
    val token: String,
    val username: String,
    val tokenId: Long,
) {
    init {
        // A half-credential is worse than none: the sync would run against a
        // token that cannot work or revoke the wrong server row.
        require(token.startsWith(VikunjaApi.TOKEN_PREFIX)) { "token must start with the tk_ prefix" }
        require(username.isNotBlank()) { "username must not be blank" }
        require(tokenId > 0) { "tokenId must be positive" }
    }

    /** Redacts the token: a stray `"$credential"` in a log or error must not leak it. */
    override fun toString(): String = "VikunjaCredential(token=[redacted], username=$username, tokenId=$tokenId)"
}

/**
 * Packs one [VikunjaCredential] into the JSON payload of the encrypted
 * credential file (Context-free, unit-tested; encryption is [KeyVault]'s job).
 * [decode] rejects partial or unsupported input instead of producing a partial
 * credential: any missing or blank field, or a token without the `tk_` prefix,
 * gives null.
 */
object VikunjaCredentialCodec {

    fun encode(credential: VikunjaCredential): String = JSONObject()
        .put("token", credential.token)
        .put("username", credential.username)
        .put("tokenId", credential.tokenId)
        .toString()

    fun decode(json: String): VikunjaCredential? {
        val root = try {
            JSONObject(json)
        } catch (e: JSONException) {
            return null
        }
        val token = root.optString("token")
        val username = root.optString("username")
        val tokenId = root.optLong("tokenId")
        if (!token.startsWith(VikunjaApi.TOKEN_PREFIX)) return null
        if (username.isBlank() || tokenId <= 0) return null
        return VikunjaCredential(token = token, username = username, tokenId = tokenId)
    }
}

/**
 * Stores the Vikunja API token under `noBackupFilesDir`: the JSON payload of
 * [VikunjaCredentialCodec], encrypted by a [KeyVault] with its own
 * `AndroidKeyStore` alias and file (pattern of the AI key and the German
 * device token, issue #599). [read] returns null and never throws when the
 * file is missing, corrupt or undecodable — a stale file can never yield a
 * half-parsed credential.
 */
class VikunjaCredentialStore(context: Context) {

    private val vault = KeyVault(context, KEY_ALIAS, FILE_NAME)

    fun save(credential: VikunjaCredential) {
        vault.save(VikunjaCredentialCodec.encode(credential))
    }

    fun read(): VikunjaCredential? = try {
        vault.read()?.let(VikunjaCredentialCodec::decode)
    } catch (e: Exception) {
        null
    }

    /** File presence only — a cheap check for UI state, no decrypt. */
    fun isSet(): Boolean = vault.isSet()

    fun clear() = vault.clear()

    companion object {
        const val KEY_ALIAS = "thumbline_vikunja_token"
        const val FILE_NAME = "vikunja_token.bin"
    }
}
