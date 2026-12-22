package com.bitchat.android.x369.coins

import com.google.gson.JsonParser
import java.math.BigDecimal
import java.math.BigInteger
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// OkHttp resolves to its Android build here, which needs the Android runtime.
@RunWith(RobolectricTestRunner::class)
class UsdtWalletTest {
    private val server = MockWebServer()
    private val calls = CopyOnWriteArrayList<String>()
    private val results = mutableMapOf(
        "eth_chainId" to "\"0x899\"",
        "eth_gasPrice" to "\"0x3b9aca00\"",
        "eth_estimateGas" to "\"0x5208\"",
        "eth_getBalance" to "\"0x1bc16d674ec80000\"", // 2.0
        "eth_getTransactionCount" to "\"0x0\"",
        "eth_sendRawTransaction" to "\"0x00\"",
    )
    private var dropBroadcast = false
    private lateinit var wallet: UsdtWallet
    private val to = "0x9858EfFD232B4033E47d90003D41EC34EcaEda94"

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val method = JsonParser.parseString(request.body!!.utf8()).asJsonObject["method"].asString
                calls += method
                if (dropBroadcast && method == "eth_sendRawTransaction") {
                    return MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build()
                }
                return MockResponse(body = """{"jsonrpc":"2.0","id":1,"result":${results[method]}}""")
            }
        }
        server.start()
        val client = OkHttpClient.Builder().retryOnConnectionFailure(false).build()
        wallet = UsdtWallet(BigInteger.TEN, EvmRpc(server.url("/").toString()) { client })
    }

    @After
    fun tearDown() = server.close()

    @Test
    fun `balance is read exactly`() = runBlocking {
        wallet.refresh()
        assertEquals(0, BigDecimal("2").compareTo(wallet.status.value.total))
    }

    @Test
    fun `a payment is signed and broadcast once`() = runBlocking {
        assertTrue(wallet.send(to, BigDecimal("1.5")) is SendResult.Sent)
        assertEquals(1, calls.count { it == "eth_sendRawTransaction" })
    }

    @Test
    fun `another chain is refused before anything is broadcast`() {
        results["eth_chainId"] = "\"0x1\""
        assertThrows(CoinException::class.java) { runBlocking { wallet.send(to, BigDecimal.ONE) } }
        assertFalse("eth_sendRawTransaction" in calls)
    }

    @Test
    fun `the fee must fit in the balance too`() {
        assertThrows(CoinException::class.java) { runBlocking { wallet.send(to, BigDecimal("2")) } }
        assertFalse("eth_sendRawTransaction" in calls)
    }

    @Test
    fun `a lost reply is reported as unknown, not as a failure`() = runBlocking {
        dropBroadcast = true
        val result = wallet.send(to, BigDecimal.ONE)
        assertTrue(result is SendResult.Unknown)
        assertTrue((result as SendResult.Unknown).txId.matches(Regex("0x[0-9a-f]{64}")))
    }

    @Test
    fun `check reports what the chain says`() = runBlocking {
        results["eth_getTransactionByHash"] = "null"
        assertEquals(PaymentStatus.NOT_FOUND, wallet.check("0x1").status)

        results["eth_getTransactionByHash"] =
            """{"to":"${wallet.status.value.address!!.lowercase()}","value":"0xde0b6b3a7640000"}"""
        results["eth_getTransactionReceipt"] = "null"
        assertEquals(PaymentStatus.PENDING, wallet.check("0x1").status)

        results["eth_getTransactionReceipt"] = """{"status":"0x1"}"""
        val check = wallet.check("0x1")
        assertEquals(PaymentStatus.CONFIRMED, check.status)
        assertTrue(check.toMe)
        assertEquals(0, BigDecimal.ONE.compareTo(check.amount))

        results["eth_getTransactionReceipt"] = """{"status":"0x0"}"""
        assertEquals(PaymentStatus.FAILED, wallet.check("0x1").status)
    }
}
