package moe.ouom.neriplayer.kmp.app

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.netease.NeteaseLibrary
import moe.ouom.neriplayer.platform.netease.api.request.NETEASE_WEB_USER_AGENT

/**
 * 把歌单的收藏同步到网易云账号，本机已经先存好了。
 *
 * [session] 是界面上那个账号的登录，没登录时是 null；[isWanted] 看同步还开着没有、本机是不是仍然这样
 */
internal class PlaylistSubscriptions(
    private val library: NeteaseLibrary,
    private val session: suspend () -> Any?,
    private val checkToken: suspend (userAgent: String) -> String?,
    private val isWanted: suspend (ref: CollectionRef, saved: Boolean) -> Boolean
) {
    private val turn = Mutex()

    /** 返回账号里改了没有。收藏要先取校验码，取消不用，所以按点的先后一个一个来，不然取消会抢在收藏前面 */
    suspend fun set(ref: CollectionRef, saved: Boolean): Boolean {
        // 排行榜也是网易云的歌单
        if (ref.platform != Platform.NETEASE || ref.kind != CollectionKind.PLAYLIST && ref.kind != CollectionKind.CHART) return false
        val id = ref.id.toLongOrNull()?.takeIf { it > 0 } ?: return false
        // 认准点的时候的那个账号，排队时换了账号就不会改到别人那里
        val login = session() ?: return false
        // 点的时候没开同步就不用排队，不然排队时再打开会把它也发出去
        if (!isWanted(ref, saved)) return false
        return turn.withLock {
            if (!isWanted(ref, saved)) return false
            if (session() !== login) throw NeriException(ErrorKind.LOGIN_REQUIRED, "the netease account changed")
            val token = if (saved) checkToken(NETEASE_WEB_USER_AGENT) else null
            // 取校验码要好几秒，这期间可能又点了一次，或者关掉了同步，发之前再问一次
            library.setSubscribed(id, saved, login, token) { isWanted(ref, saved) }
        }
    }
}
