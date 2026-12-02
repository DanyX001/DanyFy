package com.music.spotui.radio

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.util.concurrent.atomic.AtomicReference

class RadioHttpRelayTest {
    @After fun tearDown() {
        RadioHttpRelay.setEnabled(false)
    }

    @Test fun shoutcastIcyStatusLineIsNormalizedToHttp10() {
        val raw = ("ICY 200 OK\r\n" +
            "icy-name: COOL radio | Serbia\r\n" +
            "icy-metaint: 16000\r\n" +
            "Connection: keep-alive\r\n\r\n").toByteArray(Charsets.ISO_8859_1)
        val head = RadioHttpRelay.parseResponseHead(raw)
        assertNotNull(head)
        assertEquals(200, head!!.statusCode)
        assertEquals("HTTP/1.0 200 OK", head.statusLine)
        val downstream = String(RadioHttpRelay.buildDownstreamResponseHead(head), Charsets.ISO_8859_1)
        assertTrue(downstream.startsWith("HTTP/1.0 200 OK\r\n"))
        assertTrue(downstream.contains("icy-metaint: 16000\r\n"))
        assertTrue(downstream.contains("Connection: close\r\n"))
        assertTrue(!downstream.contains("keep-alive"))
    }

    @Test fun readHeaderBlockStopsAtBoundaryWithoutConsumingAudioBytes() {
        val header = "HTTP/1.0 200 OK\r\nContent-Type: audio/mpeg\r\n\r\n"
        val body = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00, 0x11, 0x22)
        val stream = ByteArrayInputStream(header.toByteArray(Charsets.ISO_8859_1) + body)
        val parsed = RadioHttpRelay.readHeaderBlock(stream)
        assertEquals(header, String(parsed!!, Charsets.ISO_8859_1))
        assertArrayEquals(body, stream.readBytes())
    }

    @Test fun upstreamRequestHeadRewritesHostAndDropsHopHeaders() {
        val head = RadioHttpRelay.buildUpstreamRequestHead(
            method = "GET",
            target = "http://naxidigital-kids128.streaming.rs:8050/stream?q=1".toHttpUrl(),
            clientHeaders = listOf(
                "Host" to "127.0.0.1:43210",
                "User-Agent" to "Danyfy/1.0",
                "Icy-MetaData" to "1",
                "Connection" to "keep-alive",
            ),
        )
        val text = String(head, Charsets.ISO_8859_1)
        assertTrue(text.startsWith("GET /stream?q=1 HTTP/1.1\r\n"))
        assertTrue(text.contains("Host: naxidigital-kids128.streaming.rs:8050\r\n"))
        assertTrue(text.contains("Icy-MetaData: 1\r\n"))
        assertTrue(text.contains("Connection: close\r\n"))
        assertTrue(!text.contains("127.0.0.1"))
    }

    @Test fun loopbackRelayRefusesPrivateUpstreamAndInvalidToken() {
        RadioHttpRelay.setEnabled(true)
        // A loopback upstream URL must never be dialed by the relay even if registered directly.
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val hit = AtomicReference(false)
        val acceptThread = Thread {
            runCatching { server.accept().close(); hit.set(true) }
        }.apply { isDaemon = true; start() }

        val localTarget = "http://127.0.0.1:${server.localPort}/secret"
        val relayUrl = RadioHttpRelay.registerForTest(localTarget)
        val conn = (URL(relayUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 2000
            readTimeout = 2000
        }
        val failed = runCatching { conn.responseCode }.isFailure
        assertTrue(failed)
        assertEquals(false, hit.get())

        // Wrong token must also fail immediately.
        val badTokenUrl = relayUrl.replaceBeforeLast('/', "http://127.0.0.1:${URL(relayUrl).port}/wrongtoken")
        val badConn = (URL(badTokenUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 2000
            readTimeout = 2000
        }
        assertTrue(runCatching { badConn.responseCode }.isFailure)

        server.close()
        acceptThread.join(500)
        assertNull(RadioHttpRelay.entryUrl(99999))
    }

    @Test(expected = EOFException::class)
    fun truncatedHeadersThrowEof() {
        RadioHttpRelay.readHeaderBlock(ByteArrayInputStream("HTTP/1.0 200 OK\r\nX: 1".toByteArray()))
    }
}
