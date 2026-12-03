package moe.ouom.neriplayer.util.media

import android.net.Uri
import coil.ImageLoader
import coil.decode.DataSource
import coil.decode.ImageSource
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.request.Options
import java.io.IOException
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.core.player.lan.artwork.LanQueueArtworkRequest
import moe.ouom.neriplayer.core.player.lan.artwork.LanQueueArtworkStore
import okio.Buffer

internal class LanQueueArtworkFetcher(
    private val request: LanQueueArtworkRequest,
    private val options: Options
) : Fetcher {
    override suspend fun fetch(): SourceResult {
        val bytes = request.load() ?: throw IOException("LAN_ARTWORK")
        return SourceResult(ImageSource(Buffer().write(bytes), options.context), "image/png", DataSource.NETWORK)
    }

    class Factory : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
            val scope = options.parameters.value<String>(LAN_QUEUE_ARTWORK_SCOPE_PARAMETER) ?: return null
            val request = LanQueueArtworkStore.request(data.toString())
                ?: throw CancellationException("LAN artwork changed")
            if (request.cacheKey != scope) throw CancellationException("LAN artwork changed")
            return LanQueueArtworkFetcher(request, options)
        }
    }
}
