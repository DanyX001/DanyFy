/*
 * Adapted from BitChord (https://github.com/kushagrasinghx/BitChord), GPL-3.0-or-later,
 * app/src/main/java/com/music/bitchord/ui/components/floatingtabbar/GlassSelectionPill.kt at edc1e6f.
 * Modified for DanyFy, 2026-10: the physics ([GlassPillMotion]) is unchanged; the lens that
 * refracts the recorded page ([GlassSelectionPill]) is drawn while Liquid Glass is on, and a
 * plain lifted pill ([LiftedSelectionPill]) stands in for it otherwise.
 */

/*
 * The selection pill's motion — the travel spring, the held lift, the
 * acceleration squash and the glass-to-flat hand-off, with their constants —
 * is ported from liquid_glass_easy's LiquidGlassAnimatedNavBar and
 * LiquidGlassLensMotion (pub.dev/packages/liquid_glass_easy, 4.3.4).
 * Copyright (c) 2025 Ahmed Gamil, MIT License.
 */
package com.music.spotui.ui.immersive.shell

import android.os.Build
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpOffset
import com.music.spotui.ui.immersive.shell.backdrop.Backdrop
import com.music.spotui.ui.immersive.shell.backdrop.backdrops.LayerBackdrop
import com.music.spotui.ui.immersive.shell.backdrop.drawBackdrop
import com.music.spotui.ui.immersive.shell.backdrop.effects.lens
import com.music.spotui.ui.immersive.shell.backdrop.highlight.Highlight
import com.music.spotui.ui.immersive.shell.backdrop.shadow.Shadow
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import com.music.spotui.rust.DanyFyRustAudio
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sign

/** How much taller than the bar the pill stands while it is lifted. */
internal val PILL_GROW_HEIGHT = 6.dp

/**
 * The selection pill's physics, owned by the tab bar and handed to whichever
 * pill is drawing it.
 *
 * A tap lifts the pill at once — it inflates past the bar on two
 * under-damped springs, one per axis, so it overshoots its raised size and
 * rebounds — and it stays up for the whole journey. The travel is its own
 * spring. Only once the pill has landed ([HANDOVER_START] of the way there) is
 * the lift released, so it deflates where it stands, dipping a little under
 * its resting size and coming back. A drag is the same lift held open by a
 * finger.
 *
 * Along the way the pill's drawn position is sampled every frame and
 * differentiated twice: it stretches wide and flat as it launches, squashes
 * narrow and tall as it brakes, and is undeformed at constant speed. A travel
 * keeps one sense of that deformation for the whole trip, keyed to where it is
 * going; a finger keeps the raw force.
 *
 * The glass is a third, much faster spring, so the pill reads as glass almost
 * as soon as it is touched, and sheds it ([glassPresence]) from the landing
 * while the size is still settling. Once nothing is left to see, [isFlat]
 * flips and the plain pill takes over — two identical pictures, so there is
 * nothing to cross-fade.
 *
 * Positions are in tab steps: `0` is the first tab, `1` the second.
 */
