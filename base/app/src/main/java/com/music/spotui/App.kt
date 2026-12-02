package com.music.spotui

import com.music.spotui.ui.theme.tone
import com.music.spotui.ui.theme.AppText

import androidx.compose.foundation.border
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import com.music.spotui.ui.components.pressable
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.background
import android.annotation.SuppressLint
import android.os.Build
import androidx.compose.material3.Scaffold
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.navigation.compose.rememberNavController
import com.music.spotui.ui.navigation.MainBottomNavigation
import com.music.spotui.ui.navigation.MyNavHost
import com.music.spotui.ui.navigation.navigateSingleTop


@SuppressLint("UnusedMaterial3ScaffoldPaddingParameter")
@Composable
fun App() {
    val navController = rememberNavController()

    // Debug and beta builds: `danyfy-cli nav <route>` (see CliReceiver).
    LaunchedEffect(Unit) { com.music.spotui.cli.CliReceiver.nav.collect { r -> runCatching { navController.navigate(r) } } }
    // A page the onboarding asked for ("See the extensions").
    LaunchedEffect(Unit) {
        com.music.spotui.ui.screens.Setup.openAfter?.let { r -> com.music.spotui.ui.screens.Setup.openAfter = null; runCatching { navController.navigate(r) } }
    }

    // "See the extensions" in the dialog a download shows when no download extension is installed.
    LaunchedEffect(Unit) { com.music.spotui.ui.components.DownloadAsk.openRoute.collect { r -> runCatching { navController.navigateSingleTop(r) } } }

    UpdatePrompt()
    // The playlists at the top of the library, fetched ahead on Wi-Fi (see PagePrefetch).
    LaunchedEffect(Unit) { com.music.spotui.data.api.PagePrefetch.start() }

    // A collaborative-playlist invitation was opened (see InviteLinks): its playlist page offers "Join".
    val invite by com.music.spotui.data.api.InviteLinks.pending.collectAsState()
    LaunchedEffect(invite) {
        val i = invite?.takeIf { !it.opened } ?: return@LaunchedEffect
        com.danyfy.host.android.DanyFyRuntime.api.ready.first { it }
        i.opened = true
        navController.navigateSingleTop(com.music.spotui.ui.navigation.playlistRoute(i.playlistId))
    }

    // A Blend invitation was opened (see InviteLinks): who invites, and "Join", over the app.
    val blendLink by com.music.spotui.data.api.InviteLinks.blend.collectAsState()
    blendLink?.let { link ->
        com.music.spotui.ui.screens.BlendInviteSheet(link, navController) {
            if (com.music.spotui.data.api.InviteLinks.blend.value === link) com.music.spotui.data.api.InviteLinks.blend.value = null
        }
    }

    // Genius's explanations of the song playing, read while it starts: ready when the lyrics open.
    val geniusLang = com.music.spotui.ui.components.readerLanguage()
    val playingUri = com.music.spotui.di.SongPlayer.nowPlaying.value.uri
    LaunchedEffect(playingUri) {
        if (!playingUri.startsWith("spotify:track:")) return@LaunchedEffect
        kotlinx.coroutines.delay(2_000) // the song's own loads first
        val st = com.music.spotui.di.Graph.currentSongState
        com.music.spotui.data.api.GeniusMeaning.prefetch(playingUri.substringAfterLast(':'), st.title.value, st.singer.value, geniusLang)
    }
    // A shared link to a list / artist / podcast: its page, over whatever was open.
    val pageLink by com.music.spotui.data.api.InviteLinks.page.collectAsState()
    LaunchedEffect(pageLink) {
        val uri = pageLink ?: return@LaunchedEffect
        com.music.spotui.data.api.InviteLinks.page.value = null
        val id = uri.substringAfterLast(':')
        com.music.spotui.ui.navigation.PlayerSheet.close()
        runCatching {
            navController.navigateSingleTop(when (uri.split(':')[1]) {
                "playlist" -> com.music.spotui.ui.navigation.playlistRoute(id)
                "album" -> com.music.spotui.ui.navigation.albumRoute("", "", id)
                "artist" -> com.music.spotui.ui.navigation.artistRoute("artist", id)
                else -> com.music.spotui.ui.navigation.showRoute(id)
            })
        }
    }
    val shareTarget by com.music.spotui.ui.components.SpotifyCode.request.collectAsState()
    shareTarget?.let { t -> com.music.spotui.ui.components.SpotifyCodeSheet(t) { com.music.spotui.ui.components.SpotifyCode.request.value = null } }

    // The look (Settings > Display) switches the shell live. The nav host keeps one place in the
    // tree in both looks, so a switch keeps the back stack, the pages' state and the playback.
    val immersive = com.music.spotui.ui.navigation.isImmersive()
    val haze = com.music.spotui.ui.immersive.shell.rememberImmersiveHazeState()
    // Liquid Glass (Settings > Display): the pages record themselves for the glass to refract.
    // Not provided while it is off or unsupported, so nothing is recorded for no reader.
    val glassPage = com.music.spotui.ui.immersive.shell.rememberImmersiveBackdrop()
    val liquidGlass = immersive && com.music.spotui.ui.immersive.shell.rememberLiquidGlassActive()
    // Without it (Android 12+), the frost blurs the same recording, which follows page and tab
    // transitions frame by frame where Haze lagged behind.
    val frostPage = immersive && !liquidGlass && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S
    // The floating chrome's fold (iOS 26): pages scroll it through immersiveChromeScroll().
    val chrome = com.music.spotui.ui.immersive.shell.rememberImmersiveChromeState()
    androidx.compose.runtime.CompositionLocalProvider(
        com.music.spotui.ui.look.LocalReduceMotion provides com.music.spotui.ui.look.rememberReduceMotion(),
        com.music.spotui.ui.immersive.shell.LocalImmersiveHaze provides if (immersive) haze else null,
        com.music.spotui.ui.immersive.shell.LocalImmersiveBackdrop provides if (liquidGlass) glassPage else null,
        com.music.spotui.ui.immersive.shell.LocalImmersiveFrostPage provides if (frostPage) glassPage else null,
        com.music.spotui.ui.immersive.shell.LocalImmersiveChrome provides if (immersive) chrome else null,
    ) {
    // Large windows (tablets, foldables, DeX) and a phone on its side: Classic's tabs in a rail at
    // the side (at the bottom they took a third of a landscape phone's height); Immersive lays out
    // its own bar (ImmersiveBottomChrome). Portrait phones keep the bottom bars.
    val rail = com.music.spotui.ui.components.windowSize().navigationRail
    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
      androidx.compose.foundation.layout.Row(Modifier.fillMaxSize()) {
        // Before the Scaffold, in a group of its own: the nav host keeps its place when the
        // window grows or shrinks past the threshold (back stack and pages kept).
        if (rail && !immersive) com.music.spotui.ui.navigation.MainNavigationRail(navController)
        Scaffold(
            modifier = Modifier.weight(1f),
            bottomBar = {
                if (!immersive) MainBottomNavigation(navController)
            }
        ) {
            MyNavHost(
                navHostController = navController,
                // Immersive: each page marks its own list as what the glass bars blur (a source on
                // the whole host would hold the pages' own top bars too).
                modifier = if (immersive) Modifier.background(com.music.spotui.ui.immersive.Immersive.Page) else Modifier,
            )
        }
      }
        if (immersive) ImmersiveShell(navController)
        // Over the pages and the bottom bar: pulling it down shows them, already in place.
        else com.music.spotui.ui.navigation.PlayerOverlay(navController)
        // "Not interested" and its Undo, over the pages and the players.
        com.music.spotui.ui.components.HiddenSongUndo()
        // A sponsor read skipped in a podcast (SponsorBlock), and its Undo.
        com.music.spotui.podcast.SponsorSkipUndo()
        // Floating pill while an update downloads/pauses in the background and the popup is minimized.
        UpdateMinimizedOverlay()
    }
    }
}



