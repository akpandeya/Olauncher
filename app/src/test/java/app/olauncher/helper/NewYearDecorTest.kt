package app.olauncher.helper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure maths of the New Year home dressing (sparkles, bubbles and the Midnight Drop).
 * The drawing itself needs a device; this covers the context-free parts that decide timing,
 * positions and particle counts (docs/design/themes/mocks/newyear-dressing-mock.html).
 */
class NewYearDecorTest {

    // ---- sparkles ----

    @Test
    fun sparklePeriodsAndStaggerMatchTheMockTable() {
        val expected = floatArrayOf(2.2f, 2.5f, 2.8f, 3.1f, 3.4f, 2.3f, 2.6f, 2.9f, 3.2f, 2.4f)
        assertEquals(10, ThemePackDecor.SPARKLE_COUNT)
        for (i in expected.indices) {
            assertEquals("period $i", expected[i], ThemePackDecor.sparklePeriodS(i), 1e-6f)
            assertEquals("delay $i", -i * 0.9f, ThemePackDecor.sparkleDelayS(i), 1e-6f)
        }
    }

    @Test
    fun sparkleScaleFollowsTwinkleAlphaAndClamps() {
        assertEquals(0.8f, ThemePackDecor.sparkleScale(0f), 1e-6f)
        assertEquals(1.05f, ThemePackDecor.sparkleScale(0.5f), 1e-6f)
        assertEquals(1.3f, ThemePackDecor.sparkleScale(1f), 1e-6f)
        assertEquals(0.8f, ThemePackDecor.sparkleScale(-2f), 1e-6f)
        assertEquals(1.3f, ThemePackDecor.sparkleScale(3f), 1e-6f)
    }

    // ---- bubbles ----

    @Test
    fun bubbleProgressFollowsTheRisePhaseAndWraps() {
        assertEquals(0f, ThemePackDecor.bubbleProgress(0f, 5f, 0f), 1e-6f)
        assertEquals(0.25f, ThemePackDecor.bubbleProgress(1.25f, 5f, 0f), 1e-6f)
        assertEquals(0.5f, ThemePackDecor.bubbleProgress(2.5f, 5f, 0f), 1e-6f)
        // Just before the top it is close to 1, then wraps back to the mouth.
        assertEquals(0.98f, ThemePackDecor.bubbleProgress(4.9f, 5f, 0f), 1e-6f)
        assertEquals(0f, ThemePackDecor.bubbleProgress(5f, 5f, 0f), 1e-6f)
        // Negative delay staggers the bubble forward into its rise.
        assertEquals(0.7f, ThemePackDecor.bubbleProgress(0f, 5f, -1.5f), 1e-6f)
    }

    @Test
    fun bubbleSwayIsASignedSineAndSymmetric() {
        assertEquals(0f, ThemePackDecor.bubbleSwayDp(0f, 2.5f), 1e-6f)
        assertEquals(2.5f, ThemePackDecor.bubbleSwayDp(0.25f, 2.5f), 1e-5f)
        assertEquals(0f, ThemePackDecor.bubbleSwayDp(0.5f, 2.5f), 1e-5f)
        assertEquals(-2.5f, ThemePackDecor.bubbleSwayDp(0.75f, 2.5f), 1e-5f)
        assertEquals(
            ThemePackDecor.bubbleSwayDp(0.2f, 3f),
            -ThemePackDecor.bubbleSwayDp(0.8f, 3f),
            1e-5f,
        )
    }

    @Test
    fun bubbleAlphaFadesInAndOutAndClampsOutsideTheRise() {
        assertEquals(0f, ThemePackDecor.bubbleAlpha(0f), 1e-6f)
        assertEquals(1f, ThemePackDecor.bubbleAlpha(0.15f), 1e-6f)
        assertEquals(1f, ThemePackDecor.bubbleAlpha(0.5f), 1e-6f)
        assertEquals(1f, ThemePackDecor.bubbleAlpha(0.8f), 1e-6f)
        assertEquals(0f, ThemePackDecor.bubbleAlpha(1f), 1e-6f)
        assertEquals(0f, ThemePackDecor.bubbleAlpha(-0.5f), 1e-6f)
        assertEquals(0f, ThemePackDecor.bubbleAlpha(1.5f), 1e-6f)
        // Midway through each fade is half opacity.
        assertEquals(0.5f, ThemePackDecor.bubbleAlpha(0.075f), 1e-5f)
        assertEquals(0.5f, ThemePackDecor.bubbleAlpha(0.9f), 1e-5f)
    }

    // ---- Midnight Drop timing and geometry ----

    @Test
    fun dropEaseIsClampedQuadratic() {
        assertEquals(0f, ThemePackDecor.dropEase(0f), 1e-6f)
        assertEquals(0.25f, ThemePackDecor.dropEase(0.5f), 1e-6f)
        assertEquals(1f, ThemePackDecor.dropEase(1f), 1e-6f)
        assertEquals(0f, ThemePackDecor.dropEase(-1f), 1e-6f)
        assertEquals(1f, ThemePackDecor.dropEase(2f), 1e-6f)
    }

    @Test
    fun ballYInterpolatesFromTopToLandingPoint() {
        assertEquals(50f, ThemePackDecor.ballYDp(50f, 506f, 0f), 1e-4f)
        assertEquals(50f + 456f * 0.25f, ThemePackDecor.ballYDp(50f, 506f, 0.25f), 1e-4f)
        assertEquals(506f, ThemePackDecor.ballYDp(50f, 506f, 1f), 1e-4f)
    }

