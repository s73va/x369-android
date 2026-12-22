package com.bitchat.android.x369.coins

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.math.BigDecimal
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class CoinWalletState(
    val loading: Boolean = true,
    val coins: Map<Coin, CoinStatus> = emptyMap(),
    val backedUp: Boolean = false,
    /** Set only while the user is looking at the recovery phrase. */
    val shownPhrase: String? = null,
    val busy: Boolean = false,
    /** The fee of the payment being reviewed, once the network has quoted it. */
    val fee: BigDecimal? = null,
    val sent: List<SentPayment> = emptyList(),
    val message: String? = null,
    val error: String? = null,
) {
    val hasWallet: Boolean get() = coins.isNotEmpty()
}

class CoinWalletViewModel(application: Application) : AndroidViewModel(application) {
    private val _state = MutableStateFlow(CoinWalletState())
    val state: StateFlow<CoinWalletState> = _state.asStateFlow()

    private var vault: CoinVault? = null
    private var wallets: List<CoinWallet> = emptyList()

    private class Prepared(val coin: Coin, val to: String, val amount: BigDecimal, val payment: PreparedPayment)
    private var prepared: Prepared? = null
    private var reviewing: Job? = null

    init {
        run { load() }
        viewModelScope.launch {
            CoinWalletLauncher.generation.drop(1).collect {
                discard()
                withContext(Dispatchers.IO) {
                    wallets.forEach(CoinWallet::close)
                    // A sync that was finishing may have saved again after the wipe.
                    MoneroCoinWallet.walletFile(getApplication()).delete()
                    ZcashCoinWallet.eraseFiles(getApplication())
                }
                vault = null
                wallets = emptyList()
                _state.value = CoinWalletState(loading = false)
            }
        }
    }

    fun createWallet() = run { save(RecoveryPhrase.generate(), backedUp = false, restored = false) }

    fun restoreWallet(phrase: String) = run {
        val valid = RecoveryPhrase.normalize(phrase)
            ?: throw CoinException("Those words don't form a valid recovery phrase. Check the spelling and order.")
        save(valid, backedUp = true, restored = true)
    }

    fun showPhrase() = run {
        val phrase = withContext(Dispatchers.IO) { openVault().phrase }
        _state.update { it.copy(shownPhrase = phrase) }
    }

    fun hidePhrase(writtenDown: Boolean) = run {
        if (writtenDown) withContext(Dispatchers.IO) { openVault().markBackedUp() }
        _state.update { it.copy(shownPhrase = null, backedUp = it.backedUp || writtenDown) }
    }

    /** Keeps every coin current while the wallet is on screen; cancel to stop. */
    suspend fun keepInSync(): Unit = coroutineScope {
        for (wallet in wallets) {
            launch {
                wallet.status.collect { status ->
                    _state.update { it.copy(coins = it.coins + (wallet.coin to status)) }
                }
            }
            launch { wallet.keepInSync() }
        }
        awaitCancellation()
    }

    /** Asks the network what a payment will cost. Nothing moves until [send]. */
    fun review(coin: Coin, to: String, amount: BigDecimal) {
        discard()
        reviewing = run {
            val payment = wallet(coin).prepare(to, amount)
            prepared = Prepared(coin, to, amount, payment)
            _state.update { it.copy(fee = payment.fee) }
        }
    }

    fun discard() {
        reviewing?.cancel()
        prepared?.payment?.close()
        prepared = null
        _state.update { it.copy(fee = null) }
    }

    override fun onCleared() {
        prepared?.payment?.close()
        wallets.forEach(CoinWallet::close)
    }

    fun normalizeAddress(coin: Coin, text: String): String? =
        wallets.firstOrNull { it.coin == coin }?.normalizeAddress(text)