@Stable
internal class GlassPillMotion(
    private val scope: CoroutineScope,
    initialIndex: Int,
) {
    /** Where the pill is drawn, in tab steps. */
    var position by mutableFloatStateOf(initialIndex.toFloat())
        private set

    /** The width lift, `0` at rest and `1` at the raised size; overshoots both. */
    var liftX by mutableFloatStateOf(0f)
        private set

    /** The height lift; see [liftX]. */
    var liftY by mutableFloatStateOf(0f)
        private set

    /** How much of the material is on, `0`..`1`. */
    var material by mutableFloatStateOf(0f)
        private set

    /** Acceleration squash: width scales by `1 + this`, height by `1 - this`. */
    var deviation by mutableFloatStateOf(0f)
        private set

    /** Additional drag-edge / vertical-pull stretch applied directly to the pill axes. */
    var stretchX by mutableFloatStateOf(0f)
        private set

    var stretchY by mutableFloatStateOf(0f)
        private set

    /** How much of the pill still reads as glass, `1` lifted to `0` flat. */
    var glassPresence by mutableFloatStateOf(0f)
        private set

    /**
     * True when there is nothing left in the pill but a flat fill at rest size,
     * where the plain pill draws exactly the same picture.
     */
    var isFlat by mutableStateOf(true)
        private set

    /** The tab the pill is headed for. */
    var index: Int = initialIndex
        private set

    /** One tab step in dp, which the squash model samples the pill's travel in. */
    var stepDp: Float = 0f

    /** "Reduce animation": every move lands at once, with no lift. */
    var reduceMotion: Boolean = false

    private var travelPos = initialIndex.toDouble()
    private var travelVel = 0.0
    private var travelTarget = travelPos
    private var travelFrom = travelPos
    private var travelActive = false

    private var lifted = false
    private var liftXPos = 0.0
    private var liftXVel = 0.0
    private var liftYPos = 0.0
    private var liftYVel = 0.0
    private var liftPos = 0.0
    private var liftVel = 0.0

    private var dragging = false
    private var dragTarget = 0.0
    private var dragFollow = 0.0

    private var travelSign = 0.0
    private var travelSignEased = 0.0
    private var handover = 1.0
    private var squash = 0.0
    private val squashModel = PillSquashModel()
    private var stretchXVal = 0.0
    private var stretchYVal = 0.0
    private var stretchXTarget = 0.0
    private var stretchYTarget = 0.0

    private var running = false
    private var rustHandle: Long = if (DanyFyRustAudio.available) DanyFyRustAudio.nativePillCreate(initialIndex) else 0L
    private val rustOut = FloatArray(9)

    /** Frees native physics state when the tab bar leaves composition. */
    fun dispose() {
        val h = rustHandle
        if (h != 0L) {
            rustHandle = 0L
            DanyFyRustAudio.nativePillDestroy(h)
        }
    }

    /** A tab was chosen: travel there, lifted. Re-choosing the current tab is a no-op. */
    fun animateTo(next: Int) {
        if (next == index) return
        if (reduceMotion) {
            snapTo(next)
            return
        }
        index = next
        if (rustHandle != 0L) {
            DanyFyRustAudio.nativePillAnimateTo(rustHandle, next)
        } else {
            travelActive = true
            lifted = true
            // Retarget from wherever the pill is; the spring keeps its velocity.
            travelFrom = travelPos
            travelTarget = next.toDouble()
            travelSign = signOfTravel(travelTarget - travelFrom)
        }
        isFlat = false
        start()
    }

    /** Place the pill on [target] at rest, with no travel and no lift. */
    fun snapTo(target: Int) {
        index = target
        if (rustHandle != 0L) {
            DanyFyRustAudio.nativePillSnap(rustHandle, target, rustOut)
            publishFromRust()
            return
        }
        travelPos = target.toDouble()
        travelTarget = travelPos
        travelFrom = travelPos
        travelVel = 0.0
        travelActive = false
        dragging = false
        lifted = false
        liftXPos = 0.0; liftXVel = 0.0
        liftYPos = 0.0; liftYVel = 0.0
        liftPos = 0.0; liftVel = 0.0
        handover = 1.0
        squash = 0.0
        squashModel.stop()
        stretchXVal = 0.0; stretchYVal = 0.0
        stretchXTarget = 0.0; stretchYTarget = 0.0
        travelSign = 0.0
        travelSignEased = 0.0
        publish()
        isFlat = true
    }

    /** Stretches the pill subtly during edge over-drag or pull. */
    fun setDragStretch(sx: Float, sy: Float) {
        if (reduceMotion) return
        val cx = sx.toDouble().coerceIn(-0.10, 0.10)
        val cy = sy.toDouble().coerceIn(-0.10, 0.10)
        if (rustHandle != 0L) {
            DanyFyRustAudio.nativePillSetDragStretch(rustHandle, cx.toFloat(), cy.toFloat())
            if (dragging) {
                stretchX = cx.toFloat()
                stretchY = cy.toFloat()
            } else if (cx != 0.0 || cy != 0.0) {
                start()
            }
            return
        }
        stretchXTarget = cx
        stretchYTarget = cy
        if (dragging) {
            stretchXVal = cx
            stretchYVal = cy
            stretchX = cx.toFloat()
            stretchY = cy.toFloat()
        } else if (cx != 0.0 || cy != 0.0) {
            start()
        }
    }

    /** A finger has picked the pill up where it stands. */
    fun startDrag() {
        dragging = true
        if (rustHandle != 0L) {
            DanyFyRustAudio.nativePillStartDrag(rustHandle, reduceMotion)
        } else {
            travelActive = false
            lifted = !reduceMotion
            // The hand takes the deformation back off the travel.
            travelSign = 0.0
            dragFollow = travelPos
            dragTarget = travelPos
            travelVel = 0.0
        }
        isFlat = false
        start()
    }

    /** The finger or external pager is over [position] tab steps. */
    fun dragTo(position: Float, immediate: Boolean = false) {
        if (!dragging) return
        if (rustHandle != 0L) {
            val imm = immediate || reduceMotion
            DanyFyRustAudio.nativePillDragTo(rustHandle, position, imm)
            if (imm) this.position = position
            return
        }
        dragTarget = position.toDouble()
        if (immediate || reduceMotion) {
            dragFollow = dragTarget
            this.position = dragFollow.toFloat()
        }
    }

    /**
     * The finger let go and the pill is to settle on [next]. It stays lifted
     * through the snap and comes down on landing, exactly as a tap's does.
     */
    fun release(next: Int) {
        if (!dragging) return
        dragging = false
        index = next
        if (reduceMotion) {
            snapTo(next)
            return
        }
        if (rustHandle != 0L) {
            DanyFyRustAudio.nativePillRelease(rustHandle, next)
            start()
            return
        }
        val from = dragFollow
        stretchXTarget = 0.0
        stretchYTarget = 0.0
        travelActive = true
        travelPos = from
        travelVel = 0.0
        travelFrom = from
        travelTarget = next.toDouble()
        travelSign = signOfTravel(travelTarget - travelFrom)
        start()
    }

    private fun start() {
        if (running) return
        running = true
        scope.launch {
            var last = -1L
            try {
                while (true) {
                    val now = withFrameNanos { it }
                    val dt = if (last < 0) 0.0 else (now - last) / 1e9
                    last = now
                    val keepGoing = if (rustHandle != 0L) {
                        val active = DanyFyRustAudio.nativePillStep(rustHandle, stepDp, reduceMotion, dt, now / 1e9, rustOut)
                        publishFromRust()
                        active
                    } else {
                        tick(dt, now / 1e9)
                    }
                    if (!keepGoing) break
                }
            } finally {
                running = false
            }
        }
    }

    private fun publishFromRust() {
        position = rustOut[0]
        liftX = rustOut[1]
        liftY = rustOut[2]
        material = rustOut[3]
        deviation = rustOut[4]
        stretchX = rustOut[5]
        stretchY = rustOut[6]
        glassPresence = rustOut[7]
        isFlat = rustOut[8] >= 0.5f
    }

    /** One frame of everything. False once all of it has settled. */
    private fun tick(dt: Double, now: Double): Boolean {
        // 1) Travel.
        var travelSettled = true
        if (travelActive) {
            val r = springStep(travelPos, travelVel, travelTarget, dt, TRAVEL_STIFFNESS, TRAVEL_DAMPING)
            travelPos = r.first
            travelVel = r.second
            travelSettled = abs(travelPos - travelTarget) < 0.003 && abs(travelVel) < 0.05
            if (travelSettled) {
                travelPos = travelTarget
                travelVel = 0.0
            }
        }

        // 2) Under a finger, chase it smoothly.
        if (dragging) {
            dragFollow += if (reduceMotion) {
                dragTarget - dragFollow
            } else {
                (dragTarget - dragFollow) * (1 - exp(-dt / FOLLOW_TAU))
            }
        }

        // 3) The lift, held for the journey and released on landing.
        if (!dragging && (travelSettled || travelProgress() >= HANDOVER_START)) {
            lifted = false
        }
        val liftTarget = if (lifted) 1.0 else 0.0
        stepLift(liftXPos, liftXVel, liftTarget, dt, LIFT_STIFFNESS, LIFT_DAMPING_X).let {
            liftXPos = it.first; liftXVel = it.second
        }
        stepLift(liftYPos, liftYVel, liftTarget, dt, LIFT_STIFFNESS, LIFT_DAMPING_Y).let {
            liftYPos = it.first; liftYVel = it.second
        }
        stepLift(liftPos, liftVel, liftTarget, dt, MATERIAL_STIFFNESS, MATERIAL_DAMPING).let {
            liftPos = it.first; liftVel = it.second
        }
        val liftSettled = !lifted && liftXPos == 0.0 && liftYPos == 0.0 && liftPos == 0.0

        // 4) The deflation outlives the spring that carried the pill there.
        if (travelActive && travelSettled && liftSettled && !dragging) {
            travelActive = false
        }

        // 5) Sample the pill where it is drawn this frame.
        val frac = if (dragging) dragFollow else travelPos
        if (stepDp > 0f) {
            if (!squashModel.isTracking) squashModel.start()
            squash = squashModel.track(frac * stepDp, now, dt)
            if (travelSignEased == 0.0) {
                travelSignEased = travelSign
            } else if (travelSignEased != travelSign) {
                travelSignEased += (travelSign - travelSignEased) * (1 - exp(-dt / SIGN_TAU))
                if (abs(travelSign - travelSignEased) < 0.01) travelSignEased = travelSign
            }
            // Keep the force's magnitude and take its sign from the direction
            // of travel, so a trip deforms one way the whole way.
            val key = travelSignEased
            if (key != 0.0) squash = squash * (1 - abs(key)) - key * abs(squash)
        }

        // 6) The hand-off rides the same landing as the deflation.
        val handoverTarget = if (lifted) 0.0 else 1.0
        val tau = if (handoverTarget > handover) HANDOVER_TAU else GLASS_RETURN_TAU
        handover += (handoverTarget - handover) * (1 - exp(-dt / tau))
        if (abs(handoverTarget - handover) < 0.002) handover = handoverTarget

        // 7) Edge/pull stretch relaxes back to rest once released.
        if (dragging) {
            stretchXVal = stretchXTarget
            stretchYVal = stretchYTarget
        } else {
            val sAlpha = 1 - exp(-dt / STRETCH_RETURN_TAU)
            stretchXVal += (stretchXTarget - stretchXVal) * sAlpha
            stretchYVal += (stretchYTarget - stretchYVal) * sAlpha
            if (abs(stretchXTarget - stretchXVal) < 0.001) stretchXVal = stretchXTarget
            if (abs(stretchYTarget - stretchYVal) < 0.001) stretchYVal = stretchYTarget
        }
        val stretchSettled = abs(stretchXVal) < 0.001 && abs(stretchYVal) < 0.001

        val settled = !travelActive && !dragging && liftSettled &&
            abs(squash) < 0.0005 && handover >= 1.0 && stretchSettled
        if (settled) {
            squashModel.stop()
            squash = 0.0
            stretchXVal = 0.0
            stretchYVal = 0.0
            stretchXTarget = 0.0
            stretchYTarget = 0.0
            travelSign = 0.0
            travelSignEased = 0.0
        }
        publish()
        isFlat = settled
        return !settled
    }

    private fun publish() {
        position = (if (dragging) dragFollow else travelPos).toFloat()
        liftX = liftXPos.toFloat()
        liftY = liftYPos.toFloat()
        material = liftPos.coerceIn(0.0, 1.0).toFloat()
        deviation = squash.toFloat()
        stretchX = stretchXVal.toFloat()
        stretchY = stretchYVal.toFloat()
        glassPresence = (1 - handover).coerceIn(0.0, 1.0).toFloat()
    }

    private fun travelProgress(): Double {
        val span = abs(travelTarget - travelFrom)
        if (span < 1e-6) return 1.0
        return (1 - abs(travelTarget - travelPos) / span).coerceIn(0.0, 1.0)
    }

    private fun signOfTravel(span: Double): Double = if (abs(span) < 1e-6) 0.0 else sign(span)

    /** The size the pill is drawn at this frame, between [rest] and [lifted]. */
    fun liveSize(rest: Size, lifted: Size): Size {
        val w = rest.width + (lifted.width - rest.width) * liftX
        val h = rest.height + (lifted.height - rest.height) * liftY
        return Size(w * (1f + deviation + stretchX), h * (1f - deviation + stretchY))
    }

    private companion object {
        const val TRAVEL_STIFFNESS = 280.0
        const val TRAVEL_DAMPING = 31.4

        /** Damping ratio ~0.85, preventing oversized overshoot or undersizing on landing. */
        const val LIFT_STIFFNESS = 250.0
        const val LIFT_DAMPING_X = 27.0
        const val LIFT_DAMPING_Y = 27.0

        /** Critically damped and four times as stiff: the glass is on long before the size settles. */
        const val MATERIAL_STIFFNESS = 1000.0
        const val MATERIAL_DAMPING = 63.3

        const val HANDOVER_START = 0.92
        const val HANDOVER_TAU = 0.09
        const val GLASS_RETURN_TAU = 0.05
        const val STRETCH_RETURN_TAU = 0.06
        const val FOLLOW_TAU = 0.022
        const val SIGN_TAU = 0.25

        /** Semi-implicit Euler in 1/240 s substeps, so a long frame cannot blow it up. */
        fun springStep(
            x: Double,
            vel: Double,
            target: Double,
            dt: Double,
            stiffness: Double,
            damping: Double,
        ): Pair<Double, Double> {
            var t = dt
            var px = x
            var pv = vel
            while (t > 0) {
                val step = if (t > 1 / 240.0) 1 / 240.0 else t
                val accel = -stiffness * (px - target) - damping * pv
                pv += accel * step
                px += pv * step
                t -= step
            }
            return px to pv
        }

        /** A spring step snapped to its target once it has nothing left to say. */
        fun stepLift(
            x: Double,
            vel: Double,
            target: Double,
            dt: Double,
            stiffness: Double,
            damping: Double,
        ): Pair<Double, Double> {
            val r = springStep(x, vel, target, dt, stiffness, damping)
            return if (abs(r.first - target) < 0.0008 && abs(r.second) < 0.01) target to 0.0 else r
        }
    }
}

