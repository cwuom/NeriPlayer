@file:androidx.annotation.OptIn(markerClass = [UnstableApi::class])

package moe.ouom.neriplayer.core.player.audio.reactive

/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.core.player/AudioReactive
 * Updated: 2025/8/16
 */

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import kotlinx.coroutines.flow.StateFlow
import java.nio.ByteBuffer

/**
 * 从 ExoPlayer PCM 管线中“分流”样本，计算音量 level 与鼓点脉冲 beat
 */
object AudioReactive {
    private val controller = AudioReactiveController()

    val enabled: Boolean get() = controller.enabled
    val level: StateFlow<Float> get() = controller.level
    val beat: StateFlow<Float> get() = controller.beat
    val teeSink: TeeAudioProcessor.AudioBufferSink get() = controller.teeSink
    fun takeBeatPeak(): Float = controller.takeBeatPeak()

    fun setEnabled(value: Boolean) { controller.enabled = value }

    fun setEnabledChangeListener(listener: ((Boolean) -> Unit)?) = controller.setEnabledChangeListener(listener)

    fun handlePcmBuffer(buffer: ByteBuffer, effectiveVolume: Float = 1f) =
        controller.handlePcmBuffer(buffer, effectiveVolume)

    internal fun handlePcmBuffer(buffer: ByteBuffer, effectiveVolume: Float, nowNs: Long) =
        controller.handlePcmBuffer(buffer, effectiveVolume, nowNs)

    internal fun resetForTest() = controller.resetForTest()
}
