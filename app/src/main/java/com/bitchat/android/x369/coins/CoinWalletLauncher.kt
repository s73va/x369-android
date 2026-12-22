package com.bitchat.android.x369.coins

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Opens the wallet sheet from places without a view model: the /wallet command and payment cards in chat. */
object CoinWalletLauncher {
    /** [link] is the payment card that was tapped, if any. */
    data class Opening(val link: PaymentLink? = null)

    private val _opening = MutableStateFlow<Opening?>(null)
    val opening: StateFlow<Opening?> = _opening.asStateFlow()

    /** Changes when the wallet is erased, so an open view model drops the old keys. */
    private val _generation = MutableStateFlow(0)
    val generation: StateFlow<Int> = _generation.asStateFlow()

    fun open(link: PaymentLink? = null) { _opening.value = Opening(link) }
    fun close() { _opening.value = null }
    internal fun walletWiped() { close(); _generation.value++ }
}
