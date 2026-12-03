package app.olauncher.data.store

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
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
    fun `init rejects a token without the tk_ prefix and never leaks the token in the message`() {
        for (bad in listOf("plain_token", "ak_test_token", "tkx_test", "TK_test", "")) {
            val thrown = assertThrows(IllegalArgumentException::class.java) {
                VikunjaCredential(bad, "probe-thumbline", tokenId = 2)
            }
            if (bad.isNotBlank()) {
                assertFalse("'$bad' must not ride in the message: ${thrown.message}", thrown.message!!.contains(bad))
            }
        }
    }

    @Test
    fun `init rejects a blank username and a non-positive token id`() {
        assertThrows(IllegalArgumentException::class.java) { VikunjaCredential(TEST_TOKEN, " ", tokenId = 2) }
        assertThrows(IllegalArgumentException::class.java) { VikunjaCredential(TEST_TOKEN, "", tokenId = 2) }
        assertThrows(IllegalArgumentException::class.java) { VikunjaCredential(TEST_TOKEN, "probe", tokenId = 0) }
        assertThrows(IllegalArgumentException::class.java) { VikunjaCredential(TEST_TOKEN, "probe", tokenId = -1) }
        // And a valid credential still constructs.
        assertEquals(2L, VikunjaCredential(TEST_TOKEN, "probe-thumbline", tokenId = 2).tokenId)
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
