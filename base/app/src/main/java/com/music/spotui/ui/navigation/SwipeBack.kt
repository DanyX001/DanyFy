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
import androidx.compose.foundation.systemGestureExclusion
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.music.spotui.di.Haptics
import com.music.spotui.ui.look.rememberReduceMotion
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

/** Pure geometry, threshold, and visual math for iOS/Telegram-style swipe navigation. */
internal object SwipeBackMath {
    const val COMMIT_FRACTION = 0.35f
    const val BACK_DISARM_FRACTION = 0.28f
    const val FLING_COMMIT_DP_PER_SEC = 650f
    const val FLING_CANCEL_DP_PER_SEC = -400f
    const val MIN_FLING_FRACTION = 0.06f

    const val TAB_COMMIT_FRACTION = 0.20f
    const val TAB_DISARM_FRACTION = 0.14f
    const val TAB_FLING_DP_PER_SEC = 550f
    const val TAB_MIN_FLING_FRACTION = 0.05f

    const val MAX_SCRIM_ALPHA = 0.28f
    const val MAX_SHADOW_ALPHA = 0.36f

    fun isHorizontalRightLock(dx: Float, dy: Float, touchSlop: Float): Boolean =
        dx > touchSlop && dx > abs(dy) * 1.25f

    /** Faster lock along the left bezel where no horizontal child scrollables start. */
    fun isEdgeRightLock(dx: Float, dy: Float, touchSlop: Float): Boolean =
        dx > touchSlop * 0.45f && dx > abs(dy) * 1.15f

    fun isHorizontalLeftLock(dx: Float, dy: Float, touchSlop: Float): Boolean =
        dx < -touchSlop && abs(dx) > abs(dy) * 1.25f

    private fun shouldCommitInternal(
        progress: Float,
        directedVelocityPx: Float,
        density: Float,
        cancelled: Boolean,
        commitFraction: Float,
        flingDpPerSec: Float,
        minFlingFraction: Float,
    ): Boolean {
        if (cancelled) return false
        val vDp = directedVelocityPx / density.coerceAtLeast(0.5f)
        if (vDp <= FLING_CANCEL_DP_PER_SEC) return false
        if (progress >= commitFraction) return true
        return vDp >= flingDpPerSec && progress >= minFlingFraction
    }

    fun shouldCommit(progress: Float, velocityXPx: Float, density: Float, cancelled: Boolean): Boolean =
        shouldCommitInternal(
            progress = progress,
            directedVelocityPx = velocityXPx,
            density = density,
            cancelled = cancelled,
            commitFraction = COMMIT_FRACTION,
            flingDpPerSec = FLING_COMMIT_DP_PER_SEC,
            minFlingFraction = MIN_FLING_FRACTION,
        )

    fun shouldCommitTab(progress: Float, directedVelocityPx: Float, density: Float, cancelled: Boolean): Boolean =
        shouldCommitInternal(
            progress = progress,
            directedVelocityPx = directedVelocityPx,
            density = density,
            cancelled = cancelled,
            commitFraction = TAB_COMMIT_FRACTION,
            flingDpPerSec = TAB_FLING_DP_PER_SEC,
            minFlingFraction = TAB_MIN_FLING_FRACTION,
        )

    fun scrimAlphaFor(progress: Float): Float =
        MAX_SCRIM_ALPHA * (1f - progress.coerceIn(0f, 1f))

    fun edgeShadowAlphaFor(progress: Float): Float =
        MAX_SHADOW_ALPHA * (1f - progress.coerceIn(0f, 1f))
}

/** Shared state tracking interactive swipe-back, modal blockers, and directional Home<->Library tab slides. */
internal object SwipeBackState {
    var interactive by mutableStateOf(false)
        private set

    var activeProgress by mutableFloatStateOf(0f)
        private set

    var blockCount by mutableIntStateOf(0)
        private set

    /** Non-zero while switching tabs via horizontal swipe (+1 Home->Library, -1 Library->Home). */
    @Volatile
    var tabSlideDirection: Int = 0

    /** Set while a navigation-level commit animation is completing (blocks duplicate pops). */
    @Volatile
    var committing: Boolean = false

