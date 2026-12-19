package com.bitchat.android.x369.payments

import java.math.BigInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MoneyTest {
    @Test
    fun `normalizes amounts to the currency's decimal places`() {
        assertEquals("12.50", Money.normalize("12.5", SandboxAsset.GBP))
        assertEquals("12.00", Money.normalize(" 12 ", SandboxAsset.USD))
        assertEquals("0.01", Money.normalize("0.01", SandboxAsset.GBP))
        assertEquals("90071992547409.93", Money.normalize("90071992547409.93", SandboxAsset.USD))
    }

    @Test
    fun `rejects zero, negative, malformed and over-precise amounts`() {
        listOf("", "0", "0.00", "-1", "1.", ".5", "1e3", "1,000", "abc", "1.001").forEach {
            assertNull(it, Money.normalize(it, SandboxAsset.GBP))
        }
    }

    @Test
    fun `formats minor units and display strings`() {
        assertEquals("12.34", Money.fromMinor(BigInteger.valueOf(1234), SandboxAsset.GBP))
        assertEquals("£25.50", Money.display("25.50", SandboxAsset.GBP))
        assertEquals("-$2.50", Money.display("-2.50", SandboxAsset.USD))
        assertEquals("1.500000", Money.normalize("1.5", SandboxAsset.USDC))
        assertEquals("USDC 1.500000", Money.display("1.500000", SandboxAsset.USDC))
    }

    @Test
    fun `receipt names the amount and reference but nothing else`() {
        assertEquals(
            "x369 sandbox payment: sent £25.50 for \"dinner\" (ref abcdef12). Test money only.",
            SandboxWalletViewModel.receipt("£25.50", " dinner ", "abcdef12-3456"),
        )
        assertEquals(
            "x369 sandbox payment: sent $1.00 (ref abc). Test money only.",
            SandboxWalletViewModel.receipt("$1.00", "", "abc"),
        )
    }
}
