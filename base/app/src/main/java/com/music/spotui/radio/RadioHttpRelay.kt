/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.radio

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import app.myspoti.extensions.SafeNet
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Loopback HTTP-to-socket relay for public `http://` internet radio streams.
 *
 * The app keeps `usesCleartextTraffic="false"` and `<base-config cleartextTrafficPermitted="false" />`
 * everywhere else (WebView, accounts, extensions, artwork), while `network_security_config.xml`
 * permits `127.0.0.1`. When Live Radio plays an `http://` station (progressive MP3/AAC/ICY or HLS),
 * [DataSource] forwards only that radio request through `127.0.0.1` into Media3's [DefaultHttpDataSource],
 * preserving chunked transfer, gzip playlists, ICY metadata headers, and HLS relative URLs while still
 * blocking private/loopback upstream targets via [SafeNet].
 */
object RadioHttpRelay {
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 15_000
    private const val MAX_HEADER_BYTES = 32 * 1024
    private const val MAX_REDIRECTS = 5
    private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
    private val HOP_REQUEST_HEADERS = setOf("host", "connection", "keep-alive", "proxy-connection", "te", "upgrade")
    private val HOP_RESPONSE_HEADERS = setOf("connection", "keep-alive", "proxy-connection")

    internal class Entry(
        val id: Int,
        val initialUrl: String,
    ) {
        @Volatile var resolvedUrl: String = initialUrl
        val upstream = AtomicReference<Socket?>(null)
        val downstream = AtomicReference<Socket?>(null)

        fun closeSockets() {
            upstream.getAndSet(null)?.let { runCatching { it.close() } }
            downstream.getAndSet(null)?.let { runCatching { it.close() } }
        }
    }

    internal data class ClientRequest(
        val method: String,
        val token: String,
        val entryId: Int,
        val headers: List<Pair<String, String>>,
    )

    internal data class ResponseHead(
        val statusCode: Int,
        val statusLine: String,
        val headers: List<Pair<String, String>>,
    )

    @Volatile
    private var enabled: Boolean = false
    private val lock = Any()
    private var server: ServerSocket? = null
    @Volatile
    private var token: String = ""
    private val nextId = AtomicInteger(0)
    private val entries = ConcurrentHashMap<Int, Entry>()
    private val pool = Executors.newCachedThreadPool { r ->
        Thread(r, "radio-http-relay").apply { isDaemon = true }
    }

    /** Turns the relay on for active radio playback, or tears down all active tunnels when leaving radio. */
    fun setEnabled(allow: Boolean) {
        enabled = allow
        if (!allow) stopAll()
    }

    /** True only while radio playback is active and [uri] is a non-private external `http://` URL without userinfo. */
    fun isAllowed(uri: Uri): Boolean {
        if (!enabled) return false
        if (!uri.scheme.equals("http", ignoreCase = true)) return false
        if (uri.encodedUserInfo != null) return false
        val host = uri.host ?: return false
        return host.isNotBlank() && !SafeNet.isPrivateHost(host)
    }

    internal fun registerForTest(url: String): String {
        val (port, entry) = register(url)
        return "http://127.0.0.1:$port/$token/${entry.id}"
    }

    internal fun entryUrl(id: Int): String? = entries[id]?.resolvedUrl

    private fun register(targetUrl: String): Pair<Int, Entry> {
        val port = ensureServer()
        val id = nextId.incrementAndGet()
        val entry = Entry(id, targetUrl)
        entries[id] = entry
        return port to entry
    }

    internal fun cancelEntry(id: Int) {
        entries.remove(id)?.closeSockets()
    }

    private fun stopAll() {
        val snapshot = entries.keys.toList()
        for (k in snapshot) cancelEntry(k)
        synchronized(lock) {
            val ss = server
            server = null
            token = ""
            if (ss != null) runCatching { ss.close() }
        }
    }

    private fun ensureServer(): Int {
        server?.takeIf { !it.isClosed }?.let { return it.localPort }
        synchronized(lock) {
            server?.takeIf { !it.isClosed }?.let { return it.localPort }
            val tok = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
            val ss = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
            token = tok
            server = ss
            Thread({ acceptLoop(ss) }, "radio-relay-accept").apply { isDaemon = true }.start()
            return ss.localPort
        }
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (!ss.isClosed && server === ss) {
            val client = try {
                ss.accept()
            } catch (_: IOException) {
                break
            }
            pool.execute { handleClient(client) }
        }
    }