    /** True while [MyNavHost] is mounted, allowing [InteractiveSwipeBackContainer] to guard first-frame seek. */
    @Volatile
    var navHostAttached: Boolean = false

    /** Positive when a nested custom-stack handler (e.g. ImmersiveSettings) handles predictive back directly. */
    @Volatile
    var directBackDepth: Int = 0

    /** Flips true once NavHost's outgoing transition actually begins seeking. */
    @Volatile
    var navSeekPrepared: Boolean = false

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
        navSeekPrepared = false
        committing = false
    }

    internal fun pushBlock() {
        blockCount++
    }

    internal fun popBlock() {
        if (blockCount > 0) blockCount--
    }

    internal fun pushDirectBack() {
        directBackDepth++
    }

    internal fun popDirectBack() {
        if (directBackDepth > 0) directBackDepth--
    }
}

/** True while an ancestor [InteractiveSwipeBackContainer] can pop on a rightward swipe. */
val LocalSwipeBackAvailable = compositionLocalOf { false }

/**
 * Temporarily suspends interactive swipe navigation while [enabled] is true (e.g., when an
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
 * Wraps navigation content to provide:
 * 1. Telegram/iOS-style full-screen rightward swipe-to-go-back on pushed detail/settings routes.
 * 2. Interactive horizontal swipe switching between root Home (swipe left -> Library) and Library
 *    (swipe right -> Home).
 * Yields to vertical scrolling and any child horizontal gesture (carousels, sliders, chip rows,
 * leftward row actions) before locking.
 */
