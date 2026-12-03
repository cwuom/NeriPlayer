package moe.ouom.neriplayer.core.player.preferences

import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * 播放器读取的用户偏好。启动流程和各设置收集器在 IO 线程写入，播放、歌词与输出路由在任意线程读取，
 * 所以每个主题用原子引用发布一组不可变值；更新返回写入前的快照，收集器据此判断设置是否真的变化
 */
internal class PlayerPreferencesOwner {
    private val qualityState = AtomicReference(PlaybackQualityPreferences())
    private val lyricSourceState = AtomicReference(LyricSourcePreferences())
    private val lyricOutputState = AtomicReference(LyricOutputPreferences())
    private val behaviorState = AtomicReference(PlaybackBehaviorPreferences())
    private val outputState = AtomicReference(AudioOutputPreferences())

    // 播放服务收集这个开关来刷新锁屏歌词，开关值始终就是流的当前值
    private val colorOsLockscreenLyricsState = MutableStateFlow(false)
    private val lyricsPreferenceRevisionState = MutableStateFlow(0L)

    val quality: PlaybackQualityPreferences
        get() = qualityState.get()
    val lyricSource: LyricSourcePreferences
        get() = lyricSourceState.get()
    val lyricOutput: LyricOutputPreferences
        get() = lyricOutputState.get()
    val behavior: PlaybackBehaviorPreferences
        get() = behaviorState.get()
    val output: AudioOutputPreferences
        get() = outputState.get()

    val colorOsLockscreenLyricsEnabledFlow: StateFlow<Boolean> = colorOsLockscreenLyricsState
    val colorOsLockscreenLyricsEnabled: Boolean
        get() = colorOsLockscreenLyricsState.value

    /** 歌词来源偏好每变化一次加一，歌词页据此丢弃按旧来源取到的结果 */
    val lyricsPreferenceRevisionFlow: StateFlow<Long> = lyricsPreferenceRevisionState

    fun updateQuality(
        transform: (PlaybackQualityPreferences) -> PlaybackQualityPreferences
    ): PlaybackQualityPreferences = qualityState.getAndUpdate(transform)

    fun updateLyricSource(
        transform: (LyricSourcePreferences) -> LyricSourcePreferences
    ): LyricSourcePreferences = lyricSourceState.getAndUpdate(transform)

    fun updateLyricOutput(
        transform: (LyricOutputPreferences) -> LyricOutputPreferences
    ): LyricOutputPreferences = lyricOutputState.getAndUpdate(transform)

    fun updateBehavior(
        transform: (PlaybackBehaviorPreferences) -> PlaybackBehaviorPreferences
    ): PlaybackBehaviorPreferences = behaviorState.getAndUpdate(transform)

    fun updateOutput(
        transform: (AudioOutputPreferences) -> AudioOutputPreferences
    ): AudioOutputPreferences = outputState.getAndUpdate(transform)

    fun setColorOsLockscreenLyricsEnabled(enabled: Boolean) {
        colorOsLockscreenLyricsState.value = enabled
    }

    /** 厂商歌词面板随播放会话挂载和释放，两端都先关掉，等设置收集器重新写入 */
    fun disableLiveLyricSurfaces() {
        colorOsLockscreenLyricsState.value = false
        lyricOutputState.getAndUpdate {
            it.copy(xiaomiSuperIslandLyricEnabled = false, liveUpdateLyricEnabled = false)
        }
    }

    /** 释放播放器时关闭依赖当前会话的歌词输出；词幕与厂商面板由各自的释放流程处理 */
    fun resetLyricOutputsForRelease() {
        lyricOutputState.getAndUpdate {
            it.copy(
                externalBluetoothLyricsEnabled = false,
                externalBluetoothTranslationEnabled = false,
                dynamicIslandLyricsEnabled = false,
                floatingLyricsEnabled = false,
                floatingLyricsShowTranslation = true,
                statusBarLyricsEnable = false
            )
        }
    }

    fun advanceLyricsPreferenceRevision() {
        lyricsPreferenceRevisionState.update { it + 1L }
    }
}
