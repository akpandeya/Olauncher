package app.olauncher.lists

import app.olauncher.helper.Notes
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ListsStatusTest {

    private val zone = ZoneOffset.UTC
    private val format = ListsStatus.Format(
        synced = { "Synced · $it" },
        justNow = "just now",
        minutesAgo = { "$it min ago" },
        todayAt = { "today $it" },
        syncing = "Syncing…",
        pending = { "Offline · $it changes waiting" },
        local = "On this phone only",
        signIn = "Sign in again to sync",
        error = "Couldn't sync · tap to retry",
    )

    private val now = LocalDate.of(2024, 1, 15).atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()

    private fun line(
        hasServer: Boolean = true,
        signedIn: Boolean = true,
        syncing: Boolean = false,
        pending: Int = 0,
        error: Boolean = false,
        lastSync: Long? = now,
    ) = ListsStatus.line(hasServer, signedIn, syncing, pending, error, lastSync, now, format, zone)

    @Test
    fun `no server is local only`() {
        val result = line(hasServer = false, pending = 4, error = true)
        assertEquals(ListsStatus.Kind.LOCAL_ONLY, result.kind)
        assertEquals("On this phone only", result.text)
        assertFalse(result.retryable)
    }

    @Test
    fun `error wins and retries`() {
        val result = line(error = true)
        assertEquals(ListsStatus.Kind.ERROR, result.kind)
        assertEquals("Couldn't sync · tap to retry", result.text)
        assertTrue(result.retryable)
    }

    @Test
    fun `lapsed sign in asks again`() {
        val result = line(signedIn = false)
        assertEquals(ListsStatus.Kind.SIGN_IN, result.kind)
        assertEquals("Sign in again to sync", result.text)
        assertTrue(result.retryable)
    }

    @Test
    fun `syncing beats pending`() {
        val result = line(syncing = true, pending = 3)
        assertEquals(ListsStatus.Kind.SYNCING, result.kind)
        assertEquals("Syncing…", result.text)
    }

    @Test
    fun `pending changes show the count`() {
        val result = line(pending = 3)
        assertEquals(ListsStatus.Kind.PENDING, result.kind)
        assertEquals("Offline · 3 changes waiting", result.text)
    }

    @Test
    fun `synced shows the relative label`() {
        assertEquals("Synced · just now", line(lastSync = now).text)
        assertEquals("Synced · 5 min ago", line(lastSync = now - 5 * 60_000L).text)
        assertEquals("Synced · today 10:00", line(lastSync = now - 2 * 3_600_000L).text)
    }

    @Test
    fun `missing lastSync reads as just now`() {
        assertEquals("Synced · just now", line(lastSync = null).text)
    }

    @Test
    fun `an older sync falls back to the short date`() {
        val lastSync = now - 30 * 3_600_000L
        val day = java.time.Instant.ofEpochMilli(lastSync).atZone(zone).toLocalDate()
        assertEquals("Synced · " + Notes.dateLabel(day), line(lastSync = lastSync).text)
    }

    @Test
    fun `relative clamps future times to just now`() {
        assertEquals("just now", ListsStatus.relative(now + 60_000L, now, zone, format))
    }
}
