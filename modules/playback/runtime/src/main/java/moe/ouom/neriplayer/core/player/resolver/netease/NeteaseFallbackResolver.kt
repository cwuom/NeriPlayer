package moe.ouom.neriplayer.core.player.resolver.netease

import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.common.logging.NPLogger
import androidx.core.net.toUri
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.core.player.url.buildLocalPlaybackAudioInfo
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.preferences.PlayerPreferencesOwner
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliClient
import moe.ouom.neriplayer.platform.bilibili.playback.BiliPlaybackRepository
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.core.player.host.PlayerDownloadAccess
import moe.ouom.neriplayer.core.player.media.LocalPlaybackMediaResolver

internal class NeteaseFallbackResolver(
    private val playerPreferences: PlayerPreferencesOwner,
    biliClient: () -> BiliClient,
    biliRepo: () -> BiliPlaybackRepository,
    private val engine: PlayerEngineHandles,
    private val localRepo: () -> LocalPlaylistRepository,
    private val downloads: () -> PlayerDownloadAccess,
    port: NeteaseFallbackResolverPort
) {
    private val biliSources = NeteaseBiliSourceFinder(biliClient, biliRepo, port::getLocalizedString)

    fun isAutoBiliSourceEnabled(): Boolean = playerPreferences.quality.neteaseAutoSourceSwitchEnabled

    suspend fun tryResolveNeteaseAutoBiliSource(
        song: SongItem,
        deferAlternates: Boolean = false,
        failedCandidate: String? = null
    ): SongUrlResult.Success? {
        if (!isAutoBiliSourceEnabled()) return null
        return biliSources.find(song, deferAlternates, failedCandidate)
    }

    suspend fun tryResolveNeteaseMatchedLocalSource(song: SongItem): SongUrlResult? {
        if (!playerPreferences.quality.neteaseLocalSourceFallbackEnabled) return null

        val localSongs = localRepo().playlists.value.flatMap { it.songs }
        val candidates = selectNeteaseLocalFallbackCandidates(song, localSongs)
        if (candidates.isEmpty()) return null

        for (candidate in candidates) {
            val sourceContext = LocalPlaybackMediaResolver.sourceContext(candidate, engine.application)
            val localMediaUri = downloads().resolvePermittedLocalPlaybackUri(
                context = engine.application,
                song = candidate,
                rawLocalReference = sourceContext?.reference,
                sourceContext = sourceContext
            ) ?: continue
            if (!LocalPlaybackMediaResolver.isReadable(localMediaUri, engine.application)) continue
            val playableUrl = LocalPlaybackMediaResolver.playableUrl(localMediaUri) ?: localMediaUri
            NPLogger.w(
                "NERI-PlayerManager",
                "Netease source unavailable, fallback to matched local audio: " +
                    "song=${song.name}, matchedSongId=${candidate.matchedSongId}, " +
                    "local=${candidate.localFileName ?: localMediaUri}, " +
                    "songDurationMs=${song.durationMs}, localDurationMs=${candidate.durationMs}"
            )
            val playableAudioInfo = runCatching { playableUrl.toUri() }.getOrNull()
                ?.let { buildLocalPlaybackAudioInfo(it, engine.application) }
                ?: PlaybackAudioInfo(source = PlaybackAudioSource.LOCAL)
            return SongUrlResult.Success(
                url = playableUrl,
                audioInfo = playableAudioInfo.copy(isNeteaseLocalFallback = true),
                isNeteaseLocalFallback = true
            )
        }

        NPLogger.w(
            "NERI-PlayerManager",
            "Matched local audio not readable, skip local fallback: id=${song.id}, song=${song.name}, candidates=${candidates.size}"
        )
        return null
    }
}

internal interface NeteaseFallbackResolverPort {
    fun getLocalizedString(resId: Int): String
}
