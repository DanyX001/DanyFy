/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.data.api

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import app.myspoti.engine.BuildConfig
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class AppUpdaterTest {

    class FocusHostActivity : Activity() {
        var fakeWindowFocus: Boolean = true
        override fun hasWindowFocus(): Boolean = fakeWindowFocus
    }

    private lateinit var app: android.app.Application

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        AppUpdater.resetForTesting(app)
        shadowOf(app).clearNextStartedActivities()
    }

    @After
    fun tearDown() {
        AppUpdater.resetForTesting(app)
    }

    @Test
    fun `background STATUS_PENDING_USER_ACTION holds ReadyToInstall and launches once on resume`() {
        AppUpdater.markPendingRelaunch(app, "1.0.256")
        val confirm = Intent("com.music.spotui.TEST_CONFIRM").setPackage(app.packageName)
        val statusIntent = Intent().apply {
            putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_PENDING_USER_ACTION)
            putExtra(Intent.EXTRA_INTENT, confirm)
        }

        AppUpdater.StatusReceiver().onReceive(app, statusIntent)

        assertNull("must not launch confirmation while backgrounded", shadowOf(app).nextStartedActivity)
        val ready = AppUpdater.state.value as? AppUpdater.State.ReadyToInstall
        assertNotNull(ready)
        assertEquals("1.0.256", ready!!.version)
        assertFalse(ready.autoLaunched)

        val host = Robolectric.buildActivity(FocusHostActivity::class.java).create().start().resume().get()
        AppUpdater.onHostResumed(host)

        val launched = shadowOf(host).nextStartedActivity
        assertNotNull("returning to app must automatically pop installer confirmation", launched)
        assertEquals("com.music.spotui.TEST_CONFIRM", launched!!.action)
        val updatedState = AppUpdater.state.value as AppUpdater.State.ReadyToInstall
        assertTrue(updatedState.autoLaunched)

        // Repeated resume / window-focus notification must not re-open the installer dialog.
        AppUpdater.onHostResumed(host)
        assertNull(shadowOf(host).nextStartedActivity)
    }

    @Test
    fun `foreground host with focus launches confirmation immediately on STATUS_PENDING_USER_ACTION`() {
        val host = Robolectric.buildActivity(FocusHostActivity::class.java).create().start().resume().get()
        host.fakeWindowFocus = true
        AppUpdater.onHostResumed(host)
        shadowOf(host).clearNextStartedActivities()

        AppUpdater.markPendingRelaunch(app, "1.0.256")
        val confirm = Intent("com.music.spotui.TEST_CONFIRM_FG").setPackage(app.packageName)
        val statusIntent = Intent().apply {
            putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_PENDING_USER_ACTION)
            putExtra(Intent.EXTRA_INTENT, confirm)
        }

        AppUpdater.StatusReceiver().onReceive(app, statusIntent)

        val launched = shadowOf(host).nextStartedActivity
        assertNotNull(launched)
        assertEquals("com.music.spotui.TEST_CONFIRM_FG", launched!!.action)
        val ready = AppUpdater.state.value as AppUpdater.State.ReadyToInstall
        assertTrue(ready.autoLaunched)
    }

    @Test
    fun `manual tap on ReadyToInstall launches pending confirmation via launchPendingInstall`() {
        AppUpdater.markPendingRelaunch(app, "1.0.256")
        val confirm = Intent("com.music.spotui.TEST_CONFIRM_TAP").setPackage(app.packageName)
        val statusIntent = Intent().apply {
            putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_PENDING_USER_ACTION)
            putExtra(Intent.EXTRA_INTENT, confirm)
        }

        AppUpdater.StatusReceiver().onReceive(app, statusIntent)
        assertNull(shadowOf(app).nextStartedActivity)

        AppUpdater.launchPendingInstall(app)
        val launched = shadowOf(app).nextStartedActivity
        assertNotNull(launched)
        assertEquals("com.music.spotui.TEST_CONFIRM_TAP", launched!!.action)
        assertTrue((launched.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)
        assertTrue((AppUpdater.state.value as AppUpdater.State.ReadyToInstall).autoLaunched)
    }

    @Test
    fun `STATUS_FAILURE_ABORTED resets state to Idle and clears pending relaunch`() {
        AppUpdater.markPendingRelaunch(app, "1.0.256")
        val pendingIntent = Intent().apply {
            putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_PENDING_USER_ACTION)
            putExtra(Intent.EXTRA_INTENT, Intent("com.music.spotui.TEST_ABORT"))
        }
        AppUpdater.StatusReceiver().onReceive(app, pendingIntent)
        assertTrue(AppUpdater.state.value is AppUpdater.State.ReadyToInstall)

        val abortIntent = Intent().apply {
            putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE_ABORTED)
        }
        AppUpdater.StatusReceiver().onReceive(app, abortIntent)

        assertEquals(AppUpdater.State.Idle, AppUpdater.state.value)
        val prefs = app.getSharedPreferences("app_updater", Context.MODE_PRIVATE)
        assertFalse(AppUpdater.shouldRelaunchOnPackageReplaced(prefs, fromInstallerStatus = false, currentVersion = "1.0.256"))
    }

    @Test
    fun `shouldRelaunchOnPackageReplaced gates relaunch to in-app updates`() {
        val prefs = app.getSharedPreferences("app_updater_policy_test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()

        assertFalse(AppUpdater.shouldRelaunchOnPackageReplaced(prefs, fromInstallerStatus = false, currentVersion = "1.0.256", nowMs = 10_000L))
        assertTrue(AppUpdater.shouldRelaunchOnPackageReplaced(prefs, fromInstallerStatus = true, currentVersion = "1.0.256", nowMs = 10_000L))

        prefs.edit()
            .putString("pending_update_version", "v1.0.256")
            .putLong("pending_update_at_ms", 1_000L)
            .commit()
        // Same version matches even across clock shifts.
        assertTrue(AppUpdater.shouldRelaunchOnPackageReplaced(prefs, fromInstallerStatus = false, currentVersion = "1.0.256", nowMs = 100_000_000L))
        // Different version relaunches only while within the fresh install window.
        assertTrue(AppUpdater.shouldRelaunchOnPackageReplaced(prefs, fromInstallerStatus = false, currentVersion = "1.0.257", nowMs = 60_000L))
        assertFalse(AppUpdater.shouldRelaunchOnPackageReplaced(prefs, fromInstallerStatus = false, currentVersion = "1.0.257", nowMs = 2_000_000L))
    }

    @Test
    fun `UpdateRestartReceiver relaunches only for pending in-app update and deduplicates with STATUS_SUCCESS`() {
        // Without pending update markers, MY_PACKAGE_REPLACED must not open the app unexpectedly.
        AppUpdater.UpdateRestartReceiver().onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertNull(shadowOf(app).nextStartedActivity)

        // STATUS_SUCCESS relaunches once and deduplicates subsequent MY_PACKAGE_REPLACED.
        AppUpdater.markPendingRelaunch(app, BuildConfig.VERSION_NAME)
        val successIntent = Intent().apply {
            putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_SUCCESS)
        }
        AppUpdater.StatusReceiver().onReceive(app, successIntent)
        val firstLaunch = shadowOf(app).nextStartedActivity
        assertNotNull("STATUS_SUCCESS should dispatch relaunch intent", firstLaunch)
        assertEquals("app.myspoti.MainActivity", firstLaunch!!.component?.className)

        AppUpdater.UpdateRestartReceiver().onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertNull("duplicate UpdateRestartReceiver must not launch twice", shadowOf(app).nextStartedActivity)
    }

    @Test
    fun `UpdateRestartReceiver in fresh replaced process relaunches and consumes marker`() {
        AppUpdater.markPendingRelaunch(app, BuildConfig.VERSION_NAME)
        AppUpdater.UpdateRestartReceiver().onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))

        val launched = shadowOf(app).nextStartedActivity
        assertNotNull("UpdateRestartReceiver should relaunch MainActivity after replacement", launched)
        assertEquals("app.myspoti.MainActivity", launched!!.component?.className)

        val prefs = app.getSharedPreferences("app_updater", Context.MODE_PRIVATE)
        assertFalse(
            "pending marker should be consumed after UpdateRestartReceiver",
            AppUpdater.shouldRelaunchOnPackageReplaced(prefs, fromInstallerStatus = false, currentVersion = BuildConfig.VERSION_NAME),
        )
    }
}
