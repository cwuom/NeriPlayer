package moe.ouom.neriplayer.core.player.lan.artwork

class LanQueueArtworkRequest internal constructor(val cacheKey: String, private val fetch: suspend () -> ByteArray?) {
    suspend fun load(): ByteArray? = fetch()
}

object LanQueueArtworkStore {
    @Volatile private var current: LanQueueArtworkClient? = null

    @Synchronized internal fun install(client: LanQueueArtworkClient) { current = client }
    @Synchronized internal fun clear(client: LanQueueArtworkClient) {
        if (current === client) current = null
    }
    fun request(url: String): LanQueueArtworkRequest? = current?.request(url)
    fun cacheKey(url: String): String? = current?.cacheKey(url)
}
