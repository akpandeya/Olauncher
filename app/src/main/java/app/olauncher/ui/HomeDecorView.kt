package app.olauncher.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.VectorDrawable
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import androidx.core.graphics.withScale
import androidx.core.graphics.withTranslation
import androidx.core.view.isGone
import androidx.core.view.isVisible
import app.olauncher.R
import app.olauncher.data.ThemePack
import app.olauncher.data.ThemePackCodec
import app.olauncher.helper.ThemePackDecor
import java.util.Calendar
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/**
 * A Diwali rocket: launch geometry and timing in animation-time ms, in mock-dp space.
 */
private class RocketLaunch(
    @JvmField val x: Float,
    @JvmField val startY: Float,
    @JvmField val apexY: Float,
    @JvmField val startMs: Long,
    @JvmField val durationMs: Long,
    @JvmField val patternIndex: Int,
)

/**
 * One dot of a burst, with its twinkle phase (mock: `.twk`, 1.1s alternating).
 */
private class BoomDot(
    @JvmField val x: Float,
    @JvmField val y: Float,
    @JvmField val radius: Float,
    @JvmField val color: Int,
    @JvmField val twinkleDelayS: Float,
)

/**
 * A willow spark tip that falls away after the boom (mock: `.spark`): start point in dp,
 * total fall in dp and ms.
 */
private class WillowSpark(
    @JvmField val x: Float,
    @JvmField val y: Float,
    @JvmField val radius: Float,
    @JvmField val dxFall: Float,
    @JvmField val dyFall: Float,
    @JvmField val fallMs: Float,
)

/**
 * A detonated burst. Geometry (paths, dot positions) is built once at detonation — a rare
 * event — so drawing is transform and alpha only, like the rest of the view.
 */
private class LiveBoom(
    @JvmField val x: Float,
    @JvmField val y: Float,
    @JvmField val startMs: Long,
    @JvmField val fadeMs: Long,
    @JvmField val raysPath: Path?,
    @JvmField val rayStrokeWidth: Float,
    @JvmField val rayColor: Int,
    @JvmField val dots: List<BoomDot>,
    @JvmField val centreRadius: Float,
    @JvmField val centreColor: Int,
    @JvmField val sparks: List<WillowSpark>?,
)

/**
 * A detonation shockwave ring (diwali-physics-mock): a circle expanding from the boom point
 * at [ThemePackDecor.SHOCKWAVE_SPEED_DP_S]. [prevRadius] remembers last frame's front so the
 * band the front swept this frame can be hit-tested; drawing is alpha and stroke width only.
 */
private class ShockRing(
    @JvmField val x: Float,
    @JvmField val y: Float,
    @JvmField val startMs: Long,
    @JvmField var prevRadius: Float,
)

/**
 * One ember shed by a detonation (diwali-physics-mock): position and velocity in dp, birth
 * and ttl in animation-time ms, and a random twinkle phase in radians. Advanced per frame by
 * [ThemePackDecor.emberStep]; state updates reuse these fields — the only per-frame allocations
 * are the small state objects the pure step functions return (kept for testability).
 */
private class Ember(
    @JvmField var x: Float,
    @JvmField var y: Float,
    @JvmField var vx: Float,
    @JvmField var vy: Float,
    @JvmField val birthMs: Long,
    @JvmField val ttlMs: Long,
    @JvmField val color: Int,
    @JvmField val phase: Float,
)

/**
 * One Christmas sleigh flyover: the anchor travels from off one edge to off the other over
 * [durationMs], bobbing and tilting on the animation clock. [prevX] is last frame's anchor,
 * used to detect the crossing of the tree and the clock exactly once per pass.
 */
private class SleighLaunch(
    @JvmField val dir: Int,
    @JvmField val baseY: Float,
    @JvmField val startMs: Long,
    @JvmField val durationMs: Long,
    @JvmField var prevX: Float,
    @JvmField var touchedTree: Boolean = false,
    @JvmField var touchedClock: Boolean = false,
)

/** One sparkle in the sleigh's trail; its position is derived from birth time and velocity. */
private class TrailSpark(
    @JvmField val x0: Float,
    @JvmField val y0: Float,
    @JvmField val vx: Float,
    @JvmField val vy: Float,
    @JvmField val birthMs: Long,
    @JvmField val ttlMs: Long,
    @JvmField val radius: Float,
    @JvmField val color: Int,
)

/** One confetti piece from a gift pop or New Year cannon, advanced by [ThemePackDecor.confettiStep]. */
private class Confetti(
    @JvmField var x: Float,
    @JvmField var y: Float,
    @JvmField var vx: Float,
    @JvmField var vy: Float,
    @JvmField val birthMs: Long,
    @JvmField val ttlMs: Long,
    @JvmField val color: Int,
    @JvmField val halfW: Float,
    @JvmField val halfH: Float,
    @JvmField var rotationDeg: Float,
    @JvmField val spinDegS: Float,
)

/**
 * One New Year Midnight Drop: the shaft x in dp and the animation-time start. [landed] flips
 * once at touchdown so the halo, sparks, cannons and clock kick fire exactly once.
 */
private class BallDrop(
    @JvmField val x: Float,
    @JvmField val startMs: Long,
    @JvmField val grand: Boolean,
    @JvmField var landed: Boolean = false,
)

/** One gold spark from a Midnight Drop touchdown, advanced by [ThemePackDecor.emberStep]. */
private class PopSpark(
    @JvmField var x: Float,
    @JvmField var y: Float,
    @JvmField var vx: Float,
    @JvmField var vy: Float,
    @JvmField val birthMs: Long,
    @JvmField val ttlMs: Long,
    @JvmField val radius: Float,
    @JvmField val phase: Float,
)

/** One row of the mock's New Year bubble table: radius, rise, stagger, sway and colour. */
private class BubbleSpec(
    @JvmField val radiusDp: Float,
    @JvmField val periodS: Float,
    @JvmField val phase: Float,
    @JvmField val swayDp: Float,
    @JvmField val mouthXDp: Float,
    @JvmField val alpha: Float,
    @JvmField val secondary: Boolean,
)

/**
 * Seasonal dressing over the home screen for decorated theme packs (Halloween, Diwali,
 * Christmas, New Year): a full-bleed, non-touchable Canvas overlay ported from the HTML mocks
 * (docs/design/themes/mocks/index.html and `newyear-dressing-mock.html`). Mock px units are
 * dp. The view draws
 * below the text layer, so nothing it draws can hide labels; plain packs draw nothing.
 *
 * Animation is one self-rescheduling frame loop capped at [ThemePackDecor.MAX_FPS]; with
 * [configure] `animate = false` (e-ink, system animations off) a single static frame is drawn.
 * All paths are built in [configure] (rocket bursts at detonation); per-frame work is transform
 * and alpha only.
 */
