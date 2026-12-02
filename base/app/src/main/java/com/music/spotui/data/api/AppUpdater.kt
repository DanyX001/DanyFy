package com.music.spotui.data.api

import android.Manifest
import android.app.Activity
import android.app.ActivityOptions
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.myspoti.engine.BuildConfig
import app.myspoti.engine.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Downloads a release's APK and installs it over this app with Android's package
 * installer: the system asks the user to confirm, nothing opens in a browser.
 * The APK is signed with the same key as the installed app, or Android refuses it.
 *
 * When confirmation arrives while the user is in another app, [state] holds
 * [State.ReadyToInstall] (plus a notification) and automatically presents the
 * confirmation sheet once the user returns to Myspoti/DanyFy. On completion,
 * [UpdateRestartReceiver] / [StatusReceiver] relaunches the updated app instead of
 * leaving it closed.
 */
object AppUpdater {
    sealed interface State {
        data object Idle : State
        /** [progress] 0..1, or -1 while the size is unknown. */
        data class Downloading(val progress: Float) : State
        /** Handed to the system installer, waiting for its confirmation prompt. */
        data object Installing : State
        /**
         * Installer session is committed and waiting for the user's confirmation.
         * Held so returning from another app can immediately show [confirmIntent].
         */
        data class ReadyToInstall(
            val version: String,
            val confirmIntent: Intent,
            val autoLaunched: Boolean = false,
        ) : State
        /** Android needs "Install unknown apps" allowed for Myspoti first. */
        data object NeedsPermission : State
        /**
         * [onlyByHand]: Android refused the APK over the installed app (signed with another key,
         * or another package): retrying cannot help, the release page is the way.
         */
        data class Failed(val message: String, val onlyByHand: Boolean = false) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state

    @Volatile
    var currentRelease: UpdateChecker.Release? = null
        private set

    private const val TAG = "AppUpdater"
    private const val ACTION = "app.myspoti.UPDATE_STATUS"
    private const val PREFS_UPDATER = "app_updater"
    private const val KEY_PENDING_VERSION = "pending_update_version"
    private const val KEY_PENDING_AT_MS = "pending_update_at_ms"
    private const val PENDING_RELAUNCH_WINDOW_MS = 15L * 60L * 1000L
    private const val RELAUNCH_FALLBACK_DELAY_MS = 1200L

    private const val CHANNEL_ID = "app_updates"
    private const val NOTIFY_ID_READY = 1002
    private const val NOTIFY_ID_RESTARTED = 1003
    private const val REQ_READY_RESUME = 1002
    private const val REQ_RELAUNCH = 1003

    /** No release of this app comes near it; a bigger answer is not an APK of ours. */
    private const val MAX_APK_BYTES = 200L * 1024 * 1024

    private val updaterScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val updateLock = Any()
    private var activeJob: Job? = null

    @Volatile
    private var attachedApp = false

    @Volatile
    private var hostRef: WeakReference<Activity>? = null

    @Volatile
    private var hostResumed = false

    @Volatile
    private var committedSessionId: Int = PackageInstaller.SessionInfo.INVALID_ID

    @Volatile
    private var pendingSessionId: Int = PackageInstaller.SessionInfo.INVALID_ID

    private val resumedSinceBoot = AtomicBoolean(false)
    private val relaunchDispatched = AtomicBoolean(false)

    private val http by lazy {
        OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    }

