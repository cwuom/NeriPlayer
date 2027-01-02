package moe.ouom.neriplayer.core.player.spatial

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.insight.TrackAudio
import moe.ouom.neriplayer.core.player.prepare.PlayerManagerSongPreparePort
import moe.ouom.neriplayer.core.player.spatial.probe.SpatialSpeed
import moe.ouom.neriplayer.core.player.spatial.probe.SpatialTakeFile
import moe.ouom.neriplayer.core.player.spatial.probe.SurroundProbe

/** 现在放的这首歌算过没有 */
enum class SpatialSongState { NO_SONG, NOT_PREPARED, PLACED }

class SpatialAudioStatus internal constructor(
    /** 这台手机有系统空间音频 */
    val supported: Boolean,
    /** 接着的耳机能用，系统设置里也开着 */
    val ready: Boolean,
    /** 应用里的开关开着，也没有冲突的功能 */
    val allowed: Boolean,
    /** 系统说能放，打开时却失败了 */
    val refused: Boolean,
    val song: SpatialSongState,
    /** 正在把六声道交给系统 */
    val playing: Boolean,
    val storedSongs: Int,
    val storedBytes: Long,
    /** 系统原样的回答，查问题时用 */
    val system: String
)

/** 给调试页用：看现在走的是哪条路，听方向对不对，量预处理要多久 */
object SpatialAudioDebug {
    /** 让声音绕着头转；只在正在放六声道时听得到 */
    var circling: Boolean
        get() = SpatialAudio.probe.circling
        set(value) {
            SpatialAudio.probe.circling = value
        }

    /**
     * 转圈时听到的声音在哪：0 到 3 依次是左前、右前、右后、左后
     *
     * 按播放进度算。系统会先存下一两秒声音，按刚交出去的那块算会早一格，看着像左右反了
     */
    val seat: Int get() = SurroundProbe.seatAt(PlayerManager.playbackPositionFlow.value / 1_000.0)

    /** 应用还没初始化完时为空 */
    suspend fun status(): SpatialAudioStatus? {
        if (!PlayerDependencies.isInitialized()) return null
        val song = PlayerManager.currentSongFlow.value
        return withContext(Dispatchers.IO) {
            val recording = song?.let { PlayerManagerSongPreparePort(PlayerDependencies.applicationContext).source(it)?.identity }
            val stored = SpatialAudio.store.usage()
            val state = when {
                song == null -> SpatialSongState.NO_SONG
                recording == null || !SpatialAudio.store.contains(recording) -> SpatialSongState.NOT_PREPARED
                else -> SpatialSongState.PLACED
            }
            SpatialAudio.statusWith(state, stored)
        }
    }

    /** 拿现在放的歌量一遍，每做完一步报告一次；没有在放歌，或者取不到音频、模型时返回假 */
    suspend fun measure(report: (SpatialSpeed) -> Unit): Boolean = withSong { _, audio -> SpatialAudio.measure(audio, report) } ?: false

    /** 现在放的歌从正在放的地方起，截一段做成三个版本；没有在放歌，或者取不到音频、模型时为空 */
    suspend fun takes(): List<SpatialTakeFile>? {
        val from = PlayerManager.playbackPositionFlow.value / 1_000.0
        return withSong { recording, audio -> SpatialAudio.takes(recording, audio, from) }
    }

    private suspend fun <R> withSong(work: suspend (recording: String, audio: TrackAudio) -> R): R? {
        if (!PlayerDependencies.isInitialized()) return null
        val song = PlayerManager.currentSongFlow.value ?: return null
        val port = PlayerManagerSongPreparePort(PlayerDependencies.applicationContext)
        val source = port.source(song) ?: return null
        source.audio?.let { return work(source.identity, it) }
        val fetched = port.fetch(song) { true } ?: return null
        return fetched.use { work(source.identity, it.audio) }
    }
}
