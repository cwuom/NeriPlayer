@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.prepare

import android.content.Context
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.insight.TrackAudio
import moe.ouom.neriplayer.core.player.insight.completeAudio
import moe.ouom.neriplayer.core.player.insight.localAudioIdentity
import moe.ouom.neriplayer.core.player.lyrics.align.FetchedAudio
import moe.ouom.neriplayer.core.player.lyrics.align.LyricWordAlignment
import moe.ouom.neriplayer.core.player.lyrics.align.recordingIdentity
import moe.ouom.neriplayer.core.player.media.PlaybackMediaItemFactory
import moe.ouom.neriplayer.core.player.prefetch.isOnFreeNetwork
import moe.ouom.neriplayer.data.local.media.LocalSongSupport
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.platform.lyrics.LyricLoadFailure

/** 按省流量的顺序找音频：本机文件、整首缓存好的，都没有才另取最低音质 */
internal class PlayerManagerSongPreparePort(private val context: Context) : SongPreparePort {
    override suspend fun source(song: SongItem): PrepareSource? {
        val resolver = PlayerManager.songUrlResolver
        resolver.localFileUrl(song)?.let { return PrepareSource(localAudioIdentity(it), TrackAudio.Local(it)) }
        if (LocalSongSupport.isLocalSong(song, context)) return null
        val recording = PlaybackMediaItemFactory.ownRecording(song) ?: return null
        val cached = resolver.completeOwnRecordingKey(song)?.let { PlayerManager.cache?.completeAudio(it) }
        return PrepareSource(recordingIdentity(recording), cached)
    }

    override suspend fun fetch(song: SongItem, permitted: () -> Boolean): FetchedAudio? =
        LyricWordAlignment.libraryFetcherOrNull()?.fetch(song, permitted = permitted)

    override fun canDownload(): Boolean = context.isOnFreeNetwork()

    override suspend fun lyrics(song: SongItem): List<LyricEntry>? = LyricLoadFailure.watch { PlayerManager.getLyrics(song) }
}
