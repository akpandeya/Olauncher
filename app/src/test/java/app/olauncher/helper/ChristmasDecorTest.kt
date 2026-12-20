package app.olauncher.helper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.exp

/**
 * Pure maths of the Christmas home dressing (sleigh flight, snow gust, gift pop, star flash,
 * ornament chase, confetti physics). The drawing itself needs a device; this covers the
 * context-free parts that decide where everything goes.
 */
class ChristmasDecorTest {

    // ---- sleigh flight ----

    @Test
    fun `sleigh progress clamps to the crossing window`() {
        assertEquals(0f, ThemePackDecor.sleighProgress(1000L, 1000L, 6000L), 1e-6f)
        assertEquals(0.5f, ThemePackDecor.sleighProgress(4000L, 1000L, 6000L), 1e-6f)
        assertEquals(1f, ThemePackDecor.sleighProgress(7000L, 1000L, 6000L), 1e-6f)
        // Outside the window it stays pinned, never overshoots.
        assertEquals(0f, ThemePackDecor.sleighProgress(0L, 1000L, 6000L), 1e-6f)
        assertEquals(1f, ThemePackDecor.sleighProgress(9000L, 1000L, 6000L), 1e-6f)
        // A zero duration is treated as finished rather than dividing by zero.
        assertEquals(1f, ThemePackDecor.sleighProgress(1000L, 1000L, 0L), 1e-6f)
    }

    @Test
    fun `sleigh crosses the full width in both directions`() {
        val viewW = 400f
        // Left to right: off the left edge, middle, off the right edge.
        assertEquals(-170f, ThemePackDecor.sleighXDp(viewW, 1, 0f), 1e-4f)
        assertEquals(200f, ThemePackDecor.sleighXDp(viewW, 1, 0.5f), 1e-4f)
        assertEquals(570f, ThemePackDecor.sleighXDp(viewW, 1, 1f), 1e-4f)
        // Right to left is the mirror image.
        assertEquals(570f, ThemePackDecor.sleighXDp(viewW, -1, 0f), 1e-4f)
        assertEquals(200f, ThemePackDecor.sleighXDp(viewW, -1, 0.5f), 1e-4f)
        assertEquals(-170f, ThemePackDecor.sleighXDp(viewW, -1, 1f), 1e-4f)
        // Out-of-range progress clamps instead of flying past the edges.
        assertEquals(-170f, ThemePackDecor.sleighXDp(viewW, 1, -2f), 1e-4f)
        assertEquals(570f, ThemePackDecor.sleighXDp(viewW, 1, 3f), 1e-4f)
    }

    @Test
    fun `sleigh bobs and tilts on one sine cycle`() {
        assertEquals(200f, ThemePackDecor.sleighYDp(200f, 0f), 1e-4f)
        assertEquals(212f, ThemePackDecor.sleighYDp(200f, 0.25f), 1e-4f)
        assertEquals(200f, ThemePackDecor.sleighYDp(200f, 0.5f), 1e-4f)
        assertEquals(188f, ThemePackDecor.sleighYDp(200f, 0.75f), 1e-4f)

        assertEquals(6f, ThemePackDecor.sleighTiltDeg(0f, 1), 1e-4f)
        assertEquals(0f, ThemePackDecor.sleighTiltDeg(0.25f, 1), 1e-4f)
        // The direction mirrors the tilt sign.
        assertEquals(-6f, ThemePackDecor.sleighTiltDeg(0f, -1), 1e-4f)
        assertEquals(0f, ThemePackDecor.sleighTiltDeg(0.25f, -1), 1e-4f)
    }

    @Test
    fun `crossedX detects a pass in either direction but not standing still`() {
        assertTrue(ThemePackDecor.crossedX(100f, 90f, 110f))
        assertTrue(ThemePackDecor.crossedX(100f, 110f, 90f))
        // Landing exactly on the target counts.
        assertTrue(ThemePackDecor.crossedX(100f, 100f, 120f))
        assertTrue(ThemePackDecor.crossedX(100f, 120f, 100f))
        // Not reached yet, already past, or not moving.
        assertFalse(ThemePackDecor.crossedX(100f, 120f, 130f))
        assertFalse(ThemePackDecor.crossedX(100f, 80f, 90f))
        assertFalse(ThemePackDecor.crossedX(100f, 100f, 100f))
    }

    // ---- snow gust ----

    @Test
    fun `snow gust decays exponentially toward zero`() {
        assertEquals(100f, ThemePackDecor.gustDecay(100f, 0f), 1e-4f)
        assertEquals(100f * exp(-1.7f), ThemePackDecor.gustDecay(100f, 1f), 1e-4f)
        // A negative step never amplifies the gust, and the sign is preserved while decaying.
        assertEquals(100f, ThemePackDecor.gustDecay(100f, -2f), 1e-4f)
        assertTrue(ThemePackDecor.gustDecay(-100f, 1f) < 0f)
    }

    // ---- gift pop and star flash ----

