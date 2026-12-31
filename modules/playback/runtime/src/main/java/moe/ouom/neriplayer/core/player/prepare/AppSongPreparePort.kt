@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.prepare

import android.content.Context
import android.os.Build
import android.os.PowerManager
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.insight.TrackAudio
import moe.ouom.neriplayer.core.player.insight.completeAudio
import moe.ouom.neriplayer.core.player.insight.localAudioIdentity
import moe.ouom.neriplayer.core.player.karaoke.device.KaraokeHeat
import moe.ouom.neriplayer.core.player.karaoke.device.KaraokePowerCondition
import moe.ouom.neriplayer.core.player.karaoke.device.deviceSignal
import moe.ouom.neriplayer.core.player.lyrics.align.FetchedAudio
import moe.ouom.neriplayer.core.player.lyrics.align.LyricWordAlignment
import moe.ouom.neriplayer.core.player.lyrics.align.recordingIdentity
import moe.ouom.neriplayer.core.player.media.PlaybackMediaItemFactory
import moe.ouom.neriplayer.core.player.prefetch.isOnUnmeteredNetwork
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry

/** 按省流量的顺序找音频：本机文件、整首缓存好的，都没有才另取最低音质 */
internal class AppSongPreparePort(private val context: Context) : SongPreparePort {
    override suspend fun source(song: SongItem): PrepareSource? {
        val resolver = PlayerManager.songUrlResolver
        resolver.localFileUrl(song)?.let { return PrepareSource(localAudioIdentity(it), TrackAudio.Local(it)) }
        if (LocalSongSupport.isLocalSong(song, context)) return null
        val recording = PlaybackMediaItemFactory.ownRecording(song) ?: return null
        val cached = resolver.completeOwnRecordingKey(song)?.let { PlayerManager.cache?.completeAudio(it) }
        return PrepareSource(recordingIdentity(recording), cached)
    }

    override suspend fun fetch(song: SongItem): FetchedAudio? = LyricWordAlignment.libraryFetcherOrNull()?.fetch(song)

    override fun canDownload(): Boolean = context.isOnUnmeteredNetwork()

    override suspend fun lyrics(song: SongItem): List<LyricEntry> = PlayerManager.getLyrics(song)
}

/** 省电或明显发热时先停着；凉到比开始限制时更低才接着做 */
internal class PrepareConditions(private val read: () -> KaraokePowerCondition) {
    constructor(context: Context) : this({ readCondition(context) })

    private var heat = KaraokeHeat()

    fun hold(): PrepareHold? {
        val condition = read()
        heat = heat.next(condition)
        return when {
            condition.powerSave -> PrepareHold.POWER_SAVER
            heat.forced -> PrepareHold.HOT
            else -> null
        }
    }
}

private fun readCondition(context: Context): KaraokePowerCondition {
    val manager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return KaraokePowerCondition()
    return KaraokePowerCondition(
        powerSave = deviceSignal("power saver") { manager.isPowerSaveMode } == true,
        thermalStatus = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            deviceSignal("thermal status") { manager.currentThermalStatus } ?: 0
        } else {
            0
        }
    )
}
