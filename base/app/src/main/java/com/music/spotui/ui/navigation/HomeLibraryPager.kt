package com.music.spotui.ui.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerSnapDistance
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.navigation.NavHostController
import com.music.spotui.ui.immersive.screens.ImmersiveHomeScreen
import com.music.spotui.ui.immersive.screens.ImmersiveLibraryScreen
import com.music.spotui.ui.immersive.shell.LocalImmersiveBackdrop
import com.music.spotui.ui.immersive.shell.LocalImmersiveChrome
import com.music.spotui.ui.immersive.shell.LocalImmersiveFrostPage
import com.music.spotui.ui.look.rememberReduceMotion
import com.music.spotui.ui.screens.HomeScreen
import com.music.spotui.ui.screens.LibraryScreen
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch

/** Shared state keeping [HomeLibraryPager], the tab bar glass pill, and navigation in sync. */
internal object HomeLibraryPagerState {
    const val PAGE_HOME = 0
    const val PAGE_LIBRARY = 1

    var activeTab by mutableIntStateOf(PAGE_HOME)
    var liveFraction by mutableFloatStateOf(0f)
    var isDragging by mutableStateOf(false)
    var isTracking by mutableStateOf(false)
    var targetTab by mutableIntStateOf(PAGE_HOME)

    internal val requests = MutableSharedFlow<Pair<Int, Boolean>>(
        extraBufferCapacity = 4,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    fun select(page: Int, animate: Boolean) {
        val clamped = page.coerceIn(PAGE_HOME, PAGE_LIBRARY)
        isDragging = false
        isTracking = false
        activeTab = clamped
        targetTab = clamped
        if (!animate) liveFraction = clamped.toFloat()
        requests.tryEmit(clamped to animate)
    }

    fun clearInteraction() {
        isDragging = false
        isTracking = false
    }

    fun reset() {
        activeTab = PAGE_HOME
        liveFraction = 0f
        isDragging = false
        isTracking = false
        targetTab = PAGE_HOME
    }
}

/**
 * Live side-by-side pager hosting Home (page 0) and Library (page 1) so swiping horizontally
 * slides both screens interactively under the finger and drives the bottom Liquid Glass pill 1:1.
 */
@Composable
fun HomeLibraryPager(
    navHostController: NavHostController,
    isImmersive: Boolean,
    modifier: Modifier = Modifier,
) = HomeLibraryPagerHost(
    modifier = modifier,
    homeContent = {
        if (isImmersive) ImmersiveHomeScreen(navHostController) else HomeScreen(navHostController)
    },
    libraryContent = {
        if (isImmersive) ImmersiveLibraryScreen(navHostController) else LibraryScreen(navHostController)
    },
)

/** Side-by-side pager host syncing [HomeLibraryPagerState] and live glass backdrop updates. */
@Composable
internal fun HomeLibraryPagerHost(
    modifier: Modifier = Modifier,
    homeContent: @Composable () -> Unit,
    libraryContent: @Composable () -> Unit,
) {
    val pagerState = rememberPagerState(
        initialPage = HomeLibraryPagerState.activeTab,
        pageCount = { 2 },
    )
    val scope = rememberCoroutineScope()
    val reduceMotion = rememberReduceMotion()
    val chrome = LocalImmersiveChrome.current
    val backdrop = LocalImmersiveBackdrop.current ?: LocalImmersiveFrostPage.current

    DisposableEffect(Unit) {
        onDispose { HomeLibraryPagerState.clearInteraction() }
    }

    BackHandler(enabled = pagerState.currentPage == HomeLibraryPagerState.PAGE_LIBRARY) {
        HomeLibraryPagerState.activeTab = HomeLibraryPagerState.PAGE_HOME
        HomeLibraryPagerState.targetTab = HomeLibraryPagerState.PAGE_HOME
        scope.launch {
            if (reduceMotion) {
                pagerState.scrollToPage(HomeLibraryPagerState.PAGE_HOME)
            } else {
                pagerState.animateScrollToPage(
                    HomeLibraryPagerState.PAGE_HOME,
                    animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 420f),
                )
            }
        }
    }

    LaunchedEffect(Unit) {
        if (pagerState.currentPage != HomeLibraryPagerState.activeTab) {
            pagerState.scrollToPage(HomeLibraryPagerState.activeTab)
        }
        HomeLibraryPagerState.requests.collect { (page, animate) ->
            if (pagerState.currentPage != page) {
                if (animate && !reduceMotion) {
                    pagerState.animateScrollToPage(
                        page,
                        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 420f),
                    )
                } else {
                    pagerState.scrollToPage(page)
                }
            }
            HomeLibraryPagerState.liveFraction = page.toFloat()
        }
    }

    LaunchedEffect(pagerState) {
        pagerState.interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is DragInteraction.Start -> {
                    HomeLibraryPagerState.isDragging = true
                    HomeLibraryPagerState.isTracking = true
                    chrome?.expand()
                }
                is DragInteraction.Stop, is DragInteraction.Cancel -> {
                    HomeLibraryPagerState.isDragging = false
                    if (!pagerState.isScrollInProgress) {
                        val dest = pagerState.currentPage.coerceIn(
                            HomeLibraryPagerState.PAGE_HOME,
                            HomeLibraryPagerState.PAGE_LIBRARY,
                        )
                        HomeLibraryPagerState.targetTab = dest
                        HomeLibraryPagerState.activeTab = dest
                        HomeLibraryPagerState.isTracking = false
                    }
                }
            }
        }
    }

    LaunchedEffect(pagerState, backdrop) {
        snapshotFlow {
            Triple(pagerState.currentPage, pagerState.currentPageOffsetFraction, pagerState.isScrollInProgress)
        }.collect { (page, offset, scrolling) ->
            val fraction = (page + offset).coerceIn(0f, 1f)
            HomeLibraryPagerState.liveFraction = fraction
            if (!scrolling && !HomeLibraryPagerState.isDragging) {
                HomeLibraryPagerState.targetTab = page
                HomeLibraryPagerState.activeTab = page
                if (HomeLibraryPagerState.isTracking) {
                    HomeLibraryPagerState.isTracking = false
                }
            }
            if (scrolling) {
                backdrop?.requestRefresh(scope)
            }
        }
    }

    HorizontalPager(
        state = pagerState,
        beyondViewportPageCount = 1,
        flingBehavior = PagerDefaults.flingBehavior(
            state = pagerState,
            pagerSnapDistance = PagerSnapDistance.atMost(1),
            snapPositionalThreshold = 0.25f,
            snapAnimationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 500f),
        ),
        modifier = modifier.fillMaxSize(),
    ) { page ->
        when (page) {
            HomeLibraryPagerState.PAGE_HOME -> homeContent()
            else -> libraryContent()
        }
    }
}
