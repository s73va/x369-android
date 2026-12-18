package com.bitchat.android.x369.payments

import java.math.BigDecimal
import java.math.BigInteger

/** Assets the sandbox backend accepts today. Others are switched off server-side. */
enum class SandboxAsset(val code: String, val decimals: Int, val symbol: String) {
    GBP("GBP", 2, "£"),
    USD("USD", 2, "$");

    companion object {
        fun fromCode(code: String): SandboxAsset? = entries.firstOrNull { it.code == code }
    }
}

/**
 * Exact amount handling, matching the backend: amounts travel as decimal
 * strings and are never parsed through floating point.
 */
object Money {
    private val AMOUNT = Regex("^\\d+(\\.\\d+)?$")

    /**
     * Returns [text] as a canonical decimal string for [asset] ("12.5" -> "12.50"),
     * or null if it is not a positive amount with at most the asset's decimals.
     */
    fun normalize(text: String, asset: SandboxAsset): String? {
        val trimmed = text.trim()
        if (!AMOUNT.matches(trimmed)) return null
        val value = BigDecimal(trimmed)
        if (value.signum() <= 0 || value.scale() > asset.decimals) return null
        return value.setScale(asset.decimals).toPlainString()
    }

    /** "1234" minor units -> "12.34". Used for display only. */
    fun fromMinor(minor: BigInteger, asset: SandboxAsset): String =
        BigDecimal(minor, asset.decimals).toPlainString()

    fun display(amount: String, asset: SandboxAsset): String {
        val negative = amount.startsWith("-")
        val body = amount.removePrefix("-")
        return (if (negative) "-" else "") + asset.symbol + body
    }
}