@SuppressLint("VisibleForTesting")
@Composable
fun InteractiveSwipeBackContainer(
    enabled: Boolean,
    modifier: Modifier = Modifier,
    excludeLeftEdge: Boolean = enabled,
    onSwipeLeftTab: (() -> Unit)? = null,
    onSwipeRightTab: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    val scope = rememberCoroutineScope()
    val reduceMotion = rememberReduceMotion()
    val density = LocalDensity.current
    var committing by remember { mutableStateOf(false) }
    var backSessionActive by remember { mutableStateOf(false) }
    var backSettleJob by remember { mutableStateOf<Job?>(null) }
    var tabSettleJob by remember { mutableStateOf<Job?>(null) }
    val tabOffset = remember { Animatable(0f) }

    val blocked = SwipeBackState.blocked
    val activeEnabled = enabled && !blocked
    val canSwipeRightTab = !enabled && !blocked && onSwipeRightTab != null
    val canSwipeLeftTab = !enabled && !blocked && onSwipeLeftTab != null

    val canSwipeBackState by rememberUpdatedState(activeEnabled)
    val swipeLeftTabState by rememberUpdatedState(onSwipeLeftTab.takeIf { canSwipeLeftTab })
    val swipeRightTabState by rememberUpdatedState(onSwipeRightTab.takeIf { canSwipeRightTab })
    val reduceState by rememberUpdatedState(reduceMotion)
    val densityState by rememberUpdatedState(density.density)
    val edgeStartPxState by rememberUpdatedState(with(density) { 20.dp.toPx() })

    DisposableEffect(dispatcher) {
        onDispose {
            val prevBack = backSettleJob
            backSettleJob = null
            prevBack?.cancel()
            val prevTab = tabSettleJob
            tabSettleJob = null
            prevTab?.cancel()
            if (backSessionActive && !committing) {
                dispatcher?.dispatchOnBackCancelled()
            }
            backSessionActive = false
            committing = false
            SwipeBackState.endInteractive()
        }
    }

    val excludeLeftThumbBand = excludeLeftEdge || canSwipeRightTab
    val gestureModifier = if (!excludeLeftThumbBand) {
        Modifier
    } else {
        Modifier.systemGestureExclusion { coords ->
            val w = coords.size.width.toFloat()
            val h = coords.size.height.toFloat()
            val edgeW = with(density) { 36.dp.toPx() }.coerceAtMost(w)
            val bandH = with(density) { 200.dp.toPx() }.coerceAtMost(h)
            val top = ((h - bandH) * 0.5f).coerceAtLeast(0f)
            Rect(left = 0f, top = top, right = edgeW, bottom = (top + bandH).coerceAtMost(h))
        }
    }

    CompositionLocalProvider(LocalSwipeBackAvailable provides activeEnabled) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .then(gestureModifier)
                .pointerInput(dispatcher) {
                    if (dispatcher == null) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Main)
                        val allowBack = canSwipeBackState
                        val leftAction = swipeLeftTabState
                        val rightAction = swipeRightTabState
                        if ((!allowBack && leftAction == null && rightAction == null) || committing) {
                            return@awaitEachGesture
                        }

                        val widthPx = size.width.toFloat().coerceAtLeast(1f)
                        val slop = viewConfiguration.touchSlop
                        val fromLeftEdge = down.position.x <= edgeStartPxState
                        var totalDx = 0f
                        var totalDy = 0f
                        var lockMode = 0 // 1 = back, 2 = left-tab (Home->Library), 3 = right-tab (Library->Home)
                        var lastPos = down.position
                        var lastUptime = down.uptimeMillis

                        // Phase 1 (Main pass): children (LazyColumn, LazyRow, sliders, chips) claim first.
                        while (true) {
                            val ev = awaitPointerEvent(PointerEventPass.Main)
                            val change = ev.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed || change.isConsumed) return@awaitEachGesture
                            val d = change.positionChange()
                            totalDx += d.x
                            totalDy += d.y
                            lastPos = change.position
                            lastUptime = change.uptimeMillis
                            if (abs(totalDy) > slop && abs(totalDy) > abs(totalDx) * 1.2f) return@awaitEachGesture

                            val rightLock = if (fromLeftEdge && allowBack) {
                                SwipeBackMath.isEdgeRightLock(totalDx, totalDy, slop)
                            } else {
                                SwipeBackMath.isHorizontalRightLock(totalDx, totalDy, slop)
                            }
                            val leftLock = SwipeBackMath.isHorizontalLeftLock(totalDx, totalDy, slop)
                            if (rightLock) {
                                lockMode = when {
                                    allowBack -> 1
                                    rightAction != null -> 3
                                    else -> return@awaitEachGesture
                                }
                                change.consume()
                                break
                            }
                            if (leftLock) {
                                lockMode = if (!allowBack && leftAction != null) 2 else return@awaitEachGesture
                                change.consume()
                                break
                            }
                        }
                        if (lockMode == 0) return@awaitEachGesture

                        // Phase 2 (Initial pass): own the gesture exclusively through release/cancel.
                        val tracker = VelocityTracker()
                        tracker.addPosition(down.uptimeMillis, down.position)
                        tracker.addPosition(lastUptime, lastPos)

                        if (lockMode == 1) {
                            // If a cancel return spring is still settling, pick up smoothly from its progress.
                            val resumeProgress = if (backSessionActive) SwipeBackState.activeProgress else 0f
                            val prevSettle = backSettleJob
                            backSettleJob = null
                            prevSettle?.cancel()
                            val startedFresh = !backSessionActive

                            var dragPx = if (startedFresh) {
                                val lead = if (fromLeftEdge) slop * 0.3f else slop * 0.4f
                                (totalDx - lead).coerceIn(1f, widthPx)
                            } else {
                                (resumeProgress * widthPx + totalDx).coerceIn(1f, widthPx)
                            }
                            var progress = (dragPx / widthPx).coerceIn(0.002f, 0.999f)
                            var detentArmed = progress >= SwipeBackMath.COMMIT_FRACTION
                            if (startedFresh && detentArmed) Haptics.threshold(true)

                            val waitNavSeek = startedFresh && !reduceState &&
                                SwipeBackState.navHostAttached && SwipeBackState.directBackDepth == 0
                            val dragStartNs = System.nanoTime()
                            var pendingNavDispatch = false

                            if (startedFresh) {
                                SwipeBackState.navSeekPrepared = false
                                SwipeBackState.beginInteractive(progress)
                                backSessionActive = true
                                dispatcher.dispatchOnBackStarted(
                                    BackEventCompat(lastPos.x, lastPos.y, 0f, BackEventCompat.EDGE_LEFT),
                                )
                                dispatcher.dispatchOnBackProgressed(
                                    BackEventCompat(lastPos.x, lastPos.y, progress, BackEventCompat.EDGE_LEFT),
                                )
                            } else {
                                SwipeBackState.beginInteractive(progress)
                                dispatcher.dispatchOnBackProgressed(
                                    BackEventCompat(lastPos.x, lastPos.y, progress, BackEventCompat.EDGE_LEFT),
                                )
                            }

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
                                if (!detentArmed && progress >= SwipeBackMath.COMMIT_FRACTION) {
                                    detentArmed = true
                                    Haptics.threshold(true)
                                } else if (detentArmed && progress < SwipeBackMath.BACK_DISARM_FRACTION) {
                                    detentArmed = false
                                    Haptics.threshold(false)
                                }
                                SwipeBackState.updateProgress(progress)
                                val navWarmupHolding = waitNavSeek &&
                                    !SwipeBackState.navSeekPrepared &&
                                    (System.nanoTime() - dragStartNs) < 56_000_000L
                                if (navWarmupHolding) {
                                    pendingNavDispatch = true
                                } else {
                                    pendingNavDispatch = false
                                    dispatcher.dispatchOnBackProgressed(
                                        BackEventCompat(lastPos.x, lastPos.y, progress, BackEventCompat.EDGE_LEFT),
                                    )
                                }
                            }

                            if (pendingNavDispatch) {
                                dispatcher.dispatchOnBackProgressed(
                                    BackEventCompat(lastPos.x, lastPos.y, progress, BackEventCompat.EDGE_LEFT),
                                )
                            }

                            val vx = tracker.calculateVelocity().x
                            val commit = SwipeBackMath.shouldCommit(progress, vx, densityState, cancelled)
                            val releasePos = lastPos
                            if (commit) {
                                committing = true
                                SwipeBackState.committing = true
                                scope.launch {
                                    try {
                                        val anim = Animatable(progress).apply { updateBounds(lowerBound = 0f, upperBound = 1f) }
                                        val initialV = (vx / widthPx).coerceAtLeast(0f)
                                        val spec = if (reduceState) {
                                            snap()
                                        } else {
                                            spring(
                                                dampingRatio = Spring.DampingRatioNoBouncy,
                                                stiffness = 560f,
                                                visibilityThreshold = 0.002f,
                                            )
                                        }
                                        anim.animateTo(1f, animationSpec = spec, initialVelocity = initialV) {
                                            val p = value.coerceIn(0f, 1f)
                                            SwipeBackState.updateProgress(p)
                                            dispatcher.dispatchOnBackProgressed(
                                                BackEventCompat(releasePos.x, releasePos.y, p, BackEventCompat.EDGE_LEFT),
                                            )
                                        }
                                        SwipeBackState.updateProgress(1f)
                                        dispatcher.dispatchOnBackProgressed(
                                            BackEventCompat(releasePos.x, releasePos.y, 1f, BackEventCompat.EDGE_LEFT),
                                        )
                                        dispatcher.onBackPressed()
                                        withFrameNanos { }
                                    } finally {
                                        backSessionActive = false
                                        committing = false
                                        SwipeBackState.endInteractive()
                                    }
                                }
                            } else {
                                var thisSettleJob: Job? = null
                                thisSettleJob = scope.launch {
                                    try {
                                        val anim = Animatable(progress).apply { updateBounds(lowerBound = 0f, upperBound = 1f) }
                                        val initialV = (vx / widthPx).coerceAtMost(0f)
                                        val spec = if (reduceState) {
                                            snap()
                                        } else {
                                            spring(
                                                dampingRatio = Spring.DampingRatioNoBouncy,
                                                stiffness = 640f,
                                                visibilityThreshold = 0.002f,
                                            )
                                        }
                                        anim.animateTo(0f, animationSpec = spec, initialVelocity = initialV) {
                                            val p = value.coerceIn(0f, 1f)
                                            SwipeBackState.updateProgress(p)
                                            dispatcher.dispatchOnBackProgressed(
                                                BackEventCompat(releasePos.x, releasePos.y, p, BackEventCompat.EDGE_LEFT),
                                            )
                                        }
                                        SwipeBackState.updateProgress(0f)
                                        dispatcher.dispatchOnBackProgressed(
                                            BackEventCompat(releasePos.x, releasePos.y, 0f, BackEventCompat.EDGE_LEFT),
                                        )
                                        dispatcher.dispatchOnBackCancelled()
                                        withFrameNanos { }
                                    } finally {
                                        if (backSettleJob === thisSettleJob) {
                                            backSettleJob = null
                                            backSessionActive = false
                                            SwipeBackState.endInteractive()
                                        }
                                    }
                                }
                                backSettleJob = thisSettleJob
                            }
                        } else {
                            // Interactive horizontal tab swipe between Home (left -> Library) and Library (right -> Home).
                            val isLeftSwipe = lockMode == 2
                            val dirSign = if (isLeftSwipe) -1f else 1f
                            val slideDir = if (isLeftSwipe) 1 else -1
                            val action = if (isLeftSwipe) leftAction else rightAction
                            val prevTabJob = tabSettleJob
                            tabSettleJob = null
                            prevTabJob?.cancel()
                            val resumePx = (tabOffset.value * dirSign).coerceAtLeast(0f) / 0.42f
                            var directedPx = (resumePx + abs(totalDx) - slop * 0.4f).coerceIn(0f, widthPx)
                            var progress = (directedPx / widthPx).coerceIn(0f, 1f)
                            var detentArmed = progress >= SwipeBackMath.TAB_COMMIT_FRACTION
                            if (detentArmed) Haptics.threshold(true)
                            scope.launch { tabOffset.snapTo(directedPx * 0.42f * dirSign) }

                            var cancelled = false
                            while (true) {
                                val ev = awaitPointerEvent(PointerEventPass.Initial)
                                val change = ev.changes.firstOrNull { it.id == down.id } ?: run {
                                    cancelled = true
                                    break
                                }
                                val delta = change.positionChange()
                                tracker.addPosition(change.uptimeMillis, change.position)
                                change.consume()
                                if (!change.pressed) break
                                directedPx = (directedPx + delta.x * dirSign).coerceIn(0f, widthPx)
                                progress = (directedPx / widthPx).coerceIn(0f, 1f)
                                if (!detentArmed && progress >= SwipeBackMath.TAB_COMMIT_FRACTION) {
                                    detentArmed = true
                                    Haptics.threshold(true)
                                } else if (detentArmed && progress < SwipeBackMath.TAB_DISARM_FRACTION) {
                                    detentArmed = false
                                    Haptics.threshold(false)
                                }
                                scope.launch { tabOffset.snapTo(directedPx * 0.42f * dirSign) }
                            }

                            val directedVel = tracker.calculateVelocity().x * dirSign
                            val commit = SwipeBackMath.shouldCommitTab(progress, directedVel, densityState, cancelled)
                            if (commit && action != null) {
                                committing = true
                                scope.launch {
                                    try {
                                        SwipeBackState.tabSlideDirection = slideDir
                                        tabOffset.snapTo(0f)
                                        action()
                                    } finally {
                                        committing = false
                                    }
                                }
                            } else {
                                var thisTabJob: Job? = null
                                thisTabJob = scope.launch {
                                    try {
                                        val spec = if (reduceState) {
                                            snap<Float>()
                                        } else {
                                            spring<Float>(
                                                dampingRatio = Spring.DampingRatioNoBouncy,
                                                stiffness = 560f,
                                            )
                                        }
                                        tabOffset.animateTo(0f, animationSpec = spec, initialVelocity = directedVel * 0.42f * dirSign)
                                    } finally {
                                        if (tabSettleJob === thisTabJob) {
                                            tabSettleJob = null
                                        }
                                    }
                                }
                                tabSettleJob = thisTabJob
                            }
                        }
                    }
                },
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { translationX = tabOffset.value },
            ) {
                content()
            }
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
 * an ancestor [InteractiveSwipeBackContainer] can handle swipe-back seamlessly.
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
            if (!allowRight() && totalDx > slop * 0.45f && totalDx > abs(totalDy)) {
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
