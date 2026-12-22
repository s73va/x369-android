package com.bitchat.android.x369.coins

import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.Normalizer
import org.bouncycastle.crypto.digests.KeccakDigest
import org.bouncycastle.crypto.digests.SHA512Digest
import org.bouncycastle.crypto.ec.CustomNamedCurves
import org.bouncycastle.crypto.generators.PKCS5S2ParametersGenerator
import org.bouncycastle.crypto.macs.HMac
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.math.ec.FixedPointCombMultiplier

/**
 * BIP-39 recovery phrases. One phrase backs every coin in the wallet, so there
 * is a single thing to write down.
 */
object RecoveryPhrase {
    private val words: List<String> by lazy {
        val stream = checkNotNull(RecoveryPhrase::class.java.getResourceAsStream("/x369/bip39-english.txt"))
        stream.bufferedReader().useLines { lines -> lines.filter(String::isNotBlank).toList() }
            .also { check(it.size == 2048) }
    }

    /** A new 24-word phrase (256 bits, the length the Zcash and Monero wallets also expect). */
    fun generate(random: SecureRandom = SecureRandom()): String =
        fromEntropy(ByteArray(32).also(random::nextBytes))

    fun fromEntropy(entropy: ByteArray): String {
        require(entropy.size in 16..32 && entropy.size % 4 == 0)
        val checksumBits = entropy.size / 4
        val bits = BigInteger(1, entropy).shiftLeft(checksumBits)
            .or(BigInteger.valueOf((sha256(entropy)[0].toLong() and 0xff) shr (8 - checksumBits)))
        val count = (entropy.size * 8 + checksumBits) / 11
        return (count - 1 downTo 0).joinToString(" ") { i ->
            words[bits.shiftRight(i * 11).and(BigInteger.valueOf(2047)).toInt()]
        }
    }

    /** Lower-cases and collapses whitespace, or returns null if the words or checksum are wrong. */
    fun normalize(phrase: String): String? {
        val parts = phrase.trim().lowercase(java.util.Locale.ROOT).split(Regex("\\s+"))
        if (parts.size !in setOf(12, 15, 18, 21, 24)) return null
        var bits = BigInteger.ZERO
        for (part in parts) {
            val index = words.binarySearch(part)
            if (index < 0) return null
            bits = bits.shiftLeft(11).or(BigInteger.valueOf(index.toLong()))
        }
        val checksumBits = parts.size / 3
        val entropy = bits.shiftRight(checksumBits).toFixedBytes(parts.size * 4 / 3)
        return parts.joinToString(" ").takeIf { fromEntropy(entropy) == it }
    }

    fun toSeed(phrase: String, passphrase: String = ""): ByteArray {
        fun nfkd(text: String) = Normalizer.normalize(text, Normalizer.Form.NFKD).toByteArray(Charsets.UTF_8)
        val generator = PKCS5S2ParametersGenerator(SHA512Digest())
        generator.init(nfkd(phrase), nfkd("mnemonic$passphrase"), 2048)
        return (generator.generateDerivedMacParameters(512) as KeyParameter).key
    }
}

/** BIP-32 private-key derivation on secp256k1. */
class HdKey private constructor(val privateKey: BigInteger, private val chainCode: ByteArray) {

    /** Derives e.g. "m/44'/60'/0'/0/0". */
    fun derive(path: String): HdKey = path.removePrefix("m/").split("/").fold(this) { key, step ->
        val hardened = step.endsWith("'")
        key.child(step.removeSuffix("'").toInt(), hardened)
    }

    private fun child(index: Int, hardened: Boolean): HdKey {
        val data = if (hardened) {
            byteArrayOf(0) + privateKey.toFixedBytes(32)
        } else {
            Secp256k1.publicPoint(privateKey).getEncoded(true)
        }
        val number = if (hardened) index or Int.MIN_VALUE else index
        val i = hmacSha512(chainCode, data + ByteBuffer.allocate(4).putInt(number).array())
        val left = BigInteger(1, i.copyOfRange(0, 32))
        val childKey = left.add(privateKey).mod(Secp256k1.n)
        // Probability 2^-127; BIP-32 says to move to the next index.
        check(left < Secp256k1.n && childKey.signum() != 0) { "Unusable derivation index" }
        return HdKey(childKey, i.copyOfRange(32, 64))
    }

    companion object {
        fun fromSeed(seed: ByteArray): HdKey {
            val i = hmacSha512("Bitcoin seed".toByteArray(), seed)
            val key = BigInteger(1, i.copyOfRange(0, 32))
            check(key.signum() != 0 && key < Secp256k1.n) { "Unusable seed" }
            return HdKey(key, i.copyOfRange(32, 64))
        }
    }
}

internal object Secp256k1 {
    val curve = checkNotNull(CustomNamedCurves.getByName("secp256k1"))
    val n: BigInteger = curve.n
    fun publicPoint(privateKey: BigInteger) =
        FixedPointCombMultiplier().multiply(curve.g, privateKey).normalize()
}

internal fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

internal fun keccak256(data: ByteArray): ByteArray = ByteArray(32).also { out ->
    KeccakDigest(256).run { update(data, 0, data.size); doFinal(out, 0) }
}

private fun hmacSha512(key: ByteArray, data: ByteArray): ByteArray = ByteArray(64).also { out ->
    HMac(SHA512Digest()).run { init(KeyParameter(key)); update(data, 0, data.size); doFinal(out, 0) }
}

internal fun BigInteger.toFixedBytes(size: Int): ByteArray {
    val raw = toByteArray().dropWhile { it == 0.toByte() }.toByteArray()
    require(signum() >= 0 && raw.size <= size)
    return ByteArray(size - raw.size) + raw
}

internal fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

internal fun String.hexToBytes(): ByteArray {
    val body = removePrefix("0x")
    require(body.length % 2 == 0)
    return ByteArray(body.length / 2) { body.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
