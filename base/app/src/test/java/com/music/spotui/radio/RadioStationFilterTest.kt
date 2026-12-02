package com.music.spotui.radio

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioStationFilterTest {
    @Test fun httpAndHttpsStreamsPlayAndUnsafeUrlsStayOut() {
        assertTrue(RadioBrowserApi.playable("https://icecast.example.com/live.mp3"))
        assertTrue(RadioBrowserApi.playable("HTTPS://icecast.example.com:8443/stream"))
        assertTrue(RadioBrowserApi.playable("http://icecast.example.com/live.mp3"))
        assertTrue(RadioBrowserApi.playable("HTTP://naxidigital-kids128.streaming.rs:8050/"))
        assertTrue(RadioBrowserApi.playable("https://cdn.example.com/live/index.m3u8"))
        assertTrue(RadioBrowserApi.playable("https://cdn.example.com/live/master.M3U8?token=1"))
        assertTrue(RadioBrowserApi.playable("http://cdn.example.com/live/index.m3u8"))
        assertTrue(RadioBrowserApi.looksHls("https://cdn.example.com/live/master.M3U8?token=1"))
        assertTrue(RadioBrowserApi.looksHls("http://cdn.example.com/live/master.M3U8?token=1"))
        assertFalse(RadioBrowserApi.looksHls("https://cdn.example.com/live.mp3?f=.m3u8"))
        assertFalse(RadioBrowserApi.playable("rtsp://cdn.example.com/live"))
        assertFalse(RadioBrowserApi.playable("mms://cdn.example.com/live"))
        assertFalse(RadioBrowserApi.playable("http://127.0.0.1:8080/live"))
        assertFalse(RadioBrowserApi.playable("http://192.168.1.50/live"))
        assertFalse(RadioBrowserApi.playable("http://user:pass@cdn.example.com/live"))
        assertFalse(RadioBrowserApi.playable("https:///no-host"))
        assertFalse(RadioBrowserApi.playable(""))
    }

    @Test fun theDirectoryListKeepsHttpAndHttpsAndCountsUnplayable() {
        val list = Json.parseToJsonElement(
            """
            [
              {"stationuuid": "a", "name": "A", "url": "http://a.example.com/raw", "url_resolved": "https://a.example.com/live", "hls": 0},
              {"stationuuid": "b", "name": "B", "url": "https://b.example.com/raw", "url_resolved": "http://b.example.com/live"},
              {"stationuuid": "c", "name": "C", "url": "https://c.example.com/live", "url_resolved": ""},
              {"stationuuid": "d", "name": "D", "url_resolved": "https://d.example.com/live", "hls": 1},
              {"stationuuid": "e", "name": "E", "url_resolved": "http://e.example.com/playlist.m3u8"},
              {"stationuuid": "f", "name": "F", "url_resolved": "rtsp://f.example.com/live"},
              {"stationuuid": "g", "name": "G", "url_resolved": "http://127.0.0.1:9000/local"},
              "not a station"
            ]
            """,
        ).jsonArray
        val kept = RadioBrowserApi.stations(list)
        assertEquals(listOf("a", "b", "c", "d", "e"), kept.map { it.stationUuid })
        assertEquals(listOf(false, false, false, true, true), kept.map { it.hls })
        assertEquals("https://a.example.com/live", kept[0].streamUrl)
        assertEquals("http://b.example.com/live", kept[1].streamUrl)
        val firstOne = RadioBrowserApi.results(list, limit = 1)
        assertEquals(listOf("a"), firstOne.stations.map { it.stationUuid })
        assertEquals(2, firstOne.unplayable)
    }

    @Test fun mergedNameAndCountryResultsDeduplicateWithoutDoubleCountingAndRankByVotes() {
        val byName = Json.parseToJsonElement(
            """
            [
              {"stationuuid": "u1", "name": "Low Vote Moldova", "url_resolved": "http://live.example.rs/1", "votes": 5},
              {"stationuuid": "bad", "name": "Broken RTSP", "url_resolved": "rtsp://bad.example.com/stream"}
            ]
            """,
        ).jsonArray
        val byCountry = Json.parseToJsonElement(
            """
            [
              {"stationuuid": "u1", "name": "Low Vote Moldova", "url_resolved": "http://live.example.rs/1", "votes": 5},
              {"stationuuid": "u2", "name": "Aquarelle FM", "url_resolved": "http://naxi128.streaming.rs:9150/", "votes": 1843},
              {"stationuuid": "bad", "name": "Broken RTSP", "url_resolved": "rtsp://bad.example.com/stream"}
            ]
            """,
        ).jsonArray
        val merged = RadioBrowserApi.mergeResults(byName, byCountry, limit = 1)
        assertEquals(listOf("u2"), merged.stations.map { it.stationUuid })
        assertEquals(1, merged.unplayable)
        val mergedAll = RadioBrowserApi.mergeResults(byName, byCountry, limit = 10)
        assertEquals(listOf("u2", "u1"), mergedAll.stations.map { it.stationUuid })
    }

    @Test fun countryQueriesResolveAliasesAndLocalizedNames() {
        assertEquals("MD", RadioBrowserApi.resolveCountryIso("Moldova"))
        assertEquals("MD", RadioBrowserApi.resolveCountryIso("  moldavia "))
        assertEquals("MD", RadioBrowserApi.resolveCountryIso("The Republic Of Moldova"))
        assertEquals("RS", RadioBrowserApi.resolveCountryIso("Serbia"))
        assertEquals("US", RadioBrowserApi.resolveCountryIso("USA"))
        assertEquals("GB", RadioBrowserApi.resolveCountryIso("UK"))
        assertEquals("KR", RadioBrowserApi.resolveCountryIso("South Korea"))
        assertEquals("AE", RadioBrowserApi.resolveCountryIso("UAE"))
        assertEquals(null, RadioBrowserApi.resolveCountryIso("Cool Radio"))
        assertEquals(null, RadioBrowserApi.resolveCountryIso(""))
    }

    @Test fun rankStationsPrioritizesHealthPopularityExactNamesAndDeduplicatesClones() {
        fun st(
            id: String,
            name: String,
            votes: Int,
            clicks: Int,
            ok: Boolean = true,
            favicon: String = "https://cdn.example.com/$id.png",
            bitrate: Int = 128,
            cc: String = "MD",
        ) = RadioStation(
            stationUuid = id, name = name, streamUrl = "https://stream.example.com/$id",
            homepage = "", favicon = favicon, tags = listOf("pop"), country = "Moldova",
            countryCode = cc, language = "ro", codec = "MP3", bitrateKbps = bitrate,
            votes = votes, clickCount = clicks, lastCheckOk = ok,
        )

        // Exact/prefix name match leads non-country searches; broken/duplicate streams sink below distinct healthy ones.
        val exact = st("1", "Kiss FM", votes = 50, clicks = 5)
        val substring = st("2", "Best Kiss FM Mix", votes = 5000, clicks = 100)
        val broken = st("3", "Kiss FM", votes = 9000, clicks = 500, ok = false)
        val clone = st("4", "Kiss FM", votes = 20, clicks = 2, bitrate = 64)
        val rankedSearch = RadioBrowserApi.rankStations(listOf(broken, clone, substring, exact), query = "Kiss FM", countryMode = false)
        assertEquals(listOf("1", "2", "4", "3"), rankedSearch.map { it.stationUuid })

        // Popular/country ranking balances all-time votes with active listener clicks and pushes low-bitrate duplicates down.
        val activeHit = st("a", "Retro FM Moldova", votes = 639, clicks = 20)
        val lowClicks = st("b", "Old Station", votes = 900, clicks = 0, favicon = "")
        val dup = st("c", "Retro FM Moldova", votes = 300, clicks = 5, bitrate = 64)
        val rankedCountry = RadioBrowserApi.rankStations(listOf(lowClicks, dup, activeHit), query = "Moldova", countryMode = true)
        assertEquals(listOf("a", "b", "c"), rankedCountry.map { it.stationUuid })
    }

    @Test fun theCuratedStationsAllPlay() {
        assertTrue(RadioBrowserApi.curatedPopular.all { RadioBrowserApi.playable(it.streamUrl) })
    }

    @Test fun onlyAUuidIsTakenForAStationId() {
        val id = "cf383460-c764-477e-a17b-33d1bff7a9aa"
        assertEquals(id, RadioBrowserApi.asStationUuid(id))
        assertEquals(id, RadioBrowserApi.asStationUuid("  $id  "))
        assertEquals(id.uppercase(), RadioBrowserApi.asStationUuid(id.uppercase()))
        assertEquals(null, RadioBrowserApi.asStationUuid("RDS"))
        assertEquals(null, RadioBrowserApi.asStationUuid("rds grandi successi"))
        assertEquals(null, RadioBrowserApi.asStationUuid(id.dropLast(1)))
        assertEquals(null, RadioBrowserApi.asStationUuid(""))
    }
}
