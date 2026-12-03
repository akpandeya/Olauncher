package app.olauncher.ui.lists

import org.junit.Assert.assertEquals
import org.junit.Test

/** The pinned detail Back row follows the real top insets, not a fixed dp value. */
class DetailTopInsetTest {

    @Test
    fun `a tall status bar moves the row down`() {
        assertEquals(126, DetailTopInset.top(statusBarTopPx = 126, cutoutTopPx = 0))
    }

    @Test
    fun `a hidden status bar contributes nothing`() {
        assertEquals(0, DetailTopInset.top(statusBarTopPx = 0, cutoutTopPx = 0))
        assertEquals(36, DetailTopInset.top(statusBarTopPx = 0, cutoutTopPx = 36))
    }

    @Test
    fun `a landscape cutout wider than the status bar wins`() {
        assertEquals(48, DetailTopInset.top(statusBarTopPx = 28, cutoutTopPx = 48))
        assertEquals(126, DetailTopInset.top(statusBarTopPx = 126, cutoutTopPx = 48))
    }

    @Test
    fun `negative insets are treated as zero`() {
        assertEquals(0, DetailTopInset.top(statusBarTopPx = -5, cutoutTopPx = -12))
    }
}
