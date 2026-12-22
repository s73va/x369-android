package com.bitchat.android.x369

/**
 * Switches for bitchat features the x369 payments build hides or adds.
 * Each one is read where the feature is offered, so the underlying code and
 * its tests stay in place.
 */
object X369Features {
    /** bitchat's `/pay` Cashu bearer-token command suggestion. Off in x369. */
    const val CASHU_PAY_SUGGESTION = false

    /** The x369 sandbox wallet, opened with `/wallet`. */
    const val SANDBOX_WALLET = false

    /** The self-custody coin wallet (test networks). Takes over `/wallet` in this edition. */
    const val COIN_WALLET = true
}
