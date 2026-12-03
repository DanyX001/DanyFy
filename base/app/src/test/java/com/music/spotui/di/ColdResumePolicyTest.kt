package com.music.spotui.di

import com.danyfy.engine.Cluster
import com.danyfy.engine.ClusterDevice
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ColdResumePolicyTest {
    private fun cluster(
        activeDeviceId: String? = null,
        trackUri: String? = null,
        contextUri: String? = null,
        positionMs: Long = 0L,
    ) = Cluster(
        activeDeviceId = activeDeviceId,
        devices = listOf(ClusterDevice(id = "self-dev", name = "Phone", type = "Computer")),
        trackUri = trackUri,
        contextUri = contextUri,
        paused = true,
        positionMs = positionMs,
        timestampMs = 0L,
        durationMs = 180_000L,
    )

    @Test
    fun claimsInactiveClusterWhenSessionPresent() {
        val c = cluster(
            activeDeviceId = null,
            trackUri = "spotify:track:5rmaqVw5NzTkiiRkcwqc6e",
            contextUri = "spotify:playlist:P1",
        )
        assertTrue(ColdResumePolicy.shouldClaimCluster(playsElsewhere = false, cluster = c, selfDeviceId = "self-dev"))
        assertFalse(
            ColdResumePolicy.shouldClaimCluster(
                playsElsewhere = false,
                cluster = cluster(activeDeviceId = "self-dev", trackUri = "spotify:track:t1"),
                selfDeviceId = "self-dev",
            ),
        )
        assertFalse(
            ColdResumePolicy.shouldClaimCluster(
                playsElsewhere = false,
                cluster = cluster(activeDeviceId = null, trackUri = null, contextUri = null),
                selfDeviceId = "self-dev",
            ),
        )
    }

    @Test
    fun picksClusterThenLocalPlayThenRestoredTargetSkippingAds() {
        val fromCluster = ColdResumePolicy.pickColdResumeTarget(
            cluster = cluster(
                activeDeviceId = null,
                trackUri = "spotify:track:5rmaqVw5NzTkiiRkcwqc6e",
                contextUri = "spotify:playlist:P1",
                positionMs = 42_000L,
            ),
            lastLocalPlay = AdRecoveryTarget("spotify:playlist:P1", "spotify:track:5rmaqVw5NzTkiiRkcwqc6e", index = 7, shuffle = true),
            restoredTarget = RestoredTrackTarget("spotify:playlist:P2", "spotify:track:old", positionMs = 5_000L),
        )!!
        assertEquals("spotify:playlist:P1", fromCluster.contextUri)
        assertEquals("spotify:track:5rmaqVw5NzTkiiRkcwqc6e", fromCluster.trackUri)
        assertEquals(7, fromCluster.index)
        assertEquals(true, fromCluster.shuffle)
        assertEquals(42_000L, fromCluster.positionMs)

        val fromRestored = ColdResumePolicy.pickColdResumeTarget(
            cluster = cluster(activeDeviceId = null, trackUri = "spotify:ad:1", contextUri = null),
            lastLocalPlay = null,
            restoredTarget = RestoredTrackTarget("spotify:playlist:P2", "spotify:track:restored", positionMs = 19_500L),
        )!!
        assertEquals("spotify:playlist:P2", fromRestored.contextUri)
        assertEquals("spotify:track:restored", fromRestored.trackUri)
        assertEquals(19_500L, fromRestored.positionMs)

        assertNull(
            ColdResumePolicy.pickColdResumeTarget(
                cluster = cluster(activeDeviceId = null, trackUri = "spotify:ad:1", contextUri = "spotify:ad:2"),
                lastLocalPlay = null,
                restoredTarget = RestoredTrackTarget("spotify:ad:3", null),
            ),
        )
    }

    @Test
    fun failedTransferSkipsLoadWaitImmediatelyWithoutStalling() = runBlocking {
        var waited = false
        var failedMsg: String? = null
        val claimed = ColdResumePolicy.claimClusterBeforeCommand(
            shouldClaim = true,
            transfer = { error("HTTP 500") },
            awaitActiveNow = { waited = true },
            onFailure = { failedMsg = it.message },
        )
        assertFalse(claimed)
        assertFalse("must not wait 6s on LOAD_WAIT_MS when transfer failed", waited)
        assertEquals("HTTP 500", failedMsg)
    }
}
