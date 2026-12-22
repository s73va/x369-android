package com.bitchat.android.x369.coins

import android.content.Context
import android.os.SystemClock
import cash.z.ecc.android.sdk.CloseableSynchronizer
import cash.z.ecc.android.sdk.SdkSynchronizer
import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.WalletInitMode
import cash.z.ecc.android.sdk.exception.TransactionEncoderException
import cash.z.ecc.android.sdk.model.Account
import cash.z.ecc.android.sdk.model.AccountBalance
import cash.z.ecc.android.sdk.model.AccountCreateSetup
import cash.z.ecc.android.sdk.model.FirstClassByteArray
import cash.z.ecc.android.sdk.model.TransactionState
import cash.z.ecc.android.sdk.model.TransactionSubmitResult
import cash.z.ecc.android.sdk.model.UnifiedAddressRequest
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.android.sdk.model.ZcashNetwork
import co.electriccoin.lightwallet.client.model.LightWalletEndpoint
import com.bitchat.android.net.TorMode
import com.bitchat.android.net.TorPreferenceManager
import java.io.File
import java.io.IOException
import java.math.BigDecimal
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

object ZcashAddress {
    private const val PREFIX = "utest"
    private const val CHARSET = "qpzry9x8gf2tvdw0s3jn54khce6mua7l"
    private const val BECH32M = 0x2bc830a3
    private val GENERATOR = intArrayOf(0x3b6a57b2, 0x26508e6d, 0x1ea119fa, 0x3d4233dd, 0x2a1462b3)

    /**
     * Accepts testnet unified addresses with a valid checksum. The older kinds are
     * left out: transparent payments are public, and the network has stopped
     * taking new payments to Sapling addresses.
     */
    fun normalize(text: String): String? {
        val address = text.trim().lowercase(java.util.Locale.ROOT)
        if (!address.startsWith("${PREFIX}1") || address.length !in 60..1000) return null
        val data = address.drop(PREFIX.length + 1).map { CHARSET.indexOf(it) }
        if (data.any { it < 0 }) return null
        val expanded = PREFIX.map { it.code shr 5 } + 0 + PREFIX.map { it.code and 31 }
        return address.takeIf { checksum(expanded + data) == BECH32M }
    }

    private fun checksum(values: List<Int>): Int = values.fold(1) { sum, value ->
        val top = sum ushr 25
        GENERATOR.foldIndexed(((sum and 0x1ffffff) shl 5) xor value) { bit, next, generator ->
            if ((top ushr bit) and 1 == 1) next xor generator else next
        }
    }
}

/**
 * Shielded Zcash held on this phone. The phone scans the chain itself, so the
 * public server never learns the balance or which payments belong to it.
 *
 * With Tor on, lookups about this wallet and its payments go through the Zcash
 * library's own Tor connection. The library always downloads the public blocks
 * directly, which shows the server that this phone uses Zcash, and no more.
 */