    private fun handleClient(client: Socket) {
        var entry: Entry? = null
        try {
            client.soTimeout = CONNECT_TIMEOUT_MS
            val reqBytes = readHeaderBlock(client.getInputStream()) ?: return
            val req = parseClientRequest(reqBytes) ?: return
            val expectedToken = token
            if (expectedToken.isEmpty() || !MessageDigest.isEqual(req.token.toByteArray(), expectedToken.toByteArray())) {
                return
            }
            entry = entries[req.entryId] ?: return
            entry.downstream.set(client)

            var current = entry.initialUrl.toHttpUrlOrNull() ?: return
            var hops = 0
            while (true) {
                if (!current.scheme.equals("http", ignoreCase = true) || current.username.isNotEmpty() || current.password.isNotEmpty()) {
                    return
                }
                if (SafeNet.isPrivateHost(current.host)) return

                val sock = connectUpstream(current)
                entry.upstream.set(sock)
                val upOut = sock.getOutputStream()
                upOut.write(buildUpstreamRequestHead(req.method, current, req.headers))
                upOut.flush()

                val upIn = sock.getInputStream()
                val rawHead = readHeaderBlock(upIn) ?: return
                val head = parseResponseHead(rawHead) ?: return

                if (head.statusCode in REDIRECT_CODES) {
                    val location = head.headers.firstOrNull { it.first.equals("location", ignoreCase = true) }?.second?.trim()
                    if (!location.isNullOrEmpty() && hops < MAX_REDIRECTS) {
                        val next = current.resolve(location) ?: return
                        if (SafeNet.isPrivateHost(next.host)) return
                        if (next.scheme.equals("http", ignoreCase = true)) {
                            hops++
                            current = next
                            entry.resolvedUrl = next.toString()
                            entry.upstream.getAndSet(null)?.let { runCatching { it.close() } }
                            continue
                        }
                        if (next.isHttps) {
                            // Hand HTTPS upgrades back to DefaultHttpDataSource so TLS runs directly over Android's stack.
                            val clientOut = client.getOutputStream()
                            clientOut.write(buildDownstreamResponseHead(head))
                            clientOut.flush()
                            return
                        }
                        return
                    }
                }

                entry.resolvedUrl = current.toString()
                val clientOut = client.getOutputStream()
                clientOut.write(buildDownstreamResponseHead(head))
                clientOut.flush()

                if (req.method.equals("HEAD", ignoreCase = true) || head.statusCode == 204 || head.statusCode == 304) {
                    return
                }
                pump(upIn, clientOut)
                return
            }
        } catch (_: IOException) {
            // Upstream or ExoPlayer closed the connection cleanly or timed out.
        } finally {
            entry?.upstream?.getAndSet(null)?.let { runCatching { it.close() } }
            runCatching { client.close() }
        }
    }

    private fun connectUpstream(url: HttpUrl): Socket {
        val addrs = SafeNet.SafeDns.lookup(url.host)
        var lastError: IOException? = null
        for (addr in addrs) {
            val s = Socket()
            try {
                s.connect(InetSocketAddress(addr, url.port), CONNECT_TIMEOUT_MS)
                s.soTimeout = READ_TIMEOUT_MS
                s.keepAlive = true
                return s
            } catch (e: IOException) {
                runCatching { s.close() }
                lastError = e
            }
        }
        throw lastError ?: IOException("No addresses resolved for ${url.host}")
    }

