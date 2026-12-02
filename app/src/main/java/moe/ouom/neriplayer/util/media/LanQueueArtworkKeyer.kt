package moe.ouom.neriplayer.util.media

import android.net.Uri
import coil.key.Keyer
import coil.request.Options

internal const val LAN_QUEUE_ARTWORK_SCOPE_PARAMETER = "neri.lan.queue.artwork.scope"

internal class LanQueueArtworkKeyer : Keyer<Uri> {
    override fun key(data: Uri, options: Options): String? =
        options.parameters.value(LAN_QUEUE_ARTWORK_SCOPE_PARAMETER)
}
