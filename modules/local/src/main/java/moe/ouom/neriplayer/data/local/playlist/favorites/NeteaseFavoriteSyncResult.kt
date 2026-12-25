package moe.ouom.neriplayer.data.local.playlist.favorites

import moe.ouom.neriplayer.platform.netease.api.client.NeteaseApiException
import moe.ouom.neriplayer.platform.netease.playlist.NeteasePlaylistBatchAddResult

sealed interface NeteaseFavoriteSyncResult {
    /**
     * 同步已走完。[skipped] 是网易云没有接受的歌曲数，[reason] 是网易云给出的原因；
     * [pending] 是因限流等原因留到下次同步的歌曲数。
     */
    data class Synced(
        val skipped: Int = 0,
        val pending: Int = 0,
        val reason: String? = null
    ) : NeteaseFavoriteSyncResult

    /** 登录失效、网络异常等原因让整次同步没有完成 */
    data object Failed : NeteaseFavoriteSyncResult
}

sealed interface NeteaseFavoriteWriteResult {
    data object Saved : NeteaseFavoriteWriteResult

    /** [reason] 是网易云给出的拒绝原因；登录失效、网络异常等情况为 null */
    data class Failed(val reason: String?) : NeteaseFavoriteWriteResult
}

/** 登录失效时网易云只回业务码，提示检查登录比照搬原文更有用 */
internal fun neteaseFavoriteRejectionReason(error: Exception): String? =
    (error as? NeteaseApiException)
        ?.takeIf { it.code !in NETEASE_LOGIN_REQUIRED_CODES }
        ?.let { it.serverMessage ?: "code ${it.code}" }

/** 记录一次同步里没能处理的歌曲，单首失败不中止其余歌曲 */
internal class NeteaseFavoriteSyncReport {
    private val skippedIds = linkedSetOf<Long>()
    private val pendingIds = linkedSetOf<Long>()
    private var reason: String? = null

    val skipped: Set<Long>
        get() = skippedIds

    fun skip(ids: Collection<Long>, reason: String? = null) {
        skippedIds += ids
        if (this.reason == null) this.reason = reason
    }

    fun postpone(ids: Collection<Long>) {
        pendingIds += ids
    }

    /** [confirmed] 是写入后重新读到的云端收藏；接口返回成功但没有出现在里面的歌曲也算未同步 */
    fun recordAdded(candidates: Set<Long>, confirmed: Set<Long>, result: NeteasePlaylistBatchAddResult) {
        val missing = candidates - confirmed
        val rejections = result.rejections.filter { (id, rejected) -> id in missing && rejected.interruptedBy == null }
        val unanswered = (missing intersect result.failedIds) - rejections.keys
        skip(missing - unanswered, rejections.values.firstOrNull()?.reason)
        postpone(unanswered)
    }

    fun toResult() = NeteaseFavoriteSyncResult.Synced(skippedIds.size, pendingIds.size, reason)
}
