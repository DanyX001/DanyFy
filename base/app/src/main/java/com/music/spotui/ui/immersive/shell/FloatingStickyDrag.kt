package com.music.spotui.ui.immersive.shell

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.music.spotui.ui.look.rememberReduceMotion
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sign

/** Pure math for subtle anchored rubber-band shift and directional jelly stretch on floating UI. */
internal object StickyDragMath {
    fun rubberBand(deltaPx: Float, maxPx: Float): Float {
        if (maxPx <= 0f || deltaPx == 0f) return 0f
        val absD = abs(deltaPx)
        return sign(deltaPx) * maxPx * (1f - 1f / (1f + absD / (maxPx * 2.2f)))
    }

    fun stretchScale(
        offsetX: Float,
        offsetY: Float,
        maxPx: Float,
        maxStretch: Float,
    ): Pair<Float, Float> {
        if (maxPx <= 0f || maxStretch <= 0f) return 1f to 1f
        val magX = (abs(offsetX) / maxPx).coerceIn(0f, 1f)
        val magY = (abs(offsetY) / maxPx).coerceIn(0f, 1f)
        val sx = (1f + maxStretch * (magX - 0.5f * magY)).coerceIn(1f - maxStretch, 1f + maxStretch)
        val sy = (1f + maxStretch * (magY - 0.5f * magX)).coerceIn(1f - maxStretch, 1f + maxStretch)
        return sx to sy
    }

    /**
     * Anchors the edge opposite the drag direction so dragging stretches a button's trailing edge
     * toward the finger while the control itself stays grounded in place.
     */
    fun stretchPivot(normX: Float, normY: Float): TransformOrigin = TransformOrigin(
        pivotFractionX = (0.5f - normX * 0.25f).coerceIn(0.25f, 0.75f),
        pivotFractionY = (0.5f - normY * 0.25f).coerceIn(0.25f, 0.75f),
    )
}

private val StickyReturnSpec = spring<Float>(
    dampingRatio = 0.62f,
    stiffness = 480f,
    visibilityThreshold = 0.002f,
)

/**
 * Adds a grounded, subtle jelly stretch (a few pixels of directional elongation with minimal shift)
 * while the user holds and drags any floating element. Runs passively on [PointerEventPass.Initial]
 * with zero per-move coroutine allocations and never consumes events.
 */
@Composable
internal fun Modifier.floatingStickyDrag(
    maxOffset: Dp = 1.8.dp,
    maxStretch: Float = 0.065f,
    pullRange: Dp = 36.dp,
    allowX: Boolean = true,
    allowY: Boolean = true,
    enabled: Boolean = true,
): Modifier {
    if (!enabled || rememberReduceMotion()) return this
    var pullX by remember { mutableFloatStateOf(0f) }
    var pullY by remember { mutableFloatStateOf(0f) }
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val maxShiftPx = with(density) { maxOffset.toPx() }
    val pullRangePx = with(density) { pullRange.toPx().coerceAtLeast(1f) }

    return this
        .graphicsLayer {
            val px = pullX
            val py = pullY
            if (px != 0f || py != 0f) {
                val (sx, sy) = StickyDragMath.stretchScale(px, py, 1f, maxStretch)
                transformOrigin = StickyDragMath.stretchPivot(px, py)
                translationX = px * maxShiftPx
                translationY = py * maxShiftPx
                scaleX = sx
                scaleY = sy
            } else {
                transformOrigin = TransformOrigin.Center
                translationX = 0f
                translationY = 0f
                scaleX = 1f
                scaleY = 1f
            }
        }
        .pointerInput(pullRangePx, allowX, allowY) {
            var returnJob: Job? = null
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                returnJob?.cancel()
                returnJob = null
                val start = down.position
                try {
                    while (true) {
                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                        val change = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        val dx = if (allowX) change.position.x - start.x else 0f
                        val dy = if (allowY) change.position.y - start.y else 0f
                        if (abs(dx) > 0.5f || abs(dy) > 0.5f || pullX != 0f || pullY != 0f) {
                            if (allowX) pullX = StickyDragMath.rubberBand(dx, pullRangePx) / pullRangePx
                            if (allowY) pullY = StickyDragMath.rubberBand(dy, pullRangePx) / pullRangePx
                        }
                    }
                } finally {
                    val sx = pullX
                    val sy = pullY
                    if (sx != 0f || sy != 0f) {
                        returnJob = scope.launch {
                            val k = Animatable(1f)
                            k.animateTo(0f, StickyReturnSpec) {
                                pullX = sx * value
                                pullY = sy * value
                            }
                            pullX = 0f
                            pullY = 0f
                        }
                    }
                }
            }
        }
}