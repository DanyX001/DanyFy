package com.music.spotui.ui.screens

import android.Manifest
import android.app.Application
import android.os.PowerManager
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.danyfy.engine.R
import com.music.spotui.data.local.LocalMusic
import com.music.spotui.data.preferences.Look
import com.music.spotui.di.Graph
import com.music.spotui.ui.look.LookStep
import com.music.spotui.ui.look.ProvideLook
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
class SetupPermissionsTest {
    @get:Rule val rule = createComposeRule()

    private val app get() = RuntimeEnvironment.getApplication()

    private fun grantAll(battery: Boolean) {
        val shadowApp = Shadows.shadowOf(app)
        shadowApp.grantPermissions(
            Manifest.permission.POST_NOTIFICATIONS,
            LocalMusic.permission,
            Manifest.permission.BLUETOOTH_CONNECT,
        )
        Shadows.shadowOf(app.getSystemService(PowerManager::class.java))
            .setIgnoringBatteryOptimizations(app.packageName, battery)
    }

    @Before fun setUp() {
        Graph::class.java.getDeclaredField("app").apply { isAccessible = true }.set(null, app)
        Shadows.shadowOf(app).denyPermissions(
            Manifest.permission.POST_NOTIFICATIONS,
            LocalMusic.permission,
            Manifest.permission.BLUETOOTH_CONNECT,
        )
        Shadows.shadowOf(app.getSystemService(PowerManager::class.java))
            .setIgnoringBatteryOptimizations(app.packageName, false)
    }

    @After fun tearDown() {
        setUp()
    }

    @Test fun `missing permission helpers report unchecked permissions and battery exemption`() {
        val missing = missingRuntimePermissions(app, sdkInt = 35)
        assertEquals(
            listOf(
                Manifest.permission.POST_NOTIFICATIONS,
                LocalMusic.permission,
                Manifest.permission.BLUETOOTH_CONNECT,
            ),
            missing,
        )
        assertFalse(allSetupPermissionsGranted(app, sdkInt = 35))

        grantAll(battery = false)
        assertTrue(missingRuntimePermissions(app, sdkInt = 35).isEmpty())
        assertFalse(allSetupPermissionsGranted(app, sdkInt = 35))

        grantAll(battery = true)
        assertTrue(allSetupPermissionsGranted(app, sdkInt = 35))
    }

    @Test fun `continue shows recommendation dialog when any permission is unchecked and allows Allow all or Continue anyway`() {
        var nextCalls = 0
        var requestedBatch: List<String> = emptyList()

        rule.setContent {
            MaterialTheme {
                ProvideLook {
                    PermissionsStep(
                        onNext = { nextCalls++ },
                        requestMultiplePermissions = { perms -> requestedBatch = perms.toList() },
                    )
                }
            }
        }

        val continueText = app.getString(R.string.setup_continue)
        rule.onNodeWithText(continueText).performScrollTo().performClick()
        rule.waitForIdle()

        assertEquals(0, nextCalls)
        rule.onNodeWithTag("setup_permissions_dialog").assertIsDisplayed()
        rule.onNodeWithText(app.getString(R.string.setup_permissions_prompt_title)).assertIsDisplayed()
        rule.onNodeWithText(app.getString(R.string.setup_permissions_prompt_body)).assertIsDisplayed()

        // Tapping "Allow all" triggers batch request for all unchecked runtime permissions without leaving the screen.
        rule.onNodeWithTag("setup_permissions_enable_all").performClick()
        rule.waitForIdle()
        assertEquals(0, nextCalls)
        assertEquals(
            listOf(
                Manifest.permission.POST_NOTIFICATIONS,
                LocalMusic.permission,
                Manifest.permission.BLUETOOTH_CONNECT,
            ),
            requestedBatch,
        )
        rule.onAllNodesWithTag("setup_permissions_dialog").assertCountEquals(0)

        // Tapping Continue again still prompts, and "Continue anyway" advances immediately.
        rule.onNodeWithText(continueText).performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("setup_permissions_continue_anyway").performClick()
        rule.waitForIdle()
        assertEquals(1, nextCalls)
    }

    @Test fun `continue requests battery exemption when only battery is unchecked and skips prompt when all allowed`() {
        grantAll(battery = false)
        var batteryRequested = 0
        var nextCalls = 0

        rule.setContent {
            MaterialTheme {
                ProvideLook {
                    PermissionsStep(
                        onNext = { nextCalls++ },
                        requestBatteryExemption = { batteryRequested++ },
                    )
                }
            }
        }

        val continueText = app.getString(R.string.setup_continue)
        rule.onNodeWithText(continueText).performScrollTo().performClick()
        rule.waitForIdle()

        assertEquals(0, nextCalls)
        rule.onNodeWithTag("setup_permissions_dialog").assertIsDisplayed()
        rule.onNodeWithTag("setup_permissions_enable_all").performClick()
        rule.waitForIdle()
        assertEquals(1, batteryRequested)

        // Once battery exemption is granted, Continue proceeds cleanly with no popup.
        grantAll(battery = true)
        rule.onNodeWithText(continueText).performScrollTo().performClick()
        rule.waitForIdle()
        rule.onAllNodesWithTag("setup_permissions_dialog").assertCountEquals(0)
        assertEquals(1, nextCalls)
    }

    @Test fun `embedded look step renders cleanly inside setup without standalone backdrop`() {
        var advanced = false
        rule.mainClock.autoAdvance = false
        rule.setContent {
            MaterialTheme {
                ProvideLook {
                    LookStep(onNext = { advanced = true }, embeddedInSetup = true)
                }
            }
        }
        rule.mainClock.advanceTimeByFrame()
        rule.onNodeWithText(app.getString(R.string.setup_look_title)).assertIsDisplayed()
        rule.onNodeWithText(app.getString(if (Look.CLASSIC == com.music.spotui.data.preferences.LookPref.look) R.string.look_classic else R.string.look_immersive)).assertIsDisplayed()
        rule.onNodeWithText(app.getString(R.string.setup_continue)).performClick()
        rule.mainClock.advanceTimeByFrame()
        assertTrue(advanced)
    }
}
