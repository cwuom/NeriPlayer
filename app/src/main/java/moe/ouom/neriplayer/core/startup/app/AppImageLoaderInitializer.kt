package moe.ouom.neriplayer.core.startup.app

import android.app.Application
import coil.Coil
import coil.ImageLoader
import coil.disk.DiskCache
import coil.memory.MemoryCache
import coil.request.CachePolicy
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.player.cache.RetainingImageDiskCache
import moe.ouom.neriplayer.util.media.LanQueueArtworkFetcher
import moe.ouom.neriplayer.util.media.LanQueueArtworkKeyer
import moe.ouom.neriplayer.util.media.LanQueueArtworkCacheInterceptor
import moe.ouom.neriplayer.util.media.OriginalCoverFetcher

internal object AppImageLoaderInitializer {
    fun initialize(app: Application) {
        val imageLoader = ImageLoader.Builder(app)
            .okHttpClient { AppContainer.sharedOkHttpClient }
            .components {
                add(LanQueueArtworkCacheInterceptor())
                add(LanQueueArtworkKeyer())
                add(LanQueueArtworkFetcher.Factory())
                add(OriginalCoverFetcher.Factory())
            }
            .respectCacheHeaders(false)
            .diskCachePolicy(CachePolicy.ENABLED)
            .memoryCachePolicy(CachePolicy.ENABLED)
            .diskCache {
                RetainingImageDiskCache(
                    delegate = DiskCache.Builder()
                        .directory(app.cacheDir.resolve("image_cache"))
                        .maxSizePercent(0.02)
                        .build(),
                    registryFile = app.cacheDir.resolve("image_cache_keys"),
                    fallbackKeys = { key -> serverCoverCacheAliases(key, AppContainer.subsonicAccounts.profiles.value) }
                )
            }
            .memoryCache {
                MemoryCache.Builder(app)
                    .maxSizePercent(0.12)
                    .build()
            }
            .build()
        Coil.setImageLoader(imageLoader)
        ImageMemoryCacheTrimmer({ imageLoader.memoryCache }).register(app)
    }
}
