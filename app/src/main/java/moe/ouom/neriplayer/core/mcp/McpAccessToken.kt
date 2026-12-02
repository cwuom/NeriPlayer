@file:Suppress("DEPRECATION")

package moe.ouom.neriplayer.core.mcp

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.io.IOException
import java.util.UUID

internal object McpAccessToken {
    @Volatile private var cached: String? = null

    @Synchronized
    fun get(context: Context, reset: Boolean = false): String {
        if (!reset) cached?.let { return it }
        val key = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        val prefs = EncryptedSharedPreferences.create(context, "listening_mcp_access", key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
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
