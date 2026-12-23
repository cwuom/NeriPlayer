package moe.ouom.neriplayer.core.player.engine.datasource

import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.source.MediaSource

/**
 * 播放列表列出的分片、密钥和子列表各发各的请求，从地址看不出是替谁取的
 *
 * 归属写在播放列表地址的片段里，这里把它带到同一首歌的每个请求上，联网范围才核对得到。
 * 片段不会发给服务器；地址没有片段时直接用原来的工厂
 */
@UnstableApi
internal class OwnedMediaSourceFactory(
    private val dataSources: DataSource.Factory,
    private val create: (DataSource.Factory) -> MediaSource.Factory
) : MediaSource.Factory by create(dataSources) {
    private val ordinary = create(dataSources)

    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        val owner = mediaItem.localConfiguration?.uri?.encodedFragment
        val factory = if (owner.isNullOrEmpty()) ordinary
        else create(ResolvingDataSource.Factory(dataSources) { withOwner(it, owner) })
        return factory.createMediaSource(mediaItem)
    }

    private fun withOwner(request: DataSpec, owner: String): DataSpec =
        if (request.uri.encodedFragment == owner || request.uri.scheme !in WEB) request
        else request.withUri(request.uri.buildUpon().encodedFragment(owner).build())

    private companion object {
        val WEB = setOf("http", "https")
    }
}
