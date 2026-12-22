package com.bitchat.android.x369.coins

import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PaymentLinkTest {
    private val address = "0x9858EfFD232B4033E47d90003D41EC34EcaEda94"
    private val monero =
        "53ePwJoJDV5ZL81653f6b3BWpU5u6XZ2SRdAaM1MxLCGDcTq6mKi9D11ZgN2hbmCdS9j66xu8Wz3J9wgiwkYssLnEExDU4i"
    private val moneroSubaddress =
        "744U6zdDWhHZL81653f6b3BWpU5u6XZ2SRdAaM1MxLCGDcTq6mKi9D11ZgN2hbmCdS9j66xu8Wz3J9wgiwkYssLnEGaLWWW"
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

    @Test
    fun `Monero requests and receipts survive the trip through chat`() {
        val ask = CoinWalletViewModel.requestMessage(Coin.XMR, monero, BigDecimal("0.25"))
        val request = PaymentLink.find(ask) as PaymentLink.Request
        assertEquals(Coin.XMR, request.coin)
        assertEquals(monero, request.address)
        assertEquals("0.25", request.amount?.toPlainString())
        assertNull((PaymentLink.find("Pay monero:$moneroSubaddress please") as PaymentLink.Request).amount)

        val id = "ab".repeat(32)
        val receipt = PaymentLink.find(CoinWalletViewModel.receiptMessage(Coin.XMR, BigDecimal.ONE, id))
        assertEquals(id, (receipt as PaymentLink.Receipt).txId)
        assertEquals(Coin.XMR, receipt.coin)
    }

    @Test
    fun `mainnet and mistyped Monero addresses are not payable`() {
        val mainnet = "43SMrTtLZsyZL81653f6b3BWpU5u6XZ2SRdAaM1MxLCGDcTq6mKi9D11ZgN2hbmCdS9j66xu8Wz3J9wgiwkYssLnEExDU4i"
        assertNull(PaymentLink.find("monero:$mainnet"))
        assertNull(PaymentLink.find("monero:${monero.replace("BWp", "BWq")}"))
        assertNull(PaymentLink.find("monero:$monero?tx_payment_id=1"))
    }

    @Test
    fun `Zcash requests and receipts survive the trip through chat`() {
        // Made up: correct prefix and checksum around random data.
        val zcash = "utest1" +
            "w5tuln6cu9yxmc2vcsalnhck93rxh0qat4j05959m7wmvjhr3q2k3r99hvzuh996mp5fqlydhma9xcyp" +
            "9kas77yftk2cyhexg0dgec0dae25xgtcq7rtpa3z3k66dlf9zy4aht"
        val request = PaymentLink.find(
            CoinWalletViewModel.requestMessage(Coin.ZEC, zcash, BigDecimal("0.1"))
        ) as PaymentLink.Request
        assertEquals(Coin.ZEC, request.coin)
        assertEquals(zcash, request.address)
        assertEquals("0.1", request.amount?.toPlainString())

        val id = "ab".repeat(32)
        val receipt = PaymentLink.find(CoinWalletViewModel.receiptMessage(Coin.ZEC, BigDecimal.ONE, id))
        assertEquals(Coin.ZEC, (receipt as PaymentLink.Receipt).coin)

        assertNull(PaymentLink.find("zcash:${zcash.dropLast(1)}q"))
        assertNull(PaymentLink.find("zcash:${zcash.replace("utest1", "u1")}"))
        assertNull(PaymentLink.find("zcash:$zcash?amount=1&memo=x"))
    }
}
