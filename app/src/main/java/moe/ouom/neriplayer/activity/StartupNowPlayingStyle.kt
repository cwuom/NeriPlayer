package moe.ouom.neriplayer.activity

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onStart
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.ui.screen.nowplaying.vinyl.readNowPlayingStyle

/**
 * 播放页的样式先读好，再放行后面的画面
 *
 * 系统在后台关掉应用后再打开时，播放页可能一开始就展开着。那时才去读的话，会先闪一下封面样式再换成唱片
 */
internal fun <T> Flow<T>.afterNowPlayingStyle(settings: SettingsRepository): Flow<T> = onStart { readNowPlayingStyle(settings) }
