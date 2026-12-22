package com.bitchat.android.x369.coins

import com.bitchat.android.net.TorMode
import com.bitchat.android.net.TorPreferenceManager
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.Socket
import java.net.URI
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class ZcashOverTorTest {
    private val original = ProxySelector.getDefault()
    private val zcash = URI("https://${ZcashTestnet.HOST}:${ZcashTestnet.PORT}")

    @Before fun install() {
        // The computer running the test may have a proxy of its own.
        ProxySelector.setDefault(ProxySelector.of(null))
        ZcashOverTor.install()
    }

    @After fun restore() {
        ProxySelector.setDefault(original)
        TorPreferenceManager.set(RuntimeEnvironment.getApplication(), TorMode.ON)
    }

    private fun proxyFor(uri: URI) = ProxySelector.getDefault().select(uri).first()

    @Test
    fun `with Tor on, Zcash gets a proxy on this phone and nothing else does`() {
        TorPreferenceManager.set(RuntimeEnvironment.getApplication(), TorMode.ON)
        val proxy = proxyFor(zcash)
        assertEquals(Proxy.Type.HTTP, proxy.type())
        assertTrue((proxy.address() as InetSocketAddress).address.isLoopbackAddress)
        assertFalse(proxyFor(URI("https://example.com")).address() == proxy.address())
    }

    @Test
    fun `with Tor off, Zcash connects as usual`() {
        TorPreferenceManager.set(RuntimeEnvironment.getApplication(), TorMode.OFF)
        assertEquals(Proxy.NO_PROXY, proxyFor(zcash))
    }

    @Test
    fun `the proxy leads nowhere but the Zcash server`() {
        TorPreferenceManager.set(RuntimeEnvironment.getApplication(), TorMode.ON)
        Socket().use {
            it.connect(proxyFor(zcash).address(), 5_000)
            it.soTimeout = 10_000
            it.getOutputStream().write("CONNECT example.com:443 HTTP/1.1\r\n\r\n".toByteArray())
            assertTrue(it.getInputStream().bufferedReader().readLine().contains("503"))
        }
    }
}
