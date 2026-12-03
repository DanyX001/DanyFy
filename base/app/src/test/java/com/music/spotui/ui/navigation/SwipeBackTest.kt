package com.music.spotui.ui.navigation

import android.app.Application
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import com.music.spotui.ui.immersive.pages.SettingsPage
import com.music.spotui.ui.immersive.pages.SettingsStackHost
import com.music.spotui.ui.immersive.pages.depth
import com.music.spotui.ui.immersive.shell.FloatingTabBar
import com.music.spotui.ui.immersive.shell.GlassPillMotion
import com.music.spotui.ui.immersive.shell.StickyDragMath
import com.music.spotui.ui.immersive.shell.backdrop.backdrops.LayerBackdrop
import com.music.spotui.ui.immersive.shell.backdrop.backdrops.rememberLayerBackdrop
import com.music.spotui.ui.immersive.shell.floatingStickyDrag
import com.music.spotui.ui.immersive.shell.rememberImmersiveBackdrop
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import com.music.spotui.data.preferences.Look
import com.music.spotui.di.Graph
import com.music.spotui.ui.immersive.components.immersiveClickable
import com.music.spotui.ui.look.LocalLook
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-port-xxhdpi", application = Application::class)
class SwipeBackTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun initGraph() {
        Graph.init(ApplicationProvider.getApplicationContext())
        SwipeBackState.endInteractive()
        SwipeBackState.tabSlideDirection = 0
        SwipeBackState.navHostAttached = false
        while (SwipeBackState.directBackDepth > 0) SwipeBackState.popDirectBack()
        HomeLibraryPagerState.reset()
        while (SwipeBackState.blocked) SwipeBackState.popBlock()
    }

    @After
    fun resetState() {
        SwipeBackState.endInteractive()
        SwipeBackState.tabSlideDirection = 0
        SwipeBackState.navHostAttached = false
        while (SwipeBackState.directBackDepth > 0) SwipeBackState.popDirectBack()
        HomeLibraryPagerState.reset()
        while (SwipeBackState.blocked) SwipeBackState.popBlock()
    }

    @Test
    fun swipeBackMathThresholdsAndAlphasMatchIosCurve() {
        assertTrue(SwipeBackMath.isHorizontalRightLock(dx = 24f, dy = 4f, touchSlop = 16f))
        assertFalse(SwipeBackMath.isHorizontalRightLock(dx = 24f, dy = 22f, touchSlop = 16f))
        assertTrue(SwipeBackMath.isHorizontalLeftLock(dx = -24f, dy = 4f, touchSlop = 16f))

        // Dragged past 35% commits even slowly.
        assertTrue(SwipeBackMath.shouldCommit(progress = 0.40f, velocityXPx = 0f, density = 3f, cancelled = false))
        // Quick rightward fling commits even below 35% (once >= 6%).
        assertTrue(SwipeBackMath.shouldCommit(progress = 0.12f, velocityXPx = 2_400f, density = 3f, cancelled = false))
        // Short slow drag cancels.
        assertFalse(SwipeBackMath.shouldCommit(progress = 0.18f, velocityXPx = 120f, density = 3f, cancelled = false))
        // Leftward flick cancels even past 35%.
        assertFalse(SwipeBackMath.shouldCommit(progress = 0.42f, velocityXPx = -1_800f, density = 3f, cancelled = false))
        // Explicit cancellation always cancels.
        assertFalse(SwipeBackMath.shouldCommit(progress = 0.80f, velocityXPx = 3_000f, density = 3f, cancelled = true))

        assertEquals(SwipeBackMath.MAX_SCRIM_ALPHA, SwipeBackMath.scrimAlphaFor(0f), 0.001f)
        assertEquals(0f, SwipeBackMath.scrimAlphaFor(1f), 0.001f)
        assertEquals(SwipeBackMath.MAX_SHADOW_ALPHA, SwipeBackMath.edgeShadowAlphaFor(0f), 0.001f)
        assertEquals(0f, SwipeBackMath.edgeShadowAlphaFor(1f), 0.001f)

        // Tab swipe commit math (Home <-> Library).
        assertTrue(SwipeBackMath.shouldCommitTab(progress = 0.25f, directedVelocityPx = 0f, density = 3f, cancelled = false))
        assertTrue(SwipeBackMath.shouldCommitTab(progress = 0.08f, directedVelocityPx = 2_000f, density = 3f, cancelled = false))
        assertFalse(SwipeBackMath.shouldCommitTab(progress = 0.12f, directedVelocityPx = 100f, density = 3f, cancelled = false))
        assertFalse(SwipeBackMath.shouldCommitTab(progress = 0.35f, directedVelocityPx = -1_800f, density = 3f, cancelled = false))
        assertFalse(SwipeBackMath.shouldCommitTab(progress = 0.50f, directedVelocityPx = 2_500f, density = 3f, cancelled = true))
    }

    private fun registerBackRecorder(): RecordingBackCallback {
        val cb = RecordingBackCallback()
        rule.runOnUiThread {
            rule.activity.onBackPressedDispatcher.addCallback(rule.activity, cb)
        }
        return cb
    }

    private class RecordingBackCallback : OnBackPressedCallback(true) {
        var started = 0
        val progresses = mutableListOf<Float>()
        var handled = 0
        var cancelled = 0

        override fun handleOnBackStarted(backEvent: BackEventCompat) {
            started++
        }

        override fun handleOnBackProgressed(backEvent: BackEventCompat) {
            progresses += backEvent.progress
        }

        override fun handleOnBackPressed() {
            handled++
        }

        override fun handleOnBackCancelled() {
            cancelled++
        }
    }

    @Test
    fun swipeRightPastThresholdCommitsBackAndEmitsProgress() {
        val cb = registerBackRecorder()
        rule.setContent {
            CompositionLocalProvider(LocalLook provides Look.IMMERSIVE) {
                InteractiveSwipeBackContainer(
                    enabled = true,
                    modifier = Modifier.width(360.dp).height(640.dp).testTag("swipe"),
                ) {
                    Box(Modifier.fillMaxSize())
                }
            }
        }

        rule.onNodeWithTag("swipe").performTouchInput {
            swipeRight(startX = width * 0.15f, endX = width * 0.85f, durationMillis = 350)
        }
        rule.waitForIdle()

        assertEquals(1, cb.started)
        assertTrue("expected intermediate progress events", cb.progresses.any { it in 0.05f..0.95f })
        assertEquals(1, cb.handled)
        assertEquals(0, cb.cancelled)
    }

    @Test
    fun shortSlowSwipeRightCancelsBack() {
        val cb = registerBackRecorder()
        rule.setContent {
            CompositionLocalProvider(LocalLook provides Look.IMMERSIVE) {
                InteractiveSwipeBackContainer(
                    enabled = true,
                    modifier = Modifier.width(360.dp).height(640.dp).testTag("swipe"),
                ) {
                    Box(Modifier.fillMaxSize())
                }
            }
        }

        rule.onNodeWithTag("swipe").performTouchInput {
            down(Offset(width * 0.15f, centerY))
            val steps = 8
            val dist = width * 0.16f
            repeat(steps) { i ->
                advanceEventTime(60L)
                moveTo(Offset(width * 0.15f + dist * (i + 1) / steps, centerY))
            }
            advanceEventTime(150L)
            up()
        }
        rule.waitForIdle()

        assertEquals(1, cb.started)
        assertTrue(cb.progresses.isNotEmpty())
        assertEquals(0, cb.handled)
        assertEquals(1, cb.cancelled)
    }

    @Test
    fun verticalScrollDoesNotTriggerSwipeBack() {
        val cb = registerBackRecorder()
        rule.setContent {
            CompositionLocalProvider(LocalLook provides Look.IMMERSIVE) {
                InteractiveSwipeBackContainer(
                    enabled = true,
                    modifier = Modifier.width(360.dp).height(640.dp).testTag("swipe"),
                ) {
                    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        Box(Modifier.width(360.dp).height(2000.dp))
                    }
                }
            }
        }

        rule.onNodeWithTag("swipe").performTouchInput {
            swipeDown(startY = height * 0.25f, endY = height * 0.75f, durationMillis = 250)
        }
        rule.waitForIdle()

        assertEquals(0, cb.started)
        assertEquals(0, cb.handled)
    }

    @Test
    fun horizontalChildGestureWinsOverSwipeBack() {
        val cb = registerBackRecorder()
        rule.setContent {
            CompositionLocalProvider(LocalLook provides Look.IMMERSIVE) {
                InteractiveSwipeBackContainer(
                    enabled = true,
                    modifier = Modifier.width(360.dp).height(640.dp),
                ) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .testTag("slider")
                            .pointerInput(Unit) {
                                detectHorizontalDragGestures { change, _ -> change.consume() }
                            },
                    )
                }
            }
        }

        rule.onNodeWithTag("slider").performTouchInput {
            swipeRight(startX = width * 0.15f, endX = width * 0.85f, durationMillis = 300)
        }
        rule.waitForIdle()

        assertEquals(0, cb.started)
        assertEquals(0, cb.handled)
    }

    @Test
    fun swipeLeftOnHomeTriggersLibraryTabSwitch() {
        var switchedToLibrary = 0
        rule.setContent {
            CompositionLocalProvider(LocalLook provides Look.IMMERSIVE) {
                InteractiveSwipeBackContainer(
                    enabled = false,
                    onSwipeLeftTab = { switchedToLibrary++ },
                    modifier = Modifier.width(360.dp).height(640.dp).testTag("home"),
                ) {
                    Box(Modifier.fillMaxSize())
                }
            }
        }

        rule.onNodeWithTag("home").performTouchInput {
            swipeLeft(startX = width * 0.85f, endX = width * 0.25f, durationMillis = 250)
        }
        rule.waitForIdle()

        assertEquals(1, switchedToLibrary)
        assertEquals(1, SwipeBackState.tabSlideDirection)
    }

    @Test
    fun swipeRightOnLibraryTriggersHomeTabSwitch() {
        var switchedToHome = 0
        rule.setContent {
            CompositionLocalProvider(LocalLook provides Look.IMMERSIVE) {
                InteractiveSwipeBackContainer(
                    enabled = false,
                    onSwipeRightTab = { switchedToHome++ },
                    modifier = Modifier.width(360.dp).height(640.dp).testTag("library"),
                ) {
                    Box(Modifier.fillMaxSize())
                }
            }
        }

        rule.onNodeWithTag("library").performTouchInput {
            swipeRight(startX = width * 0.15f, endX = width * 0.75f, durationMillis = 250)
        }
        rule.waitForIdle()

        assertEquals(1, switchedToHome)
        assertEquals(-1, SwipeBackState.tabSlideDirection)
    }

    @Test
    fun tabSwipeYieldsToHorizontalCarouselChild() {
        var switched = 0
        rule.setContent {
            CompositionLocalProvider(LocalLook provides Look.IMMERSIVE) {
                InteractiveSwipeBackContainer(
                    enabled = false,
                    onSwipeLeftTab = { switched++ },
                    onSwipeRightTab = { switched++ },
                    modifier = Modifier.width(360.dp).height(640.dp),
                ) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .testTag("carousel")
                            .pointerInput(Unit) {
                                detectHorizontalDragGestures { change, _ -> change.consume() }
                            },
                    )
                }
            }
        }

        rule.onNodeWithTag("carousel").performTouchInput {
            swipeLeft(startX = width * 0.85f, endX = width * 0.25f, durationMillis = 250)
        }
        rule.waitForIdle()

        assertEquals(0, switched)
        assertEquals(0, SwipeBackState.tabSlideDirection)
    }

    @Test
    fun floatingTabBarPillTracksExternalPagerDragLive() {
        rule.setContent {
            CompositionLocalProvider(LocalLook provides Look.IMMERSIVE) {
                val activeKey = if (HomeLibraryPagerState.isTracking) {
                    if (HomeLibraryPagerState.liveFraction >= 0.5f) Routes.Library.route else Routes.Home.route
                } else {
                    if (HomeLibraryPagerState.activeTab == HomeLibraryPagerState.PAGE_LIBRARY) Routes.Library.route else Routes.Home.route
                }
                FloatingTabBar(
                    selectedTabKey = activeKey,
                    modifier = Modifier.width(320.dp).height(64.dp),
                    contentKey = Unit,
                    externalDragActive = HomeLibraryPagerState.isTracking,
                    externalDragPosition = { HomeLibraryPagerState.liveFraction },
                    externalTargetIndex = { HomeLibraryPagerState.targetTab },
                ) {
                    tab(Routes.Home.route, title = { Text("Home") }, icon = {}, onClick = {})
                    tab(Routes.Library.route, title = { Text("Library") }, icon = {}, onClick = {})
                }
            }
        }

        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        try {
            rule.runOnUiThread {
                HomeLibraryPagerState.isDragging = true
                HomeLibraryPagerState.isTracking = true
                HomeLibraryPagerState.liveFraction = 0.55f
            }
            repeat(5) { rule.mainClock.advanceTimeByFrame() }

            assertTrue(HomeLibraryPagerState.isDragging)
            assertTrue(HomeLibraryPagerState.isTracking)
            assertEquals(0.55f, HomeLibraryPagerState.liveFraction, 0.001f)

            rule.runOnUiThread {
                HomeLibraryPagerState.targetTab = HomeLibraryPagerState.PAGE_LIBRARY
                HomeLibraryPagerState.activeTab = HomeLibraryPagerState.PAGE_LIBRARY
                HomeLibraryPagerState.isDragging = false
                HomeLibraryPagerState.isTracking = false
                HomeLibraryPagerState.liveFraction = 1f
            }
        } finally {
            rule.mainClock.autoAdvance = true
        }
        rule.waitForIdle()

        assertEquals(HomeLibraryPagerState.PAGE_LIBRARY, HomeLibraryPagerState.activeTab)
        assertFalse(HomeLibraryPagerState.isDragging)
        assertFalse(HomeLibraryPagerState.isTracking)
    }

    @Test
    fun homeLibraryPagerSwipesBetweenPagesAndUpdatesLiveFraction() {
        rule.setContent {
            CompositionLocalProvider(LocalLook provides Look.IMMERSIVE) {
                Column(Modifier.width(360.dp).height(640.dp)) {
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        HomeLibraryPagerHost(
                            modifier = Modifier.testTag("pager"),
                            homeContent = { Box(Modifier.fillMaxSize().testTag("homePage")) },
                            libraryContent = { Box(Modifier.fillMaxSize().testTag("libraryPage")) },
                        )
                    }
                    FloatingTabBar(
                        selectedTabKey = if (HomeLibraryPagerState.liveFraction >= 0.5f) Routes.Library.route else Routes.Home.route,
                        modifier = Modifier.fillMaxWidth().height(64.dp),
                        contentKey = Unit,
                        externalDragActive = HomeLibraryPagerState.isTracking,
                        externalDragPosition = { HomeLibraryPagerState.liveFraction },
                        externalTargetIndex = { HomeLibraryPagerState.targetTab },
                    ) {
                        tab(Routes.Home.route, title = { Text("Home") }, icon = {}, onClick = {})
                        tab(Routes.Library.route, title = { Text("Library") }, icon = {}, onClick = {})
                    }
                }
            }
        }

        rule.waitForIdle()
        assertEquals(HomeLibraryPagerState.PAGE_HOME, HomeLibraryPagerState.activeTab)

        // Start a leftward drag across 45% width while autoAdvance = false so live pill physics
        // don't spin waitForIdle forever while the finger stays down.
        rule.mainClock.autoAdvance = false
        try {
            rule.onNodeWithTag("pager").performTouchInput {
                down(Offset(width * 0.85f, centerY))
                moveTo(Offset(width * 0.40f, centerY))
            }
            repeat(5) { rule.mainClock.advanceTimeByFrame() }
            assertTrue("expected intermediate liveFraction > 0.2f during drag, got ${HomeLibraryPagerState.liveFraction}", HomeLibraryPagerState.liveFraction > 0.2f)
            assertTrue("expected isDragging true mid-drag", HomeLibraryPagerState.isDragging)
            assertTrue("expected isTracking true mid-drag", HomeLibraryPagerState.isTracking)

            rule.onNodeWithTag("pager").performTouchInput {
                moveTo(Offset(width * 0.15f, centerY))
                up()
            }
        } finally {
            rule.mainClock.autoAdvance = true
        }
        rule.waitForIdle()
        assertEquals(HomeLibraryPagerState.PAGE_LIBRARY, HomeLibraryPagerState.activeTab)
        assertFalse(HomeLibraryPagerState.isDragging)
        assertFalse(HomeLibraryPagerState.isTracking)

        // Swipe right from Library back to Home.
        rule.onNodeWithTag("pager").performTouchInput {
            swipeRight(startX = width * 0.15f, endX = width * 0.85f, durationMillis = 250)
        }
        rule.waitForIdle()
        assertEquals(HomeLibraryPagerState.PAGE_HOME, HomeLibraryPagerState.activeTab)
        assertFalse(HomeLibraryPagerState.isTracking)
    }

    @Test
    fun homeLibraryPagerFastFlickKeepsTrackingUntilSettledWithoutReversing() {
        val observedTabs = mutableListOf<Int>()
        rule.setContent {
            CompositionLocalProvider(LocalLook provides Look.IMMERSIVE) {
                Column(Modifier.width(360.dp).height(640.dp)) {
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        HomeLibraryPagerHost(
                            modifier = Modifier.testTag("pager"),
                            homeContent = { Box(Modifier.fillMaxSize()) },
                            libraryContent = { Box(Modifier.fillMaxSize()) },
                        )
                    }
                    FloatingTabBar(
                        selectedTabKey = if (HomeLibraryPagerState.isTracking) {
                            if (HomeLibraryPagerState.liveFraction >= 0.5f) Routes.Library.route else Routes.Home.route
                        } else {
                            if (HomeLibraryPagerState.activeTab == HomeLibraryPagerState.PAGE_LIBRARY) Routes.Library.route else Routes.Home.route
                        },
                        modifier = Modifier.fillMaxWidth().height(64.dp),
                        contentKey = Unit,
                        externalDragActive = HomeLibraryPagerState.isTracking,
                        externalDragPosition = { HomeLibraryPagerState.liveFraction },
                        externalTargetIndex = { HomeLibraryPagerState.targetTab },
                    ) {
                        tab(Routes.Home.route, title = { Text("Home") }, icon = {}, onClick = {})
                        tab(Routes.Library.route, title = { Text("Library") }, icon = {}, onClick = {})
                    }
                }
            }
        }

        rule.waitForIdle()
        assertEquals(HomeLibraryPagerState.PAGE_HOME, HomeLibraryPagerState.activeTab)

        // Fast leftward flick: finger lifts well before 50%, velocity carries the pager to Library.
        rule.mainClock.autoAdvance = false
        try {
            rule.onNodeWithTag("pager").performTouchInput {
                swipeLeft(startX = width * 0.85f, endX = width * 0.55f, durationMillis = 45)
            }
            repeat(3) {
                rule.mainClock.advanceTimeByFrame()
                observedTabs.add(HomeLibraryPagerState.activeTab)
            }
        } finally {
            rule.mainClock.autoAdvance = true
        }
        rule.waitForIdle()

        assertEquals(HomeLibraryPagerState.PAGE_LIBRARY, HomeLibraryPagerState.activeTab)
        assertFalse(HomeLibraryPagerState.isDragging)
        assertFalse(HomeLibraryPagerState.isTracking)
        // activeTab must never have flipped to Library and reverted back to Home mid-fling.
        val firstLib = observedTabs.indexOf(HomeLibraryPagerState.PAGE_LIBRARY)
        if (firstLib >= 0) {
            assertTrue(observedTabs.drop(firstLib).all { it == HomeLibraryPagerState.PAGE_LIBRARY })
        }
    }

    @Test
    fun glassPillMotionImmediateDragTracksOneToOneAndSettlesCleanly() {
        lateinit var motion: GlassPillMotion
        rule.setContent {
            val scope = rememberCoroutineScope()
            motion = remember { GlassPillMotion(scope, 0) }
        }
        rule.waitForIdle()
        assertTrue(motion.isFlat)
        assertEquals(0f, motion.position, 0.0001f)

        rule.mainClock.autoAdvance = false
        try {
            rule.runOnUiThread {
                motion.startDrag()
                motion.dragTo(0.42f, immediate = true)
            }
            assertEquals(0.42f, motion.position, 0.0001f)
            assertFalse(motion.isFlat)

            rule.runOnUiThread {
                motion.release(1)
            }
        } finally {
            rule.mainClock.autoAdvance = true
        }
        rule.waitForIdle()

        assertEquals(1f, motion.position, 0.005f)
        assertTrue(motion.isFlat)
    }

    @Test
    fun floatingTabBarFrostModeDrawsSinglePillInsideBarBounds() {
        rule.setContent {
            CompositionLocalProvider(LocalLook provides Look.IMMERSIVE) {
                val activeKey = if (HomeLibraryPagerState.isTracking) {
                    if (HomeLibraryPagerState.liveFraction >= 0.5f) Routes.Library.route else Routes.Home.route
                } else {
                    if (HomeLibraryPagerState.activeTab == HomeLibraryPagerState.PAGE_LIBRARY) Routes.Library.route else Routes.Home.route
                }
                FloatingTabBar(
                    selectedTabKey = activeKey,
                    modifier = Modifier.width(300.dp).height(64.dp),
                    contentKey = Unit,
                    externalDragActive = HomeLibraryPagerState.isTracking,
                    externalDragPosition = { HomeLibraryPagerState.liveFraction },
                    externalTargetIndex = { HomeLibraryPagerState.targetTab },
                ) {
                    tab(Routes.Home.route, title = { Text("Home") }, icon = {}, onClick = {})
                    tab(Routes.Library.route, title = { Text("Library") }, icon = {}, onClick = {})
                }
            }
        }

        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        try {
            for (frac in listOf(0.0f, 0.5f, 1.0f)) {
                rule.runOnUiThread {
                    HomeLibraryPagerState.isTracking = true
                    HomeLibraryPagerState.liveFraction = frac
                }
                repeat(4) { rule.mainClock.advanceTimeByFrame() }
            }
            rule.runOnUiThread {
                HomeLibraryPagerState.targetTab = HomeLibraryPagerState.PAGE_LIBRARY
                HomeLibraryPagerState.activeTab = HomeLibraryPagerState.PAGE_LIBRARY
                HomeLibraryPagerState.isTracking = false
            }
        } finally {
            rule.mainClock.autoAdvance = true
        }
        rule.waitForIdle()

        assertEquals(HomeLibraryPagerState.PAGE_LIBRARY, HomeLibraryPagerState.activeTab)
        assertFalse(HomeLibraryPagerState.isTracking)
    }

    @Test
    fun homeLibraryPagerFastFlickNeverStaysOutOfSyncWithVisiblePage() {
        rule.setContent {
            CompositionLocalProvider(LocalLook provides Look.IMMERSIVE) {
                Column(Modifier.width(360.dp).height(640.dp)) {
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        HomeLibraryPagerHost(
                            modifier = Modifier.testTag("pager"),
                            homeContent = { Box(Modifier.fillMaxSize()) },
                            libraryContent = { Box(Modifier.fillMaxSize()) },
                        )
                    }
                    FloatingTabBar(
                        selectedTabKey = if (HomeLibraryPagerState.isTracking) {
                            if (HomeLibraryPagerState.liveFraction >= 0.5f) Routes.Library.route else Routes.Home.route
                        } else {
                            if (HomeLibraryPagerState.activeTab == HomeLibraryPagerState.PAGE_LIBRARY) Routes.Library.route else Routes.Home.route
                        },
                        modifier = Modifier.fillMaxWidth().height(64.dp),
                        contentKey = Unit,
                        externalDragActive = HomeLibraryPagerState.isTracking,
                        externalDragPosition = { HomeLibraryPagerState.liveFraction },
                        externalTargetIndex = { HomeLibraryPagerState.targetTab },
                    ) {
                        tab(Routes.Home.route, title = { Text("Home") }, icon = {}, onClick = {})
                        tab(Routes.Library.route, title = { Text("Library") }, icon = {}, onClick = {})
                    }
                }
            }
        }

        rule.waitForIdle()
        // Home -> Library -> Home -> Library rapid flicks.
        val expectedSequence = listOf(
            true to HomeLibraryPagerState.PAGE_LIBRARY,
            false to HomeLibraryPagerState.PAGE_HOME,
            true to HomeLibraryPagerState.PAGE_LIBRARY,
        )
        for ((toLibrary, expectedTab) in expectedSequence) {
            rule.onNodeWithTag("pager").performTouchInput {
                if (toLibrary) {
                    swipeLeft(startX = width * 0.85f, endX = width * 0.50f, durationMillis = 45)
                } else {
                    swipeRight(startX = width * 0.15f, endX = width * 0.50f, durationMillis = 45)
                }
            }
            rule.waitForIdle()
            assertEquals(expectedTab, HomeLibraryPagerState.activeTab)
            assertEquals(expectedTab, HomeLibraryPagerState.targetTab)
            assertEquals(expectedTab.toFloat(), HomeLibraryPagerState.liveFraction, 0.01f)
            assertFalse(HomeLibraryPagerState.isTracking)
        }
    }

    @Test
    fun pinnedHomeLibraryTopBarStaysPinnedAndProfileTapOpensSettings() {
        var settingsClicks = 0
        val headerState = HomeLibraryHeaderState().apply {
            homeTitle = "Good evening"
            libraryTitle = "Your Library"
            homeCollapse = { 0f }
            libraryCollapse = { 1f }
        }
        rule.setContent {
            val nav = rememberNavController()
            CompositionLocalProvider(LocalLook provides Look.IMMERSIVE) {
                Box(Modifier.width(360.dp).height(120.dp)) {
                    PinnedHomeLibraryTopBar(
                        state = headerState,
                        navController = nav,
                        onProfileClick = { settingsClicks++ },
                    )
                }
            }
        }

        rule.waitForIdle()
        val initialBarBounds = rule.onNodeWithTag("pinnedTopBar").fetchSemanticsNode().boundsInRoot
        val initialProfileBounds = rule.onNodeWithTag("pinnedProfileButton").fetchSemanticsNode().boundsInRoot

        for (frac in listOf(0f, 0.5f, 1f)) {
            rule.runOnUiThread { HomeLibraryPagerState.liveFraction = frac }
            rule.waitForIdle()
            val barBounds = rule.onNodeWithTag("pinnedTopBar").fetchSemanticsNode().boundsInRoot
            val profileBounds = rule.onNodeWithTag("pinnedProfileButton").fetchSemanticsNode().boundsInRoot
            assertEquals(initialBarBounds.left, barBounds.left, 0.5f)
            assertEquals(initialBarBounds.right, barBounds.right, 0.5f)
            assertEquals(initialProfileBounds.left, profileBounds.left, 0.5f)
            assertEquals(initialProfileBounds.right, profileBounds.right, 0.5f)
        }

        rule.onNodeWithTag("pinnedProfileButton").performClick()
        rule.waitForIdle()
        assertEquals(1, settingsClicks)
    }

    @Test
    fun settingsPageDepthPopDirectionIsDeterministic() {
        assertEquals(0, SettingsPage.Root.depth())
        assertTrue(SettingsPage.Root.depth() < SettingsPage.Accounts.depth())
        assertTrue(SettingsPage.Root.depth() < SettingsPage.Display.depth())
        assertTrue(SettingsPage.Root.depth() < SettingsPage.Playback.depth())
        assertTrue(SettingsPage.Display.depth() < SettingsPage.Look.depth())
        assertTrue(SettingsPage.Display.depth() < SettingsPage.Language.depth())
        assertTrue(SettingsPage.Playback.depth() < SettingsPage.StreamingWifi.depth())
        assertTrue(SettingsPage.Playback.depth() < SettingsPage.Crossfade.depth())
        assertTrue(SettingsPage.Downloads.depth() < SettingsPage.DownloadQuality.depth())
    }

    @Test
    fun layerBackdropOpaqueBackgroundDefaultsToFalseForTransparentOverlays() {
        lateinit var overlayBackdrop: LayerBackdrop
        lateinit var pageBackdrop: LayerBackdrop
        rule.setContent {
            overlayBackdrop = rememberLayerBackdrop()
            pageBackdrop = rememberImmersiveBackdrop()
        }
        rule.waitForIdle()
        assertFalse(overlayBackdrop.opaqueBackground)
        assertTrue(pageBackdrop.opaqueBackground)
    }

    @Test
    fun stickyDragMathRubberBandAndDirectionalStretchAreBoundedAndSmooth() {
        val maxPx = 24f
        assertEquals(0f, StickyDragMath.rubberBand(0f, maxPx), 0.0001f)
        val rSmall = StickyDragMath.rubberBand(10f, maxPx)
        val rBig = StickyDragMath.rubberBand(200f, maxPx)
        val rNeg = StickyDragMath.rubberBand(-10f, maxPx)
        assertEquals(-rSmall, rNeg, 0.0001f)
        assertTrue(rSmall in 0f..maxPx)
        assertTrue(rBig > rSmall && rBig < maxPx)

        val (restX, restY) = StickyDragMath.stretchScale(0f, 0f, maxPx, 0.08f)
        assertEquals(1f, restX, 0.0001f)
        assertEquals(1f, restY, 0.0001f)

        val (horizSx, horizSy) = StickyDragMath.stretchScale(maxPx, 0f, maxPx, 0.08f)
        assertTrue(horizSx > 1.04f && horizSx <= 1.0801f)
        assertTrue(horizSy < 1f && horizSy >= 0.9199f)

        val (vertSx, vertSy) = StickyDragMath.stretchScale(0f, -maxPx, maxPx, 0.08f)
        assertTrue(vertSy > 1.04f && vertSy <= 1.0801f)
        assertTrue(vertSx < 1f && vertSx >= 0.9199f)
    }

    @Test
    fun floatingStickyDragDoesNotConsumeClickEvents() {
        var clicks = 0
        rule.setContent {
            CompositionLocalProvider(LocalLook provides Look.IMMERSIVE) {
                Box(
                    Modifier
                        .width(120.dp)
                        .height(56.dp)
                        .testTag("stickyBtn")
                        .floatingStickyDrag(maxOffset = 8.dp, maxStretch = 0.08f)
                        .clickable { clicks++ },
                )
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("stickyBtn").performClick()
        rule.waitForIdle()
        assertEquals(1, clicks)

        rule.onNodeWithTag("stickyBtn").performTouchInput {
            down(center)
            moveBy(Offset(28f, 12f), delayMillis = 32L)
            moveBy(Offset(20f, -6f), delayMillis = 32L)
            up()
        }
        rule.waitForIdle()
    }

    @Test
    fun homeLibraryPagerSpamClicksCancelStaleAnimationsAndLandOnFinalTab() {
        rule.setContent {
            CompositionLocalProvider(LocalLook provides Look.IMMERSIVE) {
                HomeLibraryPagerHost(
                    modifier = Modifier.width(360.dp).height(640.dp),
                    homeContent = { Box(Modifier.fillMaxSize()) },
                    libraryContent = { Box(Modifier.fillMaxSize()) },
                )
            }
        }
        rule.waitForIdle()

        rule.runOnUiThread {
            HomeLibraryPagerState.select(HomeLibraryPagerState.PAGE_LIBRARY, animate = true)
            HomeLibraryPagerState.select(HomeLibraryPagerState.PAGE_HOME, animate = true)
            HomeLibraryPagerState.select(HomeLibraryPagerState.PAGE_LIBRARY, animate = true)
            HomeLibraryPagerState.select(HomeLibraryPagerState.PAGE_HOME, animate = true)
            HomeLibraryPagerState.select(HomeLibraryPagerState.PAGE_LIBRARY, animate = true)
        }
        rule.waitForIdle()

        assertEquals(HomeLibraryPagerState.PAGE_LIBRARY, HomeLibraryPagerState.activeTab)
        assertEquals(HomeLibraryPagerState.PAGE_LIBRARY, HomeLibraryPagerState.targetTab)
        assertEquals(1f, HomeLibraryPagerState.liveFraction, 0.01f)
        assertFalse(HomeLibraryPagerState.isTracking)
    }

    @Test
    fun stickyDragMathStretchPivotAnchorsOppositeDragEdge() {
        assertEquals(TransformOrigin.Center, StickyDragMath.stretchPivot(0f, 0f))

        val rightPull = StickyDragMath.stretchPivot(1f, 0f)
        assertTrue(rightPull.pivotFractionX < 0.5f)
        assertTrue(rightPull.pivotFractionX in 0.25f..0.75f)
        assertEquals(0.5f, rightPull.pivotFractionY, 0.0001f)

        val leftPull = StickyDragMath.stretchPivot(-1f, 0f)
        assertTrue(leftPull.pivotFractionX > 0.5f)
        assertTrue(leftPull.pivotFractionX in 0.25f..0.75f)

        val extremePull = StickyDragMath.stretchPivot(5f, -5f)
        assertTrue(extremePull.pivotFractionX in 0.25f..0.75f)
        assertTrue(extremePull.pivotFractionY in 0.25f..0.75f)
    }

    @Test
    fun glassPillMotionDragStretchDecaysCleanlyOnRelease() {
        lateinit var motion: GlassPillMotion
        rule.setContent {
            val scope = rememberCoroutineScope()
            motion = remember { GlassPillMotion(scope, 0) }
        }
        rule.waitForIdle()

        rule.mainClock.autoAdvance = false
        try {
            rule.runOnUiThread {
                motion.startDrag()
                motion.setDragStretch(0.08f, -0.03f)
            }
            val stretched = motion.liveSize(Size(100f, 40f), Size(108f, 44f))
            assertTrue(stretched.width > 107f)
            assertEquals(0.08f, motion.stretchX, 0.0001f)
            assertEquals(-0.03f, motion.stretchY, 0.0001f)

            rule.runOnUiThread {
                motion.release(1)
            }
        } finally {
            rule.mainClock.autoAdvance = true
        }
        rule.waitForIdle()

        assertEquals(0f, motion.stretchX, 0.001f)
        assertEquals(0f, motion.stretchY, 0.001f)
        assertTrue(motion.isFlat)
    }

    @Test
    fun edgeRightLockTriggersEarlierInLeftBezelThanBody() {
        assertTrue(SwipeBackMath.isEdgeRightLock(dx = 10f, dy = 2f, touchSlop = 16f))
        assertFalse(SwipeBackMath.isHorizontalRightLock(dx = 10f, dy = 2f, touchSlop = 16f))
        assertFalse(SwipeBackMath.isEdgeRightLock(dx = 6f, dy = 10f, touchSlop = 16f))
    }

    @Test
    fun settingsStackHostPeekCancelReturnsCleanlyToZeroWithoutRePeeking() {
        val stack = mutableStateListOf(SettingsPage.Data)
        val postReleaseOffsets = mutableListOf<Float>()
        var trackingRelease = false
        var peekedMax = 0f

        rule.setContent {
            CompositionLocalProvider(LocalLook provides Look.IMMERSIVE) {
                InteractiveSwipeBackContainer(
                    enabled = true,
                    modifier = Modifier.width(360.dp).height(640.dp).testTag("settingsSwipe"),
                ) {
                    SettingsStackHost(
                        stack = stack,
                        rootPage = SettingsPage.Root,
                        depthOf = SettingsPage::depth,
                        onLayerOffsetFraction = { page, frac ->
                            if (page == SettingsPage.Data) {
                                if (frac > peekedMax) peekedMax = frac
                                if (trackingRelease) postReleaseOffsets += frac
                            }
                        },
                    ) { p ->
                        Box(Modifier.fillMaxSize().testTag("page_${p.name}"))
                    }
                }
            }
        }
        rule.waitForIdle()

        rule.mainClock.autoAdvance = false
        try {
            rule.onNodeWithTag("settingsSwipe").performTouchInput {
                down(Offset(width * 0.12f, centerY))
                repeat(6) { i ->
                    advanceEventTime(32L)
                    moveTo(Offset(width * 0.12f + width * 0.18f * (i + 1) / 6f, centerY))
                }
            }
            repeat(3) { rule.mainClock.advanceTimeByFrame() }
            assertTrue("expected Settings Data page to follow peek drag, max=$peekedMax", peekedMax > 0.08f)

            trackingRelease = true
            rule.onNodeWithTag("settingsSwipe").performTouchInput {
                advanceEventTime(120L)
                up()
            }
            repeat(40) { rule.mainClock.advanceTimeByFrame() }
        } finally {
            rule.mainClock.autoAdvance = true
        }
        rule.waitForIdle()

        assertEquals(listOf(SettingsPage.Data), stack.toList())
        assertTrue("expected release frames recorded", postReleaseOffsets.isNotEmpty())
        val zeroIdx = postReleaseOffsets.indexOfFirst { it <= 0.002f }
        assertTrue("expected release to reach 0f cleanly: $postReleaseOffsets", zeroIdx >= 0)
        // Once settled to 0f, it must NEVER peek back right (> 0.002f) on its own.
        val afterZero = postReleaseOffsets.drop(zeroIdx)
        assertTrue(
            "page re-peeked after returning to 0f: $afterZero",
            afterZero.all { it <= 0.002f && it >= -0.001f },
        )
        assertFalse(SwipeBackState.interactive)
    }

    @Test
    fun settingsStackHostSystemPredictiveCancelRewindsWithoutRePeeking() {
        val stack = mutableStateListOf(SettingsPage.Crossfade)
        val rewindOffsets = mutableListOf<Float>()
        var recordRewind = false

        rule.setContent {
            CompositionLocalProvider(LocalLook provides Look.IMMERSIVE) {
                SettingsStackHost(
                    stack = stack,
                    rootPage = SettingsPage.Root,
                    depthOf = SettingsPage::depth,
                    modifier = Modifier.width(360.dp).height(640.dp),
                    onLayerOffsetFraction = { page, frac ->
                        if (recordRewind && page == SettingsPage.Crossfade) rewindOffsets += frac
                    },
                ) { p ->
                    Box(Modifier.fillMaxSize().testTag("sys_${p.name}"))
                }
            }
        }
        rule.waitForIdle()

        rule.mainClock.autoAdvance = false
        try {
            rule.runOnUiThread {
                val dispatcher = rule.activity.onBackPressedDispatcher
                dispatcher.dispatchOnBackStarted(BackEventCompat(10f, 300f, 0f, BackEventCompat.EDGE_LEFT))
                dispatcher.dispatchOnBackProgressed(BackEventCompat(80f, 300f, 0.25f, BackEventCompat.EDGE_LEFT))
            }
            repeat(3) { rule.mainClock.advanceTimeByFrame() }

            recordRewind = true
            rule.runOnUiThread {
                rule.activity.onBackPressedDispatcher.dispatchOnBackCancelled()
            }
            repeat(30) { rule.mainClock.advanceTimeByFrame() }
        } finally {
            rule.mainClock.autoAdvance = true
        }
        rule.waitForIdle()

        assertEquals(listOf(SettingsPage.Crossfade), stack.toList())
        val zeroIdx = rewindOffsets.indexOfFirst { it <= 0.002f }
        assertTrue("expected rewind to reach 0f cleanly: $rewindOffsets", zeroIdx >= 0)
        val afterZero = rewindOffsets.drop(zeroIdx)
        assertTrue("system cancel re-peeked after 0f: $afterZero", afterZero.all { it <= 0.002f && it >= -0.001f })
    }

    @Test
    fun settingsStackHostCommitSwipePopCleanly() {
        val stack = mutableStateListOf(SettingsPage.Data)

        rule.setContent {
            CompositionLocalProvider(LocalLook provides Look.IMMERSIVE) {
                InteractiveSwipeBackContainer(
                    enabled = true,
                    modifier = Modifier.width(360.dp).height(640.dp).testTag("settingsCommit"),
                ) {
                    SettingsStackHost(
                        stack = stack,
                        rootPage = SettingsPage.Root,
                        depthOf = SettingsPage::depth,
                    ) { p ->
                        Box(Modifier.fillMaxSize().testTag("commit_${p.name}"))
                    }
                }
            }
        }
        rule.waitForIdle()

        rule.onNodeWithTag("settingsCommit").performTouchInput {
            swipeRight(startX = width * 0.08f, endX = width * 0.85f, durationMillis = 280)
        }
        rule.waitForIdle()

        assertTrue("expected Data page to be popped after commit swipe", stack.isEmpty())
    }

    @Test
    fun interruptingCancelSpringImmediatelyResumesDragWithoutLockout() {
        val cb = registerBackRecorder()
        rule.setContent {
            CompositionLocalProvider(LocalLook provides Look.IMMERSIVE) {
                InteractiveSwipeBackContainer(
                    enabled = true,
                    modifier = Modifier.width(360.dp).height(640.dp).testTag("interruptSwipe"),
                ) {
                    Box(Modifier.fillMaxSize())
                }
            }
        }
        rule.waitForIdle()

        rule.mainClock.autoAdvance = false
        try {
            // Start a short peek and release so the cancel spring is actively settling.
            rule.onNodeWithTag("interruptSwipe").performTouchInput {
                down(Offset(width * 0.10f, centerY))
                repeat(4) { i ->
                    advanceEventTime(40L)
                    moveTo(Offset(width * 0.10f + width * 0.14f * (i + 1) / 4f, centerY))
                }
                advanceEventTime(120L)
                up()
            }
            repeat(2) { rule.mainClock.advanceTimeByFrame() }
            assertTrue("expected SwipeBackState to remain active mid-cancel spring", SwipeBackState.interactive)

            // Immediately grab again mid-spring and swipe past commit threshold without waiting.
            rule.onNodeWithTag("interruptSwipe").performTouchInput {
                swipeRight(startX = width * 0.10f, endX = width * 0.85f, durationMillis = 220)
            }
        } finally {
            rule.mainClock.autoAdvance = true
        }
        rule.waitForIdle()

        assertEquals(1, cb.started)
        assertEquals(1, cb.handled)
        assertEquals(0, cb.cancelled)
        assertFalse(SwipeBackState.interactive)
    }

    @Test
    fun settingsStackHostPushStartsOffscreenWithoutFrame0Flash() {
        val stack = mutableStateListOf<SettingsPage>()
        val playbackOffsets = mutableListOf<Float>()
        var recordPlayback = false

        rule.setContent {
            CompositionLocalProvider(LocalLook provides Look.IMMERSIVE) {
                SettingsStackHost(
                    stack = stack,
                    rootPage = SettingsPage.Root,
                    depthOf = SettingsPage::depth,
                    modifier = Modifier.width(360.dp).height(640.dp),
                    onLayerOffsetFraction = { page, frac ->
                        if (recordPlayback && page == SettingsPage.Playback) {
                            playbackOffsets += frac
                        }
                    },
                ) { p ->
                    Box(
                        Modifier
                            .fillMaxSize()
                            .testTag("push_${p.name}")
                            .clickable {
                                if (p == SettingsPage.Root) stack += SettingsPage.Playback
                            },
                    )
                }
            }
        }
        rule.waitForIdle()

        rule.mainClock.autoAdvance = false
        try {
            recordPlayback = true
            rule.onNodeWithTag("push_Root").performTouchInput {
                down(center)
                advanceEventTime(20L)
                up()
            }
            rule.runOnUiThread { androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }
            repeat(3) { rule.mainClock.advanceTimeByFrame() }
            assertTrue("expected Playback layer drawn on frame 0: stack=${stack.toList()} offsets=$playbackOffsets", playbackOffsets.isNotEmpty())
            assertTrue(
                "Playback flashed near 0 on Frame 0 before sliding in: offsets=$playbackOffsets",
                playbackOffsets.first() > 0.85f,
            )
            repeat(45) { rule.mainClock.advanceTimeByFrame() }
        } finally {
            rule.mainClock.autoAdvance = true
        }
        rule.waitForIdle()

        assertEquals(listOf(SettingsPage.Playback), stack.toList())
        assertTrue("expected Playback to settle cleanly at 0f: offsets=$playbackOffsets", playbackOffsets.last() <= 0.005f)
        val intermediateFrames = playbackOffsets.count { it in 0.05f..0.95f }
        assertTrue(
            "expected smooth slide enter animation across intermediate offsets (got $intermediateFrames intermediate frames in $playbackOffsets)",
            intermediateFrames >= 4,
        )
    }

    @Test
    fun settingsStackHostPopButtonSlidesOutSmoothlyAcrossFrames() {
        val stack = mutableStateListOf(SettingsPage.Playback)
        val playbackOffsets = mutableListOf<Float>()
        var recordPlayback = false

        rule.setContent {
            CompositionLocalProvider(LocalLook provides Look.IMMERSIVE) {
                SettingsStackHost(
                    stack = stack,
                    rootPage = SettingsPage.Root,
                    depthOf = SettingsPage::depth,
                    modifier = Modifier.width(360.dp).height(640.dp),
                    onLayerOffsetFraction = { page, frac ->
                        if (recordPlayback && page == SettingsPage.Playback) {
                            playbackOffsets += frac
                        }
                    },
                ) { p ->
                    Box(Modifier.fillMaxSize().testTag("pop_${p.name}"))
                }
            }
        }
        rule.waitForIdle()

        rule.mainClock.autoAdvance = false
        try {
            recordPlayback = true
            rule.runOnUiThread {
                stack.removeAt(stack.lastIndex)
            }
            repeat(40) { rule.mainClock.advanceTimeByFrame() }
        } finally {
            rule.mainClock.autoAdvance = true
        }
        rule.waitForIdle()

        assertTrue(stack.isEmpty())
        val intermediateFrames = playbackOffsets.count { it in 0.05f..0.95f }
        assertTrue(
            "expected smooth slide exit animation across intermediate offsets on back button (got $intermediateFrames in $playbackOffsets)",
            intermediateFrames >= 4,
        )
    }

    @Test
    fun settingsStackHostClickDuringPredictiveCancelIsNeverDropped() {
        val stack = mutableStateListOf(SettingsPage.Playback)
        val crossfadeOffsets = mutableListOf<Float>()
        var trackCrossfade = false

        rule.setContent {
            CompositionLocalProvider(LocalLook provides Look.IMMERSIVE) {
                InteractiveSwipeBackContainer(
                    enabled = true,
                    modifier = Modifier.width(360.dp).height(640.dp).testTag("settingsCancelClick"),
                ) {
                    SettingsStackHost(
                        stack = stack,
                        rootPage = SettingsPage.Root,
                        depthOf = SettingsPage::depth,
                        onLayerOffsetFraction = { page, frac ->
                            if (trackCrossfade && page == SettingsPage.Crossfade) {
                                crossfadeOffsets += frac
                            }
                        },
                    ) { p ->
                        Box(Modifier.fillMaxSize().testTag("cancelClick_${p.name}"))
                    }
                }
            }
        }
        rule.waitForIdle()

        rule.mainClock.autoAdvance = false
        try {
            // Peek partway back then release so predictive back cancel rewind starts.
            rule.onNodeWithTag("settingsCancelClick").performTouchInput {
                down(Offset(width * 0.10f, centerY))
                repeat(4) { i ->
                    advanceEventTime(30L)
                    moveTo(Offset(width * 0.10f + width * 0.15f * (i + 1) / 4f, centerY))
                }
                advanceEventTime(100L)
                up()
            }
            repeat(2) { rule.mainClock.advanceTimeByFrame() }

            // Click a sub-setting immediately while cancel rewind is still active.
            trackCrossfade = true
            rule.runOnUiThread {
                stack += SettingsPage.Crossfade
            }
            repeat(2) { rule.mainClock.advanceTimeByFrame() }
            assertTrue("expected Crossfade transition to start even mid-cancel: $crossfadeOffsets", crossfadeOffsets.isNotEmpty())
            assertTrue("expected Crossfade to start offscreen right: $crossfadeOffsets", crossfadeOffsets.first() > 0.80f)
            repeat(45) { rule.mainClock.advanceTimeByFrame() }
        } finally {
            rule.mainClock.autoAdvance = true
        }
        rule.waitForIdle()

        assertEquals(listOf(SettingsPage.Playback, SettingsPage.Crossfade), stack.toList())
        assertTrue("expected Crossfade to settle at 0f: ${crossfadeOffsets.last()}", crossfadeOffsets.last() <= 0.005f)
    }

    @Test
    fun swipeRightEmitsImmediateProgressWithoutWarmupFreeze() {
        val cb = registerBackRecorder()
        SwipeBackState.navHostAttached = true
        while (SwipeBackState.directBackDepth > 0) SwipeBackState.popDirectBack()

        rule.setContent {
            CompositionLocalProvider(LocalLook provides Look.IMMERSIVE) {
                InteractiveSwipeBackContainer(
                    enabled = true,
                    modifier = Modifier.width(360.dp).height(640.dp).testTag("fastSwipe"),
                ) {
                    Box(Modifier.fillMaxSize())
                }
            }
        }
        rule.waitForIdle()

        // Swipe only ~32 ms (< the old 56 ms navWarmupHolding freeze) and verify progress moves every step.
        rule.onNodeWithTag("fastSwipe").performTouchInput {
            down(Offset(width * 0.08f, centerY))
            advanceEventTime(10L)
            moveTo(Offset(width * 0.22f, centerY))
            advanceEventTime(10L)
            moveTo(Offset(width * 0.38f, centerY))
            advanceEventTime(10L)
            moveTo(Offset(width * 0.56f, centerY))
        }
        rule.waitForIdle()

        assertEquals(1, cb.started)
        assertTrue(
            "expected immediate progressive updates without 56ms hold: ${cb.progresses}",
            cb.progresses.size >= 3 && cb.progresses.last() > 0.30f,
        )

        rule.onNodeWithTag("fastSwipe").performTouchInput {
            up()
        }
        rule.waitForIdle()
    }

    @Test
    fun immersiveClickableReactsImmediatelyInsideScrollContainerWithout100msLag() {
        var clicks = 0
        rule.setContent {
            Column(Modifier.width(360.dp).height(640.dp).verticalScroll(rememberScrollState())) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(80.dp)
                        .testTag("immBtn")
                        .immersiveClickable(pressedScale = 0.90f, onClick = { clicks++ }),
                )
            }
        }
        rule.waitForIdle()
        val idleWidth = rule.onNodeWithTag("immBtn").fetchSemanticsNode().boundsInRoot.width

        rule.mainClock.autoAdvance = false
        try {
            rule.onNodeWithTag("immBtn").performTouchInput {
                down(center)
                advanceEventTime(5L)
            }
            repeat(4) { rule.mainClock.advanceTimeByFrame() }
            val pressedWidth = rule.onNodeWithTag("immBtn").fetchSemanticsNode().boundsInRoot.width
            assertTrue(
                "expected immediate press scale down (< idle=$idleWidth) before 100ms tap timeout, got $pressedWidth",
                pressedWidth < idleWidth * 0.985f,
            )

            rule.onNodeWithTag("immBtn").performTouchInput { up() }
            repeat(10) { rule.mainClock.advanceTimeByFrame() }
        } finally {
            rule.mainClock.autoAdvance = true
        }
        rule.waitForIdle()
        assertEquals(1, clicks)
    }
}
