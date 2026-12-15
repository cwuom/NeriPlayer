@file:Suppress("DEPRECATION")

package moe.ouom.neriplayer.core.mcp

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.io.IOException
import java.util.UUID
import moe.ouom.neriplayer.common.storage.SecurePreferencesOpener

private const val STORE = "listening_mcp_access"

internal object McpAccessToken {
    @Volatile private var cached: String? = null

    @Synchronized
    fun get(context: Context, reset: Boolean = false): String {
        if (!reset) cached?.let { return it }
        // 令牌可以重新生成，存储损坏时重建，系统密钥暂不可用时本次进程改存内存
        val prefs = SecurePreferencesOpener.open(STORE, create = {
            val key = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
            EncryptedSharedPreferences.create(context, STORE, key,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
        }, delete = { context.deleteSharedPreferences(STORE) })
        val previous = prefs.getString("token", null)
        val value = if (!reset && !previous.isNullOrBlank()) previous else {
            UUID.randomUUID().toString().also {
                if (!prefs.edit().putString("token", it).commit()) throw IOException("Unable to save token")
            }
        }
        cached = value
        return value
    }
}
