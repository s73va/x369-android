package com.bitchat.android.x369.coins

import java.math.BigInteger
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.params.ECDomainParameters
import org.bouncycastle.crypto.params.ECPrivateKeyParameters
import org.bouncycastle.crypto.signers.ECDSASigner
import org.bouncycastle.crypto.signers.HMacDSAKCalculator

/** An EIP-1559 transfer of a chain's native token. */
data class EvmTransfer(
    val chainId: Long,
    val nonce: BigInteger,
    val maxPriorityFeePerGas: BigInteger,
    val maxFeePerGas: BigInteger,
    val gasLimit: BigInteger,
    val to: String,
    val value: BigInteger,
)

data class SignedEvmTransaction(val raw: String, val hash: String)

object EvmAddress {
    private val FORMAT = Regex("^0x[0-9a-fA-F]{40}$")

    fun fromPrivateKey(key: BigInteger): String {
        val point = Secp256k1.publicPoint(key).getEncoded(false)
        return checksum(keccak256(point.copyOfRange(1, 65)).copyOfRange(12, 32).toHex())
    }

    /** Returns the EIP-55 form, or null when malformed or when a mixed-case checksum is wrong. */
    fun normalize(text: String): String? {
        val trimmed = text.trim()
        if (!FORMAT.matches(trimmed)) return null
        val body = trimmed.substring(2)
        val checked = checksum(body.lowercase(java.util.Locale.ROOT))
        val singleCase = body.none { it in 'A'..'F' } || body.none { it in 'a'..'f' }
        return checked.takeIf { singleCase || it.substring(2) == body }
    }

    private fun checksum(lowerHex: String): String {
        val hash = keccak256(lowerHex.toByteArray(Charsets.US_ASCII)).toHex()
        return "0x" + lowerHex.mapIndexed { i, c ->
            if (hash[i].digitToInt(16) >= 8) c.uppercaseChar() else c
        }.joinToString("")
    }
}

object EvmSigner {
    fun sign(tx: EvmTransfer, key: BigInteger): SignedEvmTransaction {
        val fields = listOf(
            Rlp.int(BigInteger.valueOf(tx.chainId)), Rlp.int(tx.nonce),
            Rlp.int(tx.maxPriorityFeePerGas), Rlp.int(tx.maxFeePerGas), Rlp.int(tx.gasLimit),
            Rlp.bytes(tx.to.hexToBytes()), Rlp.int(tx.value), Rlp.bytes(ByteArray(0)), Rlp.list(emptyList()),
        )
        val (yParity, r, s) = signDigest(keccak256(TYPE + Rlp.list(fields)), key)
        val raw = TYPE + Rlp.list(
            fields + listOf(Rlp.int(BigInteger.valueOf(yParity.toLong())), Rlp.int(r), Rlp.int(s))
        )
        return SignedEvmTransaction("0x" + raw.toHex(), "0x" + keccak256(raw).toHex())
    }

    /** RFC 6979 deterministic ECDSA with low-s, plus the recovery bit Ethereum needs. */
    private fun signDigest(digest: ByteArray, key: BigInteger): Triple<Int, BigInteger, BigInteger> {
        val n = Secp256k1.n
        val domain = ECDomainParameters(Secp256k1.curve)
        val signer = ECDSASigner(HMacDSAKCalculator(SHA256Digest()))
        signer.init(true, ECPrivateKeyParameters(key, domain))
        val (r, highOrLowS) = signer.generateSignature(digest)
        val s = highOrLowS.min(n.subtract(highOrLowS))

        val publicKey = Secp256k1.publicPoint(key)
        val z = BigInteger(1, digest)
        val rInverse = r.modInverse(n)
        for (parity in 0..1) {
            val point = Secp256k1.curve.curve.decodePoint(byteArrayOf((2 + parity).toByte()) + r.toFixedBytes(32))
            val recovered = point.multiply(s).subtract(Secp256k1.curve.g.multiply(z.mod(n)))
                .multiply(rInverse).normalize()
            if (recovered == publicKey) return Triple(parity, r, s)
        }
        error("Could not compute the signature's recovery bit")
    }

    private operator fun Array<BigInteger>.component1() = this[0]
    private operator fun Array<BigInteger>.component2() = this[1]
    private val TYPE = byteArrayOf(2)
}

/** The part of Ethereum's RLP encoding a transaction needs. */
internal object Rlp {
    fun int(value: BigInteger): ByteArray = bytes(
        value.toByteArray().dropWhile { it == 0.toByte() }.toByteArray()
    )

    fun bytes(value: ByteArray): ByteArray =
        if (value.size == 1 && value[0] >= 0) value else header(0x80, value.size) + value

    fun list(items: List<ByteArray>): ByteArray {
        val body = items.fold(ByteArray(0)) { all, item -> all + item }
        return header(0xc0, body.size) + body
    }

    private fun header(offset: Int, size: Int): ByteArray {
        if (size < 56) return byteArrayOf((offset + size).toByte())
        val length = BigInteger.valueOf(size.toLong()).toByteArray().dropWhile { it == 0.toByte() }.toByteArray()
        return byteArrayOf((offset + 55 + length.size).toByte()) + length
    }
}
