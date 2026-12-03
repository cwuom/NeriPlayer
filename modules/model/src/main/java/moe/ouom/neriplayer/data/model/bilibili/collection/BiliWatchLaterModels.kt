package moe.ouom.neriplayer.data.model.bilibili.collection

data class BiliWatchLaterItem(
    val aid: Long,
    val bvid: String,
    val title: String,
    val coverUrl: String,
    val durationSec: Int,
    val uploaderMid: Long,
    val uploaderName: String
)

/**
 * 稍后再看的一页
 *
 * [count] 是账号里稍后再看的总条数, 按它算分页; 番剧和课堂不能按普通稿件播放, 不会出现在 [items] 里
 */
data class BiliWatchLaterPage(
    val count: Int,
    val items: List<BiliWatchLaterItem>
)
