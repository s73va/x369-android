package com.bitchat.android.x369.coins

import com.bitchat.android.net.ArtiTorManager
import com.bitchat.android.net.TorMode
import com.bitchat.android.net.TorPreferenceManager
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.net.URI
import kotlin.concurrent.thread

/**
 * Sends the Zcash library's connections through bitchat's own Tor.
 *
 * The library can only use Tor with its maker's servers, and takes no proxy
 * setting. It does ask Java for the system proxy, but understands HTTP proxies
 * only, while Tor speaks SOCKS. So this answers with a small HTTP proxy on this
 * phone that passes the still-encrypted connection on to Tor.
 *
 * While Tor is on there is no direct fallback: if Tor is down, so is Zcash.
 */
internal object ZcashOverTor {
    private val server by lazy {
        ServerSocket(0, 16, InetAddress.getByName("127.0.0.1")).also { socket ->
            daemon("zcash-tor-accept") { while (true) accept(socket) }
        }
    }

    /** Takes effect for new connections, whichever way the Tor switch is set at the time. */
    fun install() = synchronized(this) {
        val current = ProxySelector.getDefault()
        if (current !is Selector) ProxySelector.setDefault(Selector(current))
    }

    private class Selector(private val fallback: ProxySelector?) : ProxySelector() {
        override fun select(uri: URI): List<Proxy> =
            if (uri.host == ZcashTestnet.HOST && TorPreferenceManager.modeFlow.value == TorMode.ON) {
                listOf(Proxy(Proxy.Type.HTTP, server.localSocketAddress))
            } else {
                fallback?.select(uri) ?: listOf(Proxy.NO_PROXY)
            }

        override fun connectFailed(uri: URI, address: SocketAddress, error: IOException) {
            fallback?.connectFailed(uri, address, error)
        }
    }

    private fun accept(socket: ServerSocket) {
        val client = socket.accept()
        daemon("zcash-tor") {
            client.use {
                it.soTimeout = HANDSHAKE_MILLIS
                val request = readHeaders(it.getInputStream()).substringBefore("\r\n")
                val target = "${ZcashTestnet.HOST}:${ZcashTestnet.PORT}"
                val tor = ArtiTorManager.getInstance().currentSocksAddress()
                // Other apps can reach this port too, so it leads to the Zcash server and nowhere else.
                if (tor == null || !request.startsWith("CONNECT $target ")) {
                    it.getOutputStream().write("HTTP/1.1 503 Service Unavailable\r\n\r\n".toByteArray())
                    return@use
                }
                Socket(Proxy(Proxy.Type.SOCKS, tor)).use { remote ->
                    // Unresolved, so that Tor looks the name up and this phone never does.
                    remote.connect(InetSocketAddress.createUnresolved(ZcashTestnet.HOST, ZcashTestnet.PORT), HANDSHAKE_MILLIS)
                    it.getOutputStream().write("HTTP/1.1 200 OK\r\n\r\n".toByteArray())
                    it.soTimeout = 0
                    daemon("zcash-tor-up") { copyThenClose(it, remote) }
                    copyThenClose(remote, it)
                }
            }
        }
    }

    /** Closing both ends also releases the thread that copies the other way. */
    private fun copyThenClose(from: Socket, to: Socket) {
        try {
            from.getInputStream().copyTo(to.getOutputStream())
        } finally {
            from.close()
            to.close()
        }
    }

    internal fun readHeaders(input: InputStream): String {
        val text = StringBuilder()
        while (!text.endsWith("\r\n\r\n")) {
            val next = input.read()
            if (next < 0 || text.length > MAX_HEADERS) throw IOException("Bad proxy request")
            text.append(next.toChar())
        }
        return text.toString()
    }

    /** A dropped connection is normal here: the library notices and connects again. */
    private fun daemon(name: String, block: () -> Unit) = thread(name = name, isDaemon = true) {
        try {
            block()
        } catch (_: IOException) {
        }
    }

    private const val HANDSHAKE_MILLIS = 60_000
    private const val MAX_HEADERS = 8192
}
