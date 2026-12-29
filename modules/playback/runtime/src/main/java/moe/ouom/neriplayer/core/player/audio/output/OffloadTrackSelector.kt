@file:androidx.annotation.OptIn(
    markerClass = [androidx.media3.common.util.UnstableApi::class, androidx.media3.common.util.ExperimentalApi::class]
)

package moe.ouom.neriplayer.core.player.audio.output

import android.content.Context
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import moe.ouom.neriplayer.data.model.playback.effects.AudioEffectsOutput

internal class OffloadTrackSelector(
    context: Context,
    private val offload: SystemAudioOffload,
    private val publishOutput: (AudioEffectsOutput) -> Unit
) : DefaultTrackSelector(context) {
    fun onRouteChanged(output: AudioEffectsOutput) {
        val previous = offload.currentRoute()
        publishOutput(output)
        // 系统报告相同的能力时，Media3 不会主动为已选中的音轨重查卸载限制
        if (offload.exclusionsChanged(previous)) reselect()
    }

    fun onDecoderChoiceChanged() = reselect()

    /** 设置没有变，只是让 Media3 按现在的能力重新选一次 */
    private fun reselect() = invalidate(null)
}

/**
 * 重新选解码器，从现在的位置接着放。会让 Media3 重新选的设置放在 [changeSettings] 里改
 *
 * 有的 M4A 剪掉了开头，或者有好几段剪辑，换解码器时 Media3 会跳回上一次拖动到的位置，没拖过就是开头。
 * 先拖到现在的位置，它跳回来的就还是这里；要退 1 毫秒，因为原地拖动会被 Media3 忽略。
 * 别的歌不能也这样做，不支持拖动的电台会重新连接
 */
internal fun ExoPlayer.reselectDecoder(changeSettings: () -> Unit = {}) {
    if (audioFormat?.hasPrerollSamples == true) seekTo((currentPosition - 1L).coerceAtLeast(0L))
    changeSettings()
    (trackSelector as? OffloadTrackSelector)?.onDecoderChoiceChanged()
}
