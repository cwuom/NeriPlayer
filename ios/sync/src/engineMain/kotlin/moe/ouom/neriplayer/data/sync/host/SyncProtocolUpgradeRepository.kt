package moe.ouom.neriplayer.data.sync.host

import java.util.Locale
import moe.ouom.neriplayer.api.sync.webdav.WebDavApiClient

/**
 * 安卓上负责把旧格式云端数据升级成新格式；iOS 不做这一步。
 *
 * 旧格式里混着手工改过的歌词，升级要先把它们单独留出来，而这份记录在安卓和桌面端
 */
class SyncProtocolUpgradeRepository private constructor() {
    companion object {
        const val CURRENT_PROTOCOL_VERSION = 5

        fun githubTargetHash(owner: String, repo: String): String =
            targetHash(listOf("github", owner.trim().lowercase(Locale.ROOT), repo.trim().lowercase(Locale.ROOT)))

        fun webDavTargetHash(serverUrl: String, basePath: String, username: String): String =
            targetHash(listOf("webdav", WebDavApiClient.buildRemoteFileUrl(serverUrl, basePath), username))

        private fun targetHash(parts: List<String>): String =
            WebDavApiClient.calculateFingerprint(parts.joinToString("") { "${it.length}:$it" }.toByteArray(Charsets.UTF_8))
    }
}
