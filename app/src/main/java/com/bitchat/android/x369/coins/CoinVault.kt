package com.bitchat.android.x369.coins

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.bitchat.android.net.OkHttpProvider
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

data class SentPayment(val coin: Coin, val txId: String, val amount: String, val to: String, val sentAt: Long)

/**
 * Holds the recovery phrase, encrypted with a key kept in Android's Keystore.
 * It never leaves the phone, and app backups are already switched off.
 */
class CoinVault(private val prefs: SharedPreferences) {
    val phrase: String? get() = prefs.getString(KEY_PHRASE, null)
    val backedUp: Boolean get() = prefs.getBoolean(KEY_BACKED_UP, false)

    /** Never replaces an existing wallet: that would strand its coins. */
    fun create(phrase: String, backedUp: Boolean) {
        check(this.phrase == null) { "This phone already has a wallet" }
        val valid = requireNotNull(RecoveryPhrase.normalize(phrase)) { "Invalid recovery phrase" }
        check(prefs.edit().putString(KEY_PHRASE, valid).putBoolean(KEY_BACKED_UP, backedUp).commit()) {
            "Could not save the wallet"
        }
    }

    fun markBackedUp() = prefs.edit().putBoolean(KEY_BACKED_UP, true).apply()

    fun sent(): List<SentPayment> = runCatching {
        Gson().fromJson<List<SentPayment>>(prefs.getString(KEY_SENT, "[]"), SENT_TYPE)
    }.getOrNull().orEmpty()

    fun addSent(payment: SentPayment) {
        prefs.edit().putString(KEY_SENT, Gson().toJson((listOf(payment) + sent()).take(MAX_SENT))).apply()
    }

    fun openWallets(): List<CoinWallet> {
        val root = HdKey.fromSeed(RecoveryPhrase.toSeed(checkNotNull(phrase)))
        return listOf(
            UsdtWallet(
                root.derive("m/44'/60'/0'/0/0").privateKey,
                EvmRpc(StableTestnet.rpcUrl, OkHttpProvider::httpClient),
            )
        )
    }

    companion object {
        private const val FILE = "x369_coin_vault"
        private const val KEY_PHRASE = "phrase"
        private const val KEY_BACKED_UP = "backed_up"
        private const val KEY_SENT = "sent"
        private const val MAX_SENT = 20
        private val SENT_TYPE = object : TypeToken<List<SentPayment>>() {}.type

        fun open(context: Context): CoinVault {
            val app = context.applicationContext
            val key = MasterKey.Builder(app).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
            return CoinVault(
                EncryptedSharedPreferences.create(
                    app, FILE, key,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
                )
            )
        }

        /** Part of bitchat's emergency wipe. The coins survive only in a written-down phrase. */
        fun wipe(context: Context): Boolean {
            CoinWalletLauncher.walletWiped()
            return context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }
}