class ZcashCoinWallet(
    private val context: Context,
    private val seed: ByteArray,
    private val birthday: WalletBirthday,
) : CoinWallet {
    override val coin = Coin.ZEC
    private val _status = MutableStateFlow(CoinStatus(note = "Opening…"))
    override val status = _status.asStateFlow()

    private class Open(val synchronizer: CloseableSynchronizer, val account: Account, val overTor: Boolean)

    /** Prompts a regular look at the Tor setting and at whether the connection is back. */
    private val ticks = flow {
        while (true) {
            emit(Unit)
            delay(TICK_MILLIS)
        }
    }

    private val opening = Mutex()
    /** Held while a payment is in progress, so that leaving the wallet does not cut it short. */
    private val working = Mutex()
    private var open: Open? = null
    @Volatile private var closed = false

    override fun normalizeAddress(text: String): String? = ZcashAddress.normalize(text)

    override suspend fun keepInSync() {
        try {
            while (true) {
                try {
                    follow(open())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.w("ZcashWallet", "Sync stopped: ${e.javaClass.simpleName}")
                    _status.update { it.copy(note = UNREACHABLE) }
                    delay(RETRY_MILLIS)
                }
            }
        } finally {
            withContext(NonCancellable) { working.withLock { stop() } }
        }
    }

    /** Shows the wallet's progress until the Tor setting changes. */
    private suspend fun follow(current: Open) {
        val address = current.synchronizer.getCustomUnifiedAddress(current.account, UnifiedAddressRequest.Orchard)
        _status.update { it.copy(address = address) }
        var lostSince: Long? = null
        combine(
            current.synchronizer.status,
            current.synchronizer.progress,
            current.synchronizer.walletBalances,
            ticks,
        ) { state, progress, balances, _ ->
            // Some errors end the library's sync for good without closing it, so start it again.
            val now = SystemClock.elapsedRealtime()
            val lost = if (state == Synchronizer.Status.DISCONNECTED) lostSince ?: now else null
            lostSince = lost
            if (lost != null && now - lost > RESTART_MILLIS) {
                stop()
                throw IOException("Zcash sync stopped")
            }
            val balance = balances?.get(current.account.accountUuid)
            val note = when (state) {
                Synchronizer.Status.SYNCED ->
                    if (current.overTor) "Zcash blocks are downloaded directly, not through Tor." else null
                Synchronizer.Status.DISCONNECTED -> UNREACHABLE
                else -> "Syncing, ${progress.toPercentage()}% done."
            }
            CoinStatus(address, balance?.total(), balance?.spendable(), note)
        }.takeWhile { current.overTor == torEnabled() }.collect { _status.value = it }
    }

    override suspend fun prepare(to: String, amount: BigDecimal): PreparedPayment {
        val recipient = normalizeAddress(to) ?: throw CoinException("That is not a valid address.")
        val zatoshi = Zatoshi(amount.movePointRight(DECIMALS).longValueExact())
        val state = status.value
        if (state.spendable == null || state.spendable < amount) {
            throw CoinException(
                if (state.total != null && state.total >= amount) {
                    "That Zcash arrived recently. It can be spent after a few more blocks."
                } else {
                    "Not enough ZEC for this amount."
                }
            )
        }
        val proposal = working.withLock {
            val current = open()
            try {
                current.synchronizer.proposeTransfer(current.account, recipient, zatoshi)
            } catch (e: TransactionEncoderException) {
                throw CoinException("Not enough ZEC for this amount and the network fee.", e)
            }
        }
        return object : PreparedPayment {
            override val fee: BigDecimal = proposal.totalFeeRequired().toZec()
            override suspend fun send(): SendResult = working.withLock {
                val current = open()
                val results = try {
                    current.synchronizer
                        .createProposedTransactions(proposal, current.account, FirstClassByteArray(seed.copyOf()))
                        .toList()
                } catch (e: TransactionEncoderException) {
                    // Raised while the payment is still being built, before anything is sent.
                    throw CoinException("Zcash could not build this payment. Nothing was sent.", e)
                }
                val last = results.lastOrNull() ?: throw CoinException("Nothing was sent.")
                val failure = results.filterIsInstance<TransactionSubmitResult.Failure>().firstOrNull()
                when {
                    results.all { it is TransactionSubmitResult.Success } -> SendResult.Sent(last.txIdString())
                    results.size == 1 && failure != null && !failure.grpcError && !failure.isTorFailure ->
                        throw CoinException("The network refused the payment.")
                    else -> SendResult.Unknown(last.txIdString())
                }
            }
        }
    }

    override suspend fun check(txId: String): PaymentCheck = working.withLock {
        val tx = open().synchronizer.allTransactions.first().firstOrNull { it.txId.txIdString() == txId }
            ?: return PaymentCheck(PaymentStatus.NOT_FOUND, null, false)
        val status = when {
            tx.minedHeight != null -> PaymentStatus.CONFIRMED
            tx.transactionState == TransactionState.Expired -> PaymentStatus.FAILED
            else -> PaymentStatus.PENDING
        }
        PaymentCheck(status, tx.netValue.toZec().abs(), toMe = !tx.isSentTransaction)
    }

    override fun close() {
        closed = true
        open?.synchronizer?.close()
        open = null
        seed.fill(0)
    }

    private fun stop() {
        open?.synchronizer?.close()
        open = null
    }

    private suspend fun open(): Open = opening.withLock {
        check(!closed) { "Wallet erased" }
        val overTor = torEnabled()
        open?.let { if (it.overTor == overTor) return it }
        stop()
        withContext(Dispatchers.IO) {
            val app = context.applicationContext
            val ready = File(dataDir(app), "x369-ready")
            val exists = ready.exists()
            // Without the marker a first start was cut short, so begin again.
            if (!exists) Synchronizer.erase(app, NETWORK)
            val synchronizer = Synchronizer.new(
                birthday = if (birthday.justCreated) null else SdkSynchronizer.estimateBirthdayHeight(
                    app, Instant.fromEpochSeconds(birthday.earliestEpochSecond), NETWORK,
                ),
                context = app,
                lightWalletEndpoint = LightWalletEndpoint(ZcashTestnet.HOST, ZcashTestnet.PORT, isSecure = true),
                setup = if (exists) null else AccountCreateSetup("x369", null, FirstClassByteArray(seed.copyOf())),
                walletInitMode = when {
                    exists -> WalletInitMode.ExistingWallet
                    birthday.justCreated -> WalletInitMode.NewWallet
                    else -> WalletInitMode.RestoreWallet
                },
                zcashNetwork = NETWORK,
                isTorEnabled = overTor,
                isExchangeRateEnabled = false,
            )
            try {
                val account = synchronizer.getAccounts().first()
                if (!exists) check(ready.createNewFile())
                Open(synchronizer, account, overTor).also { open = it }
            } catch (e: Exception) {
                synchronizer.close()
                throw e
            }
        }
    }

    private fun torEnabled() = TorPreferenceManager.modeFlow.value == TorMode.ON

    private fun shieldedPools(balance: AccountBalance) = listOf(balance.sapling, balance.orchard, balance.ironwood)
    private fun AccountBalance.total() = shieldedPools(this).sumOf { it.total.toZec() }
    private fun AccountBalance.spendable() = shieldedPools(this).sumOf { it.available.toZec() }
    private fun Zatoshi.toZec(): BigDecimal = BigDecimal.valueOf(value, DECIMALS)

    companion object {
        private const val DECIMALS = 8
        private const val RETRY_MILLIS = 15_000L
        private const val TICK_MILLIS = 5_000L
        private const val RESTART_MILLIS = 60_000L
        private const val UNREACHABLE = "Can't reach Zcash testnet. Trying again."
        private val NETWORK = ZcashNetwork.Testnet

        /** Where the Zcash library keeps its databases. */
        private fun dataDir(context: Context) = File(context.noBackupFilesDir, "co.electricoin.zcash")

        /** Removes everything the library stored. It never stores the recovery phrase or spending keys. */
        internal fun eraseFiles(context: Context): Boolean {
            val app = context.applicationContext
            val prefsGone = listOf("cash.z.ecc.android.sdk", "cash.z.ecc.android.sdk.encrypted").map {
                app.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
            }
            return dataDir(app).deleteRecursively() && prefsGone.all { it }
        }
    }
}
