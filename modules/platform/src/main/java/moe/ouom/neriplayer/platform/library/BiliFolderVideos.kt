package moe.ouom.neriplayer.platform.library

import java.io.IOException
import moe.ouom.neriplayer.data.model.bilibili.collection.FavResourceId

private const val TYPE_VIDEO = 2

/** 编号接口最多给这么多个 */
private const val NAMED_LIMIT = 1000

/** 只要视频，不要音频和合集 */
internal fun List<FavResourceId>.videoIds(): Set<Long> = filter { it.type == TYPE_VIDEO }.mapTo(HashSet()) { it.id }

/**
 * [wanted] 里现在就在收藏夹里的那些，接收者是编号接口给的
 *
 * 编号给满时后面可能还有，没找全就用 [readAll] 翻一遍收藏夹。它读不完整时会抛出，翻完仍有找不到的也抛出：
 * 分不清是已经不在了还是平台漏了一页，都不能只删找到的那几个
 */
internal suspend fun List<FavResourceId>.savedAmong(wanted: List<Long>, readAll: suspend () -> Collection<Long>): List<Long> {
    val named = videoIds()
    if (size < NAMED_LIMIT || named.containsAll(wanted)) return wanted.filter(named::contains)
    if (!(named + readAll()).containsAll(wanted)) throw IOException("some of these videos were not found in the folder, nothing was removed")
    return wanted
}

/**
 * 一个个加进收藏夹，返回新加的数量
 *
 * 大收藏夹里排在后面的认不出来，照样发出去，平台说已经收藏过时 [add] 返回 false。
 * 一首都没新加又被拒绝过时抛出，全都早就收藏过才是 0
 */
internal suspend fun addVideos(ids: List<Long>, pauseMs: Long, add: suspend (Long) -> Boolean): Int {
    var added = 0
    var refusal: Exception? = null
    inSteps(ids, 1, pauseMs) {
        try {
            if (add(it.single())) added += 1
        } catch (error: Exception) {
            refusal = error
            throw error
        }
    }
    refusal?.takeIf { added == 0 }?.let { throw it }
    return added
}
