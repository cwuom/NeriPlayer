package moe.ouom.neriplayer.util.media

import android.net.Uri
import coil.intercept.Interceptor
import coil.memory.MemoryCache
import coil.request.ImageResult
import moe.ouom.neriplayer.core.player.lan.artwork.LanQueueArtworkStore

internal class LanQueueArtworkCacheInterceptor : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        val url = when (val data = request.data) {
            is String -> data
            is Uri -> data.toString()
            else -> return chain.proceed(request)
        }
        val scope = LanQueueArtworkStore.cacheKey(url) ?: return chain.proceed(request)
        // 缓存查找和实际取图必须属于同一房间代次，不能在切线程后改用新房间的封面
        val scoped = request.newBuilder().setParameter(LAN_QUEUE_ARTWORK_SCOPE_PARAMETER, scope, memoryCacheKey = null)
        request.memoryCacheKey?.let { explicit ->
            scoped.memoryCacheKey(MemoryCache.Key("$scope:${explicit.key}", explicit.extras))
        }
        return chain.proceed(scoped.build())
    }
}
