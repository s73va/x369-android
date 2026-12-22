package com.bitchat.android.x369.coins

import com.bitchat.android.BuildConfig
import java.math.BigDecimal
import java.math.RoundingMode
import kotlinx.coroutines.flow.StateFlow

/**
 * Coins in the wallet. Test networks only: every constant below points at a
 * network whose coins are free and worthless.
 */
enum class Coin(val code: String, val title: String, val network: String, val displayDecimals: Int) {
    /**
     * USDT0 on Stable's testnet. It is the chain's own gas token, so a user
     * needs one balance only and never has to find ETH to pay a fee.
     */
    USDT("USDT", "Tether", "Stable testnet", 6),

    XMR("XMR", "Monero", "Monero stagenet", 12),

    ZEC("ZEC", "Zcash", "Zcash testnet", 8);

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

    val faucet: String get() = when (this) {
        USDT -> StableTestnet.FAUCET
        XMR -> MoneroStagenet.FAUCET
        ZEC -> ZcashTestnet.FAUCET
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

object MoneroStagenet {
    const val NODE = "https://xmr.nodely.dev:38089"
    const val EXPLORER_TX = "https://stagenet.xmrchain.net/tx/"
    const val FAUCET = "https://faucet-stagenet.xmr.nodely.dev/"
}

object ZcashTestnet {
    const val HOST = "testnet.zec.rocks"
    const val PORT = 443
    const val EXPLORER_TX = "https://testnet.zcashexplorer.app/transactions/"
    const val FAUCET = "https://zcashfaucet.jinolabs.xyz/"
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

/** A payment the user is about to confirm. [close] releases it if they change their mind. */
interface PreparedPayment : AutoCloseable {
    val fee: BigDecimal
    suspend fun send(): SendResult
    override fun close() {}
}

/**
 * [total] is null until the balance is known. [spendable] can be lower: some
 * coins hold back money that has only just arrived. [note] says what the
 * wallet is doing, when the user should know.
 */
data class CoinStatus(
    val address: String? = null,
    val total: BigDecimal? = null,
    val spendable: BigDecimal? = null,
    val note: String? = null,
)

/** One coin's wallet. Implementations do their own threading. */
interface CoinWallet {
    val coin: Coin
    val status: StateFlow<CoinStatus>
    /** Keeps [status] current until cancelled. Problems are reported through [CoinStatus.note]. */
    suspend fun keepInSync()
    /** The canonical form of [text] if it is an address this coin can pay on this network. */
    fun normalizeAddress(text: String): String?
    suspend fun prepare(to: String, amount: BigDecimal): PreparedPayment
    suspend fun check(txId: String): PaymentCheck
    /** Releases background resources when the wallet is erased. */
    fun close() {}
}

/** Where to start scanning. Without one, Monero and Zcash would read years of blocks. */
interface WalletBirthday {
    val earliestEpochSecond: Long
    /** True while the wallet is so new that nobody can have paid it yet. */
    val justCreated: Boolean
    /** Monero's remembered starting height, or [current] when [justCreated], or null if unknown. */
    fun startHeight(current: () -> Int): Int?
}
