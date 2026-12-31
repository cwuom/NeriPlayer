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
    val manual: List<String>? = null,
    /** 只剩地址、没有令牌和密码的，撤销导入时要放回去。依次是仓库主人、仓库名，和地址、目录、用户名 */
    val addresses: Map<String, List<String>> = emptyMap()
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

/** 导入以后正在用的登录里，哪些来自那个文件：平台在 [PlatformLogins] 里的名字、服务器的编号、同步目标的名字 */
data class RestoredLogins(val platforms: Set<String>, val servers: Set<String>, val targets: Set<String>)

/** 平台账号、音乐服务器和同步连接的导出与恢复。内容全是凭据，调用方必须加密后才能写进文件 */
class LoginArchive internal constructor(
    private val vault: CredentialVault,
    private val library: LibraryStore,
    private val sync: CloudSync,
    /** 换 YouTube 的登录时用它，给它的动作返回换上的那份。正在续期的会先等完，不能把旧登录又写回来 */
    private val swapYouTube: suspend (change: suspend () -> String?) -> Unit,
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

    /** 文件里没有的账号保持现状。返回现在用着的哪些是文件里的那份 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun restore(text: String): RestoredLogins = guarded {
        val saved = decode(text)
        try {
            // 可能要等正在跑的同步，所以先换它
            sync.restoreTargets(saved.sync)
            for (key in KEYS) {
                val secret = saved.secrets[key]?.let { if (key == MusicCore.KEY_SERVERS) withSavedServers(it) else it } ?: continue
                replace(key, secret, saved.profiles[key])
            }
        } finally {
            onRestored()
        }
        val now = sync.savedTargets()
        RestoredLogins(
            platforms = PlatformLogins.names.filterTo(HashSet()) { it in saved.secrets },
            servers = decodeServers(saved.secrets[MusicCore.KEY_SERVERS]).mapTo(HashSet()) { it.id },
            targets = buildSet {
                if (saved.sync.github.isNotEmpty() && saved.sync.github == now.github) add(SyncTarget.GITHUB.name)
                if (saved.sync.webDav.isNotEmpty() && saved.sync.webDav == now.webDav) add(SyncTarget.WEBDAV.name)
            }
        )
    }

    /** 导入 [imported] 以后又不要了，回到 [text] 导出时的样子。导入没有碰过的、导入以后又换过的都不动 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun rewind(text: String, imported: String) = guarded {
        val saved = decode(text)
        val given = decode(imported)
        // 有一项换不回来，别的照样要换
        var failure: Exception? = null
        suspend fun attempt(step: suspend () -> Unit) = try {
            step()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            failure = failure ?: error
        }
        try {
            attempt { sync.rewindTargets(saved.sync, given.sync) }
            for (key in KEYS) attempt {
                if (key == MusicCore.KEY_SERVERS) {
                    given.secrets[key]?.let { removeServers(it, saved.secrets[key]) }
                } else if (isStillImported(key, given)) {
                    replace(key, saved.secrets[key], saved.profiles[key]) { isStillImported(key, given) }
                }
            }
        } finally {
            onRestored()
        }
        failure?.let { throw it }
    }

    /** YouTube 要等正在续期的做完才轮得到。等的时候可能退出了登录，所以轮到时用 [isWanted] 再看一次还要不要换 */
    private suspend fun replace(key: String, secret: String?, profile: String?, isWanted: suspend () -> Boolean = { true }) {
        suspend fun change() = vault.replace(key, secret) { library.setValue(profileKey(key), profile) }
        if (key == MusicCore.KEY_YOUTUBE) swapYouTube {
            if (isWanted()) {
                change()
                secret
            } else {
                vault.read(key)
            }
        } else change()
    }

    /** YouTube 的登录信息隔一会儿自己就会换，内容不一样时看还是不是同一次登录 */
    private suspend fun isStillImported(key: String, given: SavedLogins): Boolean {
        val imported = given.secrets[key] ?: return false
        val now = vault.read(key) ?: return false
        return now == imported || key == MusicCore.KEY_YOUTUBE && loginId(library.value(profileKey(key))) == loginId(given.profiles[key])
    }

    private fun loginId(profile: String?): String? =
        profile?.let { runCatching { LenientJson.decodeFromString(AccountInfo.serializer(), it).userId }.getOrNull() }

    private fun decode(text: String): SavedLogins = runCatching { LenientJson.decodeFromString(SavedLogins.serializer(), text) }
        .getOrElse { throw NeriException(ErrorKind.BAD_RESPONSE, "unreadable login backup") }

    /** 服务器全存在一条里，导出之后才添加的要留着 */
    private fun withSavedServers(secret: String): String? {
        val saved = decodeServers(secret)
        val ids = saved.mapTo(HashSet()) { it.id }
        return encodeServers(decodeServers(vault.read(MusicCore.KEY_SERVERS)).filter { it.id !in ids } + saved)
    }

    /** 只把 [imported] 里的服务器换回 [saved] 里的样子。导入以后才添加的、又改过的要留着，删掉的也不再加回来 */
    private suspend fun removeServers(imported: String, saved: String?) {
        // 一台都没有就没什么要换的。钥匙串一时读不出来也是这样，不能当成空的写回去
        val current = decodeServers(vault.read(MusicCore.KEY_SERVERS)).ifEmpty { return }
        val given = decodeServers(imported).associateBy { it.id }
        val before = decodeServers(saved).associateBy { it.id }
        val places = before.keys.withIndex().associate { it.value to it.index }
        val now = current.mapNotNull { if (given[it.id] == it) before[it.id] else it }
        vault.replace(MusicCore.KEY_SERVERS, encodeServers(now.sortedBy { places[it.id] ?: places.size })) {}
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
