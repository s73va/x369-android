package com.bitchat.android.x369.payments

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SandboxWalletState(
    val serverUrl: String = "",
    val apiKey: String = "",
    val asset: SandboxAsset = SandboxAsset.GBP,
    val account: SandboxAccount? = null,
    val entries: List<SandboxEntry> = emptyList(),
    val busy: Boolean = false,
    val message: String? = null,
    val error: String? = null,
)

/** State and actions for the sandbox wallet sheet. */
class SandboxWalletViewModel(application: Application) : AndroidViewModel(application) {
    private val store = SandboxWalletStore(application)
    private val _state = MutableStateFlow(SandboxWalletState())
    val state: StateFlow<SandboxWalletState> = _state.asStateFlow()

    init {
        val config = store.load()
        _state.value = SandboxWalletState(
            serverUrl = config.serverUrl,
            apiKey = config.apiKey,
            asset = config.asset,
        )
        if (config.accountId != null && config.apiKey.isNotBlank()) refresh()
    }

    fun saveServer(serverUrl: String, apiKey: String) {
        store.saveServer(serverUrl, apiKey)
        _state.update { it.copy(serverUrl = serverUrl.trim(), apiKey = apiKey.trim(), error = null) }
        if (store.load().accountId != null) refresh()
    }

    fun openAccount(asset: SandboxAsset) = perform("Account opened") { api ->
        val account = api.openAccount(store.load().ownerId, asset)
        store.saveAccount(account.id, asset)
        _state.update { it.copy(asset = asset) }
        load(api, account.id)
    }

    fun refresh() = perform(null) { api ->
        val id = store.load().accountId ?: return@perform
        load(api, id)
    }

    fun addTestMoney(amount: String) = perform("Test money added") { api ->
        val account = requireAccount()
        val normalized = requireAmount(amount, account)
        api.deposit(account.id, normalized)
        load(api, account.id)
    }

    /**
     * Pays another sandbox account. On success [onPaid] gets a short receipt
     * the chat can send, so the other person sees the payment in the conversation.
     */
    fun pay(toAccountId: String, amount: String, note: String, onPaid: (String) -> Unit) =
        perform("Payment sent") { api ->
            val account = requireAccount()
            val normalized = requireAmount(amount, account)
            val to = toAccountId.trim()
            if (to.isEmpty()) throw SandboxApiException("invalid_request", "Enter the recipient's account ID")
            val transfer = api.pay(account.id, to, normalized, note.ifBlank { null })
            load(api, account.id)
            val asset = SandboxAsset.fromCode(account.asset) ?: SandboxAsset.GBP
            onPaid(receipt(Money.display(normalized, asset), note, transfer.id))
        }

    /** Sends USDC from this account to an outside wallet, on-chain (testnet). */
    fun withdrawUsdc(toAddress: String, amount: String) = perform("Withdrawal sent. It shows on-chain in a minute or two.") { api ->
        val account = requireAccount()
        val normalized = requireAmount(amount, account)
        val to = toAddress.trim()
        if (to.isEmpty()) throw SandboxApiException("invalid_request", "Enter the wallet address to send to")
        api.withdrawUsdc(account.id, to, normalized)
        load(api, account.id)
    }

    fun forgetAccount() {
        store.saveAccount(null, _state.value.asset)
        _state.update { it.copy(account = null, entries = emptyList(), message = null, error = null) }
    }

    fun clearMessage() = _state.update { it.copy(message = null, error = null) }

    private suspend fun load(api: SandboxPaymentsApi, accountId: String) {
        val account = api.account(accountId)
        val entries = api.entries(accountId).asReversed()
        _state.update { it.copy(account = account, entries = entries) }
    }

    private fun requireAccount(): SandboxAccount =
        _state.value.account ?: throw SandboxApiException("no_account", "Open an account first")

    private fun requireAmount(amount: String, account: SandboxAccount): String {
        val asset = SandboxAsset.fromCode(account.asset)
            ?: throw SandboxApiException("unknown_asset", "Unsupported currency ${account.asset}")
        return Money.normalize(amount, asset)
            ?: throw SandboxApiException("invalid_amount", "Enter an amount like 12.50")
    }

    private fun perform(success: String?, block: suspend (SandboxPaymentsApi) -> Unit) {
        if (_state.value.busy) return
        val current = _state.value
        if (current.apiKey.isBlank()) {
            _state.update { it.copy(error = "Enter the sandbox server address and API key first") }
            return
        }
        _state.update { it.copy(busy = true, message = null, error = null) }
        viewModelScope.launch {
            try {
                block(SandboxPaymentsApi(current.serverUrl, current.apiKey))
                _state.update { it.copy(busy = false, message = success) }
            } catch (e: SandboxApiException) {
                _state.update { it.copy(busy = false, error = friendly(e)) }
            } catch (e: java.io.IOException) {
                _state.update { it.copy(busy = false, error = "Can't reach the sandbox server. Check the address and that it is running.") }
            }
        }
    }

    companion object {
        const val RECEIPT_PREFIX = "x369 sandbox payment"

        fun receipt(amount: String, note: String, transferId: String): String {
            val forNote = if (note.isBlank()) "" else " for \"${note.trim()}\""
            return "$RECEIPT_PREFIX: sent $amount$forNote (ref ${transferId.take(8)}). Test money only."
        }

        fun friendly(e: SandboxApiException): String = when (e.code) {
            "insufficient_funds" -> "Not enough money in this account"
            "unauthorized" -> "The API key was not accepted"
            "account_not_found" -> "That account ID doesn't exist on this server"
            "asset_mismatch" -> "Both accounts must use the same currency for now"
            "asset_disabled" -> "This server doesn't have that currency switched on"
            "onchain_deposit_only" -> "Fund USDC by sending testnet USDC to the deposit address"
            "invalid_address" -> "That doesn't look like a wallet address"
            "rail_error", "rail_unavailable" -> "The USDC network didn't accept this. Nothing was taken from your balance."
            else -> e.message ?: e.code
        }
    }
}
