package com.bitchat.android.x369.coins

import java.math.BigDecimal

/**
 * Payment requests and receipts as they travel in chat. Both are ordinary
 * text in public formats (EIP-681 and an explorer link), so someone on plain
 * bitchat still sees something usable.
 */
sealed interface PaymentLink {
    val coin: Coin
    val raw: String

    data class Request(
        override val coin: Coin, val address: String, val amount: BigDecimal?, override val raw: String,
    ) : PaymentLink

    data class Receipt(override val coin: Coin, val txId: String, override val raw: String) : PaymentLink

    companion object {
        private val EVM_REQUEST = Regex(
            "ethereum:(0x[0-9a-fA-F]{40})@${StableTestnet.CHAIN_ID}(?:\\?value=(\\d{1,30}))?(?![\\w?&=@/.])"
        )
        private val EVM_RECEIPT = Regex(
            Regex.escape(StableTestnet.EXPLORER_TX) + "(0x[0-9a-fA-F]{64})(?![0-9a-zA-Z])"
        )

        private val XMR_REQUEST = Regex(
            "monero:([57][1-9A-HJ-NP-Za-km-z]{94})(?:\\?tx_amount=(\\d{1,9}(?:\\.\\d{1,12})?))?(?![\\w?&=@/])"
        )
        private val ZEC_REQUEST = Regex(
            "zcash:(utest1[02-9ac-hj-np-z]{54,990})(?:\\?amount=(\\d{1,8}(?:\\.\\d{1,8})?))?(?![\\w?&=@/])"
        )
        private val ZEC_RECEIPT = Regex(
            Regex.escape(ZcashTestnet.EXPLORER_TX) + "([0-9a-fA-F]{64})(?![0-9a-zA-Z])"
        )
        private val XMR_RECEIPT = Regex(
            Regex.escape(MoneroStagenet.EXPLORER_TX) + "([0-9a-fA-F]{64})(?![0-9a-zA-Z])"
        )

        fun request(coin: Coin, address: String, amount: BigDecimal?): String = when (coin) {
            Coin.USDT -> "ethereum:$address@${StableTestnet.CHAIN_ID}" + if (amount == null) "" else
                "?value=" + amount.movePointRight(StableTestnet.DECIMALS).toBigIntegerExact()
            Coin.ZEC -> "zcash:$address" + if (amount == null) "" else "?amount=" + amount.toPlainString()
            Coin.XMR -> "monero:$address" + if (amount == null) "" else "?tx_amount=" + amount.toPlainString()
        }

        fun receipt(coin: Coin, txId: String): String = when (coin) {
            Coin.USDT -> StableTestnet.EXPLORER_TX + txId
            Coin.XMR -> MoneroStagenet.EXPLORER_TX + txId
            Coin.ZEC -> ZcashTestnet.EXPLORER_TX + txId
        }

        /** The first payment link in a chat message, or null. */
        fun find(text: String): PaymentLink? {
            if (text.length > MAX_MESSAGE) return null
            EVM_REQUEST.find(text)?.let { match ->
                val address = EvmAddress.normalize(match.groupValues[1]) ?: return null
                val amount = match.groupValues[2].takeIf(String::isNotEmpty)
                    ?.let { BigDecimal(it).movePointLeft(StableTestnet.DECIMALS) }
                // An amount the send form could not show exactly is not payable from chat.
                if (amount != null && Coin.USDT.parseAmount(amount.stripTrailingZeros().toPlainString()) == null) {
                    return null
                }
                return Request(Coin.USDT, address, amount?.stripTrailingZeros(), match.value)
            }
            EVM_RECEIPT.find(text)?.let { match ->
                return Receipt(Coin.USDT, match.groupValues[1].lowercase(java.util.Locale.ROOT), match.value)
            }
            XMR_REQUEST.find(text)?.let { match ->
                val address = MoneroKeys.normalizeAddress(match.groupValues[1]) ?: return null
                val amount = match.groupValues[2].takeIf(String::isNotEmpty)
                    ?.let { Coin.XMR.parseAmount(it) ?: return null }
                return Request(Coin.XMR, address, amount, match.value)
            }
            ZEC_REQUEST.find(text)?.let { match ->
                val address = ZcashAddress.normalize(match.groupValues[1]) ?: return null
                val amount = match.groupValues[2].takeIf(String::isNotEmpty)
                    ?.let { Coin.ZEC.parseAmount(it) ?: return null }
                return Request(Coin.ZEC, address, amount, match.value)
            }
            ZEC_RECEIPT.find(text)?.let { match ->
                return Receipt(Coin.ZEC, match.groupValues[1].lowercase(java.util.Locale.ROOT), match.value)
            }
            XMR_RECEIPT.find(text)?.let { match ->
                return Receipt(Coin.XMR, match.groupValues[1].lowercase(java.util.Locale.ROOT), match.value)
            }
            return null
        }

        private const val MAX_MESSAGE = 4_000
    }
}
