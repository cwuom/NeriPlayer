package moe.ouom.neriplayer.data.model.comments

/**
 * 歌曲对应的评论逻辑音源。
 *
 * @param resourceId 网易云为歌曲 id, 整档播客为播客 id, Bilibili 也可能是历史打包播放 id
 * @param secondaryId Bilibili 的 bvid (若已知), 网易云为 null
 */
data class CommentSource(
    val platform: CommentPlatform,
    val resourceId: Long,
    val secondaryId: String? = null,
    /** 保留 Bilibili cid，历史打包 id 需要按分 P 校验 */
    val subResourceId: Long? = null,
    /** 没有 BV 号或 cid 时，播放侧还需要按标题匹配分 P；播客的一期按它找节目 */
    val resourceTitle: String? = null,
    /** 保留 audioId 是否明确提供，沿用播放侧的历史 id 判定 */
    val hasExplicitResourceId: Boolean = false,
    /** 这个平台能不能发表和回复、能不能点赞 */
    val canWrite: Boolean = true,
    val canLike: Boolean = true,
    /** 只有网易云用。播客的一期这里仍然放歌曲 id，读评论时再换成节目 id */
    val neteaseThread: NeteaseCommentThread = NeteaseCommentThread.SONG,
    /** 播客的一期属于哪档播客 */
    val podcastName: String? = null
) {
    /** 逻辑来源键，Bilibili 分页缓存另按确认后的 aid 绑定 */
    val key: String
        get() = "$cacheScope:$resourceId"

    /** 播客 id 和歌曲 id 是两套编号，会撞上；同一个歌曲 id 的单集评论和歌曲评论也不是一回事 */
    val cacheScope: String
        get() = if (neteaseThread == NeteaseCommentThread.SONG) platform.name else "${platform.name}_${neteaseThread.name}"
}

/** 整档播客自己的评论，和其中任何一期的都不是同一个区 */
fun podcastCommentSource(radioId: Long): CommentSource =
    CommentSource(CommentPlatform.NETEASE, radioId, neteaseThread = NeteaseCommentThread.PODCAST)
