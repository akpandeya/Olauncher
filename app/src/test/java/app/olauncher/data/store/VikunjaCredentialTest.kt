package app.olauncher.data.store

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VikunjaCredentialTest {

    @Test
    fun `toString redacts the token`() {
        val credential = VikunjaCredential(TEST_TOKEN, "probe-thumbline", tokenId = 2)
        val printed = credential.toString()
        assertTrue(printed, printed.contains("[redacted]"))
        assertTrue(printed, printed.contains("probe-thumbline"))
        assertFalse(printed, printed.contains(TEST_TOKEN))
    }

    @Test
    fun `codec round trips a complete credential`() {
        val credential = VikunjaCredential(TEST_TOKEN, "probe-thumbline", tokenId = 2)
        val decoded = VikunjaCredentialCodec.decode(VikunjaCredentialCodec.encode(credential))!!
        assertEquals(credential, decoded)
    }

    @Test
    fun `codec rejects partial or unsupported payloads`() {
        // No tk_ prefix, missing or blank fields, no token id, non-JSON.
        assertNull(VikunjaCredentialCodec.decode("""{"token":"plain_token","username":"u","tokenId":2}"""))
        assertNull(VikunjaCredentialCodec.decode("""{"username":"u","tokenId":2}"""))
        assertNull(VikunjaCredentialCodec.decode("""{"token":"$TEST_TOKEN","tokenId":2}"""))
        assertNull(VikunjaCredentialCodec.decode("""{"token":"$TEST_TOKEN","username":" ","tokenId":2}"""))
        assertNull(VikunjaCredentialCodec.decode("""{"token":"$TEST_TOKEN","username":"u","tokenId":0}"""))
        assertNull(VikunjaCredentialCodec.decode("not json"))
        assertNull(VikunjaCredentialCodec.decode(""))
    }

    @Test
    fun `the vault names match the backup exclude rules`() {
        assertEquals("thumbline_vikunja_token", VikunjaCredentialStore.KEY_ALIAS)
        assertEquals("vikunja_token.bin", VikunjaCredentialStore.FILE_NAME)
    }

    companion object {
        /** Obviously synthetic `tk_` API token, never a real one. */
        private const val TEST_TOKEN = "tk_test_api_token_0001"
    }
}
