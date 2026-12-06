package moe.ouom.neriplayer.ui.screen.tab.settings.heartbeat

import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind

/**
 * 把条目解析为可直接渲染的行。
 *
 * 抽成接口而不是在 ViewModel 里直接查曲库：条目只存身份键，
 * 名称解析需要访问本地库或网易云缓存，而那属于数据层职责。
 * 由调用方在装配时注入真实实现，测试传固定实现。
 */
fun interface DislikeItemFactory {
    fun create(entry: DislikeEntry): DislikeListItem
}

/**
 * 条目类型副标题的文案。
 *
 * 类型名要跟着语言走，但工厂不持有 Context，所以由装配层把资源串传进来；
 * 这样工厂保持纯函数，测试不必启动 Android 运行时。
 */
internal data class DislikeKindStrings(
    val song: String,
    val artist: String,
)

/**
 * D1：展示元数据解析器。
 *
 * 优先使用 [DislikeEntry] 上标记的当时持久化的真实 SongItem 元数据
 * （歌名、歌手、封面），老条目或离线无缓存时回退到从身份键解析，
 * 保证列表永远有内容可显示，不会出现空白行。
 *
 * 这里就是「song → metadata」的解析入口：标记时由仓库把真实数据落盘，
 * 列表渲染时读回，避免了在 UI 层同步查询曲库/网络缓存。
 */
internal class FallbackDislikeItemFactory(
    private val kindStrings: DislikeKindStrings,
) : DislikeItemFactory {
    override fun create(entry: DislikeEntry): DislikeListItem = DislikeListItem(
        entry = entry,
        name = entry.displayName?.takeIf { it.isNotBlank() } ?: displayNameFromKey(entry),
        subtitle = entry.displaySubtitle?.takeIf { it.isNotBlank() } ?: displaySubtitleFromKind(entry),
        coverUrl = entry.coverUrl?.takeIf { it.isNotBlank() },
    )

    private fun displayNameFromKey(entry: DislikeEntry): String = when (entry.kind) {
        DislikeKind.ARTIST -> entry.key.removePrefix(ARTIST_KEY_PREFIX)
        DislikeKind.SONG -> entry.key.substringAfterLast(':')
    }

    private fun displaySubtitleFromKind(entry: DislikeEntry): String =
        if (entry.kind == DislikeKind.ARTIST) kindStrings.artist else kindStrings.song

    private companion object {
        const val ARTIST_KEY_PREFIX = "artist:"
    }
}