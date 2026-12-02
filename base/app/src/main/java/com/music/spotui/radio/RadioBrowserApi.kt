package com.music.spotui.radio

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * One station, as the public radio-browser.info directory (https://www.radio-browser.info,
 * API at https://api.radio-browser.info) describes it. Only the fields this module actually
 * shows are kept; the server sends many more.
 */
data class RadioStation(
    val stationUuid: String,
    val name: String,
    val streamUrl: String,
    val homepage: String,
    val favicon: String,
    val tags: List<String>,
    val country: String,
    val countryCode: String,
    val language: String,
    val codec: String,
    val bitrateKbps: Int,
    val votes: Int,
    val clickCount: Int,
    val lastCheckOk: Boolean,
    /** An HLS (.m3u8) stream: the player is told so, as its address does not always end in .m3u8. */
    val hls: Boolean = false,
)

data class RadioTag(val name: String, val stationCount: Int)

/**
 * A search's answer: the stations the app plays, and how many more matched that it cannot (an
 * unencrypted stream, see [RadioBrowserApi.playable]). Without that count a station listed
 * on the directory's site looked missing (BUG-40).
 */
data class RadioResults(val stations: List<RadioStation>, val unplayable: Int)

/**
 * A thin client for the radio-browser.info directory: a free, community-run index of public
 * internet radio streams (no account, no key). This module is the only place in the app that
 * talks to it, so it stays easy to replace or remove.
 *
 * The directory has no single server: a pool of community-hosted mirrors answers under
 * `all.api.radio-browser.info` (round-robin DNS). Resolving a hostname needs no extra
 * permission the app doesn't already have (INTERNET is granted), so the mirror list is read
 * once, shuffled, and tried in order; the first one that answers is kept for the session.
 */
object RadioBrowserApi {
    private const val DISCOVERY_HOST = "all.api.radio-browser.info"
    private const val MIRROR_SUFFIX = ".api.radio-browser.info"
    /** Used only if the DNS discovery above fails (a captive portal, a DNS block, …). */
    private val FALLBACK_HOSTS = listOf(
        "https://de1.api.radio-browser.info",
        "https://de2.api.radio-browser.info",
    )
    private const val CURATED_PREFIX = "curated-"
    private const val USER_AGENT = "Myspoti/1.0 (Live Radio module; +https://github.com/kota-zo/myspoti)"
    private val UUID = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
    private val SPACE_RE = Regex("\\s+")

    /**
     * Common country names/aliases whose official RadioBrowser country name differs
     * (e.g. "Moldova" -> "The Republic Of Moldova", "USA" -> "The United States Of America").
     */
    private val COUNTRY_ALIASES = mapOf(
        "usa" to "US",
        "us" to "US",
        "u.s." to "US",
        "u.s.a." to "US",
        "america" to "US",
        "united states" to "US",
        "united states of america" to "US",
        "the united states of america" to "US",
        "uk" to "GB",
        "u.k." to "GB",
        "gb" to "GB",
        "britain" to "GB",
        "great britain" to "GB",
        "england" to "GB",
        "united kingdom" to "GB",
        "the united kingdom of great britain and northern ireland" to "GB",
        "uae" to "AE",
        "united arab emirates" to "AE",
        "the united arab emirates" to "AE",
        "moldova" to "MD",
        "moldavia" to "MD",
        "republic of moldova" to "MD",
        "the republic of moldova" to "MD",
        "russia" to "RU",
        "russian federation" to "RU",
        "the russian federation" to "RU",
        "south korea" to "KR",
        "korea" to "KR",
        "republic of korea" to "KR",
        "the republic of korea" to "KR",
        "north korea" to "KP",
        "democratic peoples republic of korea" to "KP",
        "the democratic peoples republic of korea" to "KP",
        "serbia" to "RS",
        "srbija" to "RS",
        "bosnia" to "BA",
        "bosnia and herzegovina" to "BA",
        "macedonia" to "MK",
        "north macedonia" to "MK",
        "republic of north macedonia" to "MK",
        "czechia" to "CZ",
        "czech republic" to "CZ",
    )

    private val localeCountryIndex: Map<String, String> by lazy {
        val map = HashMap<String, String>(512)
        val locales = listOf(java.util.Locale.ENGLISH, java.util.Locale.getDefault()).distinct()
        for (iso in java.util.Locale.getISOCountries()) {
            val countryLocale = java.util.Locale.Builder().setRegion(iso).build()
            for (loc in locales) {
                val name = countryLocale.getDisplayCountry(loc).trim().lowercase().replace(SPACE_RE, " ")
                if (name.isNotEmpty()) map.putIfAbsent(name, iso)
            }
        }
        map
    }

    /** Resolves common/localized country queries (like "Moldova" or "The Republic Of Moldova") to an ISO 3166-1 alpha-2 code. */
    internal fun resolveCountryIso(query: String): String? {
        val norm = query.trim().lowercase().replace(SPACE_RE, " ")
        if (norm.isEmpty()) return null
        return COUNTRY_ALIASES[norm] ?: localeCountryIndex[norm]
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val http by lazy { OkHttpClient.Builder().callTimeout(12, TimeUnit.SECONDS).build() }

    @Volatile private var resolvedHost: String? = null
    private val hostLock = Any()

    private suspend fun candidateHosts(): List<String> = withContext(Dispatchers.IO) {
        synchronized(hostLock) {
            val ordered = LinkedHashSet<String>()
            resolvedHost?.let(ordered::add)
            val discovered = runCatching { java.net.InetAddress.getAllByName(DISCOVERY_HOST) }
                .getOrNull()
                ?.mapNotNull { addr ->
                    val canonical = addr.canonicalHostName.trimEnd('.')
                    if (canonical.endsWith(MIRROR_SUFFIX) && canonical != addr.hostAddress) "https://$canonical" else null
                }
                ?.distinct()?.shuffled()
                .orEmpty()
            ordered.addAll(discovered)
            ordered.addAll(FALLBACK_HOSTS)
            val list = ordered.toList()
            if (resolvedHost == null && list.isNotEmpty()) resolvedHost = list.first()
            list
        }
    }

    /** A mirror turned out unreachable: drops it if it still matches so the next call tries another. */
    private fun forgetHost(failed: String) {
        synchronized(hostLock) {
            if (resolvedHost == failed) resolvedHost = null
        }
    }

    /**
     * Stations matching [query] (name search, plus country lookup via ISO code or `/bycountry/` when
     * no [tag] is active) and/or [tag]; [limit] at most, ordered by vote count (or requested [order]).
     * Throws an [java.io.IOException] when no mirror of the directory answers.
     */
    private val NOISE_TAGS = setOf(
        "music", "música", "radio", "fm", "am", "estación", "local", "moi merino",
        "western-europe", "south-america", "central-america", "north-america",
        "norteamérica", "latinoamérica", "europe", "asia", "africa",
        "public radio", "community radio",
    )

    private fun isNoiseTag(tag: String): Boolean {
        val norm = tag.trim().lowercase()
        if (norm.length <= 2) return true
        if (norm in NOISE_TAGS) return true
        return resolveCountryIso(norm) != null
    }

    private fun containsWord(text: String, word: String): Boolean {
        var from = 0
        while (true) {
            val idx = text.indexOf(word, from)
            if (idx < 0) return false
            val startOk = idx == 0 || !text[idx - 1].isLetterOrDigit()
            val end = idx + word.length
            val endOk = end == text.length || !text[end].isLetterOrDigit()
            if (startOk && endOk) return true
            from = idx + 1
        }
    }

    internal fun popularityScore(station: RadioStation): Double {
        val v = kotlin.math.ln(1.0 + station.votes.coerceAtLeast(0))
        val c = kotlin.math.ln(1.0 + station.clickCount.coerceAtLeast(0))
        val art = when {
            station.favicon.startsWith("https://", ignoreCase = true) -> 0.6
            station.favicon.isNotBlank() -> 0.2
            else -> 0.0
        }
        val br = if (station.bitrateKbps >= 96) 0.3 else 0.0
        val sec = if (station.streamUrl.startsWith("https://", ignoreCase = true)) 0.2 else 0.0
        return v + 1.35 * c + art + br + sec
    }

    /**
     * Ranks stations by stream health, search-name relevance (for non-country queries), combined
     * popularity (`votes` + live `clickCount` + artwork/bitrate quality), and pushes duplicate streams
     * for the same station name + country behind distinct stations.
     */
    internal fun rankStations(
        list: List<RadioStation>,
        query: String = "",
        countryMode: Boolean = false,
    ): List<RadioStation> {
        val q = query.trim().lowercase()
        fun matchTier(name: String): Int {
            if (q.isEmpty() || countryMode) return 0
            val n = name.trim().lowercase()
            return when {
                n == q -> 3
                n.startsWith(q) -> 2
                containsWord(n, q) -> 1
                else -> 0
            }
        }
        val sorted = list.sortedWith(
            compareByDescending<RadioStation> { it.lastCheckOk }
                .thenByDescending { matchTier(it.name) }
                .thenByDescending { popularityScore(it) }
                .thenByDescending { it.votes }
                .thenByDescending { it.clickCount },
        )
        val seenNames = HashSet<String>(sorted.size)
        val primary = ArrayList<RadioStation>(sorted.size)
        val duplicates = ArrayList<RadioStation>()
        for (s in sorted) {
            val key = "${s.name.trim().lowercase()}|${s.countryCode.trim().uppercase()}"
            if (s.name.isBlank() || seenNames.add(key)) primary.add(s) else duplicates.add(s)
        }
        return primary + duplicates
    }

    suspend fun search(
        query: String = "",
        tag: String = "",
        limit: Int = 120,
        order: String = "votes",
    ): RadioResults = withContext(Dispatchers.IO) {
        val q = query.trim()
        val t = tag.trim()
        val params = buildString {
            append("hidebroken=true&limit=${limit * 2}&order=${enc(order)}&reverse=true")
            if (q.isNotBlank()) append("&name=${enc(q)}")
            if (t.isNotBlank()) append("&tag=${enc(t)}")
        }
        coroutineScope {
            val byNameDeferred = async { runCatching { getArray("/json/stations/search?$params") } }
            val iso = if (q.isNotBlank() && t.isBlank()) resolveCountryIso(q) else null
            // Country searches query by ISO code exact (handles "Moldova" -> "MD" / "USA" -> "US") or
            // /bycountry/ substring match when no exact country alias matched.
            val byCountryDeferred = if (t.isBlank() && (iso != null || q.length >= 3)) {
                async {
                    runCatching {
                        val path = if (iso != null) {
                            "/json/stations/bycountrycodeexact/${encPath(iso)}?hidebroken=true&limit=$limit&order=${enc(order)}&reverse=true"
                        } else {
                            "/json/stations/bycountry/${encPath(q)}?hidebroken=true&limit=$limit&order=${enc(order)}&reverse=true"
                        }
                        getArray(path)
                    }
                }
            } else null

            val byNameRes = byNameDeferred.await()
            val byCountryRes = byCountryDeferred?.await()
            if (byNameRes.isFailure && (byCountryRes == null || byCountryRes.isFailure)) {
                throw byNameRes.exceptionOrNull()!!
            }
            mergeResults(
                primary = byNameRes.getOrNull(),
                secondary = byCountryRes?.getOrNull(),
                limit = limit,
                sortByVotes = order == "votes",
                query = q,
                countryMode = iso != null,
            )
        }
    }

    /**
     * Merges [primary] and [secondary] directory lists, deduplicating by `stationuuid` (falling back
     * to stream URL) and counting unique unplayable entries. When [sortByVotes] is true, ranks results
     * via [rankStations] by health, relevance, and combined votes + listener activity.
     */
    internal fun mergeResults(
        primary: JsonArray?,
        secondary: JsonArray?,
        limit: Int,
        sortByVotes: Boolean = true,
        query: String = "",
        countryMode: Boolean = false,
    ): RadioResults {
        val seen = HashSet<String>()
        val combined = mutableListOf<JsonObject>()
        var fromSecondary = 0
        fun addUnique(array: JsonArray?, isSecondary: Boolean) {
            if (array == null) return
            for (el in array) {
                val obj = el as? JsonObject ?: continue
                val key = obj.str("stationuuid")?.takeIf { it.isNotBlank() }
                    ?: (obj.str("url_resolved")?.takeIf { it.isNotBlank() } ?: obj.str("url").orEmpty()).trim().lowercase()
                if (key.isEmpty() || seen.add(key)) {
                    combined.add(obj)
                    if (isSecondary) fromSecondary++
                }
            }
        }
        addUnique(primary, isSecondary = false)
        addUnique(secondary, isSecondary = true)
        val unplayable = combined.count { o -> station(o) == null }
        val kept = combined.mapNotNull(::station)
        val ordered = if (sortByVotes) rankStations(kept, query = query, countryMode = countryMode || fromSecondary > 0) else kept
        return RadioResults(ordered.take(limit), unplayable = unplayable)
    }

    /** Popular stations combining all-time votes and live listener clicks, ranked for health and quality. */
    suspend fun topStations(limit: Int = 60): List<RadioStation> = withContext(Dispatchers.IO) {
        coroutineScope {
            val byVotes = async { runCatching { getArray("/json/stations/search?hidebroken=true&limit=$limit&order=votes&reverse=true") } }
            val byClicks = async { runCatching { getArray("/json/stations/search?hidebroken=true&limit=$limit&order=clickcount&reverse=true") } }
            val vRes = byVotes.await()
            val cRes = byClicks.await()
            if (vRes.isFailure && cRes.isFailure) throw vRes.exceptionOrNull()!!
            mergeResults(vRes.getOrNull(), cRes.getOrNull(), limit = limit, sortByVotes = true, countryMode = true).stations
        }
    }

    /** The station [uuid] names (the id the directory's site shows); none if it has no such station. */
    suspend fun byUuid(uuid: String): RadioResults = withContext(Dispatchers.IO) {
        results(getArray("/json/stations/byuuid?uuids=${enc(uuid)}"), limit = 1)
    }

    /** [query], trimmed, when it is a station's uuid, pasted from the directory's site. */
    fun asStationUuid(query: String): String? = query.trim().takeIf { UUID.matches(it) }

    /** Genre/mood tags from the directory with country codes and generic noise filtered out. */
    suspend fun tags(limit: Int = 60): List<RadioTag> = withContext(Dispatchers.IO) {
        getArray("/json/tags?order=stationcount&reverse=true&limit=${limit * 3}").map {
            val o = it.jsonObject
            RadioTag(o.str("name").orEmpty(), o.int("stationcount") ?: 0)
        }.filter { it.name.isNotBlank() && !isNoiseTag(it.name) }.take(limit)
    }

    /**
     * Tells the directory a station was played (its "click count", how it ranks stations by
     * popularity). Best-effort: a station someone actually listens to should count even if this
     * single call fails, so errors are swallowed. The curated stations are not in the directory.
     */
    suspend fun reportClick(stationUuid: String) {
        if (stationUuid.isBlank() || stationUuid.startsWith(CURATED_PREFIX)) return
        withContext(Dispatchers.IO) { runCatching { get("/json/url/${enc(stationUuid)}") } }
    }

    /**
     * Whether this app can play [streamUrl]: public `http` or `https` URLs (cleartext radio
     * streams go through [RadioHttpRelay] without relaxing the app's manifest cleartext policy,
     * and HLS plays via media3-exoplayer-hls). Non-HTTP(S) schemes (rtsp, mms, rtmp), credentialed
     * URLs, and private/local addresses are refused.
     */
    internal fun playable(streamUrl: String): Boolean {
        val trimmed = streamUrl.trim()
        if (trimmed.isEmpty()) return false
        val uri = runCatching { java.net.URI(trimmed) }.getOrNull() ?: return false
        val schemeOk = uri.scheme.equals("https", ignoreCase = true) || uri.scheme.equals("http", ignoreCase = true)
        val host = uri.host ?: return false
        return schemeOk && host.isNotBlank() && uri.rawUserInfo == null && !app.myspoti.extensions.SafeNet.isPrivateHost(host)
    }

    /** Whether [streamUrl] is an HLS playlist by its address alone (.m3u8, any case, query left aside). */
    internal fun looksHls(streamUrl: String): Boolean =
        runCatching { java.net.URI(streamUrl.trim()).path.orEmpty() }.getOrDefault("").endsWith(".m3u8", ignoreCase = true)

    /** The directory's station list, without the ones [playable] turns down. */
    internal fun stations(array: JsonArray): List<RadioStation> = array.mapNotNull(::station)

    /** [array]'s first [limit] playable stations, and how many it holds that the app cannot play. */
    internal fun results(array: JsonArray, limit: Int): RadioResults {
        val kept = stations(array)
        return RadioResults(kept.take(limit), unplayable = array.count { it is JsonObject } - kept.size)
    }

    private fun station(e: JsonElement): RadioStation? {
        val o = e as? JsonObject ?: return null
        // url_resolved follows redirects already; url is the directory's raw entry.
        val streamUrl = o.str("url_resolved")?.takeIf { it.isNotBlank() } ?: o.str("url").orEmpty()
        if (!playable(streamUrl)) return null
        return RadioStation(
            stationUuid = o.str("stationuuid").orEmpty(),
            name = o.str("name").orEmpty().ifBlank { "?" },
            streamUrl = streamUrl,
            homepage = o.str("homepage").orEmpty(),
            favicon = o.str("favicon").orEmpty(),
            tags = o.str("tags").orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() },
            country = o.str("country").orEmpty(),
            countryCode = o.str("countrycode").orEmpty(),
            language = o.str("language").orEmpty(),
            codec = o.str("codec").orEmpty(),
            bitrateKbps = o.int("bitrate") ?: 0,
            votes = o.int("votes") ?: 0,
            clickCount = o.int("clickcount") ?: 0,
            lastCheckOk = o.bool("lastcheckok") ?: true,
            hls = o.bool("hls") == true || looksHls(streamUrl),
        )
    }

    private suspend fun getArray(path: String): JsonArray =
        get(path) as? JsonArray ?: throw java.io.IOException("radio-browser.info: $path is not a list")

    /**
     * One GET across available mirrors with a brief retry on transient HTTP/network failures;
     * throws the last failure when none answer so the screen can say the directory is unreachable.
     */
    private suspend fun get(path: String): JsonElement {
        var failure: Exception? = null
        val hosts = candidateHosts()
        val attempts = hosts + listOfNotNull(hosts.firstOrNull())
        for ((idx, base) in attempts.withIndex()) {
            val req = Request.Builder().url(base + path)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .build()
            try {
                http.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code}")
                    val parsed = json.parseToJsonElement(r.body.string())
                    resolvedHost = base
                    return parsed
                }
            } catch (e: java.io.IOException) {
                failure = e
            } catch (e: IllegalArgumentException) {
                // Not JSON (a captive portal's page): kotlinx' SerializationException is one.
                failure = e
            }
            forgetHost(base)
            if (idx + 1 < attempts.size) kotlinx.coroutines.delay(100)
        }
        throw java.io.IOException("radio-browser.info did not answer", failure)
    }

    /**
     * A handful of well-known public-broadcaster stations, shown on "Popular" before (and
     * regardless of) any directory call: the screen has something to show the instant it opens,
     * and stays useful even if the directory or this device's network has a bad moment. Public
     * broadcaster streams rather than commercial ones, since their URLs change far less often.
     */
    val curatedPopular: List<RadioStation> = listOf(
        RadioStation(
            stationUuid = "${CURATED_PREFIX}de-bayern3", name = "Bayern 3",
            streamUrl = "https://dispatcher.rndfnk.com/br/br3/live/mp3/128/stream.mp3",
            homepage = "https://www.br.de/radio/bayern-3/", favicon = "", tags = listOf("pop"),
            country = "Germany", countryCode = "DE", language = "german", codec = "MP3",
            bitrateKbps = 128, votes = 0, clickCount = 0, lastCheckOk = true,
        ),
        RadioStation(
            stationUuid = "${CURATED_PREFIX}de-wdr2", name = "WDR 2",
            streamUrl = "https://wdr-wdr2-rheinland.icecastssl.wdr.de/wdr/wdr2/rheinland/mp3/128/stream.mp3",
            homepage = "https://www1.wdr.de/radio/wdr2/", favicon = "", tags = listOf("pop"),
            country = "Germany", countryCode = "DE", language = "german", codec = "MP3",
            bitrateKbps = 128, votes = 0, clickCount = 0, lastCheckOk = true,
        ),
        RadioStation(
            stationUuid = "${CURATED_PREFIX}de-ndr2", name = "NDR 2",
            streamUrl = "https://ndr-ndr2-niedersachsen.cast.addradio.de/ndr/ndr2/niedersachsen/mp3/128/stream.mp3",
            homepage = "https://www.ndr.de/ndr2/", favicon = "", tags = listOf("pop"),
            country = "Germany", countryCode = "DE", language = "german", codec = "MP3",
            bitrateKbps = 128, votes = 0, clickCount = 0, lastCheckOk = true,
        ),
        RadioStation(
            stationUuid = "${CURATED_PREFIX}nl-radio2", name = "NPO Radio 2",
            streamUrl = "https://icecast.omroep.nl/radio2-bb-mp3",
            homepage = "https://www.nporadio2.nl/", favicon = "", tags = listOf("pop"),
            country = "Netherlands", countryCode = "NL", language = "dutch", codec = "MP3",
            bitrateKbps = 128, votes = 0, clickCount = 0, lastCheckOk = true,
        ),
        RadioStation(
            stationUuid = "${CURATED_PREFIX}nl-3fm", name = "NPO 3FM",
            streamUrl = "https://icecast.omroep.nl/3fm-bb-mp3",
            homepage = "https://www.3fm.nl/", favicon = "", tags = listOf("alternative"),
            country = "Netherlands", countryCode = "NL", language = "dutch", codec = "MP3",
            bitrateKbps = 128, votes = 0, clickCount = 0, lastCheckOk = true,
        ),
        RadioStation(
            stationUuid = "${CURATED_PREFIX}nl-radio1", name = "NPO Radio 1",
            streamUrl = "https://icecast.omroep.nl/radio1-bb-mp3",
            homepage = "https://www.nporadio1.nl/", favicon = "", tags = listOf("news"),
            country = "Netherlands", countryCode = "NL", language = "dutch", codec = "MP3",
            bitrateKbps = 128, votes = 0, clickCount = 0, lastCheckOk = true,
        ),
    )

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")
    private fun encPath(s: String) = enc(s).replace("+", "%20")
    private fun JsonObject.str(name: String): String? = (this[name] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
    private fun JsonObject.int(name: String): Int? = (this[name] as? kotlinx.serialization.json.JsonPrimitive)?.let {
        it.intOrNull ?: it.contentOrNull?.toIntOrNull()
    }
    private fun JsonObject.bool(name: String): Boolean? = (this[name] as? kotlinx.serialization.json.JsonPrimitive)?.let {
        it.booleanOrNull ?: it.contentOrNull?.let { s -> s == "true" || s == "1" }
    }
}
