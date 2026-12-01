package com.music.spotui.ui.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerSnapDistance
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import app.myspoti.engine.R
import com.music.spotui.di.Haptics
import com.music.spotui.ui.immersive.Immersive
import com.music.spotui.ui.immersive.screens.ImmersiveHomeScreen
import com.music.spotui.ui.immersive.screens.ImmersiveLibraryScreen
import com.music.spotui.ui.immersive.screens.ProfileDisc
import com.music.spotui.ui.immersive.screens.WhatsNewBell
import com.music.spotui.ui.immersive.shell.ImmersiveBarAction
import com.music.spotui.ui.immersive.shell.ImmersiveHeaderContentHeight
import com.music.spotui.ui.immersive.shell.ImmersiveTopGlass
import com.music.spotui.ui.immersive.shell.LocalImmersiveBackdrop
import com.music.spotui.ui.immersive.shell.LocalImmersiveChrome
import com.music.spotui.ui.immersive.shell.LocalImmersiveFrostPage
import com.music.spotui.ui.immersive.shell.LocalImmersiveHaze
import com.music.spotui.ui.immersive.shell.floatingStickyDrag
import com.music.spotui.ui.immersive.shell.rememberBarControlSize
import com.music.spotui.ui.look.rememberReduceMotion
import com.music.spotui.ui.screens.HomeScreen
import com.music.spotui.ui.screens.LibraryScreen
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.abs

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
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    fun select(page: Int, animate: Boolean) {
        val clamped = page.coerceIn(PAGE_HOME, PAGE_LIBRARY)
        isDragging = false
        activeTab = clamped
        targetTab = clamped
        if (!animate) {
            liveFraction = clamped.toFloat()
            isTracking = false
        }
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

/** Shared chrome header metadata published by Home & Library pages into the pinned header overlay. */
@Stable
internal class HomeLibraryHeaderState {
    var homeTitle by mutableStateOf("")
    var homeCollapse: () -> Float by mutableStateOf({ 0f })
    var onHomeProfileLongPress: () -> Unit = {}

    var libraryTitle by mutableStateOf("")
    var libraryCollapse: () -> Float by mutableStateOf({ 0f })
    var librarySearchActive by mutableStateOf(false)
    var onLibraryCreate: () -> Unit = {}
    var onLibraryToggleSearch: () -> Unit = {}
    var onLibraryProfileLongPress: () -> Unit = {}
}

internal val LocalHomeLibraryHeader = staticCompositionLocalOf<HomeLibraryHeaderState?> { null }

private data class PagerSnapshot(
    val fraction: Float,
    val page: Int,
    val tracking: Boolean,
    val scrolling: Boolean,
)

/**
 * Live side-by-side pager hosting Home (page 0) and Library (page 1) so swiping horizontally
 * slides both screens interactively under the finger and drives the bottom Liquid Glass pill 1:1.
 * In Immersive mode, keeps the top bar pinned above the pager so the profile icon never slides.
 */
@Composable
fun HomeLibraryPager(
    navHostController: NavHostController,
    isImmersive: Boolean,
    modifier: Modifier = Modifier,
) {
    if (!isImmersive) {
        HomeLibraryPagerHost(
            modifier = modifier,
            homeContent = { HomeScreen(navHostController) },
            libraryContent = { LibraryScreen(navHostController) },
        )
        return
    }
    val headerState = remember { HomeLibraryHeaderState() }
    Box(modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalHomeLibraryHeader provides headerState) {
            HomeLibraryPagerHost(
                modifier = Modifier.fillMaxSize(),
                homeContent = { ImmersiveHomeScreen(navHostController) },
                libraryContent = { ImmersiveLibraryScreen(navHostController) },
            )
        }
        PinnedHomeLibraryTopBar(
            state = headerState,
            navController = navHostController,
            modifier = Modifier.align(Alignment.TopCenter),
        )
    }
}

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
                    animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 640f),
                )
            }
        }
    }

    LaunchedEffect(Unit) {
        if (pagerState.currentPage != HomeLibraryPagerState.activeTab) {
            pagerState.scrollToPage(HomeLibraryPagerState.activeTab)
        }
        HomeLibraryPagerState.requests.collectLatest { (page, animate) ->
            if (pagerState.currentPage != page || abs(pagerState.currentPageOffsetFraction) > 0.001f) {
                if (animate && !reduceMotion) {
                    HomeLibraryPagerState.isTracking = true
                    pagerState.animateScrollToPage(
                        page,
                        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 640f),
                    )
                } else {
                    pagerState.scrollToPage(page)
                }
            }
            HomeLibraryPagerState.liveFraction = page.toFloat()
            HomeLibraryPagerState.isTracking = false
        }
    }

    LaunchedEffect(pagerState) {
        pagerState.interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is DragInteraction.Start -> {
                    HomeLibraryPagerState.isDragging = true
                    chrome?.expand()
                }
                is DragInteraction.Stop, is DragInteraction.Cancel -> {
                    HomeLibraryPagerState.isDragging = false
                }
            }
        }
    }

    LaunchedEffect(pagerState, backdrop) {
        snapshotFlow {
            val page = pagerState.currentPage
            val offset = pagerState.currentPageOffsetFraction
            val fraction = (page + offset).coerceIn(0f, 1f)
            val scrolling = pagerState.isScrollInProgress
            val settled = pagerState.settledPage
            val finger = HomeLibraryPagerState.isDragging
            val tracking = scrolling || finger || abs(fraction - settled) > 0.005f
            PagerSnapshot(
                fraction = fraction,
                page = page,
                tracking = tracking,
                scrolling = scrolling,
            )
        }.collect { snap ->
            HomeLibraryPagerState.liveFraction = snap.fraction
            if (snap.tracking) {
                HomeLibraryPagerState.isTracking = true
            } else {
                HomeLibraryPagerState.targetTab = snap.page
                HomeLibraryPagerState.activeTab = snap.page
                HomeLibraryPagerState.isTracking = false
            }
            if (snap.scrolling) {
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
            snapAnimationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 650f),
        ),
        modifier = modifier.fillMaxSize(),
    ) { page ->
        when (page) {
            HomeLibraryPagerState.PAGE_HOME -> homeContent()
            else -> libraryContent()
        }
    }
}

