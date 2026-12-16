package moe.ouom.neriplayer.data.settings

import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricFontScales
import moe.ouom.neriplayer.data.model.settings.playback.NowPlayingControlPlacement
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackControlLayoutPreferences

internal const val TABLET_SMALLEST_SCREEN_WIDTH_DP = 600

/** 折叠屏开合时进程和界面都不重建, 跟随设备的默认值要靠这里重新计算 */
internal fun Context.smallestScreenWidthDpFlow(): Flow<Int> = callbackFlow<Unit> {
    val callbacks = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            trySend(Unit)
        }

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = Unit
    }
    registerComponentCallbacks(callbacks)
    trySend(Unit)
    awaitClose { unregisterComponentCallbacks(callbacks) }
}.conflate().map { resources.configuration.smallestScreenWidthDp }.distinctUntilChanged()

internal fun defaultPlaybackControlLayoutPreferences(
    smallestScreenWidthDp: Int
): PlaybackControlLayoutPreferences = PlaybackControlLayoutPreferences(
    nowPlayingPlacement = if (smallestScreenWidthDp >= TABLET_SMALLEST_SCREEN_WIDTH_DP) {
        NowPlayingControlPlacement.BOTTOM_WITH_PROGRESS
    } else {
        NowPlayingControlPlacement.LOWER
    }
)

internal fun defaultLyricFontScales(smallestScreenWidthDp: Int): LyricFontScales {
    val isTablet = smallestScreenWidthDp >= TABLET_SMALLEST_SCREEN_WIDTH_DP
    val lyricScale = if (isTablet) 1.25f else 1.0f
    val translationScale = if (isTablet) 1.15f else 1.0f
    return LyricFontScales(
        coverLyric = lyricScale,
        coverTranslation = translationScale,
        lyricsPageLyric = lyricScale,
        lyricsPageTranslation = translationScale
    )
}
