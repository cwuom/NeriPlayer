@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.insight

import android.media.MediaDataSource
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource

/**
 * 把播放缓存里的完整歌曲交给系统解复用器。
 *
 * 没有上游数据源，读不到的字节直接报错，因此这条路径不可能产生网络流量。
 */
internal class CachedMediaDataSource(
    private val cache: Cache,
    private val cacheKey: String,
    private val length: Long
) : MediaDataSource() {
    private var source: CacheDataSource? = null
    private var position = C.INDEX_UNSET.toLong()

    override fun getSize(): Long = length

    override fun readAt(target: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (target >= length) return -1
        if (size == 0) return 0
        val active = source.takeIf { position == target } ?: reopen(target)
        val read = active.read(buffer, offset, size)
        if (read == C.RESULT_END_OF_INPUT) return -1
        position = target + read
        return read
    }

    private fun reopen(target: Long): CacheDataSource {
        close()
        val opened = CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(null)
            .createDataSource()
        source = opened
        opened.open(
            DataSpec.Builder().setUri(Uri.EMPTY).setKey(cacheKey).setPosition(target).setLength(length - target).build()
        )
        position = target
        return opened
    }

    override fun close() {
        runCatching { source?.close() }
        source = null
        position = C.INDEX_UNSET.toLong()
    }
}
