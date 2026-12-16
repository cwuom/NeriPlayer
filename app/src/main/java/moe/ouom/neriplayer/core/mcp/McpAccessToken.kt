@file:Suppress("DEPRECATION")

package moe.ouom.neriplayer.core.mcp

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.io.IOException
import java.util.UUID
import moe.ouom.neriplayer.common.storage.SecurePreferencesOpener

private const val STORE = "listening_mcp_access"
private const val KEY = "token"

internal object McpAccessToken {
    @Volatile private var cached: String? = null

    @Synchronized
    fun get(context: Context, reset: Boolean = false): String {
        if (!reset) cached?.let { return it }
        return resolveMcpToken(STORE, reset, open = {
            val key = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
            EncryptedSharedPreferences.create(context, STORE, key,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
        }, delete = { context.deleteSharedPreferences(STORE) }).also { cached = it }
    }
}

// 令牌可以重新生成，存储损坏时重建，系统密钥暂不可用时本次进程改存内存
internal fun resolveMcpToken(
    name: String, reset: Boolean, open: () -> SharedPreferences, delete: () -> Boolean
): String {
    // 密文损坏要到解密时才会暴露，首次读取放进打开流程才能一并重建
    val prefs = SecurePreferencesOpener.open(name,
        create = { open().also { it.getString(KEY, null) } }, delete = { delete() })
    val previous = prefs.getString(KEY, null)
    if (!reset && !previous.isNullOrBlank()) return previous
    // 内存存储留不住重置结果，原文件不删掉的话旧令牌会在下次启动时恢复
    if (reset && !SecurePreferencesOpener.isPersistent(prefs) && !delete()) throw IOException("Unable to revoke token")
    return UUID.randomUUID().toString().also {
        if (!prefs.edit().putString(KEY, it).commit()) throw IOException("Unable to save token")
    }
}
