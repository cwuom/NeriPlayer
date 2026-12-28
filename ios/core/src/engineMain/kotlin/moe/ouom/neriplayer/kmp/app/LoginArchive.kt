package moe.ouom.neriplayer.kmp.app

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.LenientJson
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.guarded
import moe.ouom.neriplayer.kmp.subsonic.ServerAccount

/** 依次是仓库主人、仓库名、令牌，和地址、目录、用户名、密码 */
@Serializable
internal class SavedTargets(
    val github: List<String> = emptyList(), val webDav: List<String> = emptyList(),
    /** 关掉了自动同步的那几个。为 null 是以前导出的，没有记 */
    val manual: List<String>? = null
)

@Serializable
private class SavedLogins(
    /** 钥匙串里的原文 */
    val secrets: Map<String, String> = emptyMap(),
    /** 显示用的昵称和头像 */
    val profiles: Map<String, String> = emptyMap(),
    val sync: SavedTargets = SavedTargets()
)

internal fun decodeServers(text: String?): List<ServerAccount> =
    text?.let { runCatching { LenientJson.decodeFromString(SERVERS, it) }.getOrNull() }.orEmpty()

/** 一个都没有时返回 null，直接删掉那条 */
internal fun encodeServers(servers: List<ServerAccount>): String? = if (servers.isEmpty()) null else LenientJson.encodeToString(SERVERS, servers)

private val SERVERS = ListSerializer(ServerAccount.serializer())

/** 平台账号、音乐服务器和同步连接的导出与恢复。内容全是凭据，调用方必须加密后才能写进文件 */
class LoginArchive internal constructor(
    private val vault: CredentialVault,
    private val library: LibraryStore,
    private val sync: CloudSync,
    private val onRestored: suspend () -> Unit
) {
    @Throws(NeriException::class, CancellationException::class)
    suspend fun export(): String = guarded {
        val saved = SavedLogins(
            secrets = KEYS.mapNotNull { key -> vault.read(key)?.let { key to it } }.toMap(),
            profiles = KEYS.mapNotNull { key -> library.value(profileKey(key))?.let { key to it } }.toMap(),
            sync = sync.savedTargets()
        )
        LenientJson.encodeToString(SavedLogins.serializer(), saved)
    }

    /** 文件里没有的账号保持现状 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun restore(text: String) = guarded {
        val saved = decode(text)
        try {
            for (key in KEYS) {
                val secret = saved.secrets[key]?.let { if (key == MusicCore.KEY_SERVERS) withSavedServers(it) else it } ?: continue
                vault.replace(key, secret) { library.setValue(profileKey(key), saved.profiles[key]) }
            }
            sync.restoreTargets(saved.sync)
        } finally {
            onRestored()
        }
    }

    /** 导入 [imported] 以后又不要了，回到 [text] 导出时的样子。导入没有碰过的都不动 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun rewind(text: String, imported: String) = guarded {
        val saved = decode(text)
        val given = decode(imported)
        try {
            for ((key, imports) in given.secrets.filterKeys { it in KEYS }) {
                val secret = if (key == MusicCore.KEY_SERVERS) withoutServers(imports, saved.secrets[key]) else saved.secrets[key]
                vault.replace(key, secret) { library.setValue(profileKey(key), saved.profiles[key]) }
            }
            // 已经连着的导入时没有动过，只有新连上的要断开
            for ((target, before, after) in listOf(
                Triple(SyncTarget.GITHUB, saved.sync.github, given.sync.github), Triple(SyncTarget.WEBDAV, saved.sync.webDav, given.sync.webDav)
            )) {
                if (before.isNotEmpty() || after.isEmpty()) continue
                sync.disconnect(target)
                sync.setAutomatic(target, target.name !in saved.sync.manual.orEmpty())
            }
        } finally {
            onRestored()
        }
    }

    private fun decode(text: String): SavedLogins = runCatching { LenientJson.decodeFromString(SavedLogins.serializer(), text) }
        .getOrElse { throw NeriException(ErrorKind.BAD_RESPONSE, "unreadable login backup") }

    /** 服务器全存在一条里，导出之后才添加的要留着 */
    private fun withSavedServers(secret: String): String? {
        val saved = decodeServers(secret)
        val ids = saved.mapTo(HashSet()) { it.id }
        return encodeServers(decodeServers(vault.read(MusicCore.KEY_SERVERS)).filter { it.id !in ids } + saved)
    }

    /** 只把 [imported] 里的服务器换回 [saved] 里的样子，导入以后才添加的要留着 */
    private fun withoutServers(imported: String, saved: String?): String? {
        val ids = decodeServers(imported).mapTo(HashSet()) { it.id }
        val before = decodeServers(saved)
        val untouched = decodeServers(vault.read(MusicCore.KEY_SERVERS)).filter { it.id !in ids }.associateBy { it.id }
        return encodeServers(before.mapNotNull { if (it.id in ids) it else untouched[it.id] } + (untouched - before.map { it.id }.toSet()).values)
    }

    private companion object {
        val KEYS = listOf(MusicCore.KEY_NETEASE, MusicCore.KEY_BILI, MusicCore.KEY_YOUTUBE, MusicCore.KEY_SERVERS)

        fun profileKey(key: String) = "account_$key"
    }
}

/** 三个平台的登录在钥匙串里叫什么。安全模式只清这几项，那时核心还没建 */
object PlatformLogins {
    val names: List<String> = listOf(MusicCore.KEY_NETEASE, MusicCore.KEY_BILI, MusicCore.KEY_YOUTUBE)
}
