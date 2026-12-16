package moe.ouom.neriplayer.platform.playlistimport

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.playlistimport.link.PlaylistImportLink

/** 同一行文本的一种读法：哪段是歌名、哪段是歌手 */
data class PlaylistImportReading(
    val title: String,
    val artist: String = ""
)

/** 从文本里解析出的一首待匹配歌曲 */
data class PlaylistImportEntry(
    val title: String,
    val artist: String = "",
    val album: String = "",
    val durationMs: Long = 0L,
    /** 分不清歌名歌手顺序或是否该拆分时的其他读法，匹配时一并尝试 */
    val alternatives: List<PlaylistImportReading> = emptyList(),
    /** 文本里直接带了平台歌曲 id 时不必再搜索 */
    val neteaseSongId: Long? = null,
    val biliBvid: String? = null,
    /** 多 P 视频里指定的那一 P（从 1 数）；null 表示第一 P */
    val biliPage: Int? = null,
    val qqSongMid: String? = null,
    /** 来源平台给的封面，导入 B 站音源时拿来替换视频截图 */
    val coverUrl: String? = null,
    /** 展开歌单链接时已经拿到的完整歌曲（B 站收藏夹、网易云专辑），可直接导入 */
    val resolvedSong: SongItem? = null,
    val raw: String = ""
) {
    val primaryReading: PlaylistImportReading get() = PlaylistImportReading(title, artist)

    val readings: List<PlaylistImportReading>
        get() = (listOf(primaryReading) + alternatives).distinct()

    /** 搜索关键词：歌名在前，歌手在后 */
    val query: String
        get() = listOf(title, artist).filter { it.isNotBlank() }.joinToString(" ")

    val hasDirectSource: Boolean
        get() = resolvedSong != null || neteaseSongId != null || biliBvid != null
}

enum class PlaylistImportFormat {
    EMPTY,
    PLAIN_TEXT,
    TABLE,
    JSON,
    LX_MUSIC,
    M3U,
    SHARE_LINK
}

/** 「A - B」这类文本里两段的先后顺序 */
enum class PlaylistImportOrder {
    AUTO,
    TITLE_FIRST,
    ARTIST_FIRST
}

data class PlaylistImportDraft(
    val format: PlaylistImportFormat,
    val name: String? = null,
    val entries: List<PlaylistImportEntry> = emptyList(),
    val links: List<PlaylistImportLink> = emptyList(),
    /** 重复而被合并掉的条目数 */
    val duplicateCount: Int = 0,
    /** 超过上限而被截掉的条目数 */
    val truncatedCount: Int = 0,
    /** AUTO 下实际采用的顺序，界面据此显示当前判定 */
    val resolvedOrder: PlaylistImportOrder = PlaylistImportOrder.TITLE_FIRST,
    /** 第一行被猜成了歌单名、没算作歌曲时，这里是那一行的原文；界面据此让用户改判 */
    val leadingTitle: String? = null
) {
    val isEmpty: Boolean get() = entries.isEmpty() && links.isEmpty()

    companion object {
        val Empty = PlaylistImportDraft(format = PlaylistImportFormat.EMPTY)
    }
}