    @Test
    fun shaftPulsesStayInRangeHoldThroughTheDropAndVanishAtTouchdown() {
        // Mock phase: starts and ends at min, peaking one sixth into the pulse window.
        assertEquals(
            ThemePackDecor.SHAFT_ALPHA_MIN,
            ThemePackDecor.shaftPulseAlpha(0L),
            1e-6f,
        )
        assertEquals(
            ThemePackDecor.SHAFT_ALPHA_MAX,
            ThemePackDecor.shaftPulseAlpha(ThemePackDecor.BALL_DROP_PULSE_MS / 6),
            1e-6f,
        )
        for (age in 0..ThemePackDecor.BALL_DROP_PULSE_MS step 30L) {
            val alpha = ThemePackDecor.shaftPulseAlpha(age)
            assertTrue(
                "shaft alpha $alpha out of range at $age",
                alpha >= ThemePackDecor.SHAFT_ALPHA_MIN - 1e-6f &&
                    alpha <= ThemePackDecor.SHAFT_ALPHA_MAX + 1e-6f,
            )
        }
        // The pulse window ends at min; Phase B then holds max through the drop.
        assertEquals(
            ThemePackDecor.SHAFT_ALPHA_MIN,
            ThemePackDecor.shaftPulseAlpha(ThemePackDecor.BALL_DROP_PULSE_MS - 1),
            1e-4f,
        )
        assertEquals(
            ThemePackDecor.SHAFT_ALPHA_MAX,
            ThemePackDecor.shaftPulseAlpha(ThemePackDecor.BALL_DROP_PULSE_MS),
            1e-6f,
        )
        assertEquals(
            ThemePackDecor.SHAFT_ALPHA_MAX,
            ThemePackDecor.shaftPulseAlpha(ThemePackDecor.BALL_DROP_PULSE_MS + 800L),
            1e-6f,
        )
        assertEquals(
            0f,
            ThemePackDecor.shaftPulseAlpha(
                ThemePackDecor.BALL_DROP_PULSE_MS + ThemePackDecor.BALL_DROP_MS,
            ),
            1e-6f,
        )
        assertEquals(0f, ThemePackDecor.shaftPulseAlpha(-1L), 1e-6f)
    }

    @Test
    fun midnightDropTimingConstantsMatchTheMock() {
        assertEquals(30000L, ThemePackDecor.BALL_DROP_AUTO_PERIOD_MS)
        assertEquals(900L, ThemePackDecor.BALL_DROP_PULSE_MS)
        assertEquals(1600L, ThemePackDecor.BALL_DROP_MS)
        assertEquals(
            2500L,
            ThemePackDecor.BALL_DROP_PULSE_MS + ThemePackDecor.BALL_DROP_MS,
        )
        assertEquals(2000L, ThemePackDecor.BALL_AFTERGLOW_MS)
    }

    // ---- halo ----

    @Test
    fun popRadiusGrowsFromItsSpawnRingAndClampsAtEndOfLife() {
        assertEquals(14f, ThemePackDecor.popRadiusAt(0L), 1e-4f)
        assertEquals(14f + 420f * 0.45f, ThemePackDecor.popRadiusAt(450L), 1e-3f)
        assertEquals(14f + 420f * 0.9f, ThemePackDecor.popRadiusAt(900L), 1e-3f)
        // Past life the radius is pinned (the alpha is already zero).
        assertEquals(ThemePackDecor.popRadiusAt(900L), ThemePackDecor.popRadiusAt(5000L), 1e-4f)
        assertEquals(ThemePackDecor.popRadiusAt(0L), ThemePackDecor.popRadiusAt(-100L), 1e-4f)
    }

    @Test
    fun popAlphaFadesLinearlyToZero() {
        assertEquals(0.6f, ThemePackDecor.popAlphaAt(0L), 1e-5f)
        assertEquals(0.3f, ThemePackDecor.popAlphaAt(450L), 1e-5f)
        assertEquals(0f, ThemePackDecor.popAlphaAt(900L), 1e-6f)
        assertEquals(0f, ThemePackDecor.popAlphaAt(1200L), 1e-6f)
    }

    // ---- sparks and cannons ----

    @Test
    fun popSparkCountIsTwelveThroughSixteenAndClampsTheRoll() {
        assertEquals(12, ThemePackDecor.popSparkCountFor(0f))
        assertEquals(14, ThemePackDecor.popSparkCountFor(0.5f))
        assertEquals(16, ThemePackDecor.popSparkCountFor(0.8f))
        assertEquals(16, ThemePackDecor.popSparkCountFor(1f))
        assertEquals(12, ThemePackDecor.popSparkCountFor(-1f))
        assertEquals(16, ThemePackDecor.popSparkCountFor(2f))
    }

    @Test
    fun cannonAngleIsThirtyFiveThroughFiftyFiveDegrees() {
        assertEquals(35f, ThemePackDecor.cannonAngleDeg(0f), 1e-5f)
        assertEquals(45f, ThemePackDecor.cannonAngleDeg(0.5f), 1e-5f)
        assertEquals(55f, ThemePackDecor.cannonAngleDeg(1f), 1e-5f)
        assertEquals(35f, ThemePackDecor.cannonAngleDeg(-1f), 1e-5f)
        assertEquals(55f, ThemePackDecor.cannonAngleDeg(2f), 1e-5f)
        assertEquals(2, ThemePackDecor.CANNON_COUNT)
        assertEquals(26, ThemePackDecor.CANNON_PIECES)
        assertEquals(4, ThemePackDecor.AUTO_DROP_SPARKS)
    }
}