/** Pinned floating top bar shared by Home & Library so horizontal page swipes keep controls steady. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PinnedHomeLibraryTopBar(
    state: HomeLibraryHeaderState,
    navController: NavHostController,
    modifier: Modifier = Modifier,
    onFriendsClick: () -> Unit = { navController.navigate(Routes.Friends.route) },
    onWhatsNewClick: () -> Unit = { navController.navigate(Routes.WhatsNew.route) },
    onProfileClick: () -> Unit = {
        Haptics.light()
        navController.navigate(Routes.Settings.route)
    },
) {
    val controlSize = rememberBarControlSize()
    val hazeState = LocalImmersiveHaze.current
    val showHomeActions by remember { derivedStateOf { HomeLibraryPagerState.liveFraction < 0.99f } }
    val showLibraryActions by remember { derivedStateOf { HomeLibraryPagerState.liveFraction > 0.01f } }
    val homeInteractive by remember { derivedStateOf { HomeLibraryPagerState.liveFraction < 0.5f } }

    Box(
        modifier
            .fillMaxWidth()
            .testTag("pinnedTopBar")
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent()
                }
            },
    ) {
        ImmersiveTopGlass(
            visible = {
                val f = HomeLibraryPagerState.liveFraction
                val hc = state.homeCollapse()
                val lc = state.libraryCollapse()
                hc + (lc - hc) * f
            },
            modifier = Modifier.matchParentSize(),
            hazeState = hazeState,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .height(ImmersiveHeaderContentHeight)
                .padding(start = Immersive.Gutter, end = Immersive.Gutter - 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (showHomeActions) {
                    Text(
                        text = state.homeTitle,
                        style = Immersive.Title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        autoSize = TextAutoSize.StepBased(
                            minFontSize = (Immersive.Title.fontSize.value * 0.7f).sp,
                            maxFontSize = Immersive.Title.fontSize,
                            stepSize = 0.5.sp,
                        ),
                        modifier = Modifier.graphicsLayer {
                            alpha = (1f - HomeLibraryPagerState.liveFraction * 2f).coerceIn(0f, 1f)
                        },
                    )
                }
                if (showLibraryActions) {
                    Text(
                        text = state.libraryTitle,
                        style = Immersive.Headline.copy(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.graphicsLayer {
                            val libAlpha = ((HomeLibraryPagerState.liveFraction - 0.5f) * 2f).coerceIn(0f, 1f)
                            alpha = libAlpha * state.libraryCollapse()
                        },
                    )
                }
            }
            CompositionLocalProvider(
                com.music.spotui.ui.immersive.shell.LocalBarControlSize provides controlSize,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(contentAlignment = Alignment.CenterEnd) {
                        if (showHomeActions) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.graphicsLayer {
                                    alpha = (1f - HomeLibraryPagerState.liveFraction * 2f).coerceIn(0f, 1f)
                                },
                            ) {
                                ImmersiveBarAction(
                                    icon = ImageVector.vectorResource(R.drawable.ic_friends_big),
                                    contentDescription = stringResource(R.string.friends_title),
                                    onClick = { if (homeInteractive) onFriendsClick() },
                                    modifier = Modifier.floatingStickyDrag(maxOffset = 1.5.dp, maxStretch = 0.065f),
                                )
                                WhatsNewBell(
                                    size = controlSize,
                                    modifier = Modifier.floatingStickyDrag(maxOffset = 1.5.dp, maxStretch = 0.065f),
                                ) {
                                    if (homeInteractive) onWhatsNewClick()
                                }
                            }
                        }
                        if (showLibraryActions) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.graphicsLayer {
                                    alpha = ((HomeLibraryPagerState.liveFraction - 0.5f) * 2f).coerceIn(0f, 1f)
                                },
                            ) {
                                ImmersiveBarAction(
                                    icon = Icons.Rounded.Add,
                                    contentDescription = stringResource(R.string.create_playlist_content_description),
                                    onClick = { if (!homeInteractive) state.onLibraryCreate() },
                                    modifier = Modifier.floatingStickyDrag(maxOffset = 1.5.dp, maxStretch = 0.065f),
                                )
                                ImmersiveBarAction(
                                    icon = Icons.Rounded.Search,
                                    contentDescription = stringResource(R.string.library_search_text_hint),
                                    onClick = { if (!homeInteractive) state.onLibraryToggleSearch() },
                                    modifier = Modifier.floatingStickyDrag(maxOffset = 1.5.dp, maxStretch = 0.065f),
                                    tint = if (state.librarySearchActive) Immersive.Accent else Immersive.Text,
                                )
                            }
                        }
                    }
                    Box(
                        Modifier
                            .testTag("pinnedProfileButton")
                            .floatingStickyDrag(maxOffset = 1.5.dp, maxStretch = 0.065f)
                            .height(ImmersiveHeaderContentHeight)
                            .width(controlSize + 12.dp)
                            .combinedClickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = onProfileClick,
                                onLongClick = {
                                    if (HomeLibraryPagerState.activeTab == HomeLibraryPagerState.PAGE_LIBRARY) {
                                        state.onLibraryProfileLongPress()
                                    } else {
                                        state.onHomeProfileLongPress()
                                    }
                                },
                            ),
                        contentAlignment = Alignment.CenterEnd,
                    ) {
                        Box(
                            Modifier
                                .size(controlSize)
                                .graphicsLayer {
                                    scaleX = controlSize / 44.dp
                                    scaleY = scaleX
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            ProfileDisc(onClick = null)
                        }
                    }
                }
            }
        }
    }
}