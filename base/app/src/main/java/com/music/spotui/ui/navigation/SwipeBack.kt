package com.music.spotui.ui.navigation

import android.annotation.SuppressLint
import androidx.activity.BackEventCompat
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.music.spotui.ui.look.rememberReduceMotion
import kotlinx.coroutines.launch
import kotlin.math.abs

/** Pure geometry, threshold, and visual math for iOS-style interactive swipe-right back. */
internal object SwipeBackMath {
    const val COMMIT_FRACTION = 0.35f
    const val FLING_COMMIT_DP_PER_SEC = 650f
    const val FLING_CANCEL_DP_PER_SEC = -400f
    const val MIN_FLING_FRACTION = 0.06f
    const val MAX_SCRIM_ALPHA = 0.28f
    const val MAX_SHADOW_ALPHA = 0.36f

    fun isHorizontalRightLock(dx: Float, dy: Float, touchSlop: Float): Boolean =
        dx > touchSlop && dx > abs(dy) * 1.25f

    fun isHorizontalLeftLock(dx: Float, dy: Float, touchSlop: Float): Boolean =
        dx < -touchSlop && abs(dx) > abs(dy) * 1.25f

    fun shouldCommit(progress: Float, velocityXPx: Float, density: Float, cancelled: Boolean): Boolean {
        if (cancelled) return false
        val vDp = velocityXPx / density.coerceAtLeast(0.5f)
        if (vDp <= FLING_CANCEL_DP_PER_SEC) return false
        if (progress >= COMMIT_FRACTION) return true
        return vDp >= FLING_COMMIT_DP_PER_SEC && progress >= MIN_FLING_FRACTION
    }

    fun scrimAlphaFor(progress: Float): Float =
        MAX_SCRIM_ALPHA * (1f - progress.coerceIn(0f, 1f))

    fun edgeShadowAlphaFor(progress: Float): Float =
        MAX_SHADOW_ALPHA * (1f - progress.coerceIn(0f, 1f))
}

/** Shared state tracking an active in-app interactive swipe-back gesture and modal blockers. */
internal object SwipeBackState {
    @Volatile
    var interactive: Boolean = false
        private set

    var activeProgress by mutableFloatStateOf(0f)
        private set

    var blockCount by mutableIntStateOf(0)
        private set

    val blocked: Boolean get() = blockCount > 0

    fun beginInteractive(initialProgress: Float) {
        interactive = true
        activeProgress = initialProgress.coerceIn(0f, 1f)
    }

    fun updateProgress(progress: Float) {
        activeProgress = progress.coerceIn(0f, 1f)
    }

    fun endInteractive() {
        interactive = false
        activeProgress = 0f
    }

    internal fun pushBlock() {
        blockCount++
    }

    internal fun popBlock() {
        if (blockCount > 0) blockCount--
    }
}

/** True while an ancestor [InteractiveSwipeBackContainer] can pop on a rightward swipe. */
val LocalSwipeBackAvailable = compositionLocalOf { false }

/**
 * Temporarily suspends interactive rightward swipe-back while [enabled] is true (e.g., when an
 * in-screen overlay or search mode intercepts Back inside a destination).
 */
@Composable
fun SwipeBackBlockEffect(enabled: Boolean) {
    DisposableEffect(enabled) {
        if (enabled) SwipeBackState.pushBlock()
        onDispose {
            if (enabled) SwipeBackState.popBlock()
        }
    }
}

/**
 * Wraps navigation content to provide Apple iOS-style full-screen rightward swipe-to-go-back.
 * Yields to vertical scrolling and any child horizontal gesture (carousels, sliders, left-swipe
 * row actions) before locking on a rightward drag and driving [OnBackPressedDispatcher].
 */