    /** Registers process-wide foreground activity tracking for deferred install prompts and relaunch checks. */
    fun attach(app: Application) {
        if (attachedApp) return
        synchronized(this) {
            if (attachedApp) return
            attachedApp = true
            app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
                override fun onActivityStarted(activity: Activity) = Unit
                override fun onActivityResumed(activity: Activity) {
                    onHostResumed(activity)
                }

                override fun onActivityPaused(activity: Activity) {
                    if (hostRef?.get() === activity) {
                        hostResumed = false
                    }
                }

                override fun onActivityStopped(activity: Activity) = Unit
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
                override fun onActivityDestroyed(activity: Activity) {
                    if (hostRef?.get() === activity) {
                        hostRef = null
                        hostResumed = false
                    }
                }
            })
        }
    }

    /** Called when an activity resumes or regains window focus so queued update confirmations can appear immediately. */
    fun onHostResumed(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        hostRef = WeakReference(activity)
        hostResumed = true
        resumedSinceBoot.set(true)
        NotificationManagerCompat.from(activity).cancel(NOTIFY_ID_RESTARTED)
        if (relaunchDispatched.get() && _state.value == State.Idle) {
            clearPendingRelaunch(activity)
        }
        val ready = _state.value as? State.ReadyToInstall ?: return
        if (ready.autoLaunched) return
        if (!_state.compareAndSet(ready, ready.copy(autoLaunched = true))) return
        launchReadyConfirm(activity, ready, allowExpiredRetry = true)
    }

    /** Android lets this app install packages (the "Install unknown apps" switch). */
    fun canInstall(context: Context): Boolean = context.packageManager.canRequestPackageInstalls()

    /** The system page with Myspoti's "Install unknown apps" switch. */
    fun openInstallSettings(context: Context) {
        context.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    /** Starts downloading and installing [release] on [updaterScope] so backgrounding the UI does not cancel it. */
    fun startUpdate(context: Context, release: UpdateChecker.Release) {
        val app = context.applicationContext
        synchronized(updateLock) {
            if (activeJob?.isActive == true) return
            currentRelease = release
            activeJob = updaterScope.launch {
                update(app, release)
            }
        }
    }

    /** Downloads [release]'s APK (reusing a valid cached copy if already present), then starts the install. */
    suspend fun update(context: Context, release: UpdateChecker.Release) {
        val app = context.applicationContext
        currentRelease = release
        if (!canInstall(app)) {
            _state.value = State.NeedsPermission
            return
        }
        val apk = apkFile(app, release.version)
        try {
            if (!isValidApk(apk)) {
                _state.value = State.Downloading(-1f)
                download(release, apk)
            }
            install(app, release.version, apk)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            android.util.Log.w(TAG, "update failed", t)
            _state.value = State.Failed(t.message ?: t.javaClass.simpleName)
        }
    }

    /** Launches the pending confirmation prompt when the user taps Update in [State.ReadyToInstall]. */
    fun launchPendingInstall(context: Context) {
        val ready = _state.value as? State.ReadyToInstall ?: return
        val host = hostRef?.get()?.takeIf { hostResumed && !it.isFinishing && !it.isDestroyed } ?: context.applicationContext
        _state.compareAndSet(ready, ready.copy(autoLaunched = true))
        launchReadyConfirm(host, ready, allowExpiredRetry = true)
    }

    fun reset() {
        synchronized(updateLock) {
            activeJob?.cancel()
            activeJob = null
        }
        committedSessionId = PackageInstaller.SessionInfo.INVALID_ID
        pendingSessionId = PackageInstaller.SessionInfo.INVALID_ID
        currentRelease = null
        _state.value = State.Idle
    }

    private fun launchReadyConfirm(context: Context, ready: State.ReadyToInstall, allowExpiredRetry: Boolean) {
        val app = context.applicationContext
        NotificationManagerCompat.from(app).cancel(NOTIFY_ID_READY)
        if (allowExpiredRetry && isCommittedSessionExpired(app)) {
            val release = currentRelease
            if (release != null) {
                pendingSessionId = PackageInstaller.SessionInfo.INVALID_ID
                committedSessionId = PackageInstaller.SessionInfo.INVALID_ID
                startUpdate(app, release)
                return
            }
        }
        markPendingRelaunch(app, ready.version)
        val launched = startConfirmActivity(context, ready.confirmIntent)
        if (!launched) {
            val current = _state.value
            if (current is State.ReadyToInstall) {
                _state.compareAndSet(current, current.copy(autoLaunched = false))
            }
        }
    }

    private fun isCommittedSessionExpired(context: Context): Boolean {
        val sessionId = if (pendingSessionId > 0) pendingSessionId else committedSessionId
        if (sessionId <= 0 || sessionId != committedSessionId) return false
        return runCatching { context.packageManager.packageInstaller.getSessionInfo(sessionId) == null }.getOrDefault(false)
    }

    private fun startConfirmActivity(context: Context, confirmIntent: Intent): Boolean = runCatching {
        val intent = Intent(confirmIntent)
        if (context !is Activity) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        true
    }.onFailure {
        android.util.Log.w(TAG, "Failed to launch installer confirmation", it)
    }.getOrDefault(false)

    private fun updatesDir(context: Context): File = File(context.cacheDir, "updates")

    private fun apkFile(context: Context, version: String): File {
        val safeVersion = version.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return File(updatesDir(context), "myspoti-$safeVersion.apk")
    }

    private fun isValidApk(file: File): Boolean {
        if (!file.isFile || file.length() <= 4L) return false
        return runCatching {
            file.inputStream().use { input ->
                val b0 = input.read()
                val b1 = input.read()
                b0 == 0x50 && b1 == 0x4B // ZIP 'PK' header
            }
        }.getOrDefault(false)
    }

    private fun clearCachedUpdates(context: Context) {
        runCatching { updatesDir(context).deleteRecursively() }
    }

    private suspend fun download(release: UpdateChecker.Release, file: File): Unit = withContext(Dispatchers.IO) {
        val dir = (file.parentFile ?: file.canonicalFile.parentFile ?: File(".")).apply { mkdirs() }
        dir.listFiles()?.forEach { child ->
            if (child.name != file.name) child.delete()
        }
        val part = File(dir, "${file.name}.part")
        part.delete()
        try {
            http.newCall(Request.Builder().url(release.apkUrl).build()).execute().use { r ->
                if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                val total = r.body.contentLength()
                if (total > MAX_APK_BYTES) throw IOException("the download is too big ($total bytes)")
                var done = 0L
                var shown = -1
                r.body.byteStream().use { input ->
                    part.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            if (done > MAX_APK_BYTES) throw IOException("the download is too big (over $MAX_APK_BYTES bytes)")
                            if (total > 0) {
                                val pct = (done * 100 / total).toInt()
                                if (pct != shown) {
                                    shown = pct
                                    _state.value = State.Downloading(pct / 100f)
                                }
                            }
                        }
                    }
                }
                if (total > 0 && done != total) throw IOException("download cut at $done / $total bytes")
                if (!isValidApk(part)) throw IOException("downloaded update is not a valid APK")
                if (file.exists()) file.delete()
                if (!part.renameTo(file)) {
                    part.copyTo(file, overwrite = true)
                    part.delete()
                }
            }
        } finally {
            if (part.exists()) runCatching { part.delete() }
        }
    }

    /** Streams the APK into an installer session; [StatusReceiver] gets the outcome. */
    private suspend fun install(context: Context, version: String, apk: File) = withContext(Dispatchers.IO) {
        _state.value = State.Installing
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apk.length())
            // User action stays required (the default): without the
            // UPDATE_PACKAGES_WITHOUT_USER_ACTION permission a NOT_REQUIRED flag
            // would be ignored anyway; the confirmation is the user's last check.
        }
        val id = installer.createSession(params)
        committedSessionId = id
        var committed = false
        try {
            installer.openSession(id).use { session ->
                session.openWrite("myspoti.apk", 0, apk.length()).use { out ->
                    apk.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                val callback = PendingIntent.getBroadcast(
                    context, id,
                    Intent(ACTION).setPackage(context.packageName).setClass(context, StatusReceiver::class.java),
                    // Mutable: the installer adds the status extras.
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
                markPendingRelaunch(context, version)
                session.commit(callback.intentSender)
                committed = true
            }
        } finally {
            // A session that never reached the commit would stay open, holding a copy of the APK.
            if (!committed) {
                if (committedSessionId == id) committedSessionId = PackageInstaller.SessionInfo.INVALID_ID
                runCatching { installer.abandonSession(id) }
            }
        }
    }

    private fun updaterPrefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_UPDATER, Context.MODE_PRIVATE)

    internal fun markPendingRelaunch(context: Context, version: String, nowMs: Long = System.currentTimeMillis()) {
        updaterPrefs(context).edit()
            .putString(KEY_PENDING_VERSION, version)
            .putLong(KEY_PENDING_AT_MS, nowMs)
            .apply()
    }

    private fun clearPendingRelaunch(context: Context) {
        updaterPrefs(context).edit()
            .remove(KEY_PENDING_VERSION)
            .remove(KEY_PENDING_AT_MS)
            .apply()
    }

    internal fun shouldRelaunchOnPackageReplaced(
        prefs: SharedPreferences,
        fromInstallerStatus: Boolean,
        currentVersion: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (fromInstallerStatus) return true
        val pendingVersion = prefs.getString(KEY_PENDING_VERSION, null)?.trim().orEmpty()
        if (pendingVersion.isBlank()) return false
        val normPending = pendingVersion.removePrefix("v").removePrefix("V")
        val normCurrent = currentVersion.trim().removePrefix("v").removePrefix("V")
        val versionMatches = normCurrent.isNotBlank() && normPending == normCurrent
        val pendingAt = prefs.getLong(KEY_PENDING_AT_MS, 0L)
        val fresh = pendingAt > 0L && (nowMs - pendingAt) in 0L..PENDING_RELAUNCH_WINDOW_MS
        return versionMatches || fresh
    }

    private fun onPackageUpdated(
        context: Context,
        fromInstallerStatus: Boolean,
        currentVersion: String = BuildConfig.VERSION_NAME,
    ): Boolean {
        val app = context.applicationContext
        NotificationManagerCompat.from(app).cancel(NOTIFY_ID_READY)
        committedSessionId = PackageInstaller.SessionInfo.INVALID_ID
        pendingSessionId = PackageInstaller.SessionInfo.INVALID_ID
        currentRelease = null
        clearCachedUpdates(app)
        _state.value = State.Idle

        val prefs = updaterPrefs(app)
        val shouldRelaunch = shouldRelaunchOnPackageReplaced(prefs, fromInstallerStatus, currentVersion)
        if (!fromInstallerStatus) {
            clearPendingRelaunch(app)
        }
        if (!shouldRelaunch) return false
        if (!relaunchDispatched.compareAndSet(false, true)) return false
        return launchRelaunchIntent(app)
    }

    private fun launchRelaunchIntent(context: Context): Boolean {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED,
            )
        } ?: return false
        return runCatching {
            if (Build.VERSION.SDK_INT >= 34) {
                val allowMode = if (Build.VERSION.SDK_INT >= 36) {
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS
                } else {
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                }
                val creatorOptions = ActivityOptions.makeBasic().apply {
                    setPendingIntentCreatorBackgroundActivityStartMode(allowMode)
                }.toBundle()
                val senderOptions = ActivityOptions.makeBasic().apply {
                    setPendingIntentBackgroundActivityStartMode(allowMode)
                }.toBundle()
                val pi = PendingIntent.getActivity(
                    context,
                    REQ_RELAUNCH,
                    launch,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    creatorOptions,
                )
                pi.send(context, 0, null, null, null, null, senderOptions)
            } else {
                context.startActivity(launch)
            }
            true
        }.onFailure {
            android.util.Log.w(TAG, "Relaunch via PendingIntent failed, falling back to startActivity", it)
        }.getOrElse {
            runCatching {
                context.startActivity(launch)
                true
            }.onFailure { err ->
                android.util.Log.w(TAG, "Direct relaunch startActivity failed", err)
            }.getOrDefault(false)
        }
    }

    private fun canPostNotifications(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    private fun ensureUpdateChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.update_notify_channel),
                NotificationManager.IMPORTANCE_HIGH,
            ),
        )
    }

    private fun postReadyToInstallNotification(context: Context, version: String) {
        if (!canPostNotifications(context)) return
        val resumeIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED,
            )
        } ?: return
        ensureUpdateChannel(context)
        val pi = PendingIntent.getActivity(
            context,
            REQ_READY_RESUME,
            resumeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val displayVersion = version.ifBlank { "" }.trim()
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.msp_ic_notification)
            .setContentTitle(context.getString(R.string.update_ready_notify_title, displayVersion).trim())
            .setContentText(context.getString(R.string.update_ready_notify_body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        NotificationManagerCompat.from(context).notify(NOTIFY_ID_READY, notification)
    }

    private fun postRestartedNotification(context: Context, version: String) {
        if (!canPostNotifications(context)) return
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED,
            )
        } ?: return
        ensureUpdateChannel(context)
        val pi = PendingIntent.getActivity(
            context,
            REQ_RELAUNCH,
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val displayVersion = version.ifBlank { "" }.trim()
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.msp_ic_notification)
            .setContentTitle(context.getString(R.string.update_restarted_notify_title, displayVersion).trim())
            .setContentText(context.getString(R.string.update_restarted_notify_body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        NotificationManagerCompat.from(context).notify(NOTIFY_ID_RESTARTED, notification)
    }

    internal fun resetForTesting(context: Context? = null) {
        reset()
        hostRef = null
        hostResumed = false
        resumedSinceBoot.set(false)
        relaunchDispatched.set(false)
        context?.let {
            clearPendingRelaunch(it)
            clearCachedUpdates(it)
            NotificationManagerCompat.from(it).cancel(NOTIFY_ID_READY)
            NotificationManagerCompat.from(it).cancel(NOTIFY_ID_RESTARTED)
        }
    }

    /** The installer's answer: ask the user to confirm, notify if backgrounded, or handle outcomes. */
    class StatusReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val app = context.applicationContext
            when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    pendingSessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, PackageInstaller.SessionInfo.INVALID_ID)
                    @Suppress("DEPRECATION")
                    val confirm = if (Build.VERSION.SDK_INT >= 33) {
                        intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                    } else {
                        intent.getParcelableExtra(Intent.EXTRA_INTENT)
                    }
                    if (confirm == null) {
                        _state.value = State.Failed("missing installer confirmation intent")
                        return
                    }
                    val version = currentRelease?.version
                        ?: updaterPrefs(app).getString(KEY_PENDING_VERSION, null).orEmpty()
                    val foregroundHost = hostRef?.get()?.takeIf {
                        hostResumed && !it.isFinishing && !it.isDestroyed && it.hasWindowFocus()
                    }
                    if (foregroundHost != null) {
                        NotificationManagerCompat.from(app).cancel(NOTIFY_ID_READY)
                        markPendingRelaunch(app, version)
                        _state.value = State.ReadyToInstall(version, confirm, autoLaunched = true)
                        if (!startConfirmActivity(foregroundHost, confirm)) {
                            _state.value = State.ReadyToInstall(version, confirm, autoLaunched = false)
                            postReadyToInstallNotification(app, version)
                        }
                    } else {
                        _state.value = State.ReadyToInstall(version, confirm, autoLaunched = false)
                        postReadyToInstallNotification(app, version)
                    }
                }
                PackageInstaller.STATUS_SUCCESS -> {
                    onPackageUpdated(app, fromInstallerStatus = true)
                }
                PackageInstaller.STATUS_FAILURE_ABORTED -> {
                    committedSessionId = PackageInstaller.SessionInfo.INVALID_ID
                    pendingSessionId = PackageInstaller.SessionInfo.INVALID_ID
                    NotificationManagerCompat.from(app).cancel(NOTIFY_ID_READY)
                    clearPendingRelaunch(app)
                    _state.value = State.Idle
                }
                PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> {
                    committedSessionId = PackageInstaller.SessionInfo.INVALID_ID
                    pendingSessionId = PackageInstaller.SessionInfo.INVALID_ID
                    NotificationManagerCompat.from(app).cancel(NOTIFY_ID_READY)
                    clearPendingRelaunch(app)
                    clearCachedUpdates(app)
                    _state.value = State.Failed(context.getString(R.string.sys_update_conflict), onlyByHand = true)
                }
                else -> {
                    committedSessionId = PackageInstaller.SessionInfo.INVALID_ID
                    pendingSessionId = PackageInstaller.SessionInfo.INVALID_ID
                    NotificationManagerCompat.from(app).cancel(NOTIFY_ID_READY)
                    clearPendingRelaunch(app)
                    _state.value = State.Failed(
                        intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "install status $status",
                    )
                }
            }
        }
    }

    /** Relaunches the app automatically when replaced via an in-app update. */
    class UpdateRestartReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
            val app = context.applicationContext
            val pendingResult = runCatching { goAsync() }.getOrNull()
            val launched = onPackageUpdated(app, fromInstallerStatus = false)
            if (!launched) {
                pendingResult?.finish()
                return
            }
            if (pendingResult != null) {
                updaterScope.launch {
                    try {
                        delay(RELAUNCH_FALLBACK_DELAY_MS)
                        if (!resumedSinceBoot.get()) {
                            postRestartedNotification(app, BuildConfig.VERSION_NAME)
                        }
                    } finally {
                        pendingResult.finish()
                    }
                }
            }
        }
    }
}
