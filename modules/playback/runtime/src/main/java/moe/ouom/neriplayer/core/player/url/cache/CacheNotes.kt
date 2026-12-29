@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.url.cache

import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.media.PlaybackMediaItemFactory
import moe.ouom.neriplayer.data.model.SongItem

private const val BILI_PART_NOTE = "neriplayer_bili_part"

/**
 * [cacheKey] 是同一视频的几首歌以前共用的那一份，已经归了另一首。
 * 旧版没记下存的是哪个分 P，更新后先放它的那首留着用，别的歌各自去取
 */
internal fun Cache.isKeptForAnotherPart(cacheKey: String, song: SongItem): Boolean =
    note(cacheKey, BILI_PART_NOTE)?.let { it != PlaybackMediaItemFactory.biliPartTag(song) } == true

/**
 * [song] 用上了 [cacheKey] 这一份，不只是查到；只有以前共用的才要记。
 * 查到之后可能已被另一首抢先，这时返回 false，不能再用这一份
 */
internal fun Cache.keepForPart(cacheKey: String, song: SongItem): Boolean = synchronized(this) {
    if (isKeptForAnotherPart(cacheKey, song)) return@synchronized false
    val part = PlaybackMediaItemFactory.biliPartTag(song)
    if (part != null && cacheKey == PlaybackMediaItemFactory.sharedBiliKey(song, cacheKey) && note(cacheKey, BILI_PART_NOTE) == null) {
        writeNote(cacheKey, BILI_PART_NOTE, part)
    }
    true
}

/** 记在 [cacheKey] 这份音频上的记号，音频被清掉时一起消失；没有时为空 */
internal fun Cache.note(cacheKey: String, name: String): String? = runCatching {
    getContentMetadata(cacheKey).get(ContentMetadata.KEY_CUSTOM_PREFIX + name, null as String?)
}.getOrNull()

internal fun Cache.writeNote(cacheKey: String, name: String, value: String) {
    runCatching {
        // 音频已被清掉时不留只有记号的空条目
        if (getCachedSpans(cacheKey).isEmpty()) return
        applyContentMetadataMutations(cacheKey, ContentMetadataMutations().set(ContentMetadata.KEY_CUSTOM_PREFIX + name, value))
    }.onFailure { error ->
        NPLogger.w("NERI-PlayerManager", "在缓存上写记号失败: key=$cacheKey, name=$name", error)
    }
}
