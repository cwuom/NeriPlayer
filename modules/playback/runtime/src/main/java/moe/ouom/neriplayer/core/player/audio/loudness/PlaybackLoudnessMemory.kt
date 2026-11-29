package moe.ouom.neriplayer.core.player.audio.loudness

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.player.audio.processing.LoudnessMeasurement
import moe.ouom.neriplayer.core.player.audio.processing.PlaybackVolumeNormalizationState
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.playback.PlaybackLoudnessSourceOffsets
import java.io.File

/** 进程级的逐曲响度记忆, 与播放器的初始化/释放解耦, 释放播放器时不丢未写盘的测量 */
internal object PlaybackLoudnessMemory {
    private const val FILE_NAME = "playback_loudness_measurements.bin"

    @Volatile
    private var store: LoudnessMeasurementStore? = null

    fun attach(context: Context) {
        if (store != null) return
        synchronized(this) {
            if (store != null) return
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            // 测量值可随时重新得出, 不需要随系统备份迁移
            val file = File(context.applicationContext.noBackupFilesDir, FILE_NAME)
            val created = LoudnessMeasurementStore(file, scope)
            store = created
            PlaybackVolumeNormalizationState.measurementSink = created
            scope.launch { created.load() }
        }
    }

    fun observeTuning(
        scope: CoroutineScope,
        maxBoostDb: Flow<Int>,
        sourceOffsets: Flow<PlaybackLoudnessSourceOffsets>
    ) {
        scope.launch {
            combine(maxBoostDb, sourceOffsets, ::Pair).collect { (boost, offsets) ->
                PlaybackVolumeNormalizationState.updateTuning(boost, offsets)
            }
        }
    }

    fun startTrack(song: SongItem?, source: PlaybackAudioSource?) {
        val key = loudnessTrackKey(song, source)
        val cached: LoudnessMeasurement? = key?.let { store?.get(it) }
        PlaybackVolumeNormalizationState.startTrack(key, source, cached)
    }
}

/**
 * 同一首歌在不同实际音源上的母带/转码响度不同, 自动换源后的 B 站音源要和网易云原源分开记
 */
internal fun loudnessTrackKey(song: SongItem?, source: PlaybackAudioSource?): String? {
    if (song == null || source == null) return null
    val identity = song.stableKey().takeIf { it.isNotBlank() } ?: return null
    return "$identity|${source.name}"
}
