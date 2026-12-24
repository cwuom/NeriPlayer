package moe.ouom.neriplayer.mod.server

import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import moe.ouom.neriplayer.mod.ModSessionVault

/** 每个模组自己的访问密钥，和登录信息放在同一个加密存储里 */
internal class ServerKeys(private val vault: ModSessionVault) {
    private val known = ConcurrentHashMap<String, String>()

    /** 第一次要用时才生成。存不进去时抛出 IOException，不用一个重启就会变的密钥 */
    @Synchronized
    fun of(modId: String): String = known[modId] ?: vault.read(entry(modId))?.also { known[modId] = it } ?: renew(modId)

    @Synchronized
    fun renew(modId: String): String {
        val key = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(KEY_BYTES).also(random::nextBytes))
        vault.write(entry(modId), key)
        known[modId] = key
        return key
    }

    @Synchronized
    fun forget(modId: String) {
        vault.write(entry(modId), null)
        known -= modId
    }

    /** 脚本可能把自己的地址打印出来，日志会被截图和转发，密钥不能留在里面 */
    fun hide(modId: String, message: String): String = known[modId]?.let { message.replace(it, "***") } ?: message

    /** 模组的标识里不会有斜杠，不会和谁的登录信息撞上 */
    private fun entry(modId: String) = "$modId/server"

    private companion object {
        const val KEY_BYTES = 16
        val random = SecureRandom()
    }
}
