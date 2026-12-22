package com.bitchat.android.x369.coins

import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PaymentLinkTest {
    private val address = "0x9858EfFD232B4033E47d90003D41EC34EcaEda94"
    private val hash = "0x" + "ab".repeat(32)

    @Test
    fun `a request survives the trip through chat`() {
        val text = CoinWalletViewModel.requestMessage(Coin.USDT, address, BigDecimal("1.5"))
        val link = PaymentLink.find(text) as PaymentLink.Request
        assertEquals(address, link.address)
        assertEquals("1.5", link.amount?.toPlainString())
        assertEquals("Pay me 1.50 USDT (test)", text.replace(link.raw, "").trim())
    }

    @Test
    fun `whole amounts and open requests keep their value`() {
        val ten = PaymentLink.find(PaymentLink.request(Coin.USDT, address, BigDecimal("10"))) as PaymentLink.Request
        assertEquals("10", ten.amount?.toPlainString())
        val open = PaymentLink.find(PaymentLink.request(Coin.USDT, address, null)) as PaymentLink.Request
        assertNull(open.amount)
    }

    @Test
    fun `a receipt carries only the transaction`() {
        val text = CoinWalletViewModel.receiptMessage(Coin.USDT, BigDecimal("0.5"), hash)
        assertEquals(hash, (PaymentLink.find(text) as PaymentLink.Receipt).txId)
    }

    @Test
    fun `other chains, bad checksums, odd parameters and dust are not payable`() {
        assertNull(PaymentLink.find("ethereum:$address@1?value=1000000000000000000"))
        assertNull(PaymentLink.find("ethereum:${address.replace("Ef", "eF")}@2201"))
        assertNull(PaymentLink.find("ethereum:$address@2201/transfer?address=$address"))
        assertNull(PaymentLink.find("ethereum:$address@2201?value=1"))
        assertNull(PaymentLink.find("hello"))
    }

    @Test
    fun `amounts are exact`() {
        assertEquals(BigDecimal("0.000001"), Coin.USDT.parseAmount("0.000001"))
        for (bad in listOf("0", "-1", "1e3", "1,5", "0.0000001", "", ".")) assertNull(bad, Coin.USDT.parseAmount(bad))
        assertEquals("1.999999 USDT", Coin.USDT.format(BigDecimal("1.9999999")))
        assertEquals("0.00 USDT", Coin.USDT.format(BigDecimal("0E-18")))
        assertEquals("100.00 USDT", Coin.USDT.format(BigDecimal("100")))
    }
}
