package moe.ouom.neriplayer.ui.screen.playlist

import android.content.Context
import coil.Coil
import moe.ouom.neriplayer.platform.bilibili.api.image.buildBiliThumbnailUrl

internal const val BILI_PLAYLIST_HERO_COVER_SIZE_PX = 320

internal fun buildBiliPlaylistHeroCoverUrl(coverUrl: String): String {
    return buildBiliThumbnailUrl(
        imageUrl = coverUrl,
        width = BILI_PLAYLIST_HERO_COVER_SIZE_PX,
        height = BILI_PLAYLIST_HERO_COVER_SIZE_PX
    )
}

internal fun preloadBiliPlaylistDetailVisuals(
    context: Context,
    coverUrl: String,
    offlineMode: Boolean
) {
    val heroCoverUrl = buildBiliPlaylistHeroCoverUrl(coverUrl)
    if (heroCoverUrl.isBlank()) return

    try {
        Coil.imageLoader(context).enqueue(
            playlistHeroCoverRequest(context, heroCoverUrl, offlineMode)
        )
    } catch (_: Exception) {
        // cover cache warm-up is optional; navigation must never wait for it
    }
}
