package com.bitchat.android.x369.payments

import android.content.Context
import java.util.UUID

data class SandboxWalletConfig(
    val serverUrl: String,
    val apiKey: String,
    val ownerId: String,
    val accountId: String?,
    val asset: SandboxAsset,
)

/**
 * Remembers the sandbox server, key and this phone's test account. Sandbox
 * only: the key is a shared test key, never a real credential, so it is kept
 * in ordinary app-private preferences.
 */
class SandboxWalletStore(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("x369_sandbox_wallet", Context.MODE_PRIVATE)

    fun load(): SandboxWalletConfig {
        val ownerId = prefs.getString(KEY_OWNER, null) ?: UUID.randomUUID().toString().also {
            prefs.edit().putString(KEY_OWNER, it).apply()
        }
        return SandboxWalletConfig(
            serverUrl = prefs.getString(KEY_SERVER, null) ?: DEFAULT_SERVER,
            apiKey = prefs.getString(KEY_API, null).orEmpty(),
            ownerId = ownerId,
            accountId = prefs.getString(KEY_ACCOUNT, null),
            asset = SandboxAsset.fromCode(prefs.getString(KEY_ASSET, null).orEmpty()) ?: SandboxAsset.GBP,
        )
    }

    fun saveServer(serverUrl: String, apiKey: String) {
        prefs.edit().putString(KEY_SERVER, serverUrl.trim()).putString(KEY_API, apiKey.trim()).apply()
    }

    fun saveAccount(accountId: String?, asset: SandboxAsset) {
        prefs.edit().putString(KEY_ACCOUNT, accountId).putString(KEY_ASSET, asset.code).apply()
    }

    private companion object {
        // The Android emulator reaches the host computer at 10.0.2.2.
        const val DEFAULT_SERVER = "http://10.0.2.2:8080"
        const val KEY_SERVER = "server_url"
        const val KEY_API = "api_key"
        const val KEY_OWNER = "owner_id"
        const val KEY_ACCOUNT = "account_id"
        const val KEY_ASSET = "asset"
    }
}
