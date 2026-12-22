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
class CoinVault(private val prefs: SharedPreferences) : WalletBirthday {
    val phrase: String? get() = prefs.getString(KEY_PHRASE, null)
    val backedUp: Boolean get() = prefs.getBoolean(KEY_BACKED_UP, false)

    /** Never replaces an existing wallet: that would strand its coins. */
    fun create(phrase: String, backedUp: Boolean, restored: Boolean) {
        check(this.phrase == null) { "This phone already has a wallet" }
        val valid = requireNotNull(RecoveryPhrase.normalize(phrase)) { "Invalid recovery phrase" }
        val saved = prefs.edit()
            .putString(KEY_PHRASE, valid)
            .putBoolean(KEY_BACKED_UP, backedUp)
            .putLong(KEY_CREATED, System.currentTimeMillis() / 1000)
            .putBoolean(KEY_RESTORED, restored)
            .commit()
        check(saved) { "Could not save the wallet" }
    }

    /** A restored phrase may be as old as this edition of the app, but no older. */
    override val earliestEpochSecond: Long
        get() = if (prefs.getBoolean(KEY_RESTORED, true)) EDITION_EPOCH else prefs.getLong(KEY_CREATED, EDITION_EPOCH)

    override val justCreated: Boolean
        get() = !prefs.getBoolean(KEY_RESTORED, true) &&
            System.currentTimeMillis() / 1000 - prefs.getLong(KEY_CREATED, 0) in 0..NEW_WALLET_SECONDS

    override fun startHeight(current: () -> Int): Int? {
        prefs.getInt(KEY_MONERO_HEIGHT, 0).takeIf { it > 0 }?.let { return it }
        if (!justCreated) return null
        val height = runCatching(current).getOrNull()?.minus(1)?.takeIf { it > 0 } ?: return null
        prefs.edit().putInt(KEY_MONERO_HEIGHT, height).apply()
        return height
    }

    fun markBackedUp() = prefs.edit().putBoolean(KEY_BACKED_UP, true).apply()

    fun sent(): List<SentPayment> = runCatching {
        Gson().fromJson<List<SentPayment>>(prefs.getString(KEY_SENT, "[]"), SENT_TYPE)
    }.getOrNull().orEmpty()

    fun addSent(payment: SentPayment) {
        prefs.edit().putString(KEY_SENT, Gson().toJson((listOf(payment) + sent()).take(MAX_SENT))).apply()
    }

    fun openWallets(context: Context): List<CoinWallet> {
        val seed = RecoveryPhrase.toSeed(checkNotNull(phrase))
        val root = HdKey.fromSeed(seed)
        return listOf(
            UsdtWallet(
                root.derive("m/44'/60'/0'/0/0").privateKey,
                EvmRpc(StableTestnet.rpcUrl, OkHttpProvider::httpClient),
            ),
            ZcashCoinWallet(context.applicationContext, seed, this),
            MoneroCoinWallet(context.applicationContext, MoneroKeys.spendKey(root), this, OkHttpProvider::httpClient),
        )
    }

    companion object {
        private const val FILE = "x369_coin_vault"
        private const val KEY_PHRASE = "phrase"
        private const val KEY_BACKED_UP = "backed_up"
        private const val KEY_SENT = "sent"
        private const val KEY_CREATED = "created_at"
        private const val KEY_RESTORED = "restored"
        private const val KEY_MONERO_HEIGHT = "monero_height"
        private const val MAX_SENT = 20
        private const val NEW_WALLET_SECONDS = 600L
        /** 20 December 2026, before the first build of this edition. */
        private const val EDITION_EPOCH = 1_797_724_800L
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
            val moneroFile = MoneroCoinWallet.walletFile(context)
            val moneroGone = !moneroFile.exists() || moneroFile.delete()
            val zcashGone = ZcashCoinWallet.eraseFiles(context)
            return moneroGone && zcashGone && context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }
}