/**
 * Acceleration to deformation: the pill's position over a short window,
 * differentiated twice and averaged, scaled and clamped, then eased so a
 * single noisy frame cannot flick it. Tuned in dp/s².
 */
private class PillSquashModel {
    private val xs = DoubleArray(CAPACITY)
    private val ts = DoubleArray(CAPACITY)
    private var head = 0
    private var count = 0
    var isTracking = false
        private set
    private var value = 0.0

    fun start() {
        head = 0
        count = 0
        value = 0.0
        isTracking = true
    }

    fun stop() {
        isTracking = false
        head = 0
        count = 0
        value = 0.0
    }

    fun track(x: Double, now: Double, dt: Double): Double {
        if (!isTracking) return value
        if (count == CAPACITY) {
            head = (head + 1) % CAPACITY
            count--
        }
        val tail = (head + count) % CAPACITY
        xs[tail] = x
        ts[tail] = now
        count++
        val cutoff = now - SAMPLE_WINDOW
        while (count > 0 && ts[head] < cutoff) {
            head = (head + 1) % CAPACITY
            count--
        }
        val raw = (averageAcceleration() * SENSITIVITY).coerceIn(-MAX_DEFORMATION, MAX_DEFORMATION)
        val ease = (dt / RESPONSE_TIME).coerceIn(0.0, 1.0)
        value += (raw - value) * ease
        return value
    }

