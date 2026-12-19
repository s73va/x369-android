package com.bitchat.android.x369.payments

import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// OkHttp's Android build needs the Android platform, as in GitHubReleaseClientTest.
@RunWith(RobolectricTestRunner::class)
class SandboxPaymentsApiTest {
    private lateinit var server: MockWebServer
    private lateinit var api: SandboxPaymentsApi

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        api = SandboxPaymentsApi(server.url("/").toString(), "test-key")
    }

    @After
    fun tearDown() {
        server.close()
    }

    private fun json(code: Int, body: String) =
        MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()

    @Test
    fun `pay sends the amount, key and an idempotency key`() = runTest {
        server.enqueue(json(201, """{"id":"t1","description":"dinner","postings":[]}"""))

        val transfer = api.pay("from-1", "to-2", "25.50", "dinner", idempotencyKey = "key-1")

        assertEquals("t1", transfer.id)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/v1/payments", request.url.encodedPath)
        assertEquals("Bearer test-key", request.headers["Authorization"])
        assertEquals("key-1", request.headers["Idempotency-Key"])
        val body = request.body!!.utf8()
        assertTrue(body, body.contains("\"amount\":\"25.50\""))
        assertTrue(body, body.contains("\"toAccountId\":\"to-2\""))
    }

    @Test
    fun `reads an account with its balance`() = runTest {
        server.enqueue(
            json(200, """{"id":"a1","ownerId":"o1","asset":"GBP","name":"GBP account","balance":"74.50","createdAt":"x"}"""),
        )

        val account = api.account("a1")

        assertEquals(SandboxAccount("a1", "o1", "GBP", "GBP account", "74.50"), account)
        assertEquals("/v1/accounts/a1", server.takeRequest().url.encodedPath)
    }

    @Test
    fun `surfaces the backend's error code`() = runTest {
        server.enqueue(json(422, """{"error":{"code":"insufficient_funds","message":"no"}}"""))

        try {
            api.pay("a", "b", "1.00", null)
            fail("expected an error")
        } catch (e: SandboxApiException) {
            assertEquals("insufficient_funds", e.code)
        }
    }

    @Test
    fun `each write gets a different idempotency key by default`() = runTest {
        server.enqueue(json(201, """{"id":"t1","description":"","postings":[]}"""))
        server.enqueue(json(201, """{"id":"t2","description":"","postings":[]}"""))

        api.deposit("a1", "10.00")
        api.deposit("a1", "10.00")

        val first = server.takeRequest().headers["Idempotency-Key"]
        val second = server.takeRequest().headers["Idempotency-Key"]
        assertNotNull(first)
        assertTrue(first != second)
    }

    @Test
    fun `reads a USDC account's deposit address and sends a withdrawal`() = runTest {
        server.enqueue(
            json(200, """{"id":"a1","ownerId":"o1","asset":"USDC","name":"USDC account","balance":"10.000000","depositAddress":"0xabc","chain":"base-sepolia","createdAt":"x"}"""),
        )
        server.enqueue(json(201, """{"id":"w1","status":"PENDING","amount":"5.000000","hash":null,"asset":"USDC"}"""))

        val account = api.account("a1")
        assertEquals("0xabc", account.depositAddress)
        assertEquals("base-sepolia", account.chain)
        server.takeRequest()

        val withdrawal = api.withdrawUsdc("a1", "0xdef", "5.000000", idempotencyKey = "k1")
        assertEquals("PENDING", withdrawal.status)
        assertEquals(null, withdrawal.hash)
        val request = server.takeRequest()
        assertEquals("/v1/usdc/withdrawals", request.url.encodedPath)
        assertEquals("k1", request.headers["Idempotency-Key"])
        val body = request.body!!.utf8()
        assertTrue(body, body.contains("\"toAddress\":\"0xdef\""))
    }

    @Test(expected = SandboxApiException::class)
    fun `rejects a server address that is not a URL`() {
        SandboxPaymentsApi("not a url", "k")
    }
}
