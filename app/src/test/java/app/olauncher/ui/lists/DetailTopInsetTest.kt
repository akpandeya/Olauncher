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

    @Test
    fun `side insets widen the pinned row independently on each side`() {
        val padding = DetailTopInset.horizontal(
            basePaddingPx = 36,
            barsLeftPx = 48,
            cutoutLeftPx = 90,
            barsRightPx = 24,
            cutoutRightPx = 0,
        )
        assertEquals(126, padding.left)
        assertEquals(60, padding.right)
    }

    @Test
    fun `zero side insets keep the base padding`() {
        val padding = DetailTopInset.horizontal(
            basePaddingPx = 36,
            barsLeftPx = 0,
            cutoutLeftPx = 0,
            barsRightPx = 0,
            cutoutRightPx = 0,
        )
        assertEquals(36, padding.left)
        assertEquals(36, padding.right)
    }

    @Test
    fun `negative insets add nothing and recomputing never stacks`() {
        val first = DetailTopInset.horizontal(
            basePaddingPx = 36,
            barsLeftPx = -8,
            cutoutLeftPx = 14,
            barsRightPx = 20,
            cutoutRightPx = -4,
        )
        val again = DetailTopInset.horizontal(
            basePaddingPx = 36,
            barsLeftPx = -8,
            cutoutLeftPx = 14,
            barsRightPx = 20,
            cutoutRightPx = -4,
        )
        assertEquals(50, first.left)
        assertEquals(56, first.right)
        assertEquals(first, again)
    }
}
