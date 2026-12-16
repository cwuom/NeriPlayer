package moe.ouom.neriplayer.core.player.resolver.netease

import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.data.model.bilibili.search.SearchVideoItem
import moe.ouom.neriplayer.data.model.bilibili.video.VideoBasicInfo
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.core.player.url.buildBiliPlaybackAudioInfo
import moe.ouom.neriplayer.core.player.url.buildBiliRepresentationIdentity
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
    private val biliClient: () -> BiliClient,
    private val biliRepo: () -> BiliPlaybackRepository,
    private val engine: PlayerEngineHandles,
    private val localRepo: () -> LocalPlaylistRepository,
    private val downloads: () -> PlayerDownloadAccess,
    private val port: NeteaseFallbackResolverPort
) {
    fun isAutoBiliSourceEnabled(): Boolean = playerPreferences.quality.neteaseAutoSourceSwitchEnabled

    suspend fun tryResolveNeteaseAutoBiliSource(
        song: SongItem,
        deferAlternates: Boolean = false,
        failedCandidate: String? = null
    ): SongUrlResult.Success? {
        if (!isAutoBiliSourceEnabled()) return null

        val queries = buildNeteaseAutoSourceQueries(song)
        if (queries.isEmpty()) return null

        NPLogger.w(
            "NERI-PlayerManager",
            "Netease source unavailable, trying Bili auto source: song=${song.name}, artist=${song.artist}"
        )

        return selectNeteaseBiliSources(
            queries = queries,
            deferAlternates = deferAlternates,
            failedCandidate = failedCandidate,
            rankedCandidates = { query ->
                fetchBiliAutoSourceCandidates(song, "$query 无损")
                    .sortedByDescending { scoreNeteaseAutoBiliCandidate(song, it) }
                    .take(NETEASE_AUTO_SOURCE_SEARCH_LIMIT)
            },
            resolve = { candidate -> resolveNeteaseAutoBiliCandidate(song, candidate) }
        ).also {
            if (it == null) {
                NPLogger.w(
                    "NERI-PlayerManager",
                    "Bili auto source not found: song=${song.name}, artist=${song.artist}"
                )
            }
        }
    }

    private suspend fun fetchBiliAutoSourceCandidates(
        song: SongItem,
        query: String
    ): List<SearchVideoItem> {
        val durationFilter = durationFilterForBiliSearch(song.durationMs)
        val firstTry = runCatching {
            biliClient().searchVideos(
                keyword = query,
                page = 1,
                duration = durationFilter
            ).items
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            NPLogger.w(
                "NERI-PlayerManager",
                "Bili auto source search failed: id=${song.id}, query=$query, duration=$durationFilter",
                error
            )
            emptyList()
        }

        if (firstTry.isNotEmpty() || durationFilter == 0) return firstTry

        return runCatching {
            biliClient().searchVideos(
                keyword = query,
                page = 1,
                duration = 0
            ).items
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            NPLogger.w(
                "NERI-PlayerManager",
                "Bili auto source search retry failed: id=${song.id}, query=$query",
                error
            )
            emptyList()
        }
    }

    private suspend fun resolveNeteaseAutoBiliCandidate(
        song: SongItem,
        candidate: SearchVideoItem
    ): SongUrlResult.Success? {
        val videoInfo = fetchBiliAutoSourceVideoInfo(candidate) ?: return null
        val pageMatch = selectNeteaseAutoBiliPage(song, candidate, videoInfo) ?: return null
        if (pageMatch.score < NETEASE_AUTO_SOURCE_MIN_ACCEPT_SCORE) {
            NPLogger.d(
                "NERI-PlayerManager",
                "Skip weak Bili auto source match: song=${song.name}, bvid=${videoInfo.bvid}, score=${pageMatch.score}"
            )
            return null
        }

        val (availableStreams, audioStream) = runCatching {
            biliRepo().getAudioWithDecision(videoInfo.bvid, pageMatch.page.cid)
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            NPLogger.w(
                "NERI-PlayerManager",
                "Bili auto source stream resolve failed: bvid=${videoInfo.bvid}, cid=${pageMatch.page.cid}",
                error
            )
            return null
        }

        val selectedStream = audioStream?.takeIf { it.url.isNotBlank() } ?: run {
            NPLogger.w("NERI-PlayerManager", "Bili auto source has no playable stream: bvid=${videoInfo.bvid}, streams=${availableStreams.size}")
            return null
        }

        val durationMs = pageMatch.page.durationSec
            .takeIf { it > 0 }
            ?.times(1000L)
        NPLogger.w(
            "NERI-PlayerManager",
            "Bili auto source selected: song=${song.name}, bvid=${videoInfo.bvid}, cid=${pageMatch.page.cid}, score=${pageMatch.score}"
        )
        return SongUrlResult.Success(
            url = selectedStream.url,
            candidateUrls = selectedStream.candidateUrls,
            durationMs = durationMs,
            mimeType = selectedStream.mimeType,
            audioInfo = buildBiliPlaybackAudioInfo(selectedStream, availableStreams) {
                port.getLocalizedString(it)
            },
            representationIdentity = buildBiliRepresentationIdentity(selectedStream),
            cacheKeyOverride = buildNeteaseAutoBiliCacheKey(
                bvid = videoInfo.bvid,
                cid = pageMatch.page.cid,
                selectedStream = selectedStream
            )
        )
    }

    private suspend fun fetchBiliAutoSourceVideoInfo(
        candidate: SearchVideoItem
    ): VideoBasicInfo? {
        return runCatching {
            if (candidate.bvid.isNotBlank()) {
                biliClient().getVideoBasicInfoByBvid(candidate.bvid)
            } else {
                biliClient().getVideoBasicInfoByAvid(candidate.aid)
            }
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            NPLogger.w(
                "NERI-PlayerManager",
                "Bili auto source video info failed: bvid=${candidate.bvid}, aid=${candidate.aid}",
                error
            )
            null
        }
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
