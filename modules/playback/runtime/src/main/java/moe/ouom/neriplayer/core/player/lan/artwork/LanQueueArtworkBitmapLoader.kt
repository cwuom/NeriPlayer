package moe.ouom.neriplayer.core.player.lan.artwork

import android.graphics.Bitmap
import androidx.core.graphics.scale
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.lan.LanPlaybackBinding
import moe.ouom.neriplayer.data.local.media.displayCoverUrl

internal suspend fun loadLanQueueArtwork(url: String, sizePx: Int): ByteArray? = withContext(Dispatchers.IO) {
    val app = PlayerManager.application
    val song = PlayerManager.currentQueueFlow.value.firstOrNull { LanPlaybackBinding.track(it)?.coverUrl == url }
    val reference = song?.displayCoverUrl(app) ?: url
    val original = PlayerDependencies.presentation.loadArtwork(app, reference, sizePx) ?: return@withContext null
    encodeLanQueueArtwork(original, sizePx)
}

internal fun encodeLanQueueArtwork(original: Bitmap, sizePx: Int): ByteArray? {
    val longest = maxOf(original.width, original.height)
    val bitmap = if (longest <= sizePx) original else original.scale(
        (original.width * sizePx.toDouble() / longest).roundToInt().coerceAtLeast(1),
        (original.height * sizePx.toDouble() / longest).roundToInt().coerceAtLeast(1), true)
    return try {
        ByteArrayOutputStream().use { output ->
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) return null
            output.toByteArray().takeIf { it.size <= MAX_QUEUE_ARTWORK_BYTES }
        }
    } finally { if (bitmap !== original) bitmap.recycle() }
}