    private fun pump(input: InputStream, output: OutputStream) {
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (n > 0) {
                output.write(buf, 0, n)
                if (input.available() == 0) output.flush()
            }
        }
        output.flush()
    }

    /** Reads raw HTTP headers ending at `\r\n\r\n` or `\n\n` without consuming a single body byte. */
    internal fun readHeaderBlock(input: InputStream): ByteArray? {
        val out = ByteArrayOutputStream(512)
        var crlfState = 0
        var lfState = 0
        while (out.size() < MAX_HEADER_BYTES) {
            val b = input.read()
            if (b < 0) return if (out.size() == 0) null else throw EOFException("Unexpected end of headers")
            out.write(b)
            when (b) {
                '\r'.code -> {
                    crlfState = if (crlfState == 2) 3 else 1
                    lfState = 0
                }
                '\n'.code -> {
                    crlfState = when (crlfState) {
                        1 -> 2
                        3 -> return out.toByteArray()
                        else -> 0
                    }
                    lfState = if (lfState == 1) return out.toByteArray() else 1
                }
                else -> {
                    crlfState = 0
                    lfState = 0
                }
            }
        }
        throw IOException("HTTP headers exceed $MAX_HEADER_BYTES bytes")
    }

    internal fun parseClientRequest(raw: ByteArray): ClientRequest? {
        val text = String(raw, Charsets.ISO_8859_1)
        val lines = text.split("\n").map { it.trimEnd('\r') }
        val requestLine = lines.firstOrNull()?.takeIf { it.isNotBlank() } ?: return null
        val parts = requestLine.split(' ')
        if (parts.size < 2) return null
        val method = parts[0].uppercase()
        if (method != "GET" && method != "HEAD") return null
        val path = parts[1].substringBefore('?')
        val segments = path.trimStart('/').split('/')
        if (segments.size < 2) return null
        val tok = segments[0]
        val entryId = segments[1].toIntOrNull() ?: return null
        val headers = parseHeaders(lines.drop(1))
        return ClientRequest(method, tok, entryId, headers)
    }

    internal fun buildUpstreamRequestHead(
        method: String,
        target: HttpUrl,
        clientHeaders: List<Pair<String, String>>,
    ): ByteArray {
        val path = target.encodedPath + (target.encodedQuery?.let { "?$it" } ?: "")
        val authorityHost = if (target.host.contains(':')) "[${target.host}]" else target.host
        val hostHeader = if (target.port == HttpUrl.defaultPort(target.scheme)) authorityHost else "$authorityHost:${target.port}"
        val sb = StringBuilder(256)
        sb.append(method).append(' ').append(path).append(" HTTP/1.1\r\n")
        sb.append("Host: ").append(hostHeader).append("\r\n")
        for ((name, value) in clientHeaders) {
            if (name.lowercase() in HOP_REQUEST_HEADERS) continue
            sb.append(name).append(": ").append(value).append("\r\n")
        }
        sb.append("Connection: close\r\n\r\n")
        return sb.toString().toByteArray(Charsets.ISO_8859_1)
    }

    internal fun parseResponseHead(raw: ByteArray): ResponseHead? {
        val text = String(raw, Charsets.ISO_8859_1)
        val lines = text.split("\n").map { it.trimEnd('\r') }
        val rawStatus = lines.firstOrNull()?.takeIf { it.isNotBlank() } ?: return null
        val statusLine = if (rawStatus.startsWith("ICY ", ignoreCase = true)) {
            "HTTP/1.0 " + rawStatus.substring(4)
        } else {
            rawStatus
        }
        val code = statusLine.split(' ', limit = 3).getOrNull(1)?.toIntOrNull() ?: return null
        return ResponseHead(code, statusLine, parseHeaders(lines.drop(1)))
    }

    internal fun buildDownstreamResponseHead(head: ResponseHead): ByteArray {
        val sb = StringBuilder(256)
        sb.append(head.statusLine).append("\r\n")
        for ((name, value) in head.headers) {
            if (name.lowercase() in HOP_RESPONSE_HEADERS) continue
            sb.append(name).append(": ").append(value).append("\r\n")
        }
        sb.append("Connection: close\r\n\r\n")
        return sb.toString().toByteArray(Charsets.ISO_8859_1)
    }

    private fun parseHeaders(lines: List<String>): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>(lines.size)
        for (line in lines) {
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val name = line.substring(0, colon).trim()
            val value = line.substring(colon + 1).trim()
            if (name.isNotEmpty()) out.add(name to value)
        }
        return out
    }

    /**
     * Media3 [HttpDataSource] routing allowed external `http://` radio streams through the local loopback relay,
     * preserving [HttpDataSource.getUri] for relative HLS segments and tearing down upstream sockets on [close].
     */
    @OptIn(UnstableApi::class)
    internal class RadioDataSource : HttpDataSource {
        private val inner: DefaultHttpDataSource = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(CONNECT_TIMEOUT_MS)
            .setReadTimeoutMs(READ_TIMEOUT_MS)
            .createDataSource()

        private var activeEntryId = -1
        private var initialUri: Uri? = null

        override fun addTransferListener(transferListener: TransferListener) =
            inner.addTransferListener(transferListener)

        override fun open(dataSpec: DataSpec): Long {
            val uri = dataSpec.uri
            if (!isAllowed(uri)) {
                throw HttpDataSource.HttpDataSourceException(
                    IOException("Cleartext radio traffic not permitted"),
                    dataSpec,
                    PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED,
                    HttpDataSource.HttpDataSourceException.TYPE_OPEN,
                )
            }
            val (port, entry) = register(uri.toString())
            activeEntryId = entry.id
            initialUri = uri
            val relayUri = Uri.parse("http://127.0.0.1:$port/$token/${entry.id}")
            return try {
                inner.open(dataSpec.buildUpon().setUri(relayUri).build())
            } catch (e: IOException) {
                cancelEntry(entry.id)
                activeEntryId = -1
                throw e
            }
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            inner.read(buffer, offset, length)

        override fun getUri(): Uri? {
            val u = inner.uri
            if (u != null && u.host != "127.0.0.1") return u
            val resolved = activeEntryId.takeIf { it > 0 }?.let(::entryUrl)?.let(Uri::parse)
            return resolved ?: initialUri
        }

        override fun getResponseCode(): Int = inner.responseCode
        override fun getResponseHeaders(): Map<String, List<String>> = inner.responseHeaders
        override fun setRequestProperty(name: String, value: String) = inner.setRequestProperty(name, value)
        override fun clearRequestProperty(name: String) = inner.clearRequestProperty(name)
        override fun clearAllRequestProperties() = inner.clearAllRequestProperties()

        override fun close() {
            val id = activeEntryId
            activeEntryId = -1
            if (id > 0) cancelEntry(id)
            runCatching { inner.close() }
            initialUri = null
        }
    }
}
