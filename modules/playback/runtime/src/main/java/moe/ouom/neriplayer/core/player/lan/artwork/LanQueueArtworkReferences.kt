package moe.ouom.neriplayer.core.player.lan.artwork

import java.util.UUID
import moe.ouom.neriplayer.data.model.lan.LanQueueState
import moe.ouom.neriplayer.data.model.lan.lanSharedCoverUrl

internal fun queueArtworkId(url: String): String =
    UUID.nameUUIDFromBytes("lan-queue-artwork:$url".toByteArray(Charsets.UTF_8)).toString()

internal fun queueArtworkReferences(queue: LanQueueState): Map<String, String> = queue.entries
    .mapNotNull { lanSharedCoverUrl(it.track) }
    .associateBy(::queueArtworkId)

internal const val MAX_QUEUE_ARTWORK_BYTES = 256 * 1024
