package moe.ouom.neriplayer.ui.screen.tab.settings.heartbeat

import moe.ouom.neriplayer.data.model.heartbeat.DislikeEntry
import moe.ouom.neriplayer.data.model.heartbeat.DislikeKind

/**
 * 条目元信息的内存缓存，供名单页显示真实歌名与歌手。
 *
 * 为什么放在工厂外部而不是工厂内部：工厂是无状态纯函数式接口，
 * 每次重组都会重建；缓存必须跨重组、跨页面存活，才能避免反复请求。
 *
 * 为什么只缓存歌曲：网易云的批量详情接口按 songId 取，歌手维度没有等价接口；
 * 歌手条目直接显示身份键里的文本，不发请求。
 *
 * 为什么用 ConcurrentHashMap 而不是普通 Map：批量拉取在 IO 线程写入，
 * 列表读取在主线程，两侧并发访问需要线程安全的容器。
 */
internal class DislikeMetadataCache {
    private val entries = java.util.concurrent.ConcurrentHashMap<Long, CachedDislikeMetadata>()

    /** 取一条已缓存的元信息；未缓存返回 null。 */
    fun get(songId: Long): CachedDislikeMetadata? = entries[songId]

    /** 写入一批元信息，覆盖同 id 的旧值。 */
    fun putAll(values: Map<Long, CachedDislikeMetadata>) {
        if (values.isEmpty()) return
        entries.putAll(values)
    }

    /** 已缓存的数量，供调用方判断是否需要发起请求。 */
    val size: Int get() = entries.size
}

/** 一条条目的展示元信息。 */
internal data class CachedDislikeMetadata(
    val name: String,
    val artist: String,
    val coverUrl: String?,
)

/**
 * 带元信息缓存的条目工厂。
 *
 * 解析顺序：缓存命中 → 用缓存的歌名/歌手/封面；未命中 → 回退 [FallbackDislikeItemFactory]
 * 的身份键展示（歌曲显示 id，歌手显示 key 文本）。这样即使未登录、断网或缓存缺失，
 * 列表也永远有内容可显示，不会出现空白行。
 */
internal class CachedDislikeItemFactory(
    private val cache: DislikeMetadataCache,
    private val kindStrings: DislikeKindStrings,
) : DislikeItemFactory {
    private val fallback = FallbackDislikeItemFactory(kindStrings)

    override fun create(entry: DislikeEntry): DislikeListItem {
        // 歌手维度没有按 id 取详情的接口，直接走兜底展示
        if (entry.kind == DislikeKind.ARTIST) return fallback.create(entry)
        val songId = entry.songIdOrNull() ?: return fallback.create(entry)
        val metadata = cache.get(songId) ?: return fallback.create(entry)
        return DislikeListItem(
            entry = entry,
            name = metadata.name,
            subtitle = metadata.artist,
            coverUrl = metadata.coverUrl,
        )
    }
}

/**
 * 从 `netease:123` 形式的身份键里取出 songId。
 *
 * 取不到数字 id 时返回 null，由调用方回退兜底展示；不抛异常，
 * 因为脏数据不该让整个列表渲染失败。
 */
internal fun DislikeEntry.songIdOrNull(): Long? {
    if (kind != DislikeKind.SONG) return null
    val raw = key.substringAfterLast(':')
    return raw.toLongOrNull()?.takeIf { it > 0L }
}