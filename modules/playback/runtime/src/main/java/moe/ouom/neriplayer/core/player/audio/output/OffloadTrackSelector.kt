@file:androidx.annotation.OptIn(
    markerClass = [androidx.media3.common.util.UnstableApi::class, androidx.media3.common.util.ExperimentalApi::class]
)

package moe.ouom.neriplayer.core.player.audio.output

import android.content.Context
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
        if (offload.exclusionsChanged(previous)) invalidate()
    }

    fun onDecoderChoiceChanged() = invalidate()
}
