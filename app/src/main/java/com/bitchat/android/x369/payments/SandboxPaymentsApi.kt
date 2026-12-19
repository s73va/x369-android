package com.bitchat.android.x369.payments

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID
import java.util.concurrent.TimeUnit

data class SandboxAccount(
    val id: String,
    val ownerId: String,
    val asset: String,
    val name: String,
    val balance: String,
    /** Set for USDC accounts: send testnet USDC here to fund the account. */
    val depositAddress: String? = null,
    val chain: String? = null,
)

data class UsdcWithdrawal(val id: String, val status: String, val amount: String, val hash: String?)

data class SandboxEntry(
    val transferId: String,
    val amount: String,
    val balanceAfter: String,
    val createdAt: String,
)

data class SandboxTransfer(val id: String, val description: String)

/** An error the backend reported, with its stable code (for example `insufficient_funds`). */
class SandboxApiException(val code: String, message: String) : Exception(message)

/**
 * Client for the x369 sandbox backend (`backend/` in the iOS repo). Every
 * write sends a fresh Idempotency-Key unless the caller passes one, so a retry
 * of the same call never moves money twice.
 */
class SandboxPaymentsApi(
    baseUrl: String,
    private val apiKey: String,
    private val client: OkHttpClient = defaultClient,
) {
    private val base: HttpUrl = baseUrl.trim().toHttpUrlOrNull()
        ?: throw SandboxApiException("invalid_server", "Server address is not a valid http(s) URL")

    suspend fun health(): Boolean = withContext(Dispatchers.IO) {
        call("GET", "health", null, null, auth = false).get("status")?.asString == "ok"
    }

    suspend fun openAccount(ownerId: String, asset: SandboxAsset): SandboxAccount = withContext(Dispatchers.IO) {
        val body = JsonObject().apply {
            addProperty("ownerId", ownerId)
            addProperty("asset", asset.code)
        }
        call("POST", "v1/accounts", body, null).toAccount()
    }

    suspend fun account(id: String): SandboxAccount = withContext(Dispatchers.IO) {
        call("GET", "v1/accounts/$id", null, null).toAccount()
    }

    suspend fun entries(id: String): List<SandboxEntry> = withContext(Dispatchers.IO) {
        call("GET", "v1/accounts/$id/entries", null, null)
            .getAsJsonArray("entries")
            .map { it.asJsonObject }
            .map {
                SandboxEntry(
                    transferId = it.get("transferId").asString,
                    amount = it.get("amount").asString,
                    balanceAfter = it.get("balanceAfter").asString,
                    createdAt = it.get("createdAt").asString,
                )
            }
    }

    suspend fun deposit(
        accountId: String,
        amount: String,
        idempotencyKey: String = UUID.randomUUID().toString(),
    ): SandboxTransfer = withContext(Dispatchers.IO) {
        val body = JsonObject().apply {
            addProperty("accountId", accountId)
            addProperty("amount", amount)
        }
        call("POST", "v1/sandbox/deposits", body, idempotencyKey).toTransfer()
    }

    suspend fun pay(
        fromAccountId: String,
        toAccountId: String,
        amount: String,
        description: String?,
        idempotencyKey: String = UUID.randomUUID().toString(),
    ): SandboxTransfer = withContext(Dispatchers.IO) {
        val body = JsonObject().apply {
            addProperty("fromAccountId", fromAccountId)
            addProperty("toAccountId", toAccountId)
            addProperty("amount", amount)
            if (!description.isNullOrBlank()) addProperty("description", description)
        }
        call("POST", "v1/payments", body, idempotencyKey).toTransfer()
    }

    /** Sends USDC on-chain from a USDC account to an outside wallet address. */
    suspend fun withdrawUsdc(
        accountId: String,
        toAddress: String,
        amount: String,
        idempotencyKey: String = UUID.randomUUID().toString(),
    ): UsdcWithdrawal = withContext(Dispatchers.IO) {
        val body = JsonObject().apply {
            addProperty("accountId", accountId)
            addProperty("toAddress", toAddress)
            addProperty("amount", amount)
        }
        val json = call("POST", "v1/usdc/withdrawals", body, idempotencyKey)
        UsdcWithdrawal(
            id = json.get("id").asString,
            status = json.get("status").asString,
            amount = json.get("amount").asString,
            hash = json.get("hash")?.takeIf { !it.isJsonNull }?.asString,
        )
    }

    private fun call(
        method: String,
        path: String,
        body: JsonObject?,
        idempotencyKey: String?,
        auth: Boolean = true,
    ): JsonObject {
        val url = base.newBuilder().addPathSegments(path).build()
        val builder = Request.Builder().url(url)
        if (auth) builder.header("Authorization", "Bearer $apiKey")
        if (idempotencyKey != null) builder.header("Idempotency-Key", idempotencyKey)
        val requestBody = body?.let { gson.toJson(it).toRequestBody(JSON) }
        builder.method(method, requestBody ?: if (method == "POST") "{}".toRequestBody(JSON) else null)

        client.newCall(builder.build()).execute().use { response ->
            val text = response.body.string()
            val json = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull()
            if (!response.isSuccessful) {
                val error = json?.getAsJsonObject("error")
                throw SandboxApiException(
                    error?.get("code")?.asString ?: "http_${response.code}",
                    error?.get("message")?.asString ?: "Server returned ${response.code}",
                )
            }
            return json ?: throw SandboxApiException("invalid_response", "Server did not return JSON")
        }
    }

    private fun JsonObject.toAccount() = SandboxAccount(
        id = get("id").asString,
        ownerId = get("ownerId")?.takeIf { !it.isJsonNull }?.asString.orEmpty(),
        asset = get("asset").asString,
        name = get("name").asString,
        balance = get("balance").asString,
        depositAddress = get("depositAddress")?.takeIf { !it.isJsonNull }?.asString,
        chain = get("chain")?.takeIf { !it.isJsonNull }?.asString,
    )

    private fun JsonObject.toTransfer() = SandboxTransfer(
        id = get("id").asString,
        description = get("description")?.asString.orEmpty(),
    )

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
        val gson = Gson()
        val defaultClient: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }
}