    @Test
    fun `gift lid opens, holds and closes`() {
        // No pop yet.
        assertEquals(0f, ThemePackDecor.giftLidOpenAmount(-1L), 1e-6f)
        assertEquals(0f, ThemePackDecor.giftLidOpenAmount(0L), 1e-6f)
        // Halfway through the open, the smoothstep is exactly half.
        assertEquals(0.5f, ThemePackDecor.giftLidOpenAmount(ThemePackDecor.GIFT_POP_OPEN_MS / 2), 1e-6f)
        assertEquals(1f, ThemePackDecor.giftLidOpenAmount(ThemePackDecor.GIFT_POP_OPEN_MS), 1e-6f)
        // Held fully open.
        val holdMid = ThemePackDecor.GIFT_POP_OPEN_MS + ThemePackDecor.GIFT_POP_HOLD_MS / 2
        assertEquals(1f, ThemePackDecor.giftLidOpenAmount(holdMid), 1e-6f)
        // Halfway through the close, back to half.
        val closeMid = ThemePackDecor.GIFT_POP_OPEN_MS + ThemePackDecor.GIFT_POP_HOLD_MS +
            ThemePackDecor.GIFT_POP_CLOSE_MS / 2
        assertEquals(0.5f, ThemePackDecor.giftLidOpenAmount(closeMid), 1e-6f)
        // Fully closed afterwards.
        val closed = ThemePackDecor.GIFT_POP_OPEN_MS + ThemePackDecor.GIFT_POP_HOLD_MS +
            ThemePackDecor.GIFT_POP_CLOSE_MS
        assertEquals(0f, ThemePackDecor.giftLidOpenAmount(closed), 1e-6f)
        assertEquals(0f, ThemePackDecor.giftLidOpenAmount(closed + 5000L), 1e-6f)
    }

    @Test
    fun `star flash fades over its life and scales the star`() {
        assertEquals(0f, ThemePackDecor.starFlashAmount(-1L), 1e-6f)
        assertEquals(1f, ThemePackDecor.starFlashAmount(0L), 1e-6f)
        assertEquals(0.5f, ThemePackDecor.starFlashAmount(ThemePackDecor.STAR_FLASH_MS / 2), 1e-6f)
        assertEquals(0f, ThemePackDecor.starFlashAmount(ThemePackDecor.STAR_FLASH_MS), 1e-6f)
        assertEquals(0f, ThemePackDecor.starFlashAmount(ThemePackDecor.STAR_FLASH_MS + 100L), 1e-6f)

        assertEquals(1f, ThemePackDecor.starFlashScale(0f), 1e-6f)
        assertEquals(1.8f, ThemePackDecor.starFlashScale(1f), 1e-6f)
        // Out-of-range amounts clamp.
        assertEquals(1f, ThemePackDecor.starFlashScale(-3f), 1e-6f)
        assertEquals(1.8f, ThemePackDecor.starFlashScale(9f), 1e-6f)
    }

    // ---- ornament chase ----

    @Test
    fun `ornament phases stagger down the tree`() {
        assertEquals(0f, ThemePackDecor.ornamentPhase(0f, 0), 1e-6f)
        // One stagger later the phase is one step behind, wrapped into 0 until 1.
        assertEquals(0.875f, ThemePackDecor.ornamentPhase(0f, 1), 1e-6f)
        assertEquals(0.75f, ThemePackDecor.ornamentPhase(0f, 2), 1e-6f)
        // A full period brings the first ornament back to the start.
        assertEquals(0f, ThemePackDecor.ornamentPhase(ThemePackDecor.ORNAMENT_TWINKLE_PERIOD_S, 0), 1e-6f)
    }

    @Test
    fun `ornament scale grows with twinkle alpha and clamps`() {
        assertEquals(0.87f, ThemePackDecor.ornamentScale(0.2f), 1e-4f)
        assertEquals(1.35f, ThemePackDecor.ornamentScale(1f), 1e-4f)
        assertEquals(0.75f, ThemePackDecor.ornamentScale(-1f), 1e-4f)
        assertEquals(1.35f, ThemePackDecor.ornamentScale(2f), 1e-4f)
    }

    // ---- confetti ----

    @Test
    fun `confetti gains gravity over one step`() {
        // From rest, 100ms of gravity 260dp/s^2: vy 26, y 2.6.
        val state = ThemePackDecor.confettiStep(10f, 5f, 0f, 0f, 0.1f, floorY = 1000f)
        assertEquals(10f, state.x, 1e-4f)
        assertEquals(5f + 2.6f, state.y, 1e-4f)
        assertEquals(26f, state.vy, 1e-4f)
        assertEquals(0f, state.vx, 1e-4f)
    }

    @Test
    fun `confetti bounces off the floor with restitution`() {
        val state = ThemePackDecor.confettiStep(0f, 1000f, 10f, 40f, 0.1f, floorY = 1000f)
        assertEquals(1000f, state.y, 1e-4f)
        assertEquals(-(40f + 260f * 0.1f) * 0.45f, state.vy, 1e-4f)
        assertEquals(8f, state.vx, 1e-4f)
    }
}