/**
 * The Immersive look's floating chrome: the mini player capsule over the tab bar (both hidden
 * on the full-screen routes; folded into one row while a page scrolls down), and its player over
 * everything.
 */
@Composable
private fun ImmersiveShell(navController: androidx.navigation.NavHostController) {
    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
        com.music.spotui.ui.immersive.shell.ImmersiveBottomChrome(
            navController,
            miniPlayer = { m -> com.music.spotui.ui.immersive.player.ImmersiveMiniPlayer(m) },
            modifier = Modifier.align(androidx.compose.ui.Alignment.BottomCenter),
        )
        com.music.spotui.ui.immersive.player.ImmersivePlayerOverlay(navController)
    }
}

/** The update card is on screen: the donation reminder waits for another launch. */
private val updateCardOpen = mutableStateOf(false)

/**
 * The release the update card shows. The launch check fills it; so does the manual check in
 * Settings, which is why it is not private to [UpdatePrompt].
 */
internal val updateRelease = mutableStateOf<com.music.spotui.data.api.UpdateChecker.Release?>(null)

/** True when the user minimized the update popup so it keeps downloading cleanly in the background. */
internal val updateMinimized = mutableStateOf(false)

internal fun showUpdateRelease(release: com.music.spotui.data.api.UpdateChecker.Release) {
    updateRelease.value = release
    updateMinimized.value = false
}

/**
 * The donation reminder (see SupportReminder): a card a few seconds after launch, only
 * when due, signed in, and no update card is open. "No thanks" closes it for 2 weeks.
 */
@Composable
private fun SupportPrompt() {
    val context = androidx.compose.ui.platform.LocalContext.current
    var show by androidx.compose.runtime.remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(12_000)
        val signedIn = context.getSharedPreferences("danyfy_prefs", android.content.Context.MODE_PRIVATE).getBoolean("LoggedIn", false)
        show = signedIn && !updateCardOpen.value && com.music.spotui.data.api.SupportReminder.isDue(context)
    }
    if (!show) return
    val close = { com.music.spotui.data.api.SupportReminder.shown(context); show = false }
    SupportDialog(
        supporter = com.music.spotui.data.api.SupportReminder.level != com.music.spotui.data.api.SupportReminder.Level.NONE,
        onSupport = { close(); com.music.spotui.data.api.SupportReminder.open(context) },
        onSponsor = { close(); com.music.spotui.data.api.SupportReminder.openSponsors(context) },
        onDecline = close,
        onSupported = { level -> com.music.spotui.data.api.SupportReminder.setLevel(context, level); close() },
    )
}

/**
 * The reminder card: a request, or a thank-you for someone who already gave. "I've
 * supported" (on trust) asks once or monthly, and unlocks the supporter thank-yous.
 */