    private fun averageAcceleration(): Double {
        if (count < 3) return 0.0
        var total = 0.0
        var accelCount = 0
        var hasPrev = false
        var prevVel = 0.0
        var prevTMid = 0.0
        for (i in 1 until count) {
            val prevIdx = (head + i - 1) % CAPACITY
            val currIdx = (head + i) % CAPACITY
            val dt1 = ts[currIdx] - ts[prevIdx]
            if (dt1 <= 0.0) continue
            val vel = (xs[currIdx] - xs[prevIdx]) / dt1
            val tMid = (ts[currIdx] + ts[prevIdx]) * 0.5
            if (hasPrev) {
                val dtV = tMid - prevTMid
                if (dtV > 0.0) {
                    total += (vel - prevVel) / dtV
                    accelCount++
                }
            }
            hasPrev = true
            prevVel = vel
            prevTMid = tMid
        }
        return if (accelCount == 0) 0.0 else total / accelCount
    }

    private companion object {
        const val CAPACITY = 32
        const val SAMPLE_WINDOW = 0.3
        const val SENSITIVITY = 0.00007

        /** ±5 % subtle deformation so the pill stays clean inside the bar. */
        const val MAX_DEFORMATION = 0.05
        const val RESPONSE_TIME = 0.18
    }
}

