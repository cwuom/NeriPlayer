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
internal fun interface DislikeItemFactory {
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
 * 兜底解析器：拿不到曲库信息时用身份键兜底，保证列表永远有内容可显示。
 *
 * 元信息的真实解析复用项目既有的 song → metadata 路径（网易云 API +
 * 普通歌单的 SyncSong 映射），本类只作为无缓存时的保底展示。
 */
internal class FallbackDislikeItemFactory(
    private val kindStrings: DislikeKindStrings,
) : DislikeItemFactory {
    override fun create(entry: DislikeEntry): DislikeListItem = DislikeListItem(
        entry = entry,
        name = displayNameOf(entry),
        subtitle = displaySubtitleOf(entry),
        coverUrl = null,
    )

    private fun displayNameOf(entry: DislikeEntry): String = when (entry.kind) {
        DislikeKind.ARTIST -> entry.key.removePrefix(ARTIST_KEY_PREFIX)
        DislikeKind.SONG -> entry.key.substringAfterLast(':')
    }

    private fun displaySubtitleOf(entry: DislikeEntry): String =
        if (entry.kind == DislikeKind.ARTIST) kindStrings.artist else kindStrings.song

    private companion object {
        const val ARTIST_KEY_PREFIX = "artist:"
    }
}