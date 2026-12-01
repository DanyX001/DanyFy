package com.music.spotui.ui.immersive.shell

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.music.spotui.ui.look.rememberReduceMotion
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sign

/** Pure math for magnetic rubber-banding and directional jelly stretch on floating elements. */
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
}

private val StickyReturnSpec = spring<Float>(
    dampingRatio = 0.56f,
    stiffness = 420f,
    visibilityThreshold = 0.1f,
)

/**
 * Adds a magnetic rubber-band translation and subtle directional jelly stretch while the user
 * holds and drags any floating element. Runs passively on [PointerEventPass.Initial] without
 * consuming events so clicks, long-presses, and sibling gestures continue working untouched.
 */
@Composable
internal fun Modifier.floatingStickyDrag(
    maxOffset: Dp = 8.dp,
    maxStretch: Float = 0.08f,
    allowX: Boolean = true,
    allowY: Boolean = true,
    enabled: Boolean = true,
): Modifier {
    if (!enabled || rememberReduceMotion()) return this
    val offsetX = remember { Animatable(0f) }
    val offsetY = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val maxPx = with(LocalDensity.current) { maxOffset.toPx() }

    return this
        .graphicsLayer {
            val ox = offsetX.value
            val oy = offsetY.value
            if (ox != 0f || oy != 0f) {
                val (sx, sy) = StickyDragMath.stretchScale(ox, oy, maxPx, maxStretch)
                translationX = ox
                translationY = oy
                scaleX = sx
                scaleY = sy
            }
        }
        .pointerInput(maxPx, allowX, allowY) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val start = down.position
                try {
                    while (true) {
                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                        val change = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        val dx = if (allowX) change.position.x - start.x else 0f
                        val dy = if (allowY) change.position.y - start.y else 0f
                        if (abs(dx) > 0.5f || abs(dy) > 0.5f || offsetX.value != 0f || offsetY.value != 0f) {
                            val rx = if (allowX) StickyDragMath.rubberBand(dx, maxPx) else 0f
                            val ry = if (allowY) StickyDragMath.rubberBand(dy, maxPx) else 0f
                            scope.launch {
                                if (allowX) offsetX.snapTo(rx)
                                if (allowY) offsetY.snapTo(ry)
                            }
                        }
                    }
                } finally {
                    if (offsetX.value != 0f || offsetY.value != 0f) {
                        scope.launch { offsetX.animateTo(0f, StickyReturnSpec) }
                        scope.launch { offsetY.animateTo(0f, StickyReturnSpec) }
                    }
                }
            }
        }
}