@Composable
private fun SupportDialog(supporter: Boolean, onSupport: () -> Unit, onSponsor: () -> Unit, onDecline: () -> Unit, onSupported: (com.music.spotui.data.api.SupportReminder.Level) -> Unit) {
    // The owner's reminder: no extension draws, listens or acts over it.
    com.music.spotui.extensions.ProtectedSurfaceEffect(com.danyfy.extensions.ProtectedSurface.SUPPORT)
    var choosing by androidx.compose.runtime.remember { mutableStateOf(false) }
    androidx.compose.ui.window.Dialog(onDismissRequest = onDecline) {
        androidx.compose.foundation.layout.Column(
            horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxWidth()
                .clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                .background(tone(0xFF242424))
                .padding(horizontal = 24.dp, vertical = 28.dp),
        ) {
            androidx.compose.foundation.Image(
                painter = androidx.compose.ui.res.painterResource(com.danyfy.engine.R.drawable.ic_launcher_foreground),
                contentDescription = null,
                modifier = Modifier.size(72.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(20.dp))
                    .background(tone(0xFF181818)),
            )
            androidx.compose.material3.Text(
                androidx.compose.ui.res.stringResource(if (supporter) com.danyfy.engine.R.string.supporter_thanks_title else com.danyfy.engine.R.string.support_title),
                color = AppText, fontFamily = com.music.spotui.ui.theme.AppSans,
                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, fontSize = 20.sp,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.padding(top = 18.dp),
            )
            androidx.compose.material3.Text(
                androidx.compose.ui.res.stringResource(if (supporter) com.danyfy.engine.R.string.supporter_thanks_body else com.danyfy.engine.R.string.support_body),
                color = AppText.copy(alpha = 0.8f),
                fontFamily = com.music.spotui.ui.theme.AppSans, fontSize = 14.sp, lineHeight = 20.sp,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.padding(top = 12.dp),
            )
            androidx.compose.foundation.layout.Box(
                contentAlignment = androidx.compose.ui.Alignment.Center,
                modifier = Modifier
                    .padding(top = 24.dp)
                    .fillMaxWidth()
                    .height(48.dp)
                    .pressable(0.96f, onClick = onSupport)
                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(50))
                    .background(com.music.spotui.ui.theme.AppAccent),
            ) {
                androidx.compose.material3.Text(
                    androidx.compose.ui.res.stringResource(if (supporter) com.danyfy.engine.R.string.support_again else com.danyfy.engine.R.string.support_action),
                    color = androidx.compose.ui.graphics.Color.Black, fontFamily = com.music.spotui.ui.theme.AppSans,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, fontSize = 16.sp,
                )
            }
            com.music.spotui.ui.components.GitHubSponsorButton(Modifier.padding(top = 10.dp), onClick = onSponsor)
            androidx.compose.material3.Text(
                androidx.compose.ui.res.stringResource(com.danyfy.engine.R.string.support_decline),
                color = AppText, fontFamily = com.music.spotui.ui.theme.AppSans,
                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, fontSize = 15.sp,
                modifier = Modifier.padding(top = 8.dp).pressable(0.96f, onClick = onDecline).padding(horizontal = 24.dp, vertical = 12.dp),
            )
            if (!supporter && com.music.spotui.data.api.SupportReminder.PERKS_ENABLED) {
                if (choosing) androidx.compose.foundation.layout.Column(
                    horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
                    modifier = Modifier.padding(top = 8.dp),
                ) { com.music.spotui.ui.components.SupportChoice(onChosen = onSupported) }
                else androidx.compose.material3.Text(
                    androidx.compose.ui.res.stringResource(com.danyfy.engine.R.string.supporter_i_supported),
                    color = AppText.copy(alpha = 0.6f), fontFamily = com.music.spotui.ui.theme.AppSans,
                    fontSize = 13.sp,
                    modifier = Modifier.pressable(0.96f) { choosing = true }.padding(horizontal = 24.dp, vertical = 8.dp),
                )
            }
        }
    }
}

/**
 * "New version" dialog: checked at launch and on every return to the app (off the UI thread), shown as soon as the answer is
 * known. "Later" hides it; Settings > About offers the update again.
 */
