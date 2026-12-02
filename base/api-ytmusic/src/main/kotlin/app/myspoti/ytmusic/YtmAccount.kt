/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.ytmusic

import app.myspoti.api.account.SignedOut
import app.myspoti.api.sync.ListenSyncHost
import app.myspoti.api.sync.TrackIdResolver
import app.myspoti.web.PageBridge
import app.myspoti.web.PageHost
import app.myspoti.web.SessionCookies
import app.myspoti.web.WebListenSync
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/**
 * YouTube Music as the user's account provider, on one hidden page ([host], with [cookies], the
 * session the user signed in to in a WebView of the official site): the page and its script, the
 * web app's API on that session, the library read, the metadata, and the listen sync.
 */
class YtmAccount(
    val host: PageHost,
    private val cookies: SessionCookies,
    http: OkHttpClient,
    scope: CoroutineScope,
    language: () -> String = { "en" },
    country: () -> String = { "US" },
) {
    val bridge = PageBridge(host, YtmPage.SCRIPT, scope)
    val page = YtmPage(host, bridge, scope)
    val api = InnerTube(
        http, cookies = { cookies.header(Ytm.ORIGIN) },
        clientVersion = { page.pageInfo("clientVersion") ?: InnerTube.DEFAULT_CLIENT_VERSION },
        language = { page.pageInfo("hl") ?: language() }, country = { page.pageInfo("gl") ?: country() },
    )
    val library = YtmLibrary(api)
    val metadata = YtmMetadata(api)

    private val _signedIn = MutableStateFlow(false)
    /** The session holds a signed-in account (its auth cookie), as last read ([refreshSignIn]). */
    val signedIn: StateFlow<Boolean> = _signedIn

    private val _availability = MutableStateFlow(YtmAvailability.UNKNOWN)
    /** Last known regional/service availability of YouTube Music for the current connection. */
    val availability: StateFlow<YtmAvailability> = _availability

    init {
        scope.launch {
            page.bridge.info.collect { info ->
                if (info != null && !page.available) _availability.value = YtmAvailability.UNAVAILABLE_IN_REGION
            }
        }
    }

    /** Reads the session's cookies again: true when an account is signed in. */
    suspend fun refreshSignIn(): Boolean = Ytm.signedIn(cookies.header(Ytm.ORIGIN)).also {
        _signedIn.value = it
        if (!it) _availability.value = YtmAvailability.UNKNOWN
    }

    /** Probes whether YouTube Music responds cleanly for this session and region. */
    suspend fun probeAvailability(): YtmAvailability {
        if (!refreshSignIn()) return YtmAvailability.UNKNOWN
        if (!page.available) {
            _availability.value = YtmAvailability.UNAVAILABLE_IN_REGION
            return YtmAvailability.UNAVAILABLE_IN_REGION
        }
        return try {
            api.browse(YtmLibrary.LIKED_PLAYLISTS)
            _availability.value = YtmAvailability.AVAILABLE
            YtmAvailability.AVAILABLE
        } catch (e: CancellationException) {
            throw e
        } catch (_: YtmUnavailableException) {
            _availability.value = YtmAvailability.UNAVAILABLE_IN_REGION
            YtmAvailability.UNAVAILABLE_IN_REGION
        } catch (_: SignedOut) {
            _signedIn.value = false
            _availability.value = YtmAvailability.UNKNOWN
            YtmAvailability.UNKNOWN
        } catch (_: Throwable) {
            _availability.value = YtmAvailability.ERROR
            YtmAvailability.ERROR
        }
    }

    /** Updates availability from live API outcomes without forcing an extra probe. */
    fun noteApiSuccess() { _availability.value = YtmAvailability.AVAILABLE }

    fun noteApiError(error: Throwable) {
        when (error) {
            is YtmUnavailableException -> _availability.value = YtmAvailability.UNAVAILABLE_IN_REGION
            is SignedOut -> { _signedIn.value = false; _availability.value = YtmAvailability.UNKNOWN }
            else -> _availability.value = YtmAvailability.ERROR
        }
    }

    /** Loads the web app's home in the hidden page (nothing plays there until the sync asks). */
    suspend fun open() = host.navigate(Ytm.HOME_URL)

    /** Signs out: the session's cookies are deleted, the page is loaded again signed out. */
    suspend fun signOut() {
        cookies.clear()
        _signedIn.value = false
        _availability.value = YtmAvailability.UNKNOWN
        host.navigate(Ytm.HOME_URL)
    }

    /** The listen sync on this page (see [WebListenSync]). */
    fun listenSync(syncHost: ListenSyncHost, scope: CoroutineScope, clock: () -> Long, resolver: TrackIdResolver = TrackIdResolver.KnownIds) =
        WebListenSync(Ytm.PROVIDER, page, syncHost, scope, clock, Ytm::isVideoId, resolver)
}
