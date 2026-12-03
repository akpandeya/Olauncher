package app.olauncher.helper

import org.junit.Assert.assertEquals
import org.junit.Test

class LegacyNotesCleanupTest {

    @Test
    fun `old notes json is cleared on startup`() {
        var raw = """[{"id":1,"text":"old note","created":1}]"""
        var writes = 0
        fun clear() = LegacyNotesCleanup.clearStoredNotes({ raw }, { raw = it; writes++ })

        clear()
        assertEquals("", raw)
        assertEquals(1, writes)
        // A restored backup can bring the value back; the next start clears it again.
        raw = """[{"id":2,"text":"restored note","created":2}]"""
        clear()
        assertEquals("", raw)
        assertEquals(2, writes)
    }

    @Test
    fun `an already empty preference needs no write`() {
        var writes = 0
        LegacyNotesCleanup.clearStoredNotes({ "" }, { writes++ })
        assertEquals(0, writes)
    }
}
