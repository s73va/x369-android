package com.bitchat.android.x369.coins

import android.content.Context
import androidx.security.crypto.EncryptedFile
import androidx.security.crypto.MasterKey
import com.google.gson.JsonParser
import im.molly.monero.sdk.HashDigest
import im.molly.monero.sdk.Ledger
import im.molly.monero.sdk.MoneroAmount
import im.molly.monero.sdk.MoneroNetwork
import im.molly.monero.sdk.MoneroNodeClient
import im.molly.monero.sdk.MoneroWallet
import im.molly.monero.sdk.PaymentDetail
import im.molly.monero.sdk.PaymentRequest
import im.molly.monero.sdk.PublicAddress
import im.molly.monero.sdk.RemoteNode
import im.molly.monero.sdk.RestorePoint
import im.molly.monero.sdk.SecretKey
import im.molly.monero.sdk.TxState
import im.molly.monero.sdk.WalletDataStore
import im.molly.monero.sdk.WalletProvider
import im.molly.monero.sdk.service.SandboxedWalletService
import im.molly.monero.sdk.singleNodeClient
import im.molly.monero.sdk.util.decodeBase58
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.math.BigDecimal
import java.math.BigInteger
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

object MoneroKeys {
    /** Order of the ed25519 base point. */
    private val L = BigInteger.ONE.shiftLeft(252).add(BigInteger("27742317777372353535851937790883648493"))
    private val STAGENET_ADDRESS = Regex("^[57][1-9A-HJ-NP-Za-km-z]{94}$")

    /**
     * The secret spend key for a BIP-39 seed: the BIP-44 key at
     * m/44'/128'/0'/0/0, read little-endian and reduced modulo the curve order.
     */
    fun spendKey(root: HdKey): ByteArray {
        val derived = root.derive("m/44'/128'/0'/0/0").privateKey.toFixedBytes(32)
        return BigInteger(1, derived.reversedArray()).mod(L).toFixedBytes(32).reversedArray()
    }

