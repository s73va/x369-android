package com.bitchat.android.x369.coins

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.IOException
import java.math.BigDecimal
import java.math.BigInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** Minimal Ethereum JSON-RPC client. [client] is asked per call so it follows the app's Tor setting. */
class EvmRpc(private val url: String, private val client: () -> OkHttpClient) {
    class RpcError(message: String) : IOException(message)

    fun call(method: String, vararg params: JsonElement): JsonElement {
        val body = JsonObject().apply {
            addProperty("jsonrpc", "2.0")
            addProperty("id", 1)
            addProperty("method", method)
            add("params", JsonArray().apply { params.forEach(::add) })
        }
        val request = Request.Builder().url(url).post(body.toString().toRequestBody(JSON)).build()
        client().newCall(request).execute().use { response ->
            val text = response.body.string()
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val json = runCatching { JsonParser.parseString(text).asJsonObject }
                .getOrElse { throw IOException("Unexpected reply from the network", it) }
            json.get("error")?.takeUnless { it.isJsonNull }?.let { error ->
                val message = runCatching { error.asJsonObject.get("message").asString }.getOrNull()
                throw RpcError(message?.take(200) ?: "Request refused")
            }
            return json.get("result") ?: throw IOException("Unexpected reply from the network")
        }
    }

    private companion object {
        val JSON = "application/json".toMediaType()
    }
}

/** USDT held by a key on this phone, sent as a plain transfer of the chain's native token. */
class UsdtWallet(private val privateKey: BigInteger, private val rpc: EvmRpc) : CoinWallet {
    override val coin = Coin.USDT
    private val address: String = EvmAddress.fromPrivateKey(privateKey)
    private val _status = MutableStateFlow(CoinStatus(address = address))
    override val status = _status.asStateFlow()
    private val sending = Mutex()

    override fun normalizeAddress(text: String): String? = EvmAddress.normalize(text)

    override suspend fun keepInSync() {
        while (true) {
            refresh()
            delay(REFRESH_MILLIS)
        }
    }

    internal suspend fun refresh() {
        try {
            val balance = network { BigDecimal(balanceWei(), StableTestnet.DECIMALS) }
            _status.update { it.copy(total = balance, spendable = balance, note = null) }
        } catch (e: CoinException) {
            _status.update { it.copy(note = e.message) }
        }
    }

    override suspend fun prepare(to: String, amount: BigDecimal): PreparedPayment {
        val fee = network { BigDecimal(gasPrice().multiply(TRANSFER_GAS), StableTestnet.DECIMALS) }
        return object : PreparedPayment {
            override val fee = fee
            override suspend fun send() = this@UsdtWallet.send(to, amount)
        }
    }

    internal suspend fun send(to: String, amount: BigDecimal): SendResult = sending.withLock {
        val recipient = normalizeAddress(to) ?: throw CoinException("That is not a valid address.")
        val value = amount.movePointRight(StableTestnet.DECIMALS).toBigIntegerExact()
        val signed = network {
            // Refuse to sign for any other chain, whatever server the app was pointed at.
            if (quantity(rpc.call("eth_chainId")) != BigInteger.valueOf(StableTestnet.CHAIN_ID)) {
                throw CoinException("The server is not on ${coin.network}. Nothing was sent.")
            }
            val maxFee = gasPrice().multiply(BigInteger.valueOf(2))
            // A plain transfer costs 21,000 gas; a contract recipient can need more.
            val gas = quantity(
                rpc.call("eth_estimateGas", JsonObject().apply {
                    addProperty("from", address)
                    addProperty("to", recipient)
                    addProperty("value", "0x" + value.toString(16))
                })
            ).max(TRANSFER_GAS)
            if (balanceWei() < value.add(maxFee.multiply(gas))) {
                throw CoinException("Not enough USDT for this amount plus the network fee.")
            }
            val nonce = quantity(rpc.call("eth_getTransactionCount", text(address), text("pending")))
            EvmSigner.sign(
                EvmTransfer(StableTestnet.CHAIN_ID, nonce, BigInteger.ZERO, maxFee, gas, recipient, value),
                privateKey,
            )
        }
        withContext(Dispatchers.IO) {
            try {
                rpc.call("eth_sendRawTransaction", text(signed.raw))
                SendResult.Sent(signed.hash)
            } catch (e: EvmRpc.RpcError) {
                throw CoinException("The network refused the payment: ${e.message}", e)
            } catch (_: IOException) {
                // The request may have arrived even though the reply did not.
                SendResult.Unknown(signed.hash)
            }
        }
    }

    override suspend fun check(txId: String): PaymentCheck = network {
        val tx = rpc.call("eth_getTransactionByHash", text(txId))
        if (!tx.isJsonObject) return@network PaymentCheck(PaymentStatus.NOT_FOUND, null, false)
        val to = tx.asJsonObject.get("to")?.takeIf { it.isJsonPrimitive }?.asString
        val amount = BigDecimal(quantity(tx.asJsonObject.get("value")), StableTestnet.DECIMALS)
        val receipt = rpc.call("eth_getTransactionReceipt", text(txId))
        val status = when {
            !receipt.isJsonObject -> PaymentStatus.PENDING
            quantity(receipt.asJsonObject.get("status")) == BigInteger.ONE -> PaymentStatus.CONFIRMED
            else -> PaymentStatus.FAILED
        }
        PaymentCheck(status, amount, to.equals(address, ignoreCase = true))
    }

    private fun balanceWei() = quantity(rpc.call("eth_getBalance", text(address), text("latest")))

    private fun gasPrice(): BigInteger = quantity(rpc.call("eth_gasPrice"))

    private suspend fun <T> network(block: () -> T): T = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (e: EvmRpc.RpcError) {
            throw CoinException("The network refused the request: ${e.message}", e)
        } catch (e: IOException) {
            throw CoinException("Can't reach ${coin.network}. Check your connection.", e)
        }
    }

    private fun text(value: String) = com.google.gson.JsonPrimitive(value)

    private fun quantity(value: JsonElement?): BigInteger = try {
        BigInteger(checkNotNull(value).asString.removePrefix("0x"), 16)
    } catch (e: RuntimeException) {
        throw IOException("Unexpected reply from the network", e)
    }

    private companion object {
        const val REFRESH_MILLIS = 10_000L
        val TRANSFER_GAS: BigInteger = BigInteger.valueOf(21_000)
    }
}
