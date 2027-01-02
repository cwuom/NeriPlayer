package moe.ouom.neriplayer.core.player.preferences

import moe.ouom.neriplayer.data.model.playback.spatial.SpatialTastes
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricSourcePreference
import moe.ouom.neriplayer.data.model.settings.usb.UsbExclusivePreferences

/** 移动数据下的音质，以及网易云取不到音源时的回退方式；变化后需要重新解析当前曲目 */
internal data class PlaybackQualityPreferences(
    val mobileDataFollowDefaultAudioQuality: Boolean = true,
    val mobileDataNeteaseAudioQuality: String = "standard",
    val mobileDataYouTubeAudioQuality: String = "low",
    val mobileDataBiliAudioQuality: String = "low",
    val neteaseAutoSourceSwitchEnabled: Boolean = false,
    val neteaseLocalSourceFallbackEnabled: Boolean = false
)

/** 参与歌词来源决策的设置；变化后要清空歌词缓存 */
internal data class LyricSourcePreferences(
    val amllLyricsEnabled: Boolean = false,
    val preferWordTimedLyrics: Boolean = true,
    val defaultLyricSource: LyricSourcePreference = LyricSourcePreference.Automatic,
    val biliCcSubtitleLyricsEnabled: Boolean = true,
    // 空串表示自动选择字幕轨道
    val biliCcSubtitleLanguage: String = "",
    val biliCcSubtitleAiOnlyEnabled: Boolean = true
)

/** 播放器之外的歌词输出开关 */
internal data class LyricOutputPreferences(
    val lyriconEnabled: Boolean = false,
    val statusBarLyricsEnable: Boolean = false,
    val externalBluetoothLyricsEnabled: Boolean = false,
    val externalBluetoothTranslationEnabled: Boolean = false,
    val dynamicIslandLyricsEnabled: Boolean = false,
    val xiaomiSuperIslandLyricEnabled: Boolean = false,
    val liveUpdateLyricEnabled: Boolean = false,
    val floatingLyricsEnabled: Boolean = false,
    val floatingLyricsShowTranslation: Boolean = true
)

/** 进度记忆与播放过程中的提示 */
internal data class PlaybackBehaviorPreferences(
    val biliSkipSegmentPromptEnabled: Boolean = false,
    val keepLastPlaybackProgressEnabled: Boolean = true,
    val rememberLongFormPlaybackProgressEnabled: Boolean = true,
    val keepPlaybackModeStateEnabled: Boolean = true
)

/** 输出路由相关的设置：USB 独占、混音与蓝牙断开 */
internal data class AudioOutputPreferences(
    val stopOnBluetoothDisconnectEnabled: Boolean = true,
    val usbExclusivePlaybackEnabled: Boolean = false,
    val usbExclusivePreferences: UsbExclusivePreferences = UsbExclusivePreferences(),
    val usbExclusiveFloatingKeepAliveEnabled: Boolean = false,
    val allowMixedPlaybackEnabled: Boolean = false,
    val compatiblePlaybackEnabled: Boolean = false,
    val spatialAudioEnabled: Boolean = false,
    val spatialAppRenderEnabled: Boolean = false,
    val spatialTastes: SpatialTastes = SpatialTastes()
)
