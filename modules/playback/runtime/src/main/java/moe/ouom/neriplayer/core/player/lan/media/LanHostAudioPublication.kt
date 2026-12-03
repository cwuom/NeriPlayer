package moe.ouom.neriplayer.core.player.lan.media

import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import moe.ouom.neriplayer.core.player.lan.relay.LanCompleteAudioSnapshot
import moe.ouom.neriplayer.core.player.lan.relay.LanRelayOrigin
import moe.ouom.neriplayer.data.model.lan.LanStreamResource
import moe.ouom.neriplayer.lanltw.media.LanMediaServer

/** 发布成功后由房间持有音频，失败时释放尚未交给服务端的资源 */
internal class LanHostAudioPublication private constructor(
    private val server: LanMediaServer,
    val resource: LanStreamResource,
    private val origin: LanRelayOrigin?,
) : Closeable {
    private val closed = AtomicBoolean()

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try { server.retire(resource.mediaId) }
        finally { origin?.close() }
    }

    companion object {
        fun publish(
            server: LanMediaServer,
            mediaId: String,
            mime: String,
            quality: String?,
            cached: LanCompleteAudioSnapshot?,
            origin: LanRelayOrigin?,
        ): LanHostAudioPublication {
            var retained = false
            try {
                check(cached == null || origin == null) { "SOURCE" }
                val resource = if (cached != null) {
                    LanStreamResource(mediaId, mime, cached.byteLength,
                        qualityKey = quality, sha256 = cached.sha256).also {
                        server.publishCompleteAudio(mediaId, cached.file, mime)
                    }
                } else {
                    val remote = checkNotNull(origin) { "SOURCE" }
                    LanStreamResource(mediaId, mime, remote.byteLength, qualityKey = quality).also {
                        server.publishStream(mediaId, mime, remote.byteLength, remote.window::open)
                    }
                }
                retained = true
                return LanHostAudioPublication(server, resource, origin)
            } finally {
                if (!retained) {
                    cached?.close()
                    origin?.close()
                }
            }
        }
    }
}
