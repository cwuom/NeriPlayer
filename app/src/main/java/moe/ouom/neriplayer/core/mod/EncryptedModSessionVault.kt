@file:Suppress("DEPRECATION")

package moe.ouom.neriplayer.core.mod

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.io.IOException
import moe.ouom.neriplayer.common.storage.AccountPreferencesOpener
import moe.ouom.neriplayer.mod.ModSessionVault

/** 模组登录会话与平台账号用同样的加密存储，但单独一个文件 */
internal class EncryptedModSessionVault(private val context: Context) : ModSessionVault {
    private val preferences: SharedPreferences by lazy {
        AccountPreferencesOpener.open(context, FILE, ::create, delete = { context.deleteSharedPreferences(FILE) })
    }

    override fun read(modId: String): String? = preferences.getString(modId, null)

    override fun write(modId: String, session: String?) {
        val editor = preferences.edit()
        if (session == null) editor.remove(modId) else editor.putString(modId, session)
        if (!editor.commit()) throw IOException("the mod session could not be saved")
    }

    private fun create(): SharedPreferences = EncryptedSharedPreferences.create(
        context,
        FILE,
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    private companion object {
        const val FILE = "mod_sessions_secure_prefs"
    }
}