@SuppressLint("VisibleForTesting")
@Composable
fun InteractiveSwipeBackContainer(
    enabled: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    val scope = rememberCoroutineScope()
    val reduceMotion = rememberReduceMotion()
    val density = LocalDensity.current
    var animating by remember { mutableStateOf(false) }

    val activeEnabled = enabled && !SwipeBackState.blocked
    val canSwipeState by rememberUpdatedState(activeEnabled)
    val reduceState by rememberUpdatedState(reduceMotion)
    val densityState by rememberUpdatedState(density.density)

    CompositionLocalProvider(LocalSwipeBackAvailable provides activeEnabled) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .pointerInput(dispatcher) {
                    if (dispatcher == null) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Main)
                        if (!canSwipeState || animating) return@awaitEachGesture

                        val widthPx = size.width.toFloat().coerceAtLeast(1f)
                        val slop = viewConfiguration.touchSlop
                        var totalDx = 0f
                        var totalDy = 0f
                        var locked = false
                        var lastPos = down.position
                        var lastUptime = down.uptimeMillis

                        // Phase 1 (Main pass): wait after children so LazyColumn, LazyRow, sliders,
                        // and horizontal carousels claim their gestures first.
                        while (true) {
                            val ev = awaitPointerEvent(PointerEventPass.Main)
                            val change = ev.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed || change.isConsumed) return@awaitEachGesture
                            val d = change.positionChange()
                            totalDx += d.x
                            totalDy += d.y
                            lastPos = change.position
                            lastUptime = change.uptimeMillis
                            if (totalDx < -slop * 0.5f || abs(totalDy) > slop) return@awaitEachGesture
                            if (SwipeBackMath.isHorizontalRightLock(totalDx, totalDy, slop)) {
                                change.consume()
                                locked = true
                                break
                            }
                        }
                        if (!locked || !canSwipeState || animating) return@awaitEachGesture

                        // Phase 2 (Initial pass): own the gesture exclusively through release/cancel.
                        val tracker = VelocityTracker()
                        tracker.addPosition(down.uptimeMillis, down.position)
                        tracker.addPosition(lastUptime, lastPos)

                        var dragPx = (totalDx - slop * 0.5f).coerceIn(0f, widthPx)
                        var progress = (dragPx / widthPx).coerceIn(0.001f, 0.999f)
                        SwipeBackState.beginInteractive(progress)
                        dispatcher.dispatchOnBackStarted(
                            BackEventCompat(lastPos.x, lastPos.y, 0f, BackEventCompat.EDGE_LEFT),
                        )
                        dispatcher.dispatchOnBackProgressed(
                            BackEventCompat(lastPos.x, lastPos.y, progress, BackEventCompat.EDGE_LEFT),
                        )

                        var cancelled = false
                        while (true) {
                            val ev = awaitPointerEvent(PointerEventPass.Initial)
                            val change = ev.changes.firstOrNull { it.id == down.id } ?: run {
                                cancelled = true
                                break
                            }
                            val delta = change.positionChange()
                            lastPos = change.position
                            tracker.addPosition(change.uptimeMillis, change.position)
                            change.consume()
                            if (!change.pressed) break
                            dragPx = (dragPx + delta.x).coerceIn(0f, widthPx)
                            progress = (dragPx / widthPx).coerceIn(0f, 1f)
                            SwipeBackState.updateProgress(progress)
                            dispatcher.dispatchOnBackProgressed(
                                BackEventCompat(lastPos.x, lastPos.y, progress, BackEventCompat.EDGE_LEFT),
                            )
                        }

                        val vx = tracker.calculateVelocity().x
                        val commit = SwipeBackMath.shouldCommit(progress, vx, densityState, cancelled)
                        val releasePos = lastPos
                        animating = true
                        scope.launch {
                            try {
                                val anim = Animatable(progress)
                                val target = if (commit) 1f else 0f
                                val initialV = if (commit) {
                                    (vx / widthPx).coerceAtLeast(0f)
                                } else {
                                    (vx / widthPx).coerceAtMost(0f)
                                }
                                val spec = if (reduceState) {
                                    snap()
                                } else {
                                    spring(
                                        dampingRatio = Spring.DampingRatioNoBouncy,
                                        stiffness = if (commit) 420f else 480f,
                                        visibilityThreshold = 0.002f,
                                    )
                                }
                                anim.animateTo(target, animationSpec = spec, initialVelocity = initialV) {
                                    val p = value.coerceIn(0f, 1f)
                                    SwipeBackState.updateProgress(p)
                                    dispatcher.dispatchOnBackProgressed(
                                        BackEventCompat(releasePos.x, releasePos.y, p, BackEventCompat.EDGE_LEFT),
                                    )
                                }
                                if (commit) {
                                    dispatcher.onBackPressed()
                                } else {
                                    dispatcher.dispatchOnBackCancelled()
                                }
                                withFrameNanos { }
                            } finally {
                                SwipeBackState.endInteractive()
                                animating = false
                            }
                        }
                    }
                },
        ) {
            content()
        }
    }
}