/**
 * Places a pill-sized child centred on [center] at [size], inside a parent it
 * matches the size of — so the pill can move and grow past that parent's
 * edges without ever changing its measured size. Both read on layout, not
 * composition, so a frame of motion is a relayout and nothing more.
 */
internal fun Modifier.pillPlacement(center: () -> Offset, size: () -> Size): Modifier =
    layout { measurable, constraints ->
        val s = size()
        val w = s.width.roundToInt().coerceAtLeast(1)
        val h = s.height.roundToInt().coerceAtLeast(1)
        val placeable = measurable.measure(Constraints.fixed(w, h))
        layout(constraints.minWidth, constraints.minHeight) {
            val c = center()
            placeable.place((c.x - w / 2f).roundToInt(), (c.y - h / 2f).roundToInt())
        }
    }

/**
 * GPU-friendly selection pill rendered behind the tab icons/labels: measured once at static
 * ([pillWidthPx], [pillHeightPx]) and moved smoothly in the draw/layer phase via [graphicsLayer],
 * with a clean specular edge when [interactiveLift] is enabled (Frost mode).
 */
@Composable
internal fun SmoothSelectionPill(
    motion: GlassPillMotion,
    fillColor: Color,
    pillWidthPx: Float,
    pillHeightPx: Float,
    centerX: () -> Float,
    interactiveLift: Boolean,
    modifier: Modifier = Modifier,
    extraScaleX: () -> Float = { 1f },
    extraScaleY: () -> Float = { 1f },
    extraOffsetY: () -> Float = { 0f },
) {
    val shape = remember { RoundedCornerShape(percent = 50) }
    val liftedBody = remember(fillColor) { Color.White.copy(alpha = LIFTED_BODY_ALPHA) }
    val w = pillWidthPx.roundToInt().coerceAtLeast(1)
    val h = pillHeightPx.roundToInt().coerceAtLeast(1)
    Box(
        modifier
            .layout { measurable, constraints ->
                val placeable = measurable.measure(Constraints.fixed(w, h))
                layout(constraints.minWidth, constraints.minHeight) {
                    placeable.place(0, 0)
                }
            }
            .graphicsLayer {
                translationX = centerX() - pillWidthPx / 2f
                translationY = extraOffsetY()
                val baseSx = if (interactiveLift) {
                    (1f + motion.liftX * 0.025f + motion.deviation).coerceIn(0.96f, 1.06f)
                } else 1f
                val baseSy = if (interactiveLift) {
                    (1f + motion.liftY * 0.03f - motion.deviation).coerceIn(0.95f, 1.06f)
                } else 1f
                scaleX = (baseSx * (1f + motion.stretchX) * extraScaleX()).coerceIn(0.92f, 1.12f)
                scaleY = (baseSy * (1f + motion.stretchY) * extraScaleY()).coerceIn(0.92f, 1.12f)
            }
            .drawBehind {
                val outline = shape.createOutline(size, layoutDirection, this)
                if (interactiveLift) {
                    val body = lerp(fillColor, liftedBody, motion.material)
                    drawOutline(outline, color = body)
                    val rim = motion.material * rimOf(motion.glassPresence)
                    if (rim > 0.01f) {
                        drawOutline(
                            outline,
                            brush = Brush.verticalGradient(
                                listOf(
                                    Color.White.copy(alpha = 0.36f * rim),
                                    Color.White.copy(alpha = 0.08f * rim),
                                ),
                            ),
                            style = Stroke(0.75.dp.toPx()),
                        )
                    }
                } else {
                    drawOutline(outline, color = fillColor)
                }
            },
    )
}