    /** Accepts stagenet main addresses and subaddresses with a valid checksum. */
    fun normalizeAddress(text: String): String? {
        val trimmed = text.trim()
        if (!STAGENET_ADDRESS.matches(trimmed)) return null
        val bytes = try {
            trimmed.decodeBase58()
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (bytes.size != 69 || bytes[0].toInt() !in setOf(24, 36)) return null
        val checksum = keccak256(bytes.copyOfRange(0, 65)).copyOfRange(0, 4)
        return trimmed.takeIf { checksum.contentEquals(bytes.copyOfRange(65, 69)) }
    }
}

/**
 * Monero held on this phone. The phone scans the chain itself, so the public
 * node it talks to never learns the balance or which payments belong to it.
 */
class MoneroCoinWallet(
    private val context: Context,
    private val spendKey: ByteArray,
    private val birthday: MoneroBirthday,
    private val client: () -> OkHttpClient,
) : CoinWallet {
    override val coin = Coin.XMR
    private val _status = MutableStateFlow(CoinStatus(note = "Opening…"))
    override val status = _status.asStateFlow()

    private class Open(val provider: WalletProvider, val node: MoneroNodeClient, val wallet: MoneroWallet)

    private val opening = Mutex()
    private var open: Open? = null
    @Volatile private var ledger: Ledger? = null
    @Volatile private var closed = false

    override fun normalizeAddress(text: String): String? = MoneroKeys.normalizeAddress(text)

    override suspend fun keepInSync() {
        while (true) {
            try {
                val wallet = open().wallet
                coroutineScope {
                    val updates = launch { wallet.ledger().collect(::show) }
                    try {
                        while (true) {
                            // Follow the current Tor setting.
                            open?.node?.httpClient = nodeClient()
                            _status.update { it.copy(note = it.note ?: "Checking for new payments…") }
                            // Cancelling the refresh only pauses it, so progress is kept between turns.
                            val result = withTimeoutOrNull(SYNC_SLICE_MILLIS) { wallet.awaitRefresh() }
                            wallet.save()
                            _status.update {
                                it.copy(note = when {
                                    result == null -> "Syncing. This can take a few minutes the first time."
                                    result.isError() -> UNREACHABLE
                                    else -> null
                                })
                            }
                            if (result != null) delay(REFRESH_MILLIS)
                        }
                    } finally {
                        updates.cancel()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("MoneroWallet", "Sync stopped: ${e.javaClass.simpleName}")
                _status.update { it.copy(note = UNREACHABLE) }
                delay(REFRESH_MILLIS)
            }
        }
    }

    override suspend fun prepare(to: String, amount: BigDecimal): PreparedPayment {
        val recipient = normalizeAddress(to) ?: throw CoinException("That is not a valid address.")
        val units = amount.movePointRight(MoneroAmount.ATOMIC_UNIT_SCALE).longValueExact()
        val state = status.value
        if (state.spendable == null || state.spendable < amount) {
            throw CoinException(
                if (state.total != null && state.total >= amount) {
                    "That Monero arrived recently. It can be spent after about 20 minutes."
                } else {
                    "Not enough XMR for this amount."
                }
            )
        }
        val transfer = try {
            open().wallet.createTransfer(
                PaymentRequest(
                    listOf(PaymentDetail(MoneroAmount(units), PublicAddress.parse(recipient))),
                    spendingAccountIndex = 0,
                )
            )
        } catch (e: IllegalStateException) {
            // The library reports every refusal this way, with wallet2's own wording.
            throw CoinException("Monero could not prepare this payment: ${e.message?.take(160)}", e)
        }
        val known = ledger?.transactionById?.keys.orEmpty().toSet()
        return object : PreparedPayment {
            override val fee: BigDecimal = transfer.fee.xmr
            override suspend fun send(): SendResult {
                try {
                    transfer.commit()
                } catch (e: IllegalStateException) {
                    throw CoinException("The network refused the payment: ${e.message?.take(160)}", e)
                }
                // commit() does not return the id, but the wallet lists the payment straight away.
                val txId = withTimeoutOrNull(TX_ID_WAIT_MILLIS) {
                    var found: String? = null
                    while (found == null) {
                        open().wallet.awaitRefresh()
                        found = ledger?.transactions?.firstOrNull { it.txId !in known && it.sent.isNotEmpty() }?.txId
                        if (found == null) delay(500)
                    }
                    found
                }
                open().wallet.save()
                return if (txId == null) SendResult.Unknown("") else SendResult.Sent(txId)
            }
            override fun close() = transfer.close()
        }
    }

    override suspend fun check(txId: String): PaymentCheck {
        withTimeoutOrNull(SYNC_SLICE_MILLIS) { open().wallet.awaitRefresh() }
        val tx = ledger?.transactionById?.get(HashDigest(txId).toString())
            ?: return PaymentCheck(PaymentStatus.NOT_FOUND, null, false)
        val status = when (tx.state) {
            is TxState.OnChain -> PaymentStatus.CONFIRMED
            TxState.Failed, TxState.OffChain -> PaymentStatus.FAILED
            else -> PaymentStatus.PENDING
        }
        return PaymentCheck(status, tx.amount.xmr.abs(), toMe = tx.sent.isEmpty())
    }

    override fun close() {
        closed = true
        open?.run {
            wallet.close()
            node.close()
            provider.disconnect()
        }
        open = null
        spendKey.fill(0)
    }

    private fun show(latest: Ledger) {
        ledger = latest
        val balance = latest.getBalance()
        _status.update {
            it.copy(
                address = latest.publicAddress.address,
                total = balance.totalAmount.xmr,
                spendable = balance.unlockedAmountAt(latest.checkedAt).xmr,
            )
        }
    }

    private suspend fun open(): Open = opening.withLock {
        check(!closed) { "Wallet erased" }
        open ?: withContext(Dispatchers.IO) {
            val provider = SandboxedWalletService.connect(context.applicationContext)
            val node = RemoteNode(MoneroStagenet.NODE, MoneroNetwork.Stagenet).singleNodeClient(nodeClient())
            val store = EncryptedStore(context)
            val wallet = if (walletFile(context).exists()) {
                // A damaged cache only costs a rescan: the keys come from the recovery phrase.
                runCatching { provider.openWallet(MoneroNetwork.Stagenet, store, node) }
                    .getOrElse { restore(provider, store, node) }
            } else {
                restore(provider, store, node)
            }
            Open(provider, node, wallet).also { open = it }
        }
    }

    private suspend fun restore(
        provider: WalletProvider, store: WalletDataStore, node: MoneroNodeClient,
    ): MoneroWallet {
        val from = birthday.startHeight { nodeHeight() }
            ?.let(RestorePoint::blockHeight)
            ?: RestorePoint.creationTime(birthday.earliestEpochSecond)
        return provider.restoreWallet(MoneroNetwork.Stagenet, store, node, SecretKey(spendKey), from)
    }

    private fun nodeHeight(): Int {
        val request = Request.Builder().url("${MoneroStagenet.NODE}/get_height").build()
        return nodeClient().newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            JsonParser.parseString(response.body.string()).asJsonObject["height"].asInt
        }
    }

    /** Block downloads are large, so they get longer than the app's 15-second limit. */
    private fun nodeClient(): OkHttpClient = client().newBuilder()
        .callTimeout(3, TimeUnit.MINUTES)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private class EncryptedStore(private val context: Context) : WalletDataStore {
        private fun encrypted() = EncryptedFile.Builder(
            context,
            walletFile(context),
            MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
            EncryptedFile.FileEncryptionScheme.AES256_GCM_HKDF_4KB,
        ).build()

        override suspend fun load(): InputStream = encrypted().openFileInput()

        override suspend fun save(writer: (OutputStream) -> Unit, overwrite: Boolean) {
            val file = walletFile(context)
            check(overwrite || !file.exists())
            // EncryptedFile will not overwrite. Losing the file midway costs a rescan, not coins.
            file.parentFile?.mkdirs()
            file.delete()
            encrypted().openFileOutput().use(writer)
        }
    }

    companion object {
        private const val SYNC_SLICE_MILLIS = 20_000L
        private const val REFRESH_MILLIS = 15_000L
        private const val TX_ID_WAIT_MILLIS = 30_000L
        private const val UNREACHABLE = "Can't reach Monero stagenet. Trying again."

        internal fun walletFile(context: Context) =
            File(context.applicationContext.filesDir, "x369_coins/monero.wallet")
    }
}

/** Where to start scanning. Without one, Monero would read every block since 2018. */
interface MoneroBirthday {
    val earliestEpochSecond: Long
    /** The remembered height, or [current] when this wallet was made just now, or null if unknown. */
    fun startHeight(current: () -> Int): Int?
}