    /** [onSent] receives the receipt to post in the chat behind the sheet. */
    fun send(onSent: (String) -> Unit) {
        // Taken once, so a double tap can't pay twice.
        val payment = prepared ?: return
        prepared = null
        val (coin, to, amount) = Triple(payment.coin, payment.to, payment.amount)
        run {
            val result = payment.payment.use { it.send() }
            _state.update { it.copy(fee = null) }
            val (txId, message) = when (result) {
                is SendResult.Sent -> result.txId to "Sent ${coin.format(amount)}."
                is SendResult.Unknown -> result.txId to
                    "This payment may or may not have gone out. Check your balance before trying again."
            }
            withContext(Dispatchers.IO) {
                openVault().addSent(SentPayment(coin, txId, coin.format(amount), to, System.currentTimeMillis()))
            }
            val sent = withContext(Dispatchers.IO) { openVault().sent() }
            _state.update { it.copy(message = message, sent = sent) }
            if (result is SendResult.Sent) onSent(receiptMessage(coin, amount, txId))
        }
    }

    fun checkPayment(coin: Coin, txId: String) = run {
        val check = wallet(coin).check(txId)
        val amount = check.amount?.let(coin::format).orEmpty()
        val direction = if (check.toMe) "to you" else "to another address"
        _state.update {
            when (check.status) {
                PaymentStatus.CONFIRMED -> it.copy(message = "Confirmed: $amount $direction.")
                PaymentStatus.PENDING -> it.copy(message = "On its way: $amount $direction, not confirmed yet.")
                PaymentStatus.FAILED -> it.copy(error = "This payment failed. No ${coin.code} arrived.")
                PaymentStatus.NOT_FOUND -> it.copy(error = when (coin) {
                    Coin.USDT -> "${coin.network} has no record of this payment."
                    // These are private: a wallet can only see payments that involve it.
                    Coin.XMR, Coin.ZEC -> "This wallet hasn't seen that payment. It may still be syncing."
                })
            }
        }
    }

    private suspend fun load() {
        val (phrase, backedUp, sent) = withContext(Dispatchers.IO) {
            val vault = try {
                openVault()
            } catch (e: Exception) {
                throw CoinException("The wallet's secure storage can't be opened on this phone.", e)
            }
            if (vault.phrase != null) wallets = vault.openWallets(getApplication())
            Triple(vault.phrase != null, vault.backedUp, vault.sent())
        }
        _state.update { state ->
            state.copy(
                loading = false, backedUp = backedUp, sent = sent,
                coins = if (phrase) wallets.associate { it.coin to it.status.value } else emptyMap(),
            )
        }
    }

    private suspend fun save(phrase: String, backedUp: Boolean, restored: Boolean) {
        withContext(Dispatchers.IO) { openVault().create(phrase, backedUp, restored) }
        load()
    }

    private fun openVault(): CoinVault =
        vault ?: CoinVault.open(getApplication()).also { vault = it }

    private fun wallet(coin: Coin): CoinWallet =
        wallets.firstOrNull { it.coin == coin } ?: throw CoinException("Set up the wallet first.")

    private fun run(block: suspend () -> Unit): Job {
        _state.update { it.copy(busy = true, message = null, error = null) }
        return viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: CoinException) {
                _state.update { it.copy(error = e.message) }
            } catch (e: Exception) {
                android.util.Log.e("CoinWallet", "Wallet action failed: ${e.javaClass.simpleName}")
                _state.update { it.copy(error = "Something went wrong. Please try again.") }
            } finally {
                _state.update { it.copy(busy = false, loading = false) }
            }
        }
    }

    companion object {
        fun receiptMessage(coin: Coin, amount: BigDecimal, txId: String): String =
            "Sent ${coin.format(amount)} (test) ${PaymentLink.receipt(coin, txId)}"

        fun requestMessage(coin: Coin, address: String, amount: BigDecimal?): String {
            val what = amount?.let(coin::format) ?: coin.code
            return "Pay me $what (test) ${PaymentLink.request(coin, address, amount)}"
        }
    }
}
