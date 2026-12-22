package com.bitchat.android.x369.coins

import com.bitchat.android.BuildConfig
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Coins in the wallet. Test networks only: every constant below points at a
 * network whose coins are free and worthless.
 */
enum class Coin(val code: String, val title: String, val network: String, val displayDecimals: Int) {
    /**
     * USDT0 on Stable's testnet. It is the chain's own gas token, so a user
     * needs one balance only and never has to find ETH to pay a fee.
     */
    USDT("USDT", "Tether", "Stable testnet", 6);

    /** [text] as an exact amount, or null unless it is positive and within the coin's decimals. */
    fun parseAmount(text: String): BigDecimal? {
        val trimmed = text.trim()
        if (trimmed.length > 24 || !AMOUNT.matches(trimmed)) return null
        val value = BigDecimal(trimmed)
        return value.takeIf { it.signum() > 0 && it.stripTrailingZeros().scale() <= displayDecimals }
    }

    /** Rounds down, so a balance is never shown as more than it is. */
    fun format(amount: BigDecimal): String {
        val shown = amount.setScale(displayDecimals, RoundingMode.DOWN).stripTrailingZeros()
        return "${shown.setScale(maxOf(2, shown.scale())).toPlainString()} $code"
    }

    private companion object {
        val AMOUNT = Regex("^\\d+(\\.\\d+)?$")
    }
}

object StableTestnet {
    const val CHAIN_ID = 2201L
    const val DECIMALS = 18
    const val EXPLORER_TX = "https://testnet.stablescan.xyz/tx/"
    const val FAUCET = "https://faucet.stable.xyz"
    val rpcUrl: String get() = BuildConfig.X369_USDT_RPC
}

sealed interface SendResult {
    data class Sent(val txId: String) : SendResult
    /** The network did not answer after the payment was handed over: it may or may not go through. */
    data class Unknown(val txId: String) : SendResult
}

enum class PaymentStatus { PENDING, CONFIRMED, FAILED, NOT_FOUND }

/** What the chain says about a payment, as opposed to what a chat message claims. */
data class PaymentCheck(val status: PaymentStatus, val amount: BigDecimal?, val toMe: Boolean)

class CoinException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** One coin's wallet. Implementations do their own threading. */
interface CoinWallet {
    val coin: Coin
    val address: String
    suspend fun balance(): BigDecimal
    suspend fun estimateFee(): BigDecimal
    /** The canonical form of [text] if it is an address this coin can pay on this network. */
    fun normalizeAddress(text: String): String?
    suspend fun send(to: String, amount: BigDecimal): SendResult
    suspend fun check(txId: String): PaymentCheck
}
