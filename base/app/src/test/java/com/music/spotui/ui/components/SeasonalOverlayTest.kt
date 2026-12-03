package com.music.spotui.ui.components

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.music.spotui.data.preferences.ActiveHolidayState
import com.music.spotui.data.preferences.HolidayEventPref
import com.music.spotui.data.preferences.HolidayKind
import com.music.spotui.data.preferences.HolidayMode
import com.music.spotui.di.Graph
import com.music.spotui.ui.look.LocalReduceMotion
import org.junit.Assert.assertEquals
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
class SeasonalOverlayTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun setup() {
        Graph.init(ApplicationProvider.getApplicationContext())
        HolidayEventPref.set(ApplicationProvider.getApplicationContext(), HolidayMode.AUTO)
    }

    @Test
    fun seasonalOverlayAndHolidayAvatarHatsRenderCleanlyAcrossModesAndReduceMotion() {
        var holiday by mutableStateOf(HolidayKind.WINTER)
        var suppressed by mutableStateOf(false)
        var reduce by mutableStateOf(false)

        rule.mainClock.autoAdvance = false
        try {
            rule.setContent {
                CompositionLocalProvider(LocalReduceMotion provides reduce) {
                    Box(Modifier.size(360.dp, 640.dp)) {
                        HolidayPersonalAvatar(holiday = holiday, modifier = Modifier.size(44.dp).testTag("avatarHat")) {
                            Box(Modifier.size(44.dp).clip(CircleShape).background(Color.Green))
                        }
                        SeasonalParticleOverlay(
                            holiday = holiday,
                            suppressed = suppressed,
                            modifier = Modifier.fillMaxSize().testTag("seasonalParticles"),
                        )
                    }
                }
            }

            repeat(5) { rule.mainClock.advanceTimeByFrame() }
            rule.onNodeWithTag("avatarHat").assertIsDisplayed()

            holiday = HolidayKind.HALLOWEEN
            repeat(5) { rule.mainClock.advanceTimeByFrame() }
            rule.onNodeWithTag("avatarHat").assertIsDisplayed()

            suppressed = true
            repeat(3) { rule.mainClock.advanceTimeByFrame() }

            suppressed = false
            reduce = true
            repeat(3) { rule.mainClock.advanceTimeByFrame() }
        } finally {
            rule.mainClock.autoAdvance = true
        }
        // With Reduce Motion enabled, SeasonalParticleOverlay leaves composition and becomes idle cleanly.
        rule.waitForIdle()
    }

    @Test
    fun holidayEventPrefTogglesActiveHolidayImmediately() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        HolidayEventPref.set(ctx, HolidayMode.HALLOWEEN)
        assertEquals(HolidayKind.HALLOWEEN, ActiveHolidayState.current)

        HolidayEventPref.set(ctx, HolidayMode.WINTER)
        assertEquals(HolidayKind.WINTER, ActiveHolidayState.current)

        HolidayEventPref.set(ctx, HolidayMode.OFF)
        assertEquals(HolidayKind.NONE, ActiveHolidayState.current)

        HolidayEventPref.set(ctx, HolidayMode.AUTO)
        assertEquals(HolidayEventPref.resolve(), ActiveHolidayState.current)
    }
}