@Composable
private fun UpdatePrompt() {
    val context = androidx.compose.ui.platform.LocalContext.current
    var release by updateRelease
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.LaunchedEffect(owner) {
        // Each time the app comes to the foreground (the check itself skips when the last one is
        // under an hour old), then every 6 h while it stays open. Turned off in Settings: no
        // automatic check; the manual one there still asks.
        owner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (true) {
                if (com.music.spotui.data.preferences.AutoUpdateCheckPref.on) {
                    // The request runs on the IO dispatcher, nothing waits for it.
                    com.music.spotui.data.api.UpdateChecker.check(context)?.let { release = it }
                }
                kotlinx.coroutines.delay(com.music.spotui.data.api.UpdateChecker.PERIODIC_MS)
            }
        }
    }
    val updater = com.music.spotui.data.api.AppUpdater
    val state by updater.state.collectAsState()
    var minimized by updateMinimized
    androidx.compose.runtime.LaunchedEffect(state, release) {
        if (release == null && state != com.music.spotui.data.api.AppUpdater.State.Idle) {
            release = updater.currentRelease ?: com.music.spotui.data.api.UpdateChecker.known(context)
        }
        if (release == null || state == com.music.spotui.data.api.AppUpdater.State.Idle) {
            minimized = false
        }
        if (state is com.music.spotui.data.api.AppUpdater.State.NeedsPermission ||
            state is com.music.spotui.data.api.AppUpdater.State.Failed
        ) {
            minimized = false
        }
    }
    updateCardOpen.value = release != null && !minimized
    val r = release ?: return
    com.music.spotui.extensions.ProtectedSurfaceEffect(com.danyfy.extensions.ProtectedSurface.UPDATE)
    val start = { updater.startUpdate(context, r) }
    // Back from the "Install unknown apps" page with the switch on: carry on by itself.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    androidx.compose.runtime.DisposableEffect(lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME &&
                updater.state.value == com.music.spotui.data.api.AppUpdater.State.NeedsPermission &&
                updater.canInstall(context)) start()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    if (minimized) return
    val dismiss = {
        minimized = false
        updater.reset(context)
        com.music.spotui.data.api.UpdateChecker.dismiss(context, r)
        release = null
    }
    val cancelDownload = {
        minimized = false
        updater.reset(context)
        release = null
    }
    val byHand = (state as? com.music.spotui.data.api.AppUpdater.State.Failed)?.onlyByHand == true
    val minimize = { minimized = true }
    UpdateDialog(
        release = r,
        state = state,
        byHand = byHand,
        onUpdate = {
            when {
                state is com.music.spotui.data.api.AppUpdater.State.Downloading -> minimize()
                state is com.music.spotui.data.api.AppUpdater.State.Paused -> updater.resumeUpdate(context, r)
                state == com.music.spotui.data.api.AppUpdater.State.Installing -> minimize()
                // A release without an APK for this app, or one Android refused over it: its page.
                r.apkUrl.isBlank() || byHand -> {
                    minimized = false
                    updater.reset(context)
                    release = null
                    context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(r.pageUrl))
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                state is com.music.spotui.data.api.AppUpdater.State.ReadyToInstall ->
                    updater.launchPendingInstall(context)
                state == com.music.spotui.data.api.AppUpdater.State.NeedsPermission && !updater.canInstall(context) ->
                    updater.openInstallSettings(context)
                else -> start()
            }
        },
        onPause = { updater.pauseUpdate(context) },
        onResume = { updater.resumeUpdate(context, r) },
        onMinimize = minimize,
        onLater = {
            when (state) {
                is com.music.spotui.data.api.AppUpdater.State.Downloading,
                is com.music.spotui.data.api.AppUpdater.State.Paused,
                com.music.spotui.data.api.AppUpdater.State.Installing -> minimize()
                else -> dismiss()
            }
        },
        onCancelDownload = cancelDownload,
    )
}

private fun formatUpdateMb(bytes: Long): String {
    if (bytes <= 0L) return ""
    val mb = bytes.toDouble() / (1024.0 * 1024.0)
    return java.lang.String.format(java.util.Locale.getDefault(), "%.1f MB", mb)
}

private fun formatByteCounter(downloaded: Long, total: Long): String {
    val doneMb = formatUpdateMb(downloaded)
    val totalMb = formatUpdateMb(total)
    return when {
        downloaded > 0L && total > 0L -> "$doneMb / $totalMb"
        downloaded > 0L -> doneMb
        total > 0L -> totalMb
        else -> ""
    }
}

