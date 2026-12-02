package com.music.spotui.ui.immersive.motion

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import androidx.navigation.NavBackStackEntry
import com.music.spotui.ui.look.rememberReduceMotion
import com.music.spotui.ui.navigation.Routes

/**
 * The motion constants of the Immersive look in one place, so screens share one feel instead of
 * each picking numbers. The springs are BitChord's (medium-low stiffness for moving things,
 * high for press feedback); pages push like a navigation stack, the old page sliding a third of
 * the way as the new one covers it.
 */
object ImmersiveMotion {
    /** Placement of rows in a list (reorder, insert, filter). */
    fun <T> placementSpring() = spring<T>(stiffness = Spring.StiffnessMediumLow)

    /**
     * The floating chrome folding and unfolding (the tab bar minimizing to a pill, the top bar's
     * controls shrinking): a soft spring with a hint of overshoot. Snaps under "reduce motion".
     */
    fun <T> chromeSpring(reduce: Boolean = false): androidx.compose.animation.core.FiniteAnimationSpec<T> =
        if (reduce) androidx.compose.animation.core.snap() else spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow)

    /**
     * The one set of durations and springs of the Immersive look (iOS 26 feel): everything that
     * moves on a finger uses a spring, everything that fades uses these. Screens pick from here
     * instead of writing their own numbers.
     */
    const val FADE_MS = 120
    const val MEDIUM_MS = 240
    const val LONG_MS = 320
    const val TINT_MS = 450

    /** A sheet warming into its cover's colours the first time it is seen: quicker than the player's [TINT_MS], as a sheet is brief. */
    const val SHEET_TINT_MS = 300

    /** Press feedback (scale under the finger): crisp, snappy response with zero delay. */
    fun <T> pressSpring() = spring<T>(stiffness = 2400f)

    /**
     * Glass objects that travel (the tab selection pill, a lens): one soft pass beyond the mark,
     * then settled. Damping 0.72, stiffness 420.
     */
    fun <T> glassSpring() = spring<T>(dampingRatio = 0.72f, stiffness = 420f)

    /** Release of a glass surface after a press: a touch of overshoot. */
    fun <T> releaseSpring() = spring<T>(dampingRatio = 0.62f, stiffness = 920f)

    /** Content that resizes inside a floating container (controls opening in a pill). */
    fun <T> sizeSpring() = spring<T>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium)

    /**
     * The full player rising from the mini player and going back: critically damped with a long
     * soft landing. Snaps under "reduce motion".
     */
    fun slideSpring(reduce: Boolean = false): androidx.compose.animation.core.AnimationSpec<Float> =
        if (reduce) androidx.compose.animation.core.snap()
        else spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 340f, visibilityThreshold = 0.5f)

    /** A page pushed or popped by the nav host. */
    private const val PAGE_MS = 260

    /**
     * Enter/exit specs for `NavHost` in the Immersive look. Switching between the three tabs is
     * a short fade, as in Classic (tabs are siblings, not a stack); with "reduce motion" every
     * page change is that short fade. Pass them as `enterTransition`, `exitTransition`,
     * `popEnterTransition`, `popExitTransition`.
     */
    /**
     * Page transitions: the slides here, the fades run by the page itself ([PageFade], see
     * MyNavHost's `page`), so the Liquid Glass sampling a page fades with it frame by frame
     * instead of jumping once the transition is over.
     */
    object Pages {
        private val tabRoutes = setOf(Routes.Home.route, Routes.Search.route, Routes.Library.route)

        private fun AnimatedContentTransitionScope<NavBackStackEntry>.isTabSwitch() =
            initialState.destination.route in tabRoutes && targetState.destination.route in tabRoutes

        fun enter(reduce: Boolean): AnimatedContentTransitionScope<NavBackStackEntry>.() -> EnterTransition = {
            val tabDir = com.music.spotui.ui.navigation.SwipeBackState.tabSlideDirection
            val tabSwipe = !reduce && isTabSwitch() && tabDir != 0
            val still = reduce || (isTabSwitch() && tabDir == 0)
            PageFade.slidePop = tabSwipe || !still
            PageFade.enterMs = if (still) FADE_MS else if (tabSwipe) TAB_SWIPE_MS else PAGE_MS / 2
            when {
                tabSwipe -> slideInHorizontally(tween(TAB_SWIPE_MS, easing = FastOutSlowInEasing)) { if (tabDir > 0) it else -it }
                // Tabs cross-fade over FADE_MS; without an enter transition, Compose detaches the outgoing tab immediately (#172).
                still -> fadeIn(tween(FADE_MS))
                else -> slideInHorizontally(spring(dampingRatio = 0.94f, stiffness = 560f, visibilityThreshold = IntOffset(1, 1))) { it }
            }
        }

        fun exit(reduce: Boolean): AnimatedContentTransitionScope<NavBackStackEntry>.() -> ExitTransition = {
            val tabDir = com.music.spotui.ui.navigation.SwipeBackState.tabSlideDirection
            val tabSwipe = !reduce && isTabSwitch() && tabDir != 0
            val still = reduce || (isTabSwitch() && tabDir == 0)
            PageFade.slidePop = tabSwipe || !still
            PageFade.exitMs = if (still) FADE_MS else if (tabSwipe) TAB_SWIPE_MS else 220
            when {
                tabSwipe -> slideOutHorizontally(tween(TAB_SWIPE_MS, easing = FastOutSlowInEasing)) { if (tabDir > 0) -it / 3 else it / 3 }
                still -> ExitTransition.None
                else -> slideOutHorizontally(tween(220, easing = FastOutSlowInEasing)) { -it / 4 }
            }
        }

        private const val TAB_SWIPE_MS = 220

        fun popEnter(reduce: Boolean): AnimatedContentTransitionScope<NavBackStackEntry>.() -> EnterTransition = {
            val still = reduce || isTabSwitch()
            PageFade.slidePop = !still
            PageFade.enterMs = if (still) FADE_MS else PAGE_MS
            val easing = if (com.music.spotui.ui.navigation.SwipeBackState.interactive) LinearEasing else FastOutSlowInEasing
            // Tabs cross-fade over FADE_MS; without an enter transition, Compose detaches the outgoing tab immediately (#172).
            if (still) fadeIn(tween(FADE_MS)) else slideInHorizontally(tween(PAGE_MS, easing = easing)) { -it / 3 }
        }

        fun popExit(reduce: Boolean): AnimatedContentTransitionScope<NavBackStackEntry>.() -> ExitTransition = {
            val still = reduce || isTabSwitch()
            PageFade.slidePop = !still
            PageFade.exitMs = if (still) FADE_MS else PAGE_MS / 2
            val easing = if (com.music.spotui.ui.navigation.SwipeBackState.interactive) LinearEasing else FastOutSlowInEasing
            if (still) ExitTransition.None else slideOutHorizontally(tween(PAGE_MS, easing = easing)) { it }
        }
    }

    /**
     * How long the page coming in fades in, and the one leaving fades out, in the transition
     * starting: set by [Pages] when the navigation picks its transition, read by the pages.
     */
    object PageFade {
        @Volatile var enterMs: Int = PAGE_MS / 2
        @Volatile var exitMs: Int = PAGE_MS
        @Volatile var slidePop: Boolean = false
    }
}

/**
 * Items of a lazy list glide to their new place (no cross-fade, the list stays readable), and
 * stay put under "reduce motion". Use on every row of an Immersive list.
 */
@Composable
fun LazyItemScope.immersiveItemPlacement(): Modifier {
    if (rememberReduceMotion()) return Modifier
    return Modifier.animateItem(
        fadeInSpec = null,
        fadeOutSpec = null,
        placementSpec = ImmersiveMotion.placementSpring(),
    )
}
