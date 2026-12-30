package moe.ouom.neriplayer.data.model.bilibili.collection

data class FavFolder(
    val mediaId: Long,
    val fid: Long,
    val mid: Long,
    val title: String,
    val coverUrl: String,
    val intro: String,
    val count: Int,
    val likeCount: Long?,
    val playCount: Long?,
    val collectCount: Long?,
    val upperName: String = "",
    val attr: Int = 0,
    val state: Int = 0,
    val itemType: Int = 11
)

data class FavResourceItem(
    val type: Int,           // 2: 视频稿件, 12: 音频, 21: 合集
    val id: Long,           // 对应 avid/auid/合集 id
    val bvid: String?,
    val title: String,
    val coverUrl: String,
    val intro: String,
    val durationSec: Int,
    val upperMid: Long,
    val upperName: String,
    val play: Long?,
    val danmaku: Long?,
    val favTime: Long?
)

/** 收藏夹里一个条目的编号，列表接口略过的失效视频也查得到 */
data class FavResourceId(
    val type: Int,
    val id: Long
)

data class FavResourcePage(
    val info: FavFolder,
    val items: List<FavResourceItem>,
    val hasMore: Boolean,
    /** 这一页有没有写明总数；没写时 [info] 里的 0 只是拿来显示的 */
    val saysTotal: Boolean = true
)

data class CollectionMeta(
    val seasonId: Long,
    val mid: Long,
    val title: String,
    val coverUrl: String,
    val description: String,
    val total: Int
)

data class CollectionArchiveItem(
    val aid: Long,
    val bvid: String,
    val title: String,
    val coverUrl: String,
    val durationSec: Int,
    val pubdate: Long?,
    val play: Long?
)

data class CollectionArchivePage(
    val meta: CollectionMeta,
    val items: List<CollectionArchiveItem>,
    val hasMore: Boolean
)