class HomeDecorView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private var family: String? = null
    private var mirror = false
    private var animateRequested = false
    private var configKey: String? = null
    private var animating = false
    private var animStartMs = 0L

    // Pack colours as ARGB ints; 0 snow means the pack has none.
    private var accent = 0
    private var accentSecondary = 0
    private var ink = 0
    private var inkMuted = 0
    private var background = 0
    private var snowColor = 0
    private var lightPack = false

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    // Draws the pre-built Shader shapes (Diwali flame glow, bottom light strip).
    private val gradientPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    // Geometry in mock viewBox units, built once. Positions are applied with canvas transforms.
    private val webFramePath = Path()
    private val webArcsPath = Path()
    private val spiderThreadPath = Path()
    private val spiderLegsPath = Path()
    private val batPath = Path()
    private val ghostBodyPath = Path()
    private val pumpkinStemPath = Path()
    private val pumpkinFacePath = Path()
    private val burstRaysPath = Path()
    private val lotusPath = Path()
    private val lotusBasePath = Path()
    private val flamePath = Path()
    private val flameInnerPath = Path()
    private val diyaBowlPath = Path()
    private val diyaRimPath = Path()
    private val lightsWavePath = Path()
    private val hatCrownPath = Path()
    private val treeTrianglesPath = Path()
    private val treeStarPath = Path()
    private val sparklePath = Path()
    private val fluteShadePath = Path()
    private val fluteFillPath = Path()
    private val fluteOutlinePath = Path()
    private val fluteStemPath = Path()
    private val fluteGlintPath = Path()

    // Ellipse and round-rect shapes kept as preallocated rects for drawOval/drawRoundRect.
    private val ghostMouth = RectF()
    private val pumpkinBody = RectF()
    private val pumpkinRibOuter = RectF()
    private val pumpkinRibInner = RectF()
    private val diyaRim = RectF()
    private val treeTrunk = RectF()
    private val hatBand = RectF()
    private val giftBoxTall = RectF()
    private val giftLidTall = RectF()
    private val giftRibbonTall = RectF()
    private val giftBoxSmall = RectF()
    private val giftLidSmall = RectF()
    private val giftRibbonSmall = RectF()

    private val waveMatrix = Matrix()
    private val waveScaledPath = Path()

    // Pre-built Diwali shaders. The flame glow lives in the diya's mock units, so the draw-time
    // canvas scale (density x diya width) sizes it for every diya. The light strip spans the
    // view, so it is rebuilt when the view size changes (see [onSizeChanged]). The rocket
    // trail, head glow and muzzle flash are built in dp at fixed sizes (diwali-rockets-mock).
    private var flameGlowShader: Shader? = null
    private var lightStripShader: Shader? = null
    private var rocketTrailShader: Shader? = null
    private var rocketGlowShader: Shader? = null
    private var rocketFlashShader: Shader? = null

    // Diya row spread across the real view width (dp): an edge margin at each side, widths
    // alternating 42/36, the remaining width split into equal gaps. [diyaLayoutWidth]
    // remembers the width the current lefts (and rangoli dot centres) were computed for.
    private val diyaLefts = FloatArray(DIYA_COUNT)
    private val diyaWidths = floatArrayOf(42f, 36f, 42f, 36f, 42f, 36f)
    private var diyaLayoutWidth = 0f

    // Rangoli dots: a tiny arc of three dots in each of the five gaps between adjacent diyas.
    // X spans the view width (laid out with the diyas, mirrored with [mirror]); Y is an
    // offset from the baseline.
    private val rangoliDotXs = FloatArray(RANGOLI_GAP_COUNT * 3)
    private val rangoliDotYs = FloatArray(RANGOLI_GAP_COUNT * 3)
    private val rangoliDotDelays = FloatArray(RANGOLI_GAP_COUNT * 3)

    // Burst twinkle dot centres (60x60 viewBox) and their CSS animation delays, in seconds.
    private val burstDotXs = floatArrayOf(55f, 48.5f, 30f, 11.5f, 5f, 11.5f, 30f, 48.5f)
    private val burstDotYs = floatArrayOf(30f, 48.5f, 55f, 48.5f, 30f, 11.5f, 5f, 11.5f)
    private val burstDotDelays = floatArrayOf(-0.3f, -0.9f, -1.5f, -2.1f, -1.2f, -0.6f, -1.8f, -2.4f)

    // Diwali rockets: queued launches, rockets in flight, and live bursts. All times are
    // animation-time ms since [animStartMs]; state is cleared whenever the loop starts or
    // stops, so a restart begins with an empty sky.
    private val pendingRockets = ArrayList<RocketLaunch>()
    private val risingRockets = ArrayList<RocketLaunch>()
    private val liveBooms = ArrayList<LiveBoom>()
    private var lastSalvoMs = 0L

    // Diwali shockwave physics (diwali-physics-mock): detonation rings, the embers they shed,
    // the diya flare each passing front ignites, and the rangoli scatter spring. Like the
    // rockets, all of it is advanced only inside the frame loop from animMs-derived dt and
    // cleared by [clearRockets], so it exists only while the dressing is animating.
    private val shockRings = ArrayList<ShockRing>()
    private val embers = ArrayList<Ember>()
    private val diyaFlares = FloatArray(DIYA_COUNT)
    private val rangoliScatterX = FloatArray(RANGOLI_DOT_COUNT)
    private val rangoliScatterY = FloatArray(RANGOLI_DOT_COUNT)
    private val rangoliScatterVx = FloatArray(RANGOLI_DOT_COUNT)
    private val rangoliScatterVy = FloatArray(RANGOLI_DOT_COUNT)
    private var lastPhysicsAnimMs = 0L

    // Clock wobble: the fragment hands the home clock over with [attachClockView] and this
    // view's frame loop integrates the spring each frame and writes its rotation (the mock
    // drives the clock from the same loop as the shockwaves). A kick is only ever applied
    // while a ring front actually crosses the clock, so the clock is never touched in static
    // mode or for other packs, and the rotation resets to 0 with all the other state.
    private var clockView: View? = null
    private var clockKicked = false
    private var clockAngleDeg = 0f
    private var clockAngularVelDegS = 0f
    private val clockCentreDp = FloatArray(2)

    // Christmas bulb positions in the 340-wide mock (y in the 34-tall band) and delays.
    private val bulbXs = floatArrayOf(42f, 85f, 127f, 212f, 255f, 297f)
    private val bulbYs = floatArrayOf(13f, 17.5f, 16.5f, 16.5f, 17.5f, 13f)

    // Christmas animation state: the sleigh flyover, its sparkle trail, gift-pop confetti,
    // and the snow gust a passing sleigh leaves behind. Like the Diwali sky, all of it is
    // advanced only inside the frame loop and cleared on reconfigure or loop restart.
    private var sleighArt: VectorDrawable? = null
    private var sleighLaunch: SleighLaunch? = null
    private var lastSleighLaunchMs = 0L
    private val trailSparks = ArrayList<TrailSpark>()
    private val confetti = ArrayList<Confetti>()
    private var giftPopStartMs = -1L
    private var starFlashStartMs = -1L
    private var snowWindDpS = 0f
    private var lastChristmasAnimMs = 0L

    // New Year animation state (newyear-dressing-mock.html): the Midnight Drop, its gold
    // sparks and twin confetti cannons. All times are animation-clock offsets and the whole
    // block is cleared by [clearNewYear] on reconfigure or loop restart.
    private var ballDrop: BallDrop? = null
    private var lastAutoBallDropMs = 0L
    private val popSparks = ArrayList<PopSpark>()
    private val newYearConfetti = ArrayList<Confetti>()
    private var lastNewYearAnimMs = 0L

    private val frameRunnable = object : Runnable {
        override fun run() {
            if (!animating || !isVisible) return
            invalidate()
            postOnAnimationDelayed(this, ThemePackDecor.FRAME_INTERVAL_MS)
        }
    }

    /**
     * Shows the dressing for [pack] (hidden when the pack family is not decorated) and restarts
     * the frame loop only when something changed. [alignmentRight] mirrors the mock layout
     * (mock positions assume left-aligned text); [animate] false draws one static frame.
     */
    fun configure(pack: ThemePack, alignmentRight: Boolean, animate: Boolean) {
        val nextFamily = ThemePackDecor.familyFor(pack.id)
        if (nextFamily == null) {
            stop()
            return
        }
        val key = "${pack.id}|$alignmentRight|$animate"
        if (nextFamily == family && key == configKey) {
            isVisible = true
            return
        }
        configKey = key
        family = nextFamily
        mirror = alignmentRight
        animateRequested = animate
        // The pack changed: the sky starts empty (stale launch times would misfire).
        clearRockets()
        clearChristmas()
        clearNewYear()
        // The sleigh art is bundled only for its family; other packs never load it.
        sleighArt = if (nextFamily == ThemePackDecor.FAMILY_CHRISTMAS) {
            context.getDrawable(R.drawable.christmas_sleigh) as? VectorDrawable
        } else {
            null
        }
        lightPack = pack.mode == ThemePackCodec.MODE_LIGHT
        accent = ThemePackCodec.parseHex(pack.accent)
        accentSecondary = ThemePackCodec.parseHex(pack.accentSecondary)
        ink = ThemePackCodec.parseHex(pack.ink)
        inkMuted = ThemePackCodec.parseHex(pack.inkMuted)
        background = ThemePackCodec.parseHex(pack.background)
        snowColor = pack.snow?.let { ThemePackCodec.parseHex(it) } ?: 0
        buildGeometry()
        buildLightStripShader()
        isVisible = true
        requestLayout()
        updateAnimation()
        invalidate()
    }

    /** Tears the dressing down: stops the loop and hides the view. */
    fun stop() {
        if (family == null && configKey == null && isGone) return
        family = null
        configKey = null
        animateRequested = false
        updateAnimation()
        isGone = true
    }

    /**
     * Hands the home clock view to the dressing so effects can wobble it (Diwali detonation
     * shockwaves, Christmas sleigh gusts, the New Year Midnight Drop). The wobble spring is
     * integrated by this view's own frame loop (not a fragment animator), so
     * it starts and stops with the dressing: a loop restart or reconfigure resets the spring
     * and — if a kick ever rotated the clock — writes the rotation back to 0. Pass null on
     * view teardown to detach (and reset) it. Without an attached clock the spring state is
     * simply never advanced and the clock is never rotated.
     */
    fun attachClockView(view: View?) {
        resetClockWobble()
        clockView = view
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // The bottom light strip spans the view, so its shader follows the size.
        buildLightStripShader()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateAnimation()
    }

    override fun onDetachedFromWindow() {
        updateAnimation()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        updateAnimation()
    }

    /** Runs the loop only while a decorated family is shown, animation is on and the view shows. */
    private fun updateAnimation() {
        val shouldRun = family != null && animateRequested && isVisible &&
            isAttachedToWindow && windowVisibility == VISIBLE
        if (animating == shouldRun) return
        animating = shouldRun
        removeCallbacks(frameRunnable)
        // Effect times are offsets from animStartMs, so a loop restart empties the scene.
        clearRockets()
        clearChristmas()
        clearNewYear()
        if (shouldRun) {
            animStartMs = SystemClock.uptimeMillis()
            postOnAnimationDelayed(frameRunnable, ThemePackDecor.FRAME_INTERVAL_MS)
        }
    }

    /** Empties the sky: queued and rising rockets and live bursts all go. */
    private fun clearRockets() {
        pendingRockets.clear()
        risingRockets.clear()
        liveBooms.clear()
        lastSalvoMs = 0L
        // Shockwave state dies with the sky: rings, embers, flares, scatter and the clock
        // spring all reset, so a reconfigure or loop restart starts from rest.
        shockRings.clear()
        embers.clear()
        java.util.Arrays.fill(diyaFlares, 0f)
        java.util.Arrays.fill(rangoliScatterX, 0f)
        java.util.Arrays.fill(rangoliScatterY, 0f)
        java.util.Arrays.fill(rangoliScatterVx, 0f)
        java.util.Arrays.fill(rangoliScatterVy, 0f)
        lastPhysicsAnimMs = 0L
        resetClockWobble()
    }

    /** Zeros the clock spring; writes the rotation back only if a kick ever applied one. */
    private fun resetClockWobble() {
        if (clockKicked) clockView?.rotation = 0f
        clockKicked = false
        clockAngleDeg = 0f
        clockAngularVelDegS = 0f
    }

    /**
     * Clears the Christmas animation state (sleigh, trail, confetti, gift pop, star flash,
     * snow gust). The clock spring is shared with Diwali and is reset by [clearRockets].
     */
    private fun clearChristmas() {
        sleighLaunch = null
        lastSleighLaunchMs = 0L
        trailSparks.clear()
        confetti.clear()
        giftPopStartMs = -1L
        starFlashStartMs = -1L
        snowWindDpS = 0f
        lastChristmasAnimMs = 0L
    }

    /**
     * Clears the New Year animation state (Midnight Drop, gold sparks, confetti and the auto
     * timer). The clock spring is shared with Diwali/Christmas and is reset by [clearRockets],
     * so this never touches another family's clock or particles.
     */
    private fun clearNewYear() {
        ballDrop = null
        // -1 means "not started": the next update seeds the timer with the current
        // animation time, so a reconfigure cannot inherit an already-old auto deadline.
        lastAutoBallDropMs = -1L
        popSparks.clear()
        newYearConfetti.clear()
        lastNewYearAnimMs = 0L
    }

    /**
     * Fires the decorated family's celebration (the double-tap action): a 3-5 rocket salvo for
     * Diwali, a sleigh flyover for Christmas, the Midnight Drop for New Year. Ignored unless a
     * decorated dressing is animating: other packs, e-ink and animations-off see nothing.
     */
    fun fireSalvo() {
        if (!animating) return
        val nowMs = SystemClock.uptimeMillis() - animStartMs
        when (family) {
            ThemePackDecor.FAMILY_DIWALI -> queueSalvo(ThemePackDecor.celebrationSalvoSize(), nowMs)
            ThemePackDecor.FAMILY_CHRISTMAS -> {
                lastSleighLaunchMs = nowMs
                launchSleigh(nowMs)
            }
            ThemePackDecor.FAMILY_NEWYEAR -> startBallDrop(nowMs, grand = true)
        }
    }

    /** Queues [count] rockets staggered 180-430ms apart, starting at [nowMs] (mock: salvo). */
    private fun queueSalvo(count: Int, nowMs: Long) {
        var startMs = nowMs
        for (k in 0 until count) {
            if (k > 0) {
                startMs += ROCKET_STAGGER_MIN_MS + Random.nextLong(ROCKET_STAGGER_JITTER_MS)
            }
            pendingRockets.add(newRocket(startMs))
        }
    }

    /** One rocket: random spot in the right-hand sky, apex and flight time jittered per launch. */
    private fun newRocket(startMs: Long): RocketLaunch {
        val density = resources.displayMetrics.density.coerceAtLeast(0.1f)
        val viewW = width / density
        val viewH = height / density
        return RocketLaunch(
            x = viewW * (ROCKET_MIN_X_FRACTION +
                Random.nextFloat() * (ROCKET_MAX_X_FRACTION - ROCKET_MIN_X_FRACTION)),
            startY = viewH * ROCKET_START_Y_FRACTION,
            apexY = viewH * (ROCKET_MIN_APEX_FRACTION +
                Random.nextFloat() * (ROCKET_MAX_APEX_FRACTION - ROCKET_MIN_APEX_FRACTION)),
            startMs = startMs,
            durationMs = ROCKET_RISE_MIN_MS + Random.nextLong(ROCKET_RISE_JITTER_MS),
            patternIndex = Random.nextInt(ROCKET_PATTERN_COUNT),
        )
    }

    override fun onDraw(canvas: Canvas) {
        val fam = family ?: return
        val density = resources.displayMetrics.density.coerceAtLeast(0.1f)
        val viewW = width / density
        val viewH = height / density
        if (viewW <= 0f || viewH <= 0f) return
        val t = if (animating) (SystemClock.uptimeMillis() - animStartMs) / 1000f else 0f
        canvas.withScale(density, density) {
            when (fam) {
                ThemePackDecor.FAMILY_HALLOWEEN -> drawHalloween(canvas, viewW, viewH, t)
                ThemePackDecor.FAMILY_DIWALI -> drawDiwali(canvas, viewW, viewH, t)
                ThemePackDecor.FAMILY_CHRISTMAS -> drawChristmas(canvas, viewW, viewH, t)
                ThemePackDecor.FAMILY_NEWYEAR -> drawNewYear(canvas, viewW, viewH, t)
            }
        }
    }

    /**
     * Left edge (dp) of an element [elementW] dp wide placed [offset] dp from the mock's left
     * or right edge; right-aligned home text mirrors the mock, which swaps the anchors.
     */
    private fun edgeX(anchoredRight: Boolean, offset: Float, elementW: Float, viewW: Float): Float =
        if (anchoredRight != mirror) viewW - offset - elementW else offset

    /** Top edge (dp) of an element [elementH] dp tall placed [offset] dp from top or bottom. */
    private fun edgeY(anchoredBottom: Boolean, offset: Float, elementH: Float, viewH: Float): Float =
        if (anchoredBottom) viewH - offset - elementH else offset

    // ---- Halloween ----

    private fun drawHalloween(canvas: Canvas, viewW: Float, viewH: Float, t: Float) {
        // Spider web top-right, 82dp, gently floating (mock: floaty 11s).
        val webBob = if (animating) {
            ThemePackDecor.bobOffsetDp(ThemePackDecor.phase(t, periodS = 11f), amplitudeDp = 4f)
        } else 0f
        canvas.withTranslation(
            edgeX(anchoredRight = true, offset = 0f, elementW = 82f, viewW = viewW),
            webBob,
        ) {
            canvas.withScale(82f / 86f, 82f / 86f) {
                strokePaint.color = ink
                strokePaint.strokeWidth = 1.1f
                strokePaint.alpha = (0.38f * 255).toInt()
                canvas.drawPath(webFramePath, strokePaint)
                canvas.drawPath(webArcsPath, strokePaint)
                strokePaint.strokeWidth = 1f
                strokePaint.alpha = (0.5f * 255).toInt()
                canvas.drawPath(spiderThreadPath, strokePaint)
                strokePaint.strokeWidth = 0.9f
                canvas.drawPath(spiderLegsPath, strokePaint)
                fillPaint.color = ink
                fillPaint.alpha = (0.62f * 255).toInt()
                canvas.drawCircle(56f, 54f, 3f, fillPaint)
                canvas.drawCircle(56f, 49.5f, 1.8f, fillPaint)
            }
        }

        drawBat(canvas, viewW, mockLeft = 226f, top = 58f, width = 36f, periodS = 9f, t)
        drawBat(canvas, viewW, mockLeft = 118f, top = 36f, width = 26f, periodS = 7f, t)

        // Ghost right side, floating softly (mock: floaty 6s, drop-shadow soft).
        val ghostW = 46f
        val ghostBob = if (animating) {
            ThemePackDecor.bobOffsetDp(ThemePackDecor.phase(t, periodS = 6f), amplitudeDp = 3f)
        } else 0f
        canvas.withTranslation(
            edgeX(anchoredRight = true, offset = 118f, elementW = ghostW, viewW = viewW),
            320f + ghostBob,
        ) {
            canvas.withScale(ghostW / 36f, ghostW / 36f) {
                fillPaint.color = Color.WHITE
                fillPaint.alpha = 255
                canvas.drawPath(ghostBodyPath, fillPaint)
                fillPaint.color = GHOST_FEATURES
                canvas.drawCircle(13f, 15f, 2.1f, fillPaint)
                canvas.drawCircle(23f, 15f, 2.1f, fillPaint)
                canvas.drawOval(ghostMouth, fillPaint)
            }
        }

        // Jack-o'-lantern bottom-right, static (mock: animation:none).
        val pumpkinW = 56f
        val pumpkinScale = pumpkinW / 46f
        val pumpkinH = pumpkinW * 38f / 46f
        canvas.withTranslation(
            edgeX(anchoredRight = true, offset = 14f, elementW = pumpkinW, viewW = viewW),
            edgeY(anchoredBottom = true, offset = 22f, elementH = pumpkinH, viewH = viewH),
        ) {
            canvas.withScale(pumpkinScale, pumpkinScale) {
                fillPaint.color = TRUNK_BROWN
                fillPaint.alpha = 255
                canvas.drawPath(pumpkinStemPath, fillPaint)
                fillPaint.color = accent
                canvas.drawOval(pumpkinBody, fillPaint)
                strokePaint.color = Color.BLACK
                strokePaint.strokeWidth = 1.4f
                strokePaint.alpha = (0.22f * 255).toInt()
                canvas.drawOval(pumpkinRibOuter, strokePaint)
                canvas.drawOval(pumpkinRibInner, strokePaint)
                fillPaint.color = if (lightPack) PUMPKIN_FACE_LIGHT else PUMPKIN_FACE_DARK
                fillPaint.alpha = 255
                canvas.drawPath(pumpkinFacePath, fillPaint)
            }
        }
    }

    private fun drawBat(canvas: Canvas, viewW: Float, mockLeft: Float, top: Float, width: Float, periodS: Float, t: Float) {
        var dx = 0f
        var dy = 0f
        if (animating) {
            val p = ThemePackDecor.phase(t, periodS)
            // Mock drift: translate(-7px, 4px) at mid-cycle, mirrored side to side.
            dx = ThemePackDecor.driftOffsetXDp(p, amplitudeDp = 7f)
            dy = ThemePackDecor.driftOffsetYDp(p, amplitudeDp = 4f)
        }
        canvas.withTranslation(
            edgeX(anchoredRight = false, offset = mockLeft, elementW = width, viewW = viewW) + dx,
            top + dy,
        ) {
            canvas.withScale(width / 40f, width / 40f) {
                fillPaint.color = accentSecondary
                fillPaint.alpha = 255
                canvas.drawPath(batPath, fillPaint)
                fillPaint.color = background
                canvas.drawCircle(18.6f, 8.6f, 0.8f, fillPaint)
                canvas.drawCircle(21.4f, 8.6f, 0.8f, fillPaint)
            }
        }
    }

    // ---- Diwali ----

    private fun drawDiwali(canvas: Canvas, viewW: Float, viewH: Float, t: Float) {
        // The diya row spreads across the actual screen width; rebuild only when it changes.
        if (diyaLayoutWidth != viewW) buildDiyaLayout(viewW)

        // Rockets are time-based animation state: no salvo, flight or burst in the static
        // frame (e-ink, animations off), and their times run on the animation clock.
        val animMs = if (animating) (t * 1000f).toLong() else 0L
        if (animating) {
            updateRockets(animMs)
            // Shockwave physics (rings, embers, flares, scatter, clock spring) runs only
            // here, inside the frame loop, from the same animation clock.
            updateShockPhysics(animMs, viewW, viewH)
        }

        // Light pooling along the bottom edge from the diya row (Diwali-only).
        lightStripShader?.let {
            gradientPaint.shader = it
            canvas.drawRect(0f, viewH - LIGHT_STRIP_HEIGHT_DP, viewW, viewH, gradientPaint)
            gradientPaint.shader = null
        }

        // Tiny rangoli dot arcs in the gaps between the diyas, gently twinkling.
        drawRangoliDots(canvas, viewW, viewH, t)

        // Burst positions adapted from the mock: the real clock is much larger than the
        // mock's, so the big top burst moves to the top-right and the left burst joins
        // the right side below the lotus, keeping decor out from under the text.
        drawBurst(canvas, viewW, left = 330f, top = 54f, size = 66f, periodS = 3f, delayS = 0f, t)
        drawBurst(canvas, viewW, left = 344f, top = 268f, size = 44f, periodS = 3.6f, delayS = 1.3f, t)
        drawBurst(canvas, viewW, left = 292f, top = 178f, size = 30f, periodS = 2.6f, delayS = 0.7f, t)

        // Lotus right side, static (mock: animation:none).
        val lotusW = 42f
        canvas.withTranslation(
            edgeX(anchoredRight = true, offset = 18f, elementW = lotusW, viewW = viewW),
            214f,
        ) {
            canvas.withScale(lotusW / 40f, lotusW / 40f) {
                fillPaint.color = accentSecondary
                fillPaint.alpha = (0.9f * 255).toInt()
                canvas.drawPath(lotusPath, fillPaint)
                strokePaint.color = accent
                strokePaint.strokeWidth = 1.2f
                strokePaint.alpha = (0.7f * 255).toInt()
                canvas.drawPath(lotusBasePath, strokePaint)
            }
        }

        // Diyas evenly across the bottom edge, flames flickering (mock: flicker 1.5s,
        // per-flame phase).
        for (i in diyaLefts.indices) {
            drawDiya(canvas, viewW, viewH, left = diyaLefts[i], width = diyaWidths[i], flameIndex = i, t)
        }

        // Rockets and bursts draw last, so trails and sparks sit over the static dressing;
        // the shockwave rings wash over the bursts (mock order) and the embers fall over it all.
        if (animating) {
            drawRockets(canvas, animMs)
            drawShockRings(canvas, animMs)
            drawEmbers(canvas, animMs)
        }
    }

    /**
     * Spreads the six diyas over the actual view width: a [DIYA_EDGE_MARGIN_DP] margin at
     * each edge, widths alternating 42/36, the remaining width split into equal gaps. The
     * rangoli dot arcs sit centred in each gap, so their X centres follow the same layout.
     * Mirroring swaps the 42/36 alternation via [edgeX]; the layout itself is symmetric.
     */
    private fun buildDiyaLayout(viewW: Float) {
        diyaLayoutWidth = viewW
        var used = 2f * DIYA_EDGE_MARGIN_DP
        for (w in diyaWidths) used += w
        val gap = ((viewW - used) / (DIYA_COUNT - 1)).coerceAtLeast(0f)
        var left = DIYA_EDGE_MARGIN_DP
        for (i in diyaLefts.indices) {
            diyaLefts[i] = left
            left += diyaWidths[i] + gap
        }
        var dot = 0
        for (gapIndex in 0 until RANGOLI_GAP_COUNT) {
            val gapCentre = (diyaLefts[gapIndex] + diyaWidths[gapIndex] + diyaLefts[gapIndex + 1]) / 2f
            for (d in 0 until 3) {
                rangoliDotXs[dot] = gapCentre + (d - 1) * RANGOLI_DOT_SPACING_DP
                dot++
            }
        }
    }

    /** Three accentSecondary dots in each gap between adjacent diyas, on a shallow arc. */
    private fun drawRangoliDots(canvas: Canvas, viewW: Float, viewH: Float, t: Float) {
        val baselineY = viewH - RANGOLI_BOTTOM_DP
        fillPaint.color = accentSecondary
        for (i in rangoliDotXs.indices) {
            val alpha = if (animating) {
                RANGOLI_DOT_ALPHA * ThemePackDecor.twinkleAlpha(
                    ThemePackDecor.phase(t, RANGOLI_TWINKLE_PERIOD_S, rangoliDotDelays[i])
                )
            } else RANGOLI_DOT_ALPHA
            fillPaint.alpha = (alpha * 255).toInt()
            val x = if (mirror) viewW - rangoliDotXs[i] else rangoliDotXs[i]
            // A shockwave front scatters a dot; its spring pulls the offset back to zero
            // (never nonzero in static frames — the state is cleared with the sky).
            val scatterX = if (animating) rangoliScatterX[i] else 0f
            val scatterY = if (animating) rangoliScatterY[i] else 0f
            canvas.drawCircle(
                x + scatterX,
                baselineY + rangoliDotYs[i] + scatterY,
                RANGOLI_DOT_RADIUS_DP,
                fillPaint,
            )
        }
    }

    private fun drawBurst(
        canvas: Canvas,
        viewW: Float,
        left: Float,
        top: Float,
        size: Float,
        periodS: Float,
        delayS: Float,
        t: Float,
    ) {
        val burstAlpha = if (animating) {
            ThemePackDecor.twinkleAlpha(ThemePackDecor.phase(t, periodS, delayS))
        } else 1f
        canvas.withTranslation(
            edgeX(anchoredRight = false, offset = left, elementW = size, viewW = viewW),
            top,
        ) {
            canvas.withScale(size / 60f, size / 60f) {
                strokePaint.color = accent
                strokePaint.strokeWidth = 1.4f
                strokePaint.alpha = (0.85f * burstAlpha * 255).toInt()
                canvas.drawPath(burstRaysPath, strokePaint)
                fillPaint.color = accent
                fillPaint.alpha = (burstAlpha * 255).toInt()
                canvas.drawCircle(30f, 30f, 2f, fillPaint)
                fillPaint.color = accentSecondary
                for (i in burstDotXs.indices) {
                    val dotAlpha = if (animating) {
                        burstAlpha * ThemePackDecor.twinkleAlpha(ThemePackDecor.phase(t, periodS, burstDotDelays[i]))
                    } else 1f
                    fillPaint.alpha = (dotAlpha * 255).toInt()
                    canvas.drawCircle(burstDotXs[i], burstDotYs[i], 1.6f, fillPaint)
                }
            }
        }
    }

    private fun drawDiya(
        canvas: Canvas,
        viewW: Float,
        viewH: Float,
        left: Float,
        width: Float,
        flameIndex: Int,
        t: Float,
    ) {
        val diyaH = width * 26f / 36f
        canvas.withTranslation(
            edgeX(anchoredRight = false, offset = left, elementW = width, viewW = viewW),
            edgeY(anchoredBottom = true, offset = DIYA_BOTTOM_OFFSET_DP, elementH = diyaH, viewH = viewH),
        ) {
            canvas.withScale(width / 36f, width / 36f) {
                // Glow behind the flame: radial halo in mock units, sized by the canvas scale.
                // A passing shockwave front flares it (bigger and brighter, decaying back to
                // idle); static frames never flare, so they draw exactly the idle glow.
                val flare = if (animating) diyaFlares[flameIndex] else 0f
                flameGlowShader?.let {
                    gradientPaint.shader = it
                    gradientPaint.alpha = (ThemePackDecor.flareGlowAlpha(FLAME_GLOW_ALPHA, flare) * 255).toInt()
                    val idleScale = if (animating) {
                        0.9f + 0.1f * ThemePackDecor.eased(
                            ThemePackDecor.phase(t, FLICKER_PERIOD_S, flameIndex * FLAME_PHASE_STEP_S),
                        )
                    } else 1f
                    canvas.drawCircle(
                        18f,
                        7f,
                        FLAME_GLOW_RADIUS_DP * ThemePackDecor.flareGlowScale(idleScale, flare),
                        gradientPaint,
                    )
                    gradientPaint.shader = null
                    // Same shared paint: restore full alpha for the other gradient draws.
                    gradientPaint.alpha = 255
                }
                // Flame flickers on its base pivot (mock: transform-origin 50% 100%).
                var flickerScale = 1f
                var flickerAlpha = 1f
                if (animating) {
                    val p = ThemePackDecor.phase(t, FLICKER_PERIOD_S, flameIndex * FLAME_PHASE_STEP_S)
                    flickerScale = ThemePackDecor.flickerScaleY(p)
                    flickerAlpha = ThemePackDecor.flickerAlpha(p)
                }
                canvas.withTranslation(18f, 10.5f) {
                    canvas.withScale(1f, flickerScale) {
                        canvas.withTranslation(-18f, -10.5f) {
                            fillPaint.color = accent
                            fillPaint.alpha = (flickerAlpha * 255).toInt()
                            canvas.drawPath(flamePath, fillPaint)
                            fillPaint.color = FLAME_INNER
                            fillPaint.alpha = ((if (lightPack) 0.35f else 0.95f) * flickerAlpha * 255).toInt()
                            canvas.drawPath(flameInnerPath, fillPaint)
                        }
                    }
                }
                // Bowl and rim.
                fillPaint.color = DIYA_BOWL
                fillPaint.alpha = 255
                canvas.drawPath(diyaBowlPath, fillPaint)
                fillPaint.color = DIYA_RIM
                canvas.drawOval(diyaRim, fillPaint)
            }
        }
    }

    // ---- Diwali rockets (diwali-rockets-mock.html) ----

    /**
     * Advances the rocket state machine in animation time: rolls the auto salvo every
     * [ThemePackDecor.ROCKET_SALVO_PERIOD_MS], launches queued rockets whose start time has
     * arrived, detonates finished flights and expires old bursts. Called from the frame loop
     * only; rockets never post their own callbacks.
     */
    private fun updateRockets(animMs: Long) {
        if (animMs - lastSalvoMs >= ThemePackDecor.ROCKET_SALVO_PERIOD_MS) {
            lastSalvoMs = animMs
            val evening = ThemePackDecor.isEveningHour(Calendar.getInstance().get(Calendar.HOUR_OF_DAY))
            queueSalvo(ThemePackDecor.salvoSizeFor(Random.nextFloat(), evening), animMs)
        }
        // Launches whose start time has arrived begin rising.
        val queued = pendingRockets.iterator()
        while (queued.hasNext()) {
            val rocket = queued.next()
            if (rocket.startMs <= animMs) {
                queued.remove()
                risingRockets.add(rocket)
            }
        }
        // A finished flight detonates — unless the sky is already at the burst cap, in which
        // case the rocket is skipped rather than queued (mock: boomLive() < MAX_LIVE).
        // Unlike the mock we let an over-cap rocket finish its climb before fizzling
        // without bursting (the mock skips the launch itself); visual-only difference,
        // kept because aborting a rising trail looks like a glitch.
        var flight = 0
        while (flight < risingRockets.size) {
            val rocket = risingRockets[flight]
            if (animMs >= rocket.startMs + rocket.durationMs) {
                risingRockets.removeAt(flight)
                if (liveBooms.size < ThemePackDecor.MAX_LIVE_BOOMS) {
                    liveBooms.add(buildBoom(rocket, animMs))
                    // Every detonation also emits a shockwave ring and sheds embers.
                    spawnShockRing(rocket.x, rocket.apexY, animMs)
                    spawnEmbers(rocket.x, rocket.apexY, animMs)
                }
            } else flight++
        }
        var burst = 0
        while (burst < liveBooms.size) {
            val boom = liveBooms[burst]
            if (animMs >= boom.startMs + boom.fadeMs) liveBooms.removeAt(burst) else burst++
        }
    }

    /**
     * Spawns one detonation shockwave ring (diwali-physics-mock): a circle expanding from the
     * boom point at [ThemePackDecor.SHOCKWAVE_SPEED_DP_S] over [ThemePackDecor.SHOCKWAVE_LIFE_MS].
     * Called at detonation only; the per-frame advance happens in [updateShockPhysics].
     */
    private fun spawnShockRing(x: Float, y: Float, startMs: Long) {
        shockRings.add(
            ShockRing(x, y, startMs, prevRadius = ThemePackDecor.ringRadiusAt(0)),
        )
    }

    /**
     * Spawns [ThemePackDecor.emberCountFor] embers around a detonation point (mock spawnEmbers):
     * small sideways velocity, a slight rise or fall, a 2.2-4s life, a cream/accent colour mix
     * and a random twinkle phase. Total embers are capped at [EMBER_CAP]; the oldest go first.
     */
    private fun spawnEmbers(x: Float, y: Float, startMs: Long) {
        val count = ThemePackDecor.emberCountFor(Random.nextFloat())
        for (i in 0 until count) {
            val colourRoll = Random.nextFloat()
            val colour = when {
                colourRoll < 0.4f -> accentSecondary
                colourRoll < 0.7f -> ROCKET_CREAM
                else -> accent
            }
            embers.add(
                Ember(
                    x = x + (Random.nextFloat() * 2f - 1f) * EMBER_SPAWN_JITTER_DP,
                    y = y + (Random.nextFloat() * 2f - 1f) * EMBER_SPAWN_JITTER_DP,
                    vx = (Random.nextFloat() * 2f - 1f) * EMBER_VX_RANGE_DP,
                    vy = EMBER_VY_MIN_DP + Random.nextFloat() * EMBER_VY_RANGE_DP,
                    birthMs = startMs,
                    ttlMs = EMBER_TTL_MIN_MS + Random.nextLong(EMBER_TTL_JITTER_MS),
                    color = colour,
                    phase = Random.nextFloat() * TWO_PI_F,
                ),
            )
        }
        while (embers.size > ThemePackDecor.EMBER_CAP) embers.removeAt(0)
    }

    /**
     * Advances all shockwave state one frame: ring expansion and its front-crossing impulses
     * (diya flare, rangoli scatter, clock kick), ember physics, flare decay, the scatter
     * spring and the clock spring. Called from [drawDiwali] only, inside the frame loop, with
     * dt derived from the animation clock (capped like the mock at 50ms) — never from its own
     * posted callbacks.
     */
    private fun updateShockPhysics(animMs: Long, viewW: Float, viewH: Float) {
        val dtS = ((animMs - lastPhysicsAnimMs) / 1000f).coerceIn(0f, PHYSICS_MAX_DT_S)
        lastPhysicsAnimMs = animMs
        stepShockRings(animMs, viewW, viewH)
        stepEmbers(animMs, viewH, dtS)
        for (i in diyaFlares.indices) diyaFlares[i] = ThemePackDecor.flareDecay(diyaFlares[i], dtS)
        stepRangoliScatter(dtS)
        stepClockWobble(dtS)
    }

    /** Expands the rings and applies their front-crossing impulses; expires finished rings. */
    private fun stepShockRings(animMs: Long, viewW: Float, viewH: Float) {
        var i = 0
        while (i < shockRings.size) {
            val ring = shockRings[i]
            val ageMs = animMs - ring.startMs
            if (ageMs >= ThemePackDecor.SHOCKWAVE_LIFE_MS) {
                shockRings.removeAt(i)
                continue
            }
            val radiusNow = ThemePackDecor.ringRadiusAt(ageMs)
            applyRingImpulses(ring, radiusNow, viewW, viewH)
            ring.prevRadius = radiusNow
            i++
        }
    }

    /**
     * The reactions a passing ring front triggers (mock drawRings hit()): the diya flame whose
     * glow centre it crosses flares, the rangoli dot it crosses gets a radial impulse, and the
     * clock centre crossing kicks the wobble spring. Targets are at their home positions.
     */
    private fun applyRingImpulses(ring: ShockRing, radiusNow: Float, viewW: Float, viewH: Float) {
        val radPrev = ring.prevRadius

        // Diya flame flares: the glow centre sits at mock (18, 7) in each diya's scaled box.
        for (i in diyaFlares.indices) {
            val diyaW = diyaWidths[i]
            val scale = diyaW / 36f
            val glowX = edgeX(anchoredRight = false, offset = diyaLefts[i], elementW = diyaW, viewW = viewW) + 18f * scale
            val glowY = viewH - DIYA_BOTTOM_OFFSET_DP - diyaW * 26f / 36f + 7f * scale
            val d = hypot(glowX - ring.x, glowY - ring.y)
            if (ThemePackDecor.hitBetween(d, radiusNow, radPrev)) diyaFlares[i] = 1f
        }

        // Rangoli scatter: radial impulse away from the blast (mock: 60-110dp/s magnitude).
        val baselineY = viewH - RANGOLI_BOTTOM_DP
        for (i in rangoliDotXs.indices) {
            val dotX = if (mirror) viewW - rangoliDotXs[i] else rangoliDotXs[i]
            val dotY = baselineY + rangoliDotYs[i]
            val d = hypot(dotX - ring.x, dotY - ring.y)
            if (ThemePackDecor.hitBetween(d, radiusNow, radPrev)) {
                val dx = dotX - ring.x
                val dy = dotY - ring.y
                val length = hypot(dx, dy).coerceAtLeast(0.001f)
                val impulse = RANGOLI_SCATTER_MIN_DP_S + Random.nextFloat() * RANGOLI_SCATTER_RANGE_DP_S
                rangoliScatterVx[i] += dx / length * impulse
                rangoliScatterVy[i] += dy / length * impulse
            }
        }

        // Clock wobble: one kick per front crossing of the clock centre.
        if (updateClockCentreDp()) {
            val d = hypot(clockCentreDp[0] - ring.x, clockCentreDp[1] - ring.y)
            if (ThemePackDecor.hitBetween(d, radiusNow, radPrev)) {
                clockAngularVelDegS += ThemePackDecor.clockKickDegS(clockCentreDp[0], ring.x, Random.nextFloat())
                clockKicked = true
                clockView?.let { clock ->
                    // Mock transform-origin 30% 80%: the clock tips about its lower-left area.
                    clock.pivotX = clock.width * CLOCK_PIVOT_X_FRACTION
                    clock.pivotY = clock.height * CLOCK_PIVOT_Y_FRACTION
                }
            }
        }
    }

    /**
     * Fills [clockCentreDp] with the attached clock's centre in this view's dp space, walking
     * up the layout parents. False when there is no clock, it is detached, or it is not laid
     * out yet (e.g. the words clock has the digital clock hidden) — in which case no kick.
     * The accumulated offsets are view pixels; convert with the real pixel density, NOT the
     * dp-space view width (a wrong divisor puts the centre near the origin and biases every
     * kick to one side).
     */
    private fun updateClockCentreDp(): Boolean {
        val clock = clockView ?: return false
        if (!clock.isAttachedToWindow || clock.width <= 0 || clock.height <= 0) return false
        val density = resources.displayMetrics.density.coerceAtLeast(0.1f)
        var px = 0f
        var py = 0f
        var node: Any? = clock
        while (node is View && node !== this) {
            px += node.left
            py += node.top
            node = node.parent
        }
        clockCentreDp[0] = (px + clock.width / 2f) / density
        clockCentreDp[1] = (py + clock.height / 2f) / density
        return true
    }

    /** Integrates the clock wobble spring and writes the clamped rotation to the clock view. */
    private fun stepClockWobble(dtS: Float) {
        if (!clockKicked) return
        val state = ThemePackDecor.clockSpringStep(clockAngleDeg, clockAngularVelDegS, dtS)
        clockAngleDeg = state.angleDeg
        clockAngularVelDegS = state.angularVelDegS
        clockView?.rotation = clockAngleDeg
    }

    /** Rangoli scatter spring: pull home, exponential damping, integrate ([ThemePackDecor.scatterSpringStep]). */
    private fun stepRangoliScatter(dtS: Float) {
        for (i in rangoliDotXs.indices) {
            val state = ThemePackDecor.scatterSpringStep(
                rangoliScatterX[i], rangoliScatterY[i], rangoliScatterVx[i], rangoliScatterVy[i], dtS,
            )
            rangoliScatterX[i] = state.offsetX
            rangoliScatterY[i] = state.offsetY
            rangoliScatterVx[i] = state.vx
            rangoliScatterVy[i] = state.vy
        }
    }

    /** Ember physics: gravity, integration, light-strip bounce with settle (mock stepEmbers). */
    private fun stepEmbers(animMs: Long, viewH: Float, dtS: Float) {
        val floorY = viewH - LIGHT_STRIP_HEIGHT_DP
        var i = 0
        while (i < embers.size) {
            val ember = embers[i]
            if (animMs - ember.birthMs >= ember.ttlMs) {
                embers.removeAt(i)
                continue
            }
            val state = ThemePackDecor.emberStep(ember.x, ember.y, ember.vx, ember.vy, dtS, floorY)
            ember.x = state.x
            ember.y = state.y
            ember.vx = state.vx
            ember.vy = state.vy
            i++
        }
    }

    /** Draws the shockwave rings over the bursts: cream circles fading and thinning as they go. */
    private fun drawShockRings(canvas: Canvas, animMs: Long) {
        for (ring in shockRings) {
            val ageMs = animMs - ring.startMs
            if (ageMs < 0 || ageMs >= ThemePackDecor.SHOCKWAVE_LIFE_MS) continue
            strokePaint.color = ROCKET_CREAM
            strokePaint.alpha = (ThemePackDecor.ringStrokeAlphaAt(ageMs) * 255).toInt()
            strokePaint.strokeWidth = ThemePackDecor.ringStrokeWidthAt(ageMs)
            canvas.drawCircle(
                ring.x,
                ring.y,
                ThemePackDecor.ringRadiusAt(ageMs),
                strokePaint,
            )
        }
    }

    /** Draws the embers: small twinkling dots fading out over their life (mock drawEmbers). */
    private fun drawEmbers(canvas: Canvas, animMs: Long) {
        val timeS = animMs / 1000f
        for (ember in embers) {
            fillPaint.color = ember.color
            fillPaint.alpha = (
                ThemePackDecor.emberAlpha(
                    lifeS = (animMs - ember.birthMs) / 1000f,
                    ttlS = ember.ttlMs / 1000f,
                    timeS = timeS,
                    phase = ember.phase,
                ) * 255
                ).toInt()
            canvas.drawCircle(ember.x, ember.y, EMBER_RADIUS_DP, fillPaint)
        }
        // The shared fill paint is reused by the static dressing, which expects full alpha.
        fillPaint.alpha = 255
    }

    /**
     * Builds one burst's geometry once at detonation (rare, so allocations are fine here):
     * a random pattern from five, sized [ROCKET_BURST_SIZE_DP] with per-launch jitter. All
     * coordinates end up in absolute dp, so drawing is transform and alpha only.
     */
    private fun buildBoom(rocket: RocketLaunch, startMs: Long): LiveBoom {
        val burstSize = ROCKET_BURST_SIZE_DP * (0.85f + Random.nextFloat() * 0.3f)
        val u = burstSize / BOOM_BOX_UNITS // dp per mock unit (the mock viewBox is 60x60)
        val cx = rocket.x
        val cy = rocket.apexY
        return when (rocket.patternIndex % ROCKET_PATTERN_COUNT) {
            PATTERN_RING -> ringBoom(cx, cy, u, startMs)
            PATTERN_WILLOW -> willowBoom(cx, cy, u, startMs)
            PATTERN_PALM -> palmBoom(cx, cy, u, startMs)
            PATTERN_DOUBLE_RING -> doubleRingBoom(cx, cy, u, startMs)
            else -> chrysanthemumBoom(cx, cy, u, startMs)
        }
    }

    /** Chrysanthemum: 8-12 radial accent rays, twinkle dots at alternating tips, centre dot. */
    private fun chrysanthemumBoom(cx: Float, cy: Float, u: Float, startMs: Long): LiveBoom {
        val rays = Path()
        val dots = ArrayList<BoomDot>(6)
        val n = 8 + Random.nextInt(5)
        for (k in 0 until n) {
            val a = k * TWO_PI_F / n
            val j = 0.9f + Random.nextFloat() * 0.25f
            val innerX = cx + 7f * u * cos(a)
            val innerY = cy + 7f * u * sin(a)
            val tipX = cx + 25f * j * u * cos(a)
            val tipY = cy + 25f * j * u * sin(a)
            rays.moveTo(innerX, innerY)
            rays.lineTo(tipX, tipY)
            if (k % 2 == 1) {
                dots.add(BoomDot(tipX, tipY, 1.7f * u, accentSecondary, -Random.nextFloat() * BOOM_TWINKLE_PERIOD_S))
            }
        }
        return LiveBoom(cx, cy, startMs, fadeMs = 1500, rays, 1.5f * u, accent, dots, 2.1f * u, accent, null)
    }

    /** Ring: 11-14 glowing dots on a loose circle, every third accentSecondary, cream centre. */
    private fun ringBoom(cx: Float, cy: Float, u: Float, startMs: Long): LiveBoom {
        val n = 11 + Random.nextInt(4)
        val radius = (21f + Random.nextFloat() * 4f) * u
        val dots = ArrayList<BoomDot>(n)
        for (k in 0 until n) {
            val a = k * TWO_PI_F / n
            dots.add(
                BoomDot(
                    cx + radius * cos(a), cy + radius * sin(a),
                    (1.5f + Random.nextFloat() * 1.3f) * u,
                    if (k % 3 == 0) accentSecondary else accent,
                    -Random.nextFloat() * BOOM_TWINKLE_PERIOD_S,
                )
            )
        }
        return LiveBoom(cx, cy, startMs, fadeMs = 1600, null, 0f, 0, dots, 1.8f * u, ROCKET_CREAM, null)
    }

    /**
     * Willow: 6-8 drooping cream arcs; spark dots at the tips fall 20-42dp over 1.5-2.4s,
     * drifting up to ±7dp sideways, outliving the main boom.
     */
    private fun willowBoom(cx: Float, cy: Float, u: Float, startMs: Long): LiveBoom {
        val arcs = Path()
        val sparks = ArrayList<WillowSpark>(8)
        val n = 6 + Random.nextInt(3)
        for (k in 0 until n) {
            val a = k * TWO_PI_F / n + Random.nextFloat() * 0.2f
            val tipX = cx + 24f * u * cos(a)
            val tipY = cy + (18f * abs(sin(a)) + 4f) * u
            val midA = k * TWO_PI_F / n + 0.1f
            arcs.moveTo(cx, cy)
            arcs.quadTo(cx + 20f * u * cos(midA), cy + 6f * u * sin(midA), tipX, tipY)
            sparks.add(
                WillowSpark(
                    tipX, tipY, 1.6f * u,
                    (Random.nextFloat() - 0.5f) * 2f * WILLOW_DRIFT_DP,
                    WILLOW_FALL_MIN_DP + Random.nextFloat() * (WILLOW_FALL_MAX_DP - WILLOW_FALL_MIN_DP),
                    WILLOW_FALL_MIN_MS + Random.nextFloat() * (WILLOW_FALL_MAX_MS - WILLOW_FALL_MIN_MS),
                )
            )
        }
        return LiveBoom(cx, cy, startMs, fadeMs = 2200, arcs, 1.2f * u, ROCKET_CREAM, emptyList(), 0f, 0, sparks)
    }

    /** Palm: 5-6 thick curved accent fronds with accentSecondary crackle tips. */
    private fun palmBoom(cx: Float, cy: Float, u: Float, startMs: Long): LiveBoom {
        val fronds = Path()
        val dots = ArrayList<BoomDot>(6)
        val n = 5 + Random.nextInt(2)
        for (k in 0 until n) {
            val a = k * TWO_PI_F / n + Random.nextFloat() * 0.3f
            val midX = cx + 14f * u * cos(a)
            val midY = cy + 14f * u * sin(a)
            val tipX = cx + 26f * u * cos(a)
            val tipY = cy + 26f * u * sin(a)
            fronds.moveTo(cx, cy)
            fronds.quadTo(midX, midY, tipX, tipY)
            dots.add(BoomDot(tipX, tipY, 2.1f * u, accentSecondary, -Random.nextFloat() * BOOM_TWINKLE_PERIOD_S))
        }
        return LiveBoom(cx, cy, startMs, fadeMs = 1400, fronds, 2.4f * u, accent, dots, 2.4f * u, accentSecondary, null)
    }

    /** Double-ring: 8 inner accent dots and 14 outer accentSecondary dots in opposite phase. */
    private fun doubleRingBoom(cx: Float, cy: Float, u: Float, startMs: Long): LiveBoom {
        val outerRadius = (24f + Random.nextFloat() * 2f) * u
        val dots = ArrayList<BoomDot>(22)
        for (k in 0 until 8) {
            val a = k * TWO_PI_F / 8f
            dots.add(BoomDot(cx + 11f * u * cos(a), cy + 11f * u * sin(a), 1.8f * u, accent, 0f))
        }
        // Half a twinkle period apart twirls the rings in opposite phase (mock: delay -.55s).
        for (k in 0 until 14) {
            val a = k * TWO_PI_F / 14f + 0.2f
            dots.add(
                BoomDot(
                    cx + outerRadius * cos(a), cy + outerRadius * sin(a), 1.4f * u,
                    accentSecondary, -BOOM_TWINKLE_PERIOD_S / 2f,
                )
            )
        }
        return LiveBoom(cx, cy, startMs, fadeMs = 1700, null, 0f, 0, dots, 1.6f * u, ROCKET_CREAM, null)
    }

    /** Draws the rising trails and the live bursts over the static dressing. */
    private fun drawRockets(canvas: Canvas, animMs: Long) {
        for (rocket in risingRockets) drawRocketTrail(canvas, rocket, animMs)
        for (boom in liveBooms) drawBoom(canvas, boom, animMs)
    }

    /** Cream trail bar and warm glow dot riding the head of a rising rocket. */
    private fun drawRocketTrail(canvas: Canvas, rocket: RocketLaunch, animMs: Long) {
        val p = (animMs - rocket.startMs).toFloat() / rocket.durationMs
        if (p <= 0f || p >= 1f) return
        // Decelerating rise (mock: cubic ease-out).
        val eased = 1f - (1f - p).pow(3)
        val headY = rocket.startY + (rocket.apexY - rocket.startY) * eased
        // Mock opacity keyframes: in by 10%, held to 75%, then fading away.
        val alpha = when {
            p < 0.10f -> p / 0.10f
            p < 0.75f -> 1f
            p < 0.92f -> 1f - 0.45f * ((p - 0.75f) / 0.17f)
            else -> 0.55f * (1f - (p - 0.92f) / 0.08f)
        }
        val widthScale = if (p < 0.92f) 1f else 0.55f * (1f - (p - 0.92f) / 0.08f)
        val trailShader = rocketTrailShader ?: return
        val glowShader = rocketGlowShader ?: return
        gradientPaint.shader = trailShader
        gradientPaint.alpha = (alpha * 255).toInt()
        val halfWidth = ROCKET_TRAIL_WIDTH_DP / 2f * widthScale
        canvas.withTranslation(rocket.x, headY) {
            canvas.drawRect(-halfWidth, 0f, halfWidth, ROCKET_TRAIL_LENGTH_DP, gradientPaint)
        }
        gradientPaint.shader = glowShader
        canvas.drawCircle(rocket.x, headY, ROCKET_GLOW_RADIUS_DP, gradientPaint)
        gradientPaint.shader = null
        // The shared paint is reused by the static light strip and diya glow, which
        // expect full alpha; leave no fading trail alpha behind for them to inherit.
        gradientPaint.alpha = 255
    }

    /** One burst: mock `@keyframes boom` envelope over the pre-built geometry. */
    private fun drawBoom(canvas: Canvas, boom: LiveBoom, animMs: Long) {
        val p = (animMs - boom.startMs).toFloat() / boom.fadeMs
        if (p <= 0f || p >= 1f) return
        // Pop in fast, hold, then swell slightly as it fades.
        val scale = when {
            p < 0.12f -> 0.15f + 0.40f * (p / 0.12f)
            p < 0.30f -> 0.55f + 0.45f * ((p - 0.12f) / 0.18f)
            else -> 1f + 0.22f * ((p - 0.30f) / 0.70f)
        }
        val alpha = when {
            p < 0.12f -> p / 0.12f
            p < 0.30f -> 1f - 0.05f * ((p - 0.12f) / 0.18f)
            else -> 0.95f * (1f - (p - 0.30f) / 0.70f)
        }
        canvas.save()
        canvas.scale(scale, scale, boom.x, boom.y)

        // Muzzle flash for the first half second (mock: .flash).
        val flashP = (animMs - boom.startMs).toFloat() / ROCKET_FLASH_MS
        rocketFlashShader?.takeIf { flashP in 0f..1f }?.let {
            gradientPaint.shader = it
            gradientPaint.alpha = ((0.95f * (1f - flashP)) * 255).toInt()
            val flashScale = 0.2f + 1.4f * flashP
            canvas.save()
            canvas.scale(flashScale, flashScale, boom.x, boom.y)
            canvas.drawCircle(boom.x, boom.y, ROCKET_FLASH_RADIUS_DP, gradientPaint)
            canvas.restore()
            gradientPaint.shader = null
            // Same shared paint: restore full alpha for the strip/diya glow draws.
            gradientPaint.alpha = 255
        }

        boom.raysPath?.let {
            strokePaint.color = boom.rayColor
            strokePaint.strokeWidth = boom.rayStrokeWidth
            strokePaint.alpha = (alpha * 255).toInt()
            canvas.drawPath(it, strokePaint)
        }
        if (boom.centreRadius > 0f) {
            fillPaint.color = boom.centreColor
            fillPaint.alpha = (alpha * 255).toInt()
            canvas.drawCircle(boom.x, boom.y, boom.centreRadius, fillPaint)
        }
        val twinkleT = animMs / 1000f
        for (dot in boom.dots) {
            fillPaint.color = dot.color
            fillPaint.alpha = (
                alpha * ThemePackDecor.twinkleAlpha(
                    ThemePackDecor.phase(twinkleT, BOOM_TWINKLE_PERIOD_S, dot.twinkleDelayS),
                    )
                * 255
                ).toInt()
            canvas.drawCircle(dot.x, dot.y, dot.radius, fillPaint)
        }
        // Willow sparks fall from the tips and fade with their own clock.
        boom.sparks?.let { sparks ->
            fillPaint.color = ROCKET_CREAM
            for (spark in sparks) {
                val f = ((animMs - boom.startMs).toFloat() / spark.fallMs).coerceIn(0f, 1f)
                val sparkAlpha = if (f < 0.7f) {
                    0.95f - 0.25f * (f / 0.7f)
                } else {
                    0.70f * (1f - (f - 0.7f) / 0.3f)
                }
                fillPaint.alpha = (alpha * sparkAlpha * 255).toInt()
                canvas.drawCircle(
                    spark.x + spark.dxFall * f,
                    spark.y + spark.dyFall * f,
                    spark.radius,
                    fillPaint,
                )
            }
        }
        canvas.restore()
    }

    // ---- Christmas ----

    private fun drawChristmas(canvas: Canvas, viewW: Float, viewH: Float, t: Float) {
        val animMs = if (animating) (t * 1000f).toLong() else 0L
        if (animating) updateChristmas(animMs, viewW, viewH)

        // String lights across the top; the 340-wide mock wave stretches to the view width.
        strokePaint.color = inkMuted
        strokePaint.strokeWidth = 1.2f
        strokePaint.alpha = (0.55f * 255).toInt()
        if (viewW > 0f) {
            waveMatrix.setScale(viewW / 340f, 1f)
            lightsWavePath.transform(waveMatrix, waveScaledPath)
            canvas.drawPath(waveScaledPath, strokePaint)
        }
        for (i in bulbXs.indices) {
            val bulbColor = bulbColor(i)
            var x = bulbXs[i] * viewW / 340f
            if (mirror) x = viewW - x
            val y = bulbYs[i]
            fillPaint.color = bulbColor
            fillPaint.alpha = (0.22f * 255).toInt()
            canvas.drawCircle(x, y, 6.5f, fillPaint)
            fillPaint.alpha = if (animating) {
                (ThemePackDecor.twinkleAlpha(ThemePackDecor.phase(t, periodS = 2.6f, delayS = -i * 0.8f)) * 255).toInt()
            } else 255
            canvas.drawCircle(x, y, 3.4f, fillPaint)
        }

        // Santa hat top-left, tilted (mock: rotate(-16deg) about the box centre), static.
        canvas.withTranslation(
            edgeX(anchoredRight = false, offset = 8f, elementW = 60f, viewW = viewW),
            32f,
        ) {
            canvas.rotate(-16f, 30f, 22f)
            fillPaint.color = HAT_RED
            fillPaint.alpha = 255
            canvas.drawPath(hatCrownPath, fillPaint)
            fillPaint.color = Color.WHITE
            canvas.drawRoundRect(hatBand, 4.5f, 4.5f, fillPaint)
            canvas.drawCircle(53.5f, 13f, 5f, fillPaint)
        }

        // Tree right side: ornaments chase in sequence and the star flashes when the
        // sleigh passes.
        canvas.withTranslation(
            edgeX(anchoredRight = true, offset = CHRISTMAS_TREE_EDGE_DP, elementW = CHRISTMAS_TREE_W_DP, viewW = viewW),
            CHRISTMAS_TREE_TOP_DP,
        ) {
            canvas.withScale(CHRISTMAS_TREE_W_DP / 44f, CHRISTMAS_TREE_W_DP / 44f) {
                fillPaint.color = TREE_GREEN
                fillPaint.alpha = 255
                canvas.drawPath(treeTrianglesPath, fillPaint)
                fillPaint.color = TRUNK_BROWN
                canvas.drawRoundRect(treeTrunk, 1.5f, 1.5f, fillPaint)
                drawOrnament(canvas, 17f, 20f, accent, 0, t)
                drawOrnament(canvas, 27f, 27f, accentSecondary, 1, t)
                drawOrnament(canvas, 14f, 34f, accentSecondary, 2, t)
                drawOrnament(canvas, 30f, 38f, accent, 3, t)
                drawOrnament(canvas, 22f, 43f, accent, 4, t)
                drawTreeStar(canvas, animMs)
            }
        }

        // Gifts bottom-right: the lids spring open when the sleigh passes the tree.
        val giftAgeMs = if (animating && giftPopStartMs >= 0L) animMs - giftPopStartMs else -1L
        val lidOpen = ThemePackDecor.giftLidOpenAmount(giftAgeMs)
        canvas.withTranslation(
            edgeX(anchoredRight = true, offset = CHRISTMAS_GIFTS_EDGE_DP, elementW = CHRISTMAS_GIFTS_W_DP, viewW = viewW),
            edgeY(anchoredBottom = true, offset = CHRISTMAS_GIFTS_BOTTOM_DP, elementH = CHRISTMAS_GIFTS_W_DP * 34f / 40f, viewH = viewH),
        ) {
            canvas.withScale(CHRISTMAS_GIFTS_W_DP / 40f, CHRISTMAS_GIFTS_W_DP / 40f) {
                fillPaint.color = accent
                fillPaint.alpha = 255
                canvas.drawRoundRect(giftBoxTall, 2f, 2f, fillPaint)
                fillPaint.color = accentSecondary
                canvas.drawRect(giftRibbonTall, fillPaint)
                canvas.save()
                canvas.rotate(-ThemePackDecor.GIFT_LID_TILT_DEG * lidOpen, giftLidTall.left, giftLidTall.bottom)
                canvas.translate(0f, -ThemePackDecor.GIFT_LID_LIFT_DP * lidOpen)
                fillPaint.color = accent
                canvas.drawRoundRect(giftLidTall, 2f, 2f, fillPaint)
                strokePaint.color = Color.BLACK
                strokePaint.strokeWidth = 1f
                strokePaint.alpha = (0.18f * 255).toInt()
                canvas.drawRoundRect(giftLidTall, 2f, 2f, strokePaint)
                canvas.restore()

                fillPaint.color = accentSecondary
                canvas.drawRoundRect(giftBoxSmall, 1.5f, 1.5f, fillPaint)
                canvas.save()
                canvas.rotate(ThemePackDecor.GIFT_LID_TILT_DEG * 0.8f * lidOpen, giftLidSmall.right, giftLidSmall.bottom)
                canvas.translate(0f, -ThemePackDecor.GIFT_LID_LIFT_DP * 0.8f * lidOpen)
                canvas.drawRoundRect(giftLidSmall, 1.5f, 1.5f, fillPaint)
                strokePaint.alpha = (0.15f * 255).toInt()
                canvas.drawRoundRect(giftLidSmall, 1.5f, 1.5f, strokePaint)
                canvas.restore()

                fillPaint.color = accent
                canvas.drawRect(giftRibbonSmall, fillPaint)
            }
        }

        if (snowColor != 0) drawSnow(canvas, viewW, viewH, t)

        if (animating) {
            drawTrailSparks(canvas, animMs)
            drawConfetti(canvas, animMs)
            drawSleigh(canvas, viewW, animMs)
        }
    }

    /**
     * Advances the Christmas animation in animation time: auto-launches the sleigh every
     * [ThemePackDecor.SLEIGH_LAUNCH_PERIOD_MS], detects its tree and clock crossings once
     * per pass, spawns the trail, decays the snow gust, steps the confetti and the shared
     * clock spring. Called from [drawChristmas] only, inside the frame loop.
     */
    private fun updateChristmas(animMs: Long, viewW: Float, viewH: Float) {
        val dtS = ((animMs - lastChristmasAnimMs) / 1000f).coerceIn(0f, PHYSICS_MAX_DT_S)
        lastChristmasAnimMs = animMs

        snowWindDpS = ThemePackDecor.gustDecay(snowWindDpS, dtS)

        if (sleighLaunch == null && animMs - lastSleighLaunchMs >= ThemePackDecor.SLEIGH_LAUNCH_PERIOD_MS) {
            lastSleighLaunchMs = animMs
            launchSleigh(animMs)
        }

        sleighLaunch?.let { launch ->
            val progress = ThemePackDecor.sleighProgress(animMs, launch.startMs, launch.durationMs)
            val x = ThemePackDecor.sleighXDp(viewW, launch.dir, progress)
            val y = ThemePackDecor.sleighYDp(launch.baseY, progress)

            // Passing the tree: the star flashes, the gift lids pop and confetti bursts.
            if (!launch.touchedTree) {
                val treeCentreX = edgeX(
                    anchoredRight = true,
                    offset = CHRISTMAS_TREE_EDGE_DP,
                    elementW = CHRISTMAS_TREE_W_DP,
                    viewW = viewW,
                ) + CHRISTMAS_TREE_W_DP / 2f
                if (ThemePackDecor.crossedX(treeCentreX, launch.prevX, x)) {
                    launch.touchedTree = true
                    giftPopStartMs = animMs
                    starFlashStartMs = animMs
                    spawnConfetti(animMs, viewW, viewH)
                }
            }

            // Passing the clock: a snow gust and a kick on the shared clock spring.
            if (!launch.touchedClock && updateClockCentreDp()) {
                if (ThemePackDecor.crossedX(clockCentreDp[0], launch.prevX, x)) {
                    launch.touchedClock = true
                    snowWindDpS += launch.dir * ThemePackDecor.SLEIGH_GUST_DP_S
                    clockAngularVelDegS += ThemePackDecor.clockKickDegS(
                        clockCentreDp[0], x, Random.nextFloat(),
                    )
                    clockKicked = true
                    clockView?.let { clock ->
                        clock.pivotX = clock.width * CLOCK_PIVOT_X_FRACTION
                        clock.pivotY = clock.height * CLOCK_PIVOT_Y_FRACTION
                    }
                }
            }

            // Sparkle trail shed from the back of the sleigh.
            if (progress < 1f && Random.nextFloat() < 0.75f) {
                trailSparks.add(
                    TrailSpark(
                        x0 = x - launch.dir * CHRISTMAS_TRAIL_OFFSET_X_DP + (Random.nextFloat() * 2f - 1f) * 8f,
                        y0 = y + 18f + Random.nextFloat() * 16f,
                        vx = -launch.dir * (6f + Random.nextFloat() * 14f) + (Random.nextFloat() * 2f - 1f) * 6f,
                        vy = 5f + Random.nextFloat() * 11f,
                        birthMs = animMs,
                        ttlMs = 500L + Random.nextLong(400L),
                        radius = 1f + Random.nextFloat() * 1.2f,
                        color = christmasParticleColor(),
                    ),
                )
            }

            launch.prevX = x
            if (progress >= 1f) sleighLaunch = null
        }

        trailSparks.removeAll { animMs - it.birthMs >= it.ttlMs }

        val floorY = viewH - CHRISTMAS_CONFETTI_FLOOR_DP
        var i = 0
        while (i < confetti.size) {
            val piece = confetti[i]
            if (animMs - piece.birthMs >= piece.ttlMs) {
                confetti.removeAt(i)
                continue
            }
            val state = ThemePackDecor.confettiStep(
                piece.x, piece.y, piece.vx, piece.vy, dtS, floorY,
            )
            piece.x = state.x
            piece.y = state.y
            piece.vx = state.vx
            piece.vy = state.vy
            piece.rotationDeg += piece.spinDegS * dtS
            i++
        }

        stepClockWobble(dtS)
    }

    /**
     * Starts one flyover at [startMs]: a random direction, a baseline in the band below the
     * header text, and a 6-7.6s crossing. No-op unless the Christmas dressing is animating.
     */
    private fun launchSleigh(startMs: Long) {
        if (!animating || family != ThemePackDecor.FAMILY_CHRISTMAS) return
        val density = resources.displayMetrics.density.coerceAtLeast(0.1f)
        val viewW = width / density
        val viewH = height / density
        if (viewW <= 0f || viewH <= 0f) return
        val dir = if (Random.nextBoolean()) 1 else -1
        val baseY = viewH * (
            ThemePackDecor.SLEIGH_MIN_Y_FRACTION +
                Random.nextFloat() * (ThemePackDecor.SLEIGH_MAX_Y_FRACTION - ThemePackDecor.SLEIGH_MIN_Y_FRACTION)
            )
        sleighLaunch = SleighLaunch(
            dir = dir,
            baseY = baseY,
            startMs = startMs,
            durationMs = ThemePackDecor.SLEIGH_MIN_DURATION_MS + Random.nextLong(ThemePackDecor.SLEIGH_DURATION_JITTER_MS),
            prevX = ThemePackDecor.sleighXDp(viewW, dir, 0f),
        )
    }

    /** Bursts [ThemePackDecor.CONFETTI_COUNT] confetti pieces from the gift pile. */
    private fun spawnConfetti(animMs: Long, viewW: Float, viewH: Float) {
        val giftsH = CHRISTMAS_GIFTS_W_DP * 34f / 40f
        val left = edgeX(anchoredRight = true, offset = CHRISTMAS_GIFTS_EDGE_DP, elementW = CHRISTMAS_GIFTS_W_DP, viewW = viewW)
        val top = edgeY(anchoredBottom = true, offset = CHRISTMAS_GIFTS_BOTTOM_DP, elementH = giftsH, viewH = viewH)
        for (i in 0 until ThemePackDecor.CONFETTI_COUNT) {
            confetti.add(
                Confetti(
                    x = left + CHRISTMAS_GIFTS_W_DP / 2f + (Random.nextFloat() * 2f - 1f) * 6f,
                    y = top + 8f + (Random.nextFloat() * 2f - 1f) * 4f,
                    vx = (Random.nextFloat() * 2f - 1f) * 130f,
                    vy = -70f - Random.nextFloat() * 160f,
                    birthMs = animMs,
                    ttlMs = ThemePackDecor.CONFETTI_TTL_MIN_MS + Random.nextLong(ThemePackDecor.CONFETTI_TTL_JITTER_MS),
                    color = christmasParticleColor(),
                    halfW = 1.5f + Random.nextFloat(),
                    halfH = 2f + Random.nextFloat() * 1.5f,
                    rotationDeg = Random.nextFloat() * 360f,
                    spinDegS = (Random.nextFloat() * 2f - 1f) * 480f,
                ),
            )
        }
    }

    /** Accent, second accent or snow, so trail and confetti follow the active pack. */
    private fun christmasParticleColor(): Int = when (Random.nextInt(3)) {
        0 -> accent
        1 -> accentSecondary
        else -> if (snowColor != 0) snowColor else Color.WHITE
    }

    /** Draws the sleigh art at its flight position, mirrored when flying right to left. */
    private fun drawSleigh(canvas: Canvas, viewW: Float, animMs: Long) {
        val launch = sleighLaunch ?: return
        val art = sleighArt ?: return
        val progress = ThemePackDecor.sleighProgress(animMs, launch.startMs, launch.durationMs)
        if (progress <= 0f || progress >= 1f) return
        val x = ThemePackDecor.sleighXDp(viewW, launch.dir, progress)
        val y = ThemePackDecor.sleighYDp(launch.baseY, progress)
        canvas.withTranslation(x, y) {
            if (launch.dir < 0) canvas.scale(-1f, 1f)
            canvas.rotate(ThemePackDecor.sleighTiltDeg(progress, launch.dir))
            val scale = ThemePackDecor.SLEIGH_SCALE
            art.setBounds(
                (-ThemePackDecor.SLEIGH_ANCHOR_X_DP * scale).toInt(),
                (-ThemePackDecor.SLEIGH_ANCHOR_Y_DP * scale).toInt(),
                ((ThemePackDecor.SLEIGH_ART_W_DP - ThemePackDecor.SLEIGH_ANCHOR_X_DP) * scale).toInt(),
                ((ThemePackDecor.SLEIGH_ART_H_DP - ThemePackDecor.SLEIGH_ANCHOR_Y_DP) * scale).toInt(),
            )
            art.draw(canvas)
        }
    }

    /** Trail sparkles: small dots fading over their life, drifting from their birth point. */
    private fun drawTrailSparks(canvas: Canvas, animMs: Long) {
        for (spark in trailSparks) {
            val ageMs = animMs - spark.birthMs
            val life = ageMs.toFloat() / spark.ttlMs
            val ageS = ageMs / 1000f
            fillPaint.color = spark.color
            fillPaint.alpha = ((1f - life).coerceIn(0f, 1f) * 255).toInt()
            canvas.drawCircle(spark.x0 + spark.vx * ageS, spark.y0 + spark.vy * ageS, spark.radius, fillPaint)
        }
        fillPaint.alpha = 255
    }

    /** Gift-pop confetti: rotated rectangles fading out as they fall and bounce. */
    private fun drawConfetti(canvas: Canvas, animMs: Long) {
        for (piece in confetti) {
            val life = (animMs - piece.birthMs).toFloat() / piece.ttlMs
            fillPaint.color = piece.color
            fillPaint.alpha = ((1f - life).coerceIn(0f, 1f) * 255).toInt()
            canvas.save()
            canvas.translate(piece.x, piece.y)
            canvas.rotate(piece.rotationDeg)
            canvas.drawRect(-piece.halfW, -piece.halfH, piece.halfW, piece.halfH, fillPaint)
            canvas.restore()
        }
        fillPaint.alpha = 255
    }

    private fun bulbColor(index: Int): Int = when (index % 3) {
        0 -> accent
        1 -> accentSecondary
        else -> if (snowColor != 0) snowColor else accent
    }

    /** One tree ornament: its twinkle phase is staggered by [index] so the lights chase. */
    private fun drawOrnament(canvas: Canvas, cx: Float, cy: Float, color: Int, index: Int, t: Float) {
        val alpha = if (animating) {
            ThemePackDecor.twinkleAlpha(ThemePackDecor.ornamentPhase(t, index))
        } else {
            1f
        }
        fillPaint.color = color
        fillPaint.alpha = (alpha * 255).toInt()
        canvas.drawCircle(cx, cy, 2f * ThemePackDecor.ornamentScale(alpha), fillPaint)
    }

    /** Tree star: flashes and swells with a soft halo as the sleigh passes. */
    private fun drawTreeStar(canvas: Canvas, animMs: Long) {
        val flash = if (animating && starFlashStartMs >= 0L) {
            ThemePackDecor.starFlashAmount(animMs - starFlashStartMs)
        } else {
            0f
        }
        fillPaint.color = accentSecondary
        if (flash > 0f) {
            fillPaint.alpha = (0.25f * flash * 255).toInt()
            canvas.drawCircle(22f, 4.6f, 6f + 6f * flash, fillPaint)
        }
        fillPaint.alpha = 255
        canvas.withTranslation(22f, 4.6f) {
            val scale = ThemePackDecor.starFlashScale(flash)
            canvas.withScale(scale, scale) {
                canvas.withTranslation(-22f, -4.6f) {
                    canvas.drawPath(treeStarPath, fillPaint)
                }
            }
        }
    }

    private fun drawSnow(canvas: Canvas, viewW: Float, viewH: Float, t: Float) {
        fillPaint.color = snowColor
        val wind = if (animating) snowWindDpS else 0f
        for (i in 0 until SNOWFLAKE_COUNT) {
            val xFraction = (i + 0.5f) / SNOWFLAKE_COUNT
            var x = (if (mirror) 1f - xFraction else xFraction) * viewW + wind
            // A gust blows flakes across the edge; wrap them so none pile up off-screen.
            if (viewW > 0f) x = ((x % viewW) + viewW) % viewW
            val progress = if (animating) {
                ThemePackDecor.snowProgress(t, periodS = SNOW_FALL_BASE_S + (i % 4) * 2.5f, delayS = -i * 1.7f)
            } else {
                (i + 0.5f) / SNOWFLAKE_COUNT
            }
            // Mock: flake starts 6px above the view and falls 740px (view height + 6 above + 14 below).
            val y = -6f + progress * (viewH + 20f)
            fillPaint.alpha = (0.8f * 255).toInt()
            canvas.drawCircle(x, y, 2.5f, fillPaint)
        }
    }

    // ---- New Year (newyear-dressing-mock.html) ----

    /**
     * Static sparkles and champagne flute, the rising bubbles, and the Midnight Drop.
     * With animations off only the static layer and fixed bubbles draw; all drop state is
     * cleared by [clearNewYear], so no shaft, ball, sparks or confetti can leak into it.
     */
    private fun drawNewYear(canvas: Canvas, viewW: Float, viewH: Float, t: Float) {
        val animMs = if (animating) (t * 1000f).toLong() else 0L
        if (animating) updateNewYear(animMs, viewW, viewH)

        drawNewYearSparkles(canvas, viewW, viewH, t)
        drawChampagneFlute(canvas, viewW, viewH)
        drawNewYearBubbles(canvas, viewW, viewH, t)
        if (animating) {
            drawBallDrop(canvas, viewH, animMs)
            drawPopSparks(canvas, animMs)
            drawNewYearConfetti(canvas, animMs)
        }
    }

    /** Ten four-point concave diamonds at the mock's positions, alternating the accents. */
    private fun drawNewYearSparkles(canvas: Canvas, viewW: Float, viewH: Float, t: Float) {
        for (i in 0 until ThemePackDecor.SPARKLE_COUNT) {
            val alpha = if (animating) {
                ThemePackDecor.twinkleAlpha(
                    ThemePackDecor.phase(
                        t,
                        ThemePackDecor.sparklePeriodS(i),
                        ThemePackDecor.sparkleDelayS(i),
                    ),
                )
            } else {
                1f
            }
            val scale = if (animating) ThemePackDecor.sparkleScale(alpha) else 1f
            val rawX = SPARKLE_XS[i] / SPARKLE_MOCK_W * viewW
            val x = if (mirror) viewW - rawX else rawX
            val y = SPARKLE_YS[i] / SPARKLE_MOCK_H * viewH
            fillPaint.color = if (i % 2 == 0) accent else accentSecondary
            fillPaint.alpha = (alpha * 255).toInt()
            canvas.withTranslation(x, y) {
                canvas.withScale(SPARKLE_RADII[i] * scale, SPARKLE_RADII[i] * scale) {
                    canvas.drawPath(sparklePath, fillPaint)
                }
            }
        }
        fillPaint.alpha = 255
    }

    /** The flute's bottom-right anchor in dp, shared by the glass and its bubbles. */
    private fun fluteLeftDp(viewW: Float): Float =
        edgeX(anchoredRight = true, offset = FLUTE_RIGHT_DP, elementW = FLUTE_W_DP, viewW = viewW)

    private fun fluteTopDp(viewH: Float): Float =
        edgeY(anchoredBottom = true, offset = FLUTE_BOTTOM_DP, elementH = FLUTE_H_DP, viewH = viewH)

    /** Static champagne flute: gold bowl, muted outline/stem/base and an ink rim glint. */
    private fun drawChampagneFlute(canvas: Canvas, viewW: Float, viewH: Float) {
        val left = fluteLeftDp(viewW)
        val top = fluteTopDp(viewH)
        canvas.withTranslation(left + if (mirror) FLUTE_W_DP else 0f, top) {
            if (mirror) canvas.scale(-1f, 1f)
            fillPaint.color = accent
            fillPaint.alpha = (0.28f * 255).toInt()
            canvas.drawPath(fluteShadePath, fillPaint)
            fillPaint.alpha = (0.85f * 255).toInt()
            canvas.drawPath(fluteFillPath, fillPaint)

            strokePaint.color = inkMuted
            strokePaint.strokeWidth = 1.2f
            strokePaint.alpha = (0.8f * 255).toInt()
            canvas.drawPath(fluteOutlinePath, strokePaint)
            canvas.drawPath(fluteStemPath, strokePaint)

            fillPaint.color = ink
            fillPaint.alpha = (0.9f * 255).toInt()
            canvas.drawPath(fluteGlintPath, fillPaint)
        }
        fillPaint.alpha = 255
        strokePaint.alpha = 255
    }

    /** Eight bubbles rising from the flute mouth; static mode uses the fixed stagger table. */
    private fun drawNewYearBubbles(canvas: Canvas, viewW: Float, viewH: Float, t: Float) {
        val left = fluteLeftDp(viewW)
        val mouthY = fluteTopDp(viewH)
        val riseDp = viewH * BUBBLE_RISE_FRACTION
        for (i in BUBBLE_SPECS.indices) {
            val spec = BUBBLE_SPECS[i]
            val p = if (animating) {
                ThemePackDecor.bubbleProgress(t, spec.periodS, spec.phase * spec.periodS)
            } else {
                STATIC_BUBBLE_P[i]
            }
            val fade = if (animating) ThemePackDecor.bubbleAlpha(p) else 1f
            // Mock sway: two sine cycles over the rise with a per-bubble phase offset.
            val sway = ThemePackDecor.bubbleSwayDp(
                2f * p + i * BUBBLE_SWAY_PHASE_STEP, spec.swayDp,
            )
            val localX = spec.mouthXDp + sway
            val x = left + if (mirror) FLUTE_W_DP - localX else localX
            val y = mouthY - p * riseDp
            fillPaint.color = if (spec.secondary) accentSecondary else accent
            fillPaint.alpha = (spec.alpha * fade * 255).toInt()
            canvas.drawCircle(x, y, spec.radiusDp, fillPaint)
        }
        fillPaint.alpha = 255
    }

    /** Starts a grand double-tap drop or a small automatic one at [nowMs]. */
    private fun startBallDrop(nowMs: Long, grand: Boolean) {
        if (!animating || family != ThemePackDecor.FAMILY_NEWYEAR) return
        val density = resources.displayMetrics.density.coerceAtLeast(0.1f)
        val viewW = width / density
        val viewH = height / density
        if (viewW <= 0f || viewH <= 0f) return
        val xFraction = ThemePackDecor.BALL_MIN_X_FRACTION +
            Random.nextFloat() * (ThemePackDecor.BALL_MAX_X_FRACTION - ThemePackDecor.BALL_MIN_X_FRACTION)
        ballDrop = BallDrop(x = viewW * xFraction, startMs = nowMs, grand = grand)
        lastAutoBallDropMs = nowMs
    }

    /**
     * Advances the Midnight Drop state machine in animation time: a quiet automatic small drop
     * every [ThemePackDecor.BALL_DROP_AUTO_PERIOD_MS], touchdown effects exactly once, particle
     * physics, and the shared clock spring. Called only from [drawNewYear]'s frame loop.
     */
    private fun updateNewYear(animMs: Long, viewW: Float, viewH: Float) {
        val dtS = ((animMs - lastNewYearAnimMs) / 1000f).coerceIn(0f, PHYSICS_MAX_DT_S)
        lastNewYearAnimMs = animMs
        // Seed the auto timer on the first frame after a configure/loop restart. Without
        // this, an animation clock already past 30s would fire an immediate spurious drop.
        if (lastAutoBallDropMs < 0L) lastAutoBallDropMs = animMs

        if (ballDrop == null && animMs - lastAutoBallDropMs >= ThemePackDecor.BALL_DROP_AUTO_PERIOD_MS) {
            startBallDrop(animMs, grand = false)
        }

        ballDrop?.let { drop ->
            val ageMs = animMs - drop.startMs
            val touchdownMs = ThemePackDecor.BALL_DROP_PULSE_MS + ThemePackDecor.BALL_DROP_MS
            if (!drop.landed && ageMs >= touchdownMs) {
                drop.landed = true
                spawnPopSparks(
                    drop.x,
                    viewH * ThemePackDecor.BALL_LAND_Y_FRACTION,
                    if (drop.grand) {
                        ThemePackDecor.popSparkCountFor(Random.nextFloat())
                    } else {
                        ThemePackDecor.AUTO_DROP_SPARKS
                    },
                    animMs,
                )
                if (drop.grand) {
                    spawnNewYearConfetti(animMs, viewW, viewH)
                    kickClockFromDrop(drop.x)
                }
            }
            if (ageMs >= touchdownMs + ThemePackDecor.BALL_AFTERGLOW_MS) {
                ballDrop = null
                popSparks.clear()
                newYearConfetti.clear()
            }
        }

        stepPopSparks(animMs, viewH, dtS)
        stepNewYearConfetti(animMs, viewH, dtS)
        stepClockWobble(dtS)
    }

    /** Applies the grand drop's clock impulse and the same pivot as Diwali/Christmas. */
    private fun kickClockFromDrop(dropXDp: Float) {
        if (!updateClockCentreDp()) return
        clockAngularVelDegS += ThemePackDecor.clockKickDegS(
            clockCentreDp[0], dropXDp, Random.nextFloat(),
        )
        clockKicked = true
        clockView?.let { clock ->
            clock.pivotX = clock.width * CLOCK_PIVOT_X_FRACTION
            clock.pivotY = clock.height * CLOCK_PIVOT_Y_FRACTION
        }
    }

    /** Gold touchdown sparks: random radial velocity, gravity/bounce from [ThemePackDecor.emberStep]. */
    private fun spawnPopSparks(x: Float, y: Float, count: Int, animMs: Long) {
        for (i in 0 until count) {
            val angle = Random.nextFloat() * TWO_PI_F
            val speed = 70f + Random.nextFloat() * 160f
            popSparks.add(
                PopSpark(
                    x = x,
                    y = y,
                    vx = cos(angle) * speed,
                    vy = sin(angle) * speed - 30f,
                    birthMs = animMs,
                    ttlMs = 800L + Random.nextLong(700L),
                    radius = 1.1f + Random.nextFloat() * 1.1f,
                    phase = Random.nextFloat() * TWO_PI_F,
                ),
            )
        }
        while (popSparks.size > ThemePackDecor.POP_SPARK_CAP) popSparks.removeAt(0)
    }

    private fun stepPopSparks(animMs: Long, viewH: Float, dtS: Float) {
        var i = 0
        while (i < popSparks.size) {
            val spark = popSparks[i]
            if (animMs - spark.birthMs >= spark.ttlMs) {
                popSparks.removeAt(i)
                continue
            }
            val state = ThemePackDecor.emberStep(spark.x, spark.y, spark.vx, spark.vy, dtS, viewH)
            spark.x = state.x
            spark.y = state.y
            spark.vx = state.vx
            spark.vy = state.vy
            i++
        }
    }

    private fun drawPopSparks(canvas: Canvas, animMs: Long) {
        val timeS = animMs / 1000f
        for (spark in popSparks) {
            val lifeS = (animMs - spark.birthMs) / 1000f
            fillPaint.color = accent
            fillPaint.alpha = (
                ThemePackDecor.emberAlpha(lifeS, spark.ttlMs / 1000f, timeS, spark.phase) * 255
                ).toInt()
            canvas.drawCircle(spark.x, spark.y, spark.radius, fillPaint)
        }
        fillPaint.alpha = 255
    }

    /** Two 26-piece cannons from the bottom corners, aimed up and inward. */
    private fun spawnNewYearConfetti(animMs: Long, viewW: Float, viewH: Float) {
        for (side in -1..1 step 2) {
            for (i in 0 until ThemePackDecor.CANNON_PIECES) {
                val angleRad = ThemePackDecor.cannonAngleDeg(Random.nextFloat()) * PI.toFloat() / 180f
                val speed = 250f + Random.nextFloat() * 180f
                newYearConfetti.add(
                    Confetti(
                        x = if (side < 0) 0f else viewW,
                        y = viewH - 24f,
                        vx = -side * cos(angleRad) * speed,
                        vy = -sin(angleRad) * speed,
                        birthMs = animMs,
                        ttlMs = 1600L + Random.nextLong(400L),
                        color = newYearConfettiColor(),
                        halfW = 1.5f + Random.nextFloat(),
                        halfH = 2f + Random.nextFloat() * 1.5f,
                        rotationDeg = Random.nextFloat() * 360f,
                        spinDegS = (Random.nextFloat() * 2f - 1f) * 515f,
                    ),
                )
            }
        }
        while (newYearConfetti.size > ThemePackDecor.NEW_YEAR_CONFETTI_CAP) {
            newYearConfetti.removeAt(0)
        }
    }

    private fun newYearConfettiColor(): Int = when (Random.nextInt(3)) {
        0 -> accent
        1 -> accentSecondary
        else -> ink
    }

    private fun stepNewYearConfetti(animMs: Long, viewH: Float, dtS: Float) {
        val floorY = viewH - 24f
        var i = 0
        while (i < newYearConfetti.size) {
            val piece = newYearConfetti[i]
            if (animMs - piece.birthMs >= piece.ttlMs) {
                newYearConfetti.removeAt(i)
                continue
            }
            val state = ThemePackDecor.confettiStep(
                piece.x, piece.y, piece.vx, piece.vy, dtS, floorY,
            )
            piece.x = state.x
            piece.y = state.y
            piece.vx = state.vx
            piece.vy = state.vy
            piece.rotationDeg += piece.spinDegS * dtS
            i++
        }
    }

    private fun drawNewYearConfetti(canvas: Canvas, animMs: Long) {
        for (piece in newYearConfetti) {
            val life = (animMs - piece.birthMs).toFloat() / piece.ttlMs
            fillPaint.color = piece.color
            fillPaint.alpha = ((1f - life).coerceIn(0f, 1f) * 255).toInt()
            canvas.withTranslation(piece.x, piece.y) {
                canvas.rotate(piece.rotationDeg)
                canvas.drawRect(-piece.halfW, -piece.halfH, piece.halfW, piece.halfH, fillPaint)
            }
        }
        fillPaint.alpha = 255
    }

    /** Shaft, descending ball and trail, then the touchdown halo and resting afterglow. */
    private fun drawBallDrop(canvas: Canvas, viewH: Float, animMs: Long) {
        val drop = ballDrop ?: return
        val ageMs = animMs - drop.startMs
        if (ageMs < 0L) return
        val topY = viewH * ThemePackDecor.BALL_TOP_Y_FRACTION
        val landY = viewH * ThemePackDecor.BALL_LAND_Y_FRACTION
        val touchdownMs = ThemePackDecor.BALL_DROP_PULSE_MS + ThemePackDecor.BALL_DROP_MS

        if (ageMs < ThemePackDecor.BALL_DROP_PULSE_MS) {
            strokePaint.color = inkMuted
            strokePaint.strokeWidth = 1f
            strokePaint.alpha = (ThemePackDecor.shaftPulseAlpha(ageMs) * 255).toInt()
            canvas.drawLine(drop.x, topY, drop.x, landY, strokePaint)
            strokePaint.alpha = 255
        }

        if (ageMs >= ThemePackDecor.BALL_DROP_PULSE_MS && ageMs < touchdownMs) {
            val p = (ageMs - ThemePackDecor.BALL_DROP_PULSE_MS).toFloat() /
                ThemePackDecor.BALL_DROP_MS
            val y = ThemePackDecor.ballYDp(topY, landY, ThemePackDecor.dropEase(p))
            for (i in 3 downTo 1) {
                fillPaint.color = accent
                fillPaint.alpha = (0.42f * (1f - i / 4f) * 255).toInt()
                canvas.drawCircle(drop.x, y - i * 17f, 3.4f - i * 0.7f, fillPaint)
            }
            drawBall(canvas, drop.x, y, 1f)
        }

        if (ageMs >= touchdownMs) {
            val ringCount = if (drop.grand) 3 else 1
            for (ring in 0 until ringCount) {
                val ringAgeMs = ageMs - touchdownMs - ring * 550L
                if (ringAgeMs < 0L || ringAgeMs > ThemePackDecor.POP_LIFE_MS) continue
                val ringProgress = ringAgeMs.toFloat() / ThemePackDecor.POP_LIFE_MS
                strokePaint.color = accent
                strokePaint.strokeWidth = 3f - 2f * ringProgress
                strokePaint.alpha = (ThemePackDecor.popAlphaAt(ringAgeMs) * 255).toInt()
                canvas.drawCircle(
                    drop.x,
                    landY,
                    ThemePackDecor.popRadiusAt(ringAgeMs),
                    strokePaint,
                )
            }
            strokePaint.alpha = 255

            val restAlpha = when {
                ageMs < 3400L -> 1f
                ageMs < touchdownMs + ThemePackDecor.BALL_AFTERGLOW_MS ->
                    1f - (ageMs - 3400L).toFloat() / 1100f
                else -> 0f
            }
            if (restAlpha > 0f) drawBall(canvas, drop.x, landY, restAlpha)
        }
    }

    /** Gold ball with the mock's small bright core. */
    private fun drawBall(canvas: Canvas, x: Float, y: Float, alpha: Float) {
        fillPaint.color = accent
        fillPaint.alpha = (alpha * 255).toInt()
        canvas.drawCircle(x, y, ThemePackDecor.BALL_RADIUS_DP, fillPaint)
        fillPaint.color = NEW_YEAR_CORE
        fillPaint.alpha = (minOf(1f, alpha + 0.1f) * 255).toInt()
        canvas.drawCircle(x, y, 2f, fillPaint)
        fillPaint.alpha = 255
    }

    // ---- Geometry (mock viewBox units) ----

    /** Rebuilds the Diwali bottom light strip shader for the current view size and accent. */
    private fun buildLightStripShader() {
        // Diwali-only: nothing draws the strip for other families, so skip the allocation.
        if (family != ThemePackDecor.FAMILY_DIWALI) {
            lightStripShader = null
            return
        }
        val density = resources.displayMetrics.density.coerceAtLeast(0.1f)
        val viewH = height / density
        if (viewH <= 0f) {
            lightStripShader = null
            return
        }
        // Built in dp like every mock unit; the draw-time density scale maps it to px.
        lightStripShader = LinearGradient(
            0f, viewH, 0f, viewH - LIGHT_STRIP_HEIGHT_DP,
            Color.argb((LIGHT_STRIP_ALPHA * 255).toInt(), Color.red(accent), Color.green(accent), Color.blue(accent)),
            Color.argb(0, Color.red(accent), Color.green(accent), Color.blue(accent)),
            Shader.TileMode.CLAMP,
        )
    }

    private fun buildGeometry() {
        // Spider web: straight frame strokes, then the hanging arcs.
        webFramePath.rewind()
        webFramePath.moveTo(86f, 0f)
        webFramePath.lineTo(86f, 86f)
        webFramePath.moveTo(86f, 0f)
        webFramePath.lineTo(0f, 0f)
        webFramePath.moveTo(86f, 0f)
        webFramePath.lineTo(40f, 46f)
        webArcsPath.rewind()
        webArcsPath.moveTo(86f, 22f)
        webArcsPath.quadTo(77f, 9f, 64f, 0f)
        webArcsPath.moveTo(86f, 44f)
        webArcsPath.quadTo(67f, 19f, 42f, 0f)
        webArcsPath.moveTo(86f, 66f)
        webArcsPath.quadTo(58f, 28f, 20f, 0f)
        spiderThreadPath.rewind()
        spiderThreadPath.moveTo(56f, 30f)
        spiderThreadPath.lineTo(56f, 52f)
        spiderLegsPath.rewind()
        spiderLegsPath.moveTo(53.5f, 52f)
        spiderLegsPath.lineTo(49f, 49f)
        spiderLegsPath.moveTo(53.5f, 55f)
        spiderLegsPath.lineTo(49f, 58f)
        spiderLegsPath.moveTo(58.5f, 52f)
        spiderLegsPath.lineTo(63f, 49f)
        spiderLegsPath.moveTo(58.5f, 55f)
        spiderLegsPath.lineTo(63f, 58f)

        // Bat: body oval, two scalloped wings, two ears (fill), eyes drawn separately.
        batPath.rewind()
        batPath.addOval(17f, 5.4f, 23f, 14.6f, Path.Direction.CW)
        batPath.moveTo(17.6f, 8f)
        batPath.cubicTo(13f, 3f, 7f, 3f, 2f, 7f)
        batPath.cubicTo(5f, 7f, 6f, 9f, 5f, 11f)
        batPath.cubicTo(8f, 11f, 9f, 13f, 8.5f, 15f)
        batPath.cubicTo(12.5f, 15.5f, 16f, 13f, 17.6f, 10.5f)
        batPath.close()
        batPath.moveTo(22.4f, 8f)
        batPath.cubicTo(27f, 3f, 33f, 3f, 38f, 7f)
        batPath.cubicTo(35f, 7f, 34f, 9f, 35f, 11f)
        batPath.cubicTo(32f, 11f, 31f, 13f, 31.5f, 15f)
        batPath.cubicTo(27.5f, 15.5f, 24f, 13f, 22.4f, 10.5f)
        batPath.close()
        batPath.moveTo(18.4f, 5.4f)
        batPath.lineTo(17.6f, 1.8f)
        batPath.lineTo(20.4f, 3.8f)
        batPath.lineTo(23.6f, 1.8f)
        batPath.lineTo(21.6f, 5.4f)
        batPath.close()

        // Ghost: rounded top, four scallops along the bottom.
        ghostBodyPath.rewind()
        ghostBodyPath.moveTo(18f, 3f)
        ghostBodyPath.cubicTo(10f, 3f, 5f, 10f, 5f, 18f)
        ghostBodyPath.lineTo(5f, 35f)
        ghostBodyPath.quadTo(7.5f, 31f, 10f, 35f)
        ghostBodyPath.quadTo(12.5f, 39f, 15f, 35f)
        ghostBodyPath.quadTo(17.5f, 31f, 20f, 35f)
        ghostBodyPath.quadTo(22.5f, 39f, 25f, 35f)
        ghostBodyPath.quadTo(27.5f, 31f, 31f, 35f)
        ghostBodyPath.lineTo(31f, 18f)
        ghostBodyPath.cubicTo(31f, 10f, 26f, 3f, 18f, 3f)
        ghostBodyPath.close()
        ghostMouth.set(18f - 1.6f, 21.5f - 2.2f, 18f + 1.6f, 21.5f + 2.2f)

        // Pumpkin: curved stem, ellipse body, two rib ellipses, carved face.
        pumpkinStemPath.rewind()
        pumpkinStemPath.moveTo(21.5f, 7.5f)
        pumpkinStemPath.cubicTo(21f, 4.5f, 22.5f, 2f, 25.5f, 1f)
        pumpkinStemPath.cubicTo(24f, 3.5f, 24f, 5.5f, 24.5f, 8f)
        pumpkinStemPath.close()
        pumpkinBody.set(23f - 19f, 22.5f - 13.5f, 23f + 19f, 22.5f + 13.5f)
        pumpkinRibOuter.set(23f - 11.5f, 22.5f - 13.5f, 23f + 11.5f, 22.5f + 13.5f)
        pumpkinRibInner.set(23f - 4.5f, 22.5f - 13.5f, 23f + 4.5f, 22.5f + 13.5f)
        pumpkinFacePath.rewind()
        pumpkinFacePath.moveTo(13f, 20.5f)
        pumpkinFacePath.lineTo(17.5f, 20.5f)
        pumpkinFacePath.lineTo(15.2f, 15.5f)
        pumpkinFacePath.close()
        pumpkinFacePath.moveTo(28.5f, 20.5f)
        pumpkinFacePath.lineTo(33f, 20.5f)
        pumpkinFacePath.lineTo(30.8f, 15.5f)
        pumpkinFacePath.close()
        pumpkinFacePath.moveTo(12f, 27.5f)
        pumpkinFacePath.lineTo(15.5f, 25f)
        pumpkinFacePath.lineTo(18.5f, 28f)
        pumpkinFacePath.lineTo(21.5f, 24.5f)
        pumpkinFacePath.lineTo(24.5f, 28f)
        pumpkinFacePath.lineTo(27.5f, 25f)
        pumpkinFacePath.lineTo(31f, 27.5f)
        pumpkinFacePath.lineTo(29.5f, 30.5f)
        pumpkinFacePath.lineTo(13.5f, 30.5f)
        pumpkinFacePath.close()

        // Firework burst: eight radial rays from the ring edge to the tips.
        burstRaysPath.rewind()
        burstRaysPath.moveTo(38f, 30f)
        burstRaysPath.lineTo(54f, 30f)
        burstRaysPath.moveTo(35.7f, 35.7f)
        burstRaysPath.lineTo(47f, 47f)
        burstRaysPath.moveTo(30f, 38f)
        burstRaysPath.lineTo(30f, 54f)
        burstRaysPath.moveTo(24.3f, 35.7f)
        burstRaysPath.lineTo(13f, 47f)
        burstRaysPath.moveTo(22f, 30f)
        burstRaysPath.lineTo(6f, 30f)
        burstRaysPath.moveTo(24.3f, 24.3f)
        burstRaysPath.lineTo(13f, 13f)
        burstRaysPath.moveTo(30f, 22f)
        burstRaysPath.lineTo(30f, 6f)
        burstRaysPath.moveTo(35.7f, 24.3f)
        burstRaysPath.lineTo(47f, 13f)

        // Lotus: five petals over a base arc.
        lotusPath.rewind()
        lotusPath.moveTo(20f, 3f)
        lotusPath.cubicTo(16.5f, 8f, 16.5f, 13f, 20f, 17.5f)
        lotusPath.cubicTo(23.5f, 13f, 23.5f, 8f, 20f, 3f)
        lotusPath.close()
        lotusPath.moveTo(11f, 7f)
        lotusPath.cubicTo(12.5f, 12f, 15.5f, 15.5f, 19.5f, 17.5f)
        lotusPath.cubicTo(13.5f, 18f, 9.5f, 14.5f, 9f, 9.5f)
        lotusPath.close()
        lotusPath.moveTo(29f, 7f)
        lotusPath.cubicTo(27.5f, 12f, 24.5f, 15.5f, 20.5f, 17.5f)
        lotusPath.cubicTo(26.5f, 18f, 30.5f, 14.5f, 31f, 9.5f)
        lotusPath.close()
        lotusPath.moveTo(3f, 12.5f)
        lotusPath.cubicTo(7.5f, 12.5f, 13f, 14.5f, 18f, 17.5f)
        lotusPath.cubicTo(11f, 19f, 5.5f, 17f, 3f, 12.5f)
        lotusPath.close()
        lotusPath.moveTo(37f, 12.5f)
        lotusPath.cubicTo(32.5f, 12.5f, 27f, 14.5f, 22f, 17.5f)
        lotusPath.cubicTo(29f, 19f, 34.5f, 17f, 37f, 12.5f)
        lotusPath.close()
        lotusBasePath.rewind()
        lotusBasePath.moveTo(8f, 20.5f)
        lotusBasePath.quadTo(20f, 24f, 32f, 20.5f)

        // Diya: outer and inner flame, bowl, rim ellipse.
        flamePath.rewind()
        flamePath.moveTo(18f, 1f)
        flamePath.cubicTo(14.8f, 4.8f, 14.5f, 7.8f, 18f, 10.5f)
        flamePath.cubicTo(21.5f, 7.8f, 21.2f, 4.8f, 18f, 1f)
        flamePath.close()
        flameInnerPath.rewind()
        flameInnerPath.moveTo(18f, 4.5f)
        flameInnerPath.cubicTo(16.6f, 6.2f, 16.5f, 7.6f, 18f, 8.9f)
        flameInnerPath.cubicTo(19.5f, 7.6f, 19.4f, 6.2f, 18f, 4.5f)
        flameInnerPath.close()
        diyaBowlPath.rewind()
        diyaBowlPath.moveTo(6f, 14f)
        diyaBowlPath.cubicTo(6f, 19.5f, 11f, 23f, 18f, 23f)
        diyaBowlPath.cubicTo(25f, 23f, 30f, 19.5f, 30f, 14f)
        diyaBowlPath.quadTo(24f, 16.4f, 18f, 16.4f)
        diyaBowlPath.quadTo(12f, 16.4f, 6f, 14f)
        diyaBowlPath.close()
        diyaRim.set(18f - 12f, 14f - 2.6f, 18f + 12f, 14f + 2.6f)

        // Diwali dressing: radial halo behind each flame. Built in the diya's mock units,
        // so the draw-time canvas scale sizes it for both diya widths. Diwali-only: only
        // drawDiya reads it, so skip the allocation for other families.
        if (family == ThemePackDecor.FAMILY_DIWALI) {
            val accentR = Color.red(accent)
            val accentG = Color.green(accent)
            val accentB = Color.blue(accent)
            flameGlowShader = RadialGradient(
                18f, 7f, FLAME_GLOW_RADIUS_DP,
                Color.argb(255, accentR, accentG, accentB),
                Color.argb(0, accentR, accentG, accentB),
                Shader.TileMode.CLAMP,
            )
        }

        // Rockets: cream trail fading tail-wards, warm head glow, muzzle flash. Diwali-only,
        // like the flame halo: nothing else reads them.
        if (family == ThemePackDecor.FAMILY_DIWALI) {
            val creamR = Color.red(ROCKET_CREAM)
            val creamG = Color.green(ROCKET_CREAM)
            val creamB = Color.blue(ROCKET_CREAM)
            rocketTrailShader = LinearGradient(
                0f, 0f, 0f, ROCKET_TRAIL_LENGTH_DP,
                ROCKET_CREAM,
                Color.argb(0, creamR, creamG, creamB),
                Shader.TileMode.CLAMP,
            )
            val accentR = Color.red(accent)
            val accentG = Color.green(accent)
            val accentB = Color.blue(accent)
            rocketGlowShader = RadialGradient(
                0f, 0f, ROCKET_GLOW_RADIUS_DP,
                Color.argb((ROCKET_GLOW_ALPHA * 255).toInt(), accentR, accentG, accentB),
                Color.argb(0, accentR, accentG, accentB),
                Shader.TileMode.CLAMP,
            )
            val flashR = Color.red(ROCKET_FLASH)
            val flashG = Color.green(ROCKET_FLASH)
            val flashB = Color.blue(ROCKET_FLASH)
            rocketFlashShader = RadialGradient(
                0f, 0f, ROCKET_FLASH_RADIUS_DP,
                Color.argb((ROCKET_FLASH_ALPHA * 255).toInt(), flashR, flashG, flashB),
                Color.argb(0, flashR, flashG, flashB),
                Shader.TileMode.CLAMP,
            )
        } else {
            rocketTrailShader = null
            rocketGlowShader = null
            rocketFlashShader = null
        }

        // Rangoli dot arcs: shallow arc shape and twinkle delays, staggered dot by dot.
        // The X centres follow the diya layout and are set in [buildDiyaLayout].
        var dot = 0
        for (gap in 0 until RANGOLI_GAP_COUNT) {
            for (d in 0 until 3) {
                rangoliDotYs[dot] = if (d == 1) -RANGOLI_DOT_RISE_DP else 0f
                rangoliDotDelays[dot] = -dot * RANGOLI_TWINKLE_STAGGER_S
                dot++
            }
        }

        // String lights: the wave is drawn stretched to the view width via [waveMatrix].
        lightsWavePath.rewind()
        lightsWavePath.moveTo(0f, 6f)
        lightsWavePath.quadTo(85f, 26f, 170f, 12f)
        lightsWavePath.quadTo(255f, 26f, 340f, 6f)

        // Santa hat: crown, band, pom.
        hatCrownPath.rewind()
        hatCrownPath.moveTo(9f, 34f)
        hatCrownPath.cubicTo(11f, 18f, 23f, 6f, 40f, 4f)
        hatCrownPath.cubicTo(50f, 3f, 55f, 8f, 53f, 14f)
        hatCrownPath.cubicTo(44f, 13f, 30f, 21f, 25f, 34f)
        hatCrownPath.close()
        hatBand.set(4f, 31f, 31f, 40f)

        // Tree: three stacked triangles, trunk, star.
        treeTrianglesPath.rewind()
        treeTrianglesPath.moveTo(22f, 3f)
        treeTrianglesPath.lineTo(31f, 17f)
        treeTrianglesPath.lineTo(13f, 17f)
        treeTrianglesPath.close()
        treeTrianglesPath.moveTo(22f, 12f)
        treeTrianglesPath.lineTo(36f, 32f)
        treeTrianglesPath.lineTo(8f, 32f)
        treeTrianglesPath.close()
        treeTrianglesPath.moveTo(22f, 23f)
        treeTrianglesPath.lineTo(40f, 47f)
        treeTrianglesPath.lineTo(4f, 47f)
        treeTrianglesPath.close()
        treeTrunk.set(19f, 47f, 26f, 55f)
        treeStarPath.rewind()
        treeStarPath.moveTo(22f, 0f)
        treeStarPath.lineTo(23.4f, 3.2f)
        treeStarPath.lineTo(26.8f, 3.6f)
        treeStarPath.lineTo(24.3f, 5.9f)
        treeStarPath.lineTo(25f, 9.3f)
        treeStarPath.lineTo(22f, 7.6f)
        treeStarPath.lineTo(19f, 9.3f)
        treeStarPath.lineTo(19.7f, 5.9f)
        treeStarPath.lineTo(17.2f, 3.6f)
        treeStarPath.lineTo(20.6f, 3.2f)
        treeStarPath.close()

        // Gifts: tall accent box with lid and ribbon, small accentSecondary box likewise.
        giftBoxTall.set(2f, 14f, 20f, 30f)
        giftLidTall.set(0f, 10f, 22f, 16f)
        giftRibbonTall.set(9.5f, 10f, 12.5f, 30f)
        giftBoxSmall.set(22f, 22f, 36f, 30f)
        giftLidSmall.set(20.5f, 19.5f, 37.5f, 23.5f)
        giftRibbonSmall.set(27.5f, 19.5f, 30.1f, 30f)

        // New Year (newyear-dressing-mock.html): a unit four-point concave diamond and the
        // champagne flute's local paths. Built only for the family that draws them.
        if (family == ThemePackDecor.FAMILY_NEWYEAR) {
            sparklePath.rewind()
            sparklePath.moveTo(0f, -1f)
            sparklePath.quadTo(0.22f, -0.22f, 1f, 0f)
            sparklePath.quadTo(0.22f, 0.22f, 0f, 1f)
            sparklePath.quadTo(-0.22f, 0.22f, -1f, 0f)
            sparklePath.quadTo(-0.22f, -0.22f, 0f, -1f)
            sparklePath.close()

            fluteShadePath.rewind()
            fluteShadePath.moveTo(3f, 2f)
            fluteShadePath.lineTo(27f, 2f)
            fluteShadePath.cubicTo(27f, 16f, 22f, 26f, 15f, 28f)
            fluteShadePath.cubicTo(8f, 26f, 3f, 16f, 3f, 2f)
            fluteShadePath.close()

            fluteFillPath.rewind()
            fluteFillPath.moveTo(5f, 5f)
            fluteFillPath.lineTo(25f, 5f)
            fluteFillPath.cubicTo(25f, 15f, 21f, 23f, 15f, 25f)
            fluteFillPath.cubicTo(9f, 23f, 5f, 15f, 5f, 5f)
            fluteFillPath.close()

            fluteOutlinePath.rewind()
            fluteOutlinePath.moveTo(2f, 0f)
            fluteOutlinePath.lineTo(28f, 0f)
            fluteOutlinePath.cubicTo(28f, 16f, 22f, 28f, 15f, 30f)
            fluteOutlinePath.cubicTo(8f, 28f, 2f, 16f, 2f, 0f)
            fluteOutlinePath.close()

            fluteStemPath.rewind()
            fluteStemPath.moveTo(15f, 30f)
            fluteStemPath.lineTo(15f, 52f)
            fluteStemPath.moveTo(7f, 58f)
            fluteStemPath.quadTo(15f, 53f, 23f, 58f)

            fluteGlintPath.rewind()
            fluteGlintPath.moveTo(26f, -2.2f)
            fluteGlintPath.quadTo(26.4f, -0.4f, 28.2f, 0f)
            fluteGlintPath.quadTo(26.4f, 0.4f, 26f, 2.2f)
            fluteGlintPath.quadTo(25.6f, 0.4f, 23.8f, 0f)
            fluteGlintPath.quadTo(25.6f, -0.4f, 26f, -2.2f)
            fluteGlintPath.close()
        }
    }

    companion object {
        // Fixed mock colours (docs/design/themes/mocks/index.html, decorHTML).
        private const val GHOST_FEATURES = 0xFF2A1233.toInt()
        private const val PUMPKIN_FACE_LIGHT = 0xFF5C2A10.toInt()
        private const val PUMPKIN_FACE_DARK = 0xFFFFD54A.toInt()
        private const val DIYA_BOWL = 0xFF8A3B1E.toInt()
        private const val DIYA_RIM = 0xFFC96A2E.toInt()
        private const val FLAME_INNER = 0xFFFFE9A8.toInt()
        private const val HAT_RED = 0xFFD0343A.toInt()
        private const val TREE_GREEN = 0xFF2F7D46.toInt()
        private const val TRUNK_BROWN = 0xFF7A4A21.toInt()

        /** Flame flicker period and per-flame phase step, in seconds (mock: flicker 1.5s). */
        private const val FLICKER_PERIOD_S = 1.5f
        private const val FLAME_PHASE_STEP_S = 0.37f

        // Diwali dressing extras: flame halo, bottom light strip, rangoli dots, diya row.
        private const val DIYA_COUNT = 6
        private const val DIYA_EDGE_MARGIN_DP = 16f
        private const val FLAME_GLOW_RADIUS_DP = 11f
        private const val FLAME_GLOW_ALPHA = 0.18f
        private const val LIGHT_STRIP_HEIGHT_DP = 26f
        private const val LIGHT_STRIP_ALPHA = 0.10f
        private const val RANGOLI_GAP_COUNT = 5
        private const val RANGOLI_DOT_COUNT = RANGOLI_GAP_COUNT * 3
        private const val RANGOLI_DOT_RADIUS_DP = 1.2f
        private const val RANGOLI_DOT_SPACING_DP = 4f
        private const val RANGOLI_DOT_RISE_DP = 1.8f
        private const val RANGOLI_BOTTOM_DP = 14f
        private const val RANGOLI_DOT_ALPHA = 0.30f
        private const val RANGOLI_TWINKLE_PERIOD_S = 2.6f
        private const val RANGOLI_TWINKLE_STAGGER_S = 0.5f

        // Diwali rockets (diwali-rockets-mock.html): flight area, timing, trail and bursts.
        // Positions are fractions of the view in mock-dp; sizes are dp in the mock's space.
        private const val ROCKET_CREAM = 0xFFFFD9A0.toInt()
        private const val ROCKET_FLASH = 0xFFFFE9A8.toInt()
        private const val ROCKET_START_Y_FRACTION = 0.86f
        private const val ROCKET_MIN_X_FRACTION = 0.35f
        private const val ROCKET_MAX_X_FRACTION = 0.88f
        private const val ROCKET_MIN_APEX_FRACTION = 0.12f
        private const val ROCKET_MAX_APEX_FRACTION = 0.33f
        private const val ROCKET_RISE_MIN_MS = 1500L
        private const val ROCKET_RISE_JITTER_MS = 500L
        private const val ROCKET_STAGGER_MIN_MS = 180L
        private const val ROCKET_STAGGER_JITTER_MS = 250L
        private const val ROCKET_TRAIL_WIDTH_DP = 3f
        private const val ROCKET_TRAIL_LENGTH_DP = 44f
        private const val ROCKET_GLOW_RADIUS_DP = 5f
        private const val ROCKET_GLOW_ALPHA = 0.5f
        private const val ROCKET_BURST_SIZE_DP = 54f
        private const val BOOM_BOX_UNITS = 60f
        private const val BOOM_TWINKLE_PERIOD_S = 1.1f
        private const val ROCKET_FLASH_MS = 500f
        private const val ROCKET_FLASH_RADIUS_DP = 10f
        private const val ROCKET_FLASH_ALPHA = 0.95f
        private const val WILLOW_FALL_MIN_DP = 20f
        private const val WILLOW_FALL_MAX_DP = 42f
        private const val WILLOW_DRIFT_DP = 7f
        private const val WILLOW_FALL_MIN_MS = 1500f
        private const val WILLOW_FALL_MAX_MS = 2400f
        private const val ROCKET_PATTERN_COUNT = 5
        private const val PATTERN_RING = 1
        private const val PATTERN_WILLOW = 2
        private const val PATTERN_PALM = 3
        private const val PATTERN_DOUBLE_RING = 4
        private const val TWO_PI_F = (2.0 * PI).toFloat()

        // Diwali shockwave physics (diwali-physics-mock): per-frame dt cap, diya row anchor
        // shared by the draw and the ring hit-test, and the ember spawn envelope.
        private const val PHYSICS_MAX_DT_S = 0.05f
        private const val DIYA_BOTTOM_OFFSET_DP = 20f
        private const val RANGOLI_SCATTER_MIN_DP_S = 60f
        private const val RANGOLI_SCATTER_RANGE_DP_S = 50f
        private const val CLOCK_PIVOT_X_FRACTION = 0.3f
        private const val CLOCK_PIVOT_Y_FRACTION = 0.8f
        private const val EMBER_RADIUS_DP = 1.8f
        private const val EMBER_SPAWN_JITTER_DP = 8f
        private const val EMBER_VX_RANGE_DP = 60f
        private const val EMBER_VY_MIN_DP = -20f
        private const val EMBER_VY_RANGE_DP = 80f
        private const val EMBER_TTL_MIN_MS = 2200L
        private const val EMBER_TTL_JITTER_MS = 1800L

        // Christmas dressing (christmas-dressing-mock.html): tree and gift anchors are shared
        // by the drawing and the sleigh's crossing triggers.
        private const val CHRISTMAS_TREE_W_DP = 88f
        private const val CHRISTMAS_TREE_EDGE_DP = 12f
        private const val CHRISTMAS_TREE_TOP_DP = 278f
        private const val CHRISTMAS_GIFTS_W_DP = 56f
        private const val CHRISTMAS_GIFTS_EDGE_DP = 12f
        private const val CHRISTMAS_GIFTS_BOTTOM_DP = 20f
        private const val CHRISTMAS_TRAIL_OFFSET_X_DP = 36f
        private const val CHRISTMAS_CONFETTI_FLOOR_DP = 28f

        private const val SNOWFLAKE_COUNT = 14
        private const val SNOW_FALL_BASE_S = 7f

        // New Year dressing (newyear-dressing-mock.html): mock-space sparkle centres and
        // radii, the flute anchor (30x58dp at mock x=322, 20dp off the bottom) and bubbles.
        private const val NEW_YEAR_CORE = 0xFFFFF6D8.toInt()
        private const val SPARKLE_MOCK_W = 390f
        private const val SPARKLE_MOCK_H = 844f
        private val SPARKLE_XS = floatArrayOf(
            19.5f, 58.5f, 97.5f, 136.5f, 175.5f, 214.5f, 253.5f, 292.5f, 331.5f, 370.5f,
        )
        private val SPARKLE_YS = floatArrayOf(
            84.4f, 219.44f, 135.04f, 354.48f, 185.68f,
            422f, 109.72f, 286.96f, 405.12f, 168.8f,
        )
        private val SPARKLE_RADII = floatArrayOf(
            4.6f, 3.4f, 5.2f, 3.8f, 4.2f, 3.2f, 5.0f, 3.6f, 4.8f, 4.0f,
        )

        private const val FLUTE_W_DP = 30f
        private const val FLUTE_H_DP = 58f
        private const val FLUTE_RIGHT_DP = 38f
        private const val FLUTE_BOTTOM_DP = 20f
        private const val BUBBLE_RISE_FRACTION = 700f / 844f
        private val BUBBLE_SWAY_PHASE_STEP = 1.7f / TWO_PI_F
        private val STATIC_BUBBLE_P = floatArrayOf(
            0.10f, 0.22f, 0.34f, 0.46f, 0.58f, 0.68f, 0.78f, 0.88f,
        )
        private val BUBBLE_SPECS = arrayOf(
            BubbleSpec(1.4f, 5.2f, 0.00f, 2.2f, 12f, 0.70f, secondary = false),
            BubbleSpec(2.2f, 6.4f, 0.13f, 3.0f, 16f, 0.55f, secondary = true),
            BubbleSpec(1.8f, 7.1f, 0.27f, 2.4f, 14f, 0.80f, secondary = false),
            BubbleSpec(2.6f, 5.8f, 0.41f, 2.8f, 18f, 0.62f, secondary = true),
            BubbleSpec(1.2f, 7.8f, 0.55f, 2.0f, 11f, 0.75f, secondary = false),
            BubbleSpec(2.0f, 6.0f, 0.68f, 3.0f, 15f, 0.58f, secondary = true),
            BubbleSpec(1.6f, 5.4f, 0.81f, 2.6f, 13f, 0.72f, secondary = false),
            BubbleSpec(2.4f, 7.4f, 0.93f, 2.2f, 17f, 0.66f, secondary = true),
        )
    }
}
