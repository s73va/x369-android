package com.bitchat.android.x369.coins

import com.google.gson.JsonParser
import java.math.BigInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class WalletKeysTest {
    private val phrase = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about"

    private fun resource(name: String) =
        checkNotNull(javaClass.getResourceAsStream("/x369/$name")).bufferedReader().readText()

    @Test
    fun `phrases and seeds match the published BIP-39 vectors`() {
        val vectors = JsonParser.parseString(resource("bip39-vectors.json")).asJsonArray
        assertEquals(4, vectors.size())
        for (vector in vectors.map { it.asJsonObject }) {
            val words = vector["phrase"].asString
            assertEquals(words, RecoveryPhrase.fromEntropy(vector["entropy"].asString.hexToBytes()))
            assertEquals(words, RecoveryPhrase.normalize("  ${words.uppercase()}\n"))
            assertEquals(vector["seed"].asString, RecoveryPhrase.toSeed(words, "TREZOR").toHex())
        }
    }

    @Test
    fun `mistyped phrases are refused`() {
        assertNull(RecoveryPhrase.normalize(phrase.replace("about", "abandon")))
        assertNull(RecoveryPhrase.normalize(phrase.replace("about", "abbout")))
        assertNull(RecoveryPhrase.normalize("abandon"))
    }

    @Test
    fun `new phrases have 24 words and are valid`() {
        val generated = RecoveryPhrase.generate()
        assertEquals(24, generated.split(" ").size)
        assertNotNull(RecoveryPhrase.normalize(generated))
    }

    /** Expected values were produced by the Python eth-account library. */
    @Test
    fun `address and signed transfers match eth-account`() {
        val key = HdKey.fromSeed(RecoveryPhrase.toSeed(phrase)).derive("m/44'/60'/0'/0/0").privateKey
        assertEquals("0x9858EfFD232B4033E47d90003D41EC34EcaEda94", EvmAddress.fromPrivateKey(key))

        val rows = resource("evm-transfers.csv").trim().lines().map { it.split(",") }
        assertEquals(5, rows.size)
        for ((nonce, value, raw, hash) in rows) {
            val signed = EvmSigner.sign(
                EvmTransfer(
                    2201, BigInteger(nonce), BigInteger.ZERO, BigInteger.valueOf(2_000_000_000),
                    BigInteger.valueOf(21_000), "0x9858EfFD232B4033E47d90003D41EC34EcaEda94", BigInteger(value),
                ),
                key,
            )
            assertEquals("0x$raw", signed.raw)
            assertEquals("0x$hash", signed.hash)
        }
    }

    @Test
    fun `addresses with a wrong checksum are refused`() {
        val good = "0x9858EfFD232B4033E47d90003D41EC34EcaEda94"
        assertEquals(good, EvmAddress.normalize(" $good "))
        assertEquals(good, EvmAddress.normalize(good.lowercase()))
        assertNull(EvmAddress.normalize(good.replace("Ef", "eF")))
        assertNull(EvmAddress.normalize(good.dropLast(1)))
    }

    /** Expected values were produced by an independent ed25519 implementation in Python. */
    @Test
    fun `Monero spend key is the reduced BIP-44 key`() {
        val expected = mapOf(
            phrase to "bfafd1eb0e43da200c5c11537d355e458e7c326b3bc1b19f4546573d6bac9d0f",
            "legal winner thank year wave sausage worth useful legal winner thank yellow" to
                "64b146563ab609f93e8d790c7800bae2218f860beeaff108b3478cb7859f190b",
        )
        for ((words, key) in expected) {
            assertEquals(key, MoneroKeys.spendKey(HdKey.fromSeed(RecoveryPhrase.toSeed(words))).toHex())
        }
    }
}
