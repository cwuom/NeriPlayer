package moe.ouom.neriplayer.core.player.audio.output

import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink

@UnstableApi
internal fun sinkConfig(format: Format): AudioSink.AudioSinkConfig = AudioSink.AudioSinkConfig.Builder(format).build()