/** Draws an iOS-style vertical left-edge drop shadow just outside a sliding page while popping. */
internal fun Modifier.swipeBackEdgeShadow(
    active: () -> Boolean,
    progress: () -> Float,
): Modifier = drawWithContent {
    drawContent()
    if (!active()) return@drawWithContent
    val alpha = SwipeBackMath.edgeShadowAlphaFor(progress())
    if (alpha <= 0.002f) return@drawWithContent
    val shadowW = 24.dp.toPx()
    drawRect(
        brush = Brush.horizontalGradient(
            colors = listOf(Color.Transparent, Color.Black.copy(alpha = alpha)),
            startX = -shadowW,
            endX = 0f,
        ),
        topLeft = Offset(-shadowW, 0f),
        size = Size(shadowW, size.height),
    )
}

/** Draws an iOS-style dimming scrim over the previous page peeking behind during a back swipe. */
internal fun Modifier.swipeBackScrim(
    active: () -> Boolean,
    progress: () -> Float,
): Modifier = drawWithContent {
    drawContent()
    if (!active()) return@drawWithContent
    val alpha = SwipeBackMath.scrimAlphaFor(progress())
    if (alpha <= 0.002f) return@drawWithContent
    drawRect(color = Color.Black.copy(alpha = alpha))
}

/**
 * Tracks a row-level horizontal drag, yielding rightward drags when [allowRight] returns false so
 * an ancestor [InteractiveSwipeBackContainer] can handle Apple-style swipe-back seamlessly.
 */
internal suspend fun PointerInputScope.detectDirectionalHorizontalDrag(
    allowRight: () -> Boolean,
    onDrag: (dx: Float) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val slop = viewConfiguration.touchSlop
        var totalDx = 0f
        var totalDy = 0f
        var locked = false
        while (true) {
            val ev = awaitPointerEvent()
            val change = ev.changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed || change.isConsumed) return@awaitEachGesture
            val d = change.positionChange()
            totalDx += d.x
            totalDy += d.y
            if (abs(totalDy) > slop && abs(totalDy) >= abs(totalDx)) return@awaitEachGesture
            if (!allowRight() && totalDx > slop * 0.5f && totalDx > abs(totalDy)) {
                return@awaitEachGesture
            }
            val leftLock = SwipeBackMath.isHorizontalLeftLock(totalDx, totalDy, slop)
            val rightLock = allowRight() && SwipeBackMath.isHorizontalRightLock(totalDx, totalDy, slop)
            if (leftLock || rightLock) {
                change.consume()
                locked = true
                onDrag(totalDx)
                break
            }
        }
        if (!locked) return@awaitEachGesture
        while (true) {
            val ev = awaitPointerEvent()
            val change = ev.changes.firstOrNull { it.id == down.id } ?: run {
                onDragCancel()
                return@awaitEachGesture
            }
            if (!change.pressed) {
                change.consume()
                onDragEnd()
                return@awaitEachGesture
            }
            val dx = change.positionChange().x
            change.consume()
            if (dx != 0f) onDrag(dx)
        }
    }
}