/** Floating background pill shown above the app while [updateMinimized] is active. */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.UpdateMinimizedOverlay() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val updater = com.music.spotui.data.api.AppUpdater
    val state by updater.state.collectAsState()
    val r by updateRelease
    val minimized by updateMinimized
    val show = minimized && r != null
    androidx.compose.animation.AnimatedVisibility(
        visible = show,
        enter = androidx.compose.animation.slideInVertically(
            animationSpec = androidx.compose.animation.core.spring(dampingRatio = 0.82f, stiffness = 520f),
            initialOffsetY = { -it },
        ) + androidx.compose.animation.fadeIn(),
        exit = androidx.compose.animation.slideOutVertically(
            animationSpec = androidx.compose.animation.core.spring(dampingRatio = 0.9f, stiffness = 620f),
            targetOffsetY = { -it },
        ) + androidx.compose.animation.fadeOut(),
        modifier = Modifier
            .align(androidx.compose.ui.Alignment.TopCenter)
            .statusBarsPadding()
            .padding(top = 8.dp, start = 16.dp, end = 16.dp),
    ) {
        val release = r ?: return@AnimatedVisibility
        val isDownloading = state is com.music.spotui.data.api.AppUpdater.State.Downloading
        val isPaused = state is com.music.spotui.data.api.AppUpdater.State.Paused
        val isReady = state is com.music.spotui.data.api.AppUpdater.State.ReadyToInstall
        val rawProgress = when (val s = state) {
            is com.music.spotui.data.api.AppUpdater.State.Downloading -> s.progress
            is com.music.spotui.data.api.AppUpdater.State.Paused -> s.progress
            is com.music.spotui.data.api.AppUpdater.State.ReadyToInstall -> 1f
            com.music.spotui.data.api.AppUpdater.State.Installing -> -1f
            else -> 0f
        }
        val smoothProgress by androidx.compose.animation.core.animateFloatAsState(
            targetValue = rawProgress.coerceIn(0f, 1f),
            animationSpec = androidx.compose.animation.core.spring(stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow),
            label = "pill_progress",
        )
        val pct = if (rawProgress >= 0f) (rawProgress * 100f).toInt().coerceIn(0, 100) else -1
        val subtitle = when (val s = state) {
            is com.music.spotui.data.api.AppUpdater.State.Downloading -> buildString {
                if (pct >= 0) append(context.getString(com.danyfy.engine.R.string.update_downloading_bg_pct, pct))
                else append(context.getString(com.danyfy.engine.R.string.update_downloading_bg_indeterminate))
                val bytesText = formatByteCounter(s.downloadedBytes, s.totalBytes)
                if (bytesText.isNotEmpty()) append(" • ").append(bytesText)
            }
            is com.music.spotui.data.api.AppUpdater.State.Paused -> buildString {
                if (pct >= 0) append(context.getString(com.danyfy.engine.R.string.update_paused, pct))
                else append(context.getString(com.danyfy.engine.R.string.update_paused_indeterminate))
                val bytesText = formatByteCounter(s.downloadedBytes, s.totalBytes)
                if (bytesText.isNotEmpty()) append(" • ").append(bytesText)
            }
            com.music.spotui.data.api.AppUpdater.State.Installing -> context.getString(com.danyfy.engine.R.string.update_installing)
            is com.music.spotui.data.api.AppUpdater.State.ReadyToInstall -> context.getString(com.danyfy.engine.R.string.update_pill_ready, release.version)
            else -> "DanyFy ${release.version}"
        }
        androidx.compose.foundation.layout.Column(
            modifier = Modifier
                .widthIn(max = 360.dp)
                .fillMaxWidth()
                .clip(androidx.compose.foundation.shape.RoundedCornerShape(22.dp))
                .background(tone(0xFF1A1C21).copy(alpha = 0.96f))
                .border(
                    1.dp,
                    androidx.compose.ui.graphics.Color.White.copy(alpha = 0.14f),
                    androidx.compose.foundation.shape.RoundedCornerShape(22.dp),
                )
                .pressable(0.97f) {
                    if (isReady) updater.launchPendingInstall(context)
                    else updateMinimized.value = false
                }
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            androidx.compose.foundation.layout.Row(
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                androidx.compose.foundation.layout.Box(
                    contentAlignment = androidx.compose.ui.Alignment.Center,
                    modifier = Modifier
                        .size(34.dp)
                        .clip(androidx.compose.foundation.shape.CircleShape)
                        .background(com.music.spotui.ui.theme.AppAccent.copy(alpha = 0.16f)),
                ) {
                    androidx.compose.material3.Icon(
                        imageVector = when {
                            isPaused -> Icons.Rounded.Pause
                            else -> Icons.Rounded.Download
                        },
                        contentDescription = null,
                        tint = com.music.spotui.ui.theme.AppAccent,
                        modifier = Modifier.size(18.dp),
                    )
                }
                androidx.compose.foundation.layout.Spacer(Modifier.width(10.dp))
                androidx.compose.foundation.layout.Column(modifier = Modifier.weight(1f)) {
                    androidx.compose.material3.Text(
                        text = "DanyFy ${release.version}",
                        color = AppText,
                        fontFamily = com.music.spotui.ui.theme.AppSans,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                        fontSize = 13.sp,
                        maxLines = 1,
                    )
                    androidx.compose.material3.Text(
                        text = subtitle,
                        color = AppText.copy(alpha = 0.72f),
                        fontFamily = com.music.spotui.ui.theme.AppSans,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                    )
                }
                if (isDownloading || isPaused) {
                    androidx.compose.foundation.layout.Spacer(Modifier.width(8.dp))
                    androidx.compose.foundation.layout.Box(
                        contentAlignment = androidx.compose.ui.Alignment.Center,
                        modifier = Modifier
                            .size(34.dp)
                            .clip(androidx.compose.foundation.shape.CircleShape)
                            .background(
                                if (isPaused) com.music.spotui.ui.theme.AppAccent
                                else androidx.compose.ui.graphics.Color.White.copy(alpha = 0.10f),
                            )
                            .pressable(0.90f) {
                                if (isPaused) updater.resumeUpdate(context, release)
                                else updater.pauseUpdate(context)
                            },
                    ) {
                        androidx.compose.material3.Icon(
                            imageVector = if (isPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                            contentDescription = androidx.compose.ui.res.stringResource(
                                if (isPaused) com.danyfy.engine.R.string.update_resume else com.danyfy.engine.R.string.update_pause,
                            ),
                            tint = if (isPaused) androidx.compose.ui.graphics.Color.Black else AppText,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
            if (isDownloading || isPaused || state == com.music.spotui.data.api.AppUpdater.State.Installing) {
                val trackMod = Modifier
                    .padding(top = 8.dp)
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(50))
                if (rawProgress < 0f && !isPaused) {
                    androidx.compose.material3.LinearProgressIndicator(
                        modifier = trackMod,
                        color = com.music.spotui.ui.theme.AppAccent,
                        trackColor = AppText.copy(alpha = 0.12f),
                    )
                } else {
                    androidx.compose.material3.LinearProgressIndicator(
                        progress = { smoothProgress },
                        modifier = trackMod,
                        color = if (isPaused) com.music.spotui.ui.theme.AppAccent.copy(alpha = 0.65f) else com.music.spotui.ui.theme.AppAccent,
                        trackColor = AppText.copy(alpha = 0.12f),
                        drawStopIndicator = {},
                    )
                }
            }
        }
    }
}

/** The update card, in the app's own clean dark glass-accent aesthetic, with background pause/resume & minimize. */
@Composable
private fun UpdateDialog(
    release: com.music.spotui.data.api.UpdateChecker.Release,
    state: com.music.spotui.data.api.AppUpdater.State,
    byHand: Boolean,
    onUpdate: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onMinimize: () -> Unit,
    onLater: () -> Unit,
    onCancelDownload: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val res = context.resources
    val isDownloading = state is com.music.spotui.data.api.AppUpdater.State.Downloading
    val isPaused = state is com.music.spotui.data.api.AppUpdater.State.Paused
    val isInstalling = state == com.music.spotui.data.api.AppUpdater.State.Installing
    val isFailed = state is com.music.spotui.data.api.AppUpdater.State.Failed
    val isNeedsPerm = state == com.music.spotui.data.api.AppUpdater.State.NeedsPermission
    val rawProgress: Float? = when (state) {
        is com.music.spotui.data.api.AppUpdater.State.Downloading -> state.progress
        is com.music.spotui.data.api.AppUpdater.State.Paused -> state.progress
        com.music.spotui.data.api.AppUpdater.State.Installing -> -1f
        is com.music.spotui.data.api.AppUpdater.State.ReadyToInstall -> 1f
        else -> null
    }
    val smoothProgress by androidx.compose.animation.core.animateFloatAsState(
        targetValue = (rawProgress ?: 0f).coerceIn(0f, 1f),
        animationSpec = androidx.compose.animation.core.spring(stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow),
        label = "dialog_progress",
    )
    val bytesCounter = when (state) {
        is com.music.spotui.data.api.AppUpdater.State.Downloading -> formatByteCounter(state.downloadedBytes, state.totalBytes)
        is com.music.spotui.data.api.AppUpdater.State.Paused -> formatByteCounter(state.downloadedBytes, state.totalBytes)
        else -> ""
    }
    val statusText: String? = when (state) {
        is com.music.spotui.data.api.AppUpdater.State.Downloading -> {
            val pct = (state.progress * 100f).toInt().coerceIn(0, 100)
            if (state.progress >= 0f) res.getString(com.danyfy.engine.R.string.update_downloading_bg, pct)
            else res.getString(com.danyfy.engine.R.string.update_downloading_bg_indeterminate)
        }
        is com.music.spotui.data.api.AppUpdater.State.Paused -> {
            val pct = (state.progress * 100f).toInt().coerceIn(0, 100)
            if (state.progress >= 0f) res.getString(com.danyfy.engine.R.string.update_paused, pct)
            else res.getString(com.danyfy.engine.R.string.update_paused_indeterminate)
        }
        com.music.spotui.data.api.AppUpdater.State.Installing -> res.getString(com.danyfy.engine.R.string.update_installing)
        is com.music.spotui.data.api.AppUpdater.State.ReadyToInstall -> res.getString(com.danyfy.engine.R.string.update_ready)
        com.music.spotui.data.api.AppUpdater.State.NeedsPermission -> res.getString(com.danyfy.engine.R.string.update_needs_permission)
        is com.music.spotui.data.api.AppUpdater.State.Failed ->
            if (state.onlyByHand) state.message else res.getString(com.danyfy.engine.R.string.update_failed, state.message)
        com.music.spotui.data.api.AppUpdater.State.Idle -> null
    }
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onLater,
        properties = androidx.compose.ui.window.DialogProperties(dismissOnClickOutside = false),
    ) {
        androidx.compose.foundation.layout.Column(
            horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxWidth()
                .clip(androidx.compose.foundation.shape.RoundedCornerShape(24.dp))
                .background(
                    androidx.compose.ui.graphics.Brush.verticalGradient(
                        listOf(tone(0xFF21262D), tone(0xFF17181C)),
                    ),
                )
                .border(
                    1.dp,
                    androidx.compose.ui.graphics.Color.White.copy(alpha = 0.11f),
                    androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
                )
                .padding(horizontal = 22.dp, vertical = 24.dp),
        ) {
            androidx.compose.foundation.layout.Row(
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                androidx.compose.foundation.Image(
                    painter = androidx.compose.ui.res.painterResource(com.danyfy.engine.R.drawable.ic_launcher_foreground),
                    contentDescription = null,
                    modifier = Modifier
                        .size(54.dp)
                        .clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                        .background(tone(0xFF121316))
                        .border(
                            1.dp,
                            com.music.spotui.ui.theme.AppAccent.copy(alpha = 0.28f),
                            androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                        ),
                )
                androidx.compose.foundation.layout.Spacer(Modifier.width(14.dp))
                androidx.compose.foundation.layout.Column(modifier = Modifier.weight(1f)) {
                    androidx.compose.material3.Text(
                        text = androidx.compose.ui.res.stringResource(com.danyfy.engine.R.string.main_update_available),
                        color = AppText,
                        fontFamily = com.music.spotui.ui.theme.AppSans,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                        fontSize = 18.sp,
                    )
                    androidx.compose.foundation.layout.Spacer(Modifier.height(4.dp))
                    androidx.compose.foundation.layout.Box(
                        modifier = Modifier
                            .clip(androidx.compose.foundation.shape.RoundedCornerShape(50))
                            .background(com.music.spotui.ui.theme.AppAccent.copy(alpha = 0.16f))
                            .padding(horizontal = 10.dp, vertical = 3.dp),
                    ) {
                        androidx.compose.material3.Text(
                            text = "DanyFy ${release.version}",
                            color = com.music.spotui.ui.theme.AppAccent,
                            fontFamily = com.music.spotui.ui.theme.AppSans,
                            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                            fontSize = 12.sp,
                        )
                    }
                }
            }

            // What's new release highlights inside a clean structured card.
            if (release.notes.isNotBlank()) {
                val lines = androidx.compose.runtime.remember(release.notes) {
                    release.notes.lines().map { it.trim() }.filter { it.isNotEmpty() }
                }
                androidx.compose.foundation.layout.Column(
                    modifier = Modifier
                        .padding(top = 16.dp)
                        .fillMaxWidth()
                        .clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                        .background(tone(0xFF111215))
                        .border(
                            1.dp,
                            androidx.compose.ui.graphics.Color.White.copy(alpha = 0.06f),
                            androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                        )
                        .padding(14.dp),
                ) {
                    androidx.compose.material3.Text(
                        text = androidx.compose.ui.res.stringResource(com.danyfy.engine.R.string.update_whats_new).uppercase(),
                        color = AppText.copy(alpha = 0.52f),
                        fontFamily = com.music.spotui.ui.theme.AppSans,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                        fontSize = 11.sp,
                        letterSpacing = 0.8.sp,
                    )
                    androidx.compose.foundation.layout.Spacer(Modifier.height(8.dp))
                    androidx.compose.foundation.layout.Column(
                        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 200.dp)
                            .verticalScroll(androidx.compose.foundation.rememberScrollState()),
                    ) {
                        lines.forEach { raw ->
                            val isBullet = raw.startsWith("- ") || raw.startsWith("* ") || raw.startsWith("• ")
                            val clean = if (isBullet) raw.drop(2).trimStart() else raw
                            androidx.compose.foundation.layout.Row(
                                verticalAlignment = androidx.compose.ui.Alignment.Top,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                if (isBullet) {
                                    androidx.compose.foundation.layout.Box(
                                        modifier = Modifier
                                            .padding(top = 7.dp, end = 8.dp)
                                            .size(5.dp)
                                            .clip(androidx.compose.foundation.shape.CircleShape)
                                            .background(com.music.spotui.ui.theme.AppAccent),
                                    )
                                }
                                androidx.compose.material3.Text(
                                    text = clean,
                                    color = AppText.copy(alpha = 0.86f),
                                    fontFamily = com.music.spotui.ui.theme.AppSans,
                                    fontSize = 13.5.sp,
                                    lineHeight = 19.sp,
                                )
                            }
                        }
                    }
                }
            }

            // Live status & progress card.
            if (statusText != null || rawProgress != null) {
                val cardBg = if (isFailed) androidx.compose.ui.graphics.Color(0xFF2B181A) else tone(0xFF111215)
                val cardBorder = if (isFailed) androidx.compose.ui.graphics.Color(0xFFCF6679).copy(alpha = 0.35f)
                else androidx.compose.ui.graphics.Color.White.copy(alpha = 0.08f)
                androidx.compose.foundation.layout.Column(
                    modifier = Modifier
                        .padding(top = 14.dp)
                        .fillMaxWidth()
                        .clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                        .background(cardBg)
                        .border(1.dp, cardBorder, androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                        .padding(14.dp),
                ) {
                    androidx.compose.foundation.layout.Row(
                        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween,
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        androidx.compose.material3.Text(
                            text = statusText.orEmpty(),
                            color = if (isFailed) androidx.compose.ui.graphics.Color(0xFFFF8A95) else AppText.copy(alpha = 0.92f),
                            fontFamily = com.music.spotui.ui.theme.AppSans,
                            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                            fontSize = 13.sp,
                            modifier = Modifier.weight(1f),
                        )
                        if (bytesCounter.isNotEmpty()) {
                            androidx.compose.material3.Text(
                                text = bytesCounter,
                                color = AppText.copy(alpha = 0.62f),
                                fontFamily = com.music.spotui.ui.theme.AppSans,
                                fontSize = 12.sp,
                            )
                        }
                    }
                    if (rawProgress != null) {
                        val bar = Modifier
                            .padding(top = 10.dp)
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(androidx.compose.foundation.shape.RoundedCornerShape(50))
                        if (rawProgress < 0f && !isPaused) {
                            androidx.compose.material3.LinearProgressIndicator(
                                modifier = bar,
                                color = com.music.spotui.ui.theme.AppAccent,
                                trackColor = AppText.copy(alpha = 0.14f),
                            )
                        } else {
                            androidx.compose.material3.LinearProgressIndicator(
                                progress = { smoothProgress },
                                modifier = bar,
                                color = if (isPaused) com.music.spotui.ui.theme.AppAccent.copy(alpha = 0.65f) else com.music.spotui.ui.theme.AppAccent,
                                trackColor = AppText.copy(alpha = 0.14f),
                                drawStopIndicator = {},
                            )
                        }
                    }
                    if (isDownloading) {
                        androidx.compose.material3.Text(
                            text = androidx.compose.ui.res.stringResource(com.danyfy.engine.R.string.update_downloading_bg_hint),
                            color = AppText.copy(alpha = 0.64f),
                            fontFamily = com.music.spotui.ui.theme.AppSans,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    } else if (isPaused) {
                        androidx.compose.material3.Text(
                            text = androidx.compose.ui.res.stringResource(com.danyfy.engine.R.string.update_paused_hint),
                            color = AppText.copy(alpha = 0.64f),
                            fontFamily = com.music.spotui.ui.theme.AppSans,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                }
            } else {
                androidx.compose.material3.Text(
                    text = androidx.compose.ui.res.stringResource(com.danyfy.engine.R.string.update_idle_bg_hint),
                    color = AppText.copy(alpha = 0.62f),
                    fontFamily = com.music.spotui.ui.theme.AppSans,
                    fontSize = 12.5.sp,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }

            // Primary action buttons.
            if (isDownloading || isPaused) {
                androidx.compose.foundation.layout.Row(
                    horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(top = 18.dp).fillMaxWidth(),
                ) {
                    val leftAccent = isPaused
                    androidx.compose.foundation.layout.Row(
                        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp)
                            .pressable(0.95f) { if (isPaused) onResume() else onPause() }
                            .clip(androidx.compose.foundation.shape.RoundedCornerShape(50))
                            .background(if (leftAccent) com.music.spotui.ui.theme.AppAccent else tone(0xFF282A30))
                            .then(
                                if (leftAccent) Modifier
                                else Modifier.border(
                                    1.dp,
                                    androidx.compose.ui.graphics.Color.White.copy(alpha = 0.14f),
                                    androidx.compose.foundation.shape.RoundedCornerShape(50),
                                ),
                            ),
                    ) {
                        androidx.compose.material3.Icon(
                            imageVector = if (isPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                            contentDescription = null,
                            tint = if (leftAccent) androidx.compose.ui.graphics.Color.Black else AppText,
                            modifier = Modifier.size(18.dp),
                        )
                        androidx.compose.foundation.layout.Spacer(Modifier.width(6.dp))
                        androidx.compose.material3.Text(
                            text = androidx.compose.ui.res.stringResource(
                                if (isPaused) com.danyfy.engine.R.string.update_resume else com.danyfy.engine.R.string.update_pause,
                            ),
                            color = if (leftAccent) androidx.compose.ui.graphics.Color.Black else AppText,
                            fontFamily = com.music.spotui.ui.theme.AppSans,
                            fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                            fontSize = 14.5.sp,
                        )
                    }
                    val rightAccent = isDownloading
                    androidx.compose.foundation.layout.Row(
                        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp)
                            .pressable(0.95f, onClick = onMinimize)
                            .clip(androidx.compose.foundation.shape.RoundedCornerShape(50))
                            .background(if (rightAccent) com.music.spotui.ui.theme.AppAccent else tone(0xFF282A30))
                            .then(
                                if (rightAccent) Modifier
                                else Modifier.border(
                                    1.dp,
                                    androidx.compose.ui.graphics.Color.White.copy(alpha = 0.14f),
                                    androidx.compose.foundation.shape.RoundedCornerShape(50),
                                ),
                            ),
                    ) {
                        androidx.compose.material3.Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = null,
                            tint = if (rightAccent) androidx.compose.ui.graphics.Color.Black else AppText,
                            modifier = Modifier.size(18.dp),
                        )
                        androidx.compose.foundation.layout.Spacer(Modifier.width(4.dp))
                        androidx.compose.material3.Text(
                            text = androidx.compose.ui.res.stringResource(com.danyfy.engine.R.string.update_minimize),
                            color = if (rightAccent) androidx.compose.ui.graphics.Color.Black else AppText,
                            fontFamily = com.music.spotui.ui.theme.AppSans,
                            fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                            fontSize = 14.5.sp,
                        )
                    }
                }
                androidx.compose.material3.Text(
                    text = androidx.compose.ui.res.stringResource(com.danyfy.engine.R.string.update_cancel_download),
                    color = AppText.copy(alpha = 0.66f),
                    fontFamily = com.music.spotui.ui.theme.AppSans,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                    fontSize = 13.5.sp,
                    modifier = Modifier
                        .padding(top = 10.dp)
                        .pressable(0.95f, onClick = onCancelDownload)
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                )
            } else {
                val primaryLabel = res.getString(
                    when {
                        isInstalling -> com.danyfy.engine.R.string.update_minimize
                        isNeedsPerm -> com.danyfy.engine.R.string.update_allow
                        isFailed && byHand -> com.danyfy.engine.R.string.sys_update_open_page
                        isFailed -> com.danyfy.engine.R.string.update_retry
                        else -> com.danyfy.engine.R.string.version_sunsetting_dialog_cta_update
                    },
                )
                androidx.compose.foundation.layout.Box(
                    contentAlignment = androidx.compose.ui.Alignment.Center,
                    modifier = Modifier
                        .padding(top = 18.dp)
                        .fillMaxWidth()
                        .height(48.dp)
                        .pressable(0.96f, onClick = if (isInstalling) onMinimize else onUpdate)
                        .clip(androidx.compose.foundation.shape.RoundedCornerShape(50))
                        .background(com.music.spotui.ui.theme.AppAccent),
                ) {
                    androidx.compose.material3.Text(
                        text = primaryLabel,
                        color = androidx.compose.ui.graphics.Color.Black,
                        fontFamily = com.music.spotui.ui.theme.AppSans,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                        fontSize = 15.5.sp,
                    )
                }
                if (!isInstalling) {
                    androidx.compose.material3.Text(
                        text = androidx.compose.ui.res.stringResource(com.danyfy.engine.R.string.age_assurance_intro_cta_not_now),
                        color = AppText.copy(alpha = 0.78f),
                        fontFamily = com.music.spotui.ui.theme.AppSans,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                        fontSize = 14.5.sp,
                        modifier = Modifier
                            .padding(top = 8.dp)
                            .pressable(0.96f, onClick = onLater)
                            .padding(horizontal = 24.dp, vertical = 10.dp),
                    )
                }
            }
        }
    }
}