/** The rim and its shadow are gone by the time the hand-off is 55% through. */
private fun rimOf(presence: Float): Float = ((presence - 0.45f) / 0.55f).coerceIn(0f, 1f)

private const val LIFTED_BODY_ALPHA = 0.20f

/**
 * The lifted pill with Liquid Glass on (BitChord's GlassSelectionPill): a lens over the tab bar
 * that refracts the bar's own glass and its tab row, drawn above both and free to stand past the
 * bar's edges.
 *
 * Clear while it is lifted (the selection fill fades out as the material comes on and back in as
 * it goes), with a rim and a contact shadow that are the first things shed on landing, and
 * refraction that eases out behind them. At the end of that it is drawing the bar, the fill and
 * the tabs with no lens, which is the same picture [SmoothSelectionPill] draws under the tabs.
 */
@Composable
internal fun GlassSelectionPill(
    motion: GlassPillMotion,
    fillColor: Color,
    page: LayerBackdrop,
    barGlass: LayerBackdrop,
    tabRow: LayerBackdrop,
    modifier: Modifier,
) {
    val shape = remember { RoundedCornerShape(percent = 50) }
    val backdrop = remember(page, barGlass, tabRow, fillColor) {
        SelectionPillBackdrop(PageBackdrop(page), barGlass, tabRow) {
            fillColor.copy(alpha = fillColor.alpha * (1f - motion.material))
        }
    }
    Box(
        modifier.drawBackdrop(
            backdrop = backdrop,
            shape = { shape },
            effects = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val h = LENS_HEIGHT.toPx() * motion.glassPresence
                    val a = LENS_AMOUNT.toPx() * motion.material
                    if (h > 0.5f && a > 0.5f) {
                        lens(
                            refractionHeight = h,
                            refractionAmount = a,
                            chromaticAberration = false,
                        )
                    }
                }
            },
            highlight = {
                val alpha = motion.material * rimOf(motion.glassPresence)
                if (alpha > 0f) Highlight.Default.copy(alpha = alpha) else null
            },
            shadow = {
                val alpha = motion.material * rimOf(motion.glassPresence)
                if (alpha > 0f) PILL_SHADOW.copy(alpha = alpha) else null
            },
        ),
    )
}

private val LENS_HEIGHT = 12.dp
private val LENS_AMOUNT = 13.dp

private val PILL_SHADOW = Shadow(
    radius = 12.dp,
    offset = DpOffset(0.dp, 2.dp),
    color = Color.Black.copy(alpha = 0.3f),
)

/**
 * What the pill refracts, bottom to top: the page, the bar's glass, the selection fill, and the
 * tab row. The fill sits under the tabs here for the same reason the flat pill does: over them it
 * would grey the glyphs.
 */
private class SelectionPillBackdrop(
    private val page: Backdrop,
    private val bar: Backdrop,
    private val tabs: Backdrop,
    private val fill: () -> Color,
) : Backdrop {

    override val isCoordinatesDependent: Boolean = true

    override fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
    ) {
        with(page) { drawBackdrop(density, coordinates, layerBlock) }
        with(bar) { drawBackdrop(density, coordinates, layerBlock) }
        val color = fill()
        if (color.alpha > 0f) {
            // Past every edge: the recorded area includes the lens's padding.
            drawRect(
                color = color,
                topLeft = Offset(-size.width, -size.height),
                size = Size(size.width * 3, size.height * 3),
            )
        }
        with(tabs) { drawBackdrop(density, coordinates, layerBlock) }
    }
}
