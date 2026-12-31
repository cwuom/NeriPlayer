package moe.ouom.neriplayer.core.download.quality

import android.content.Context
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.DOWNLOAD_MANAGER_TAG as TAG
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomStore
import moe.ouom.neriplayer.core.download.execution.persistence.IN_FLIGHT_OPERATION_STATES
import moe.ouom.neriplayer.core.download.execution.persistence.REUSABLE_OPERATION_STATES
import moe.ouom.neriplayer.core.download.execution.persistence.WAITING_STORAGE_MUTATION_OPERATION_STATE
import moe.ouom.neriplayer.core.download.host.DownloadHosts
import moe.ouom.neriplayer.core.player.download.source.AudioDownloadSourceResolver
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModAudioProvider
import moe.ouom.neriplayer.data.model.extension.ModQualityUse
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.data.model.extension.ModSourceLevels
import moe.ouom.neriplayer.data.model.extension.isModSong
import moe.ouom.neriplayer.data.model.server.isServerSong
import moe.ouom.neriplayer.data.model.settings.download.DownloadAudioQualitySelection
import moe.ouom.neriplayer.data.settings.download.asksDownloadAudioQuality
import moe.ouom.neriplayer.data.settings.download.readDownloadFollowPlaybackAudioQualityStartupValue
import moe.ouom.neriplayer.data.settings.download.resolveDownloadAudioQualitySelection
import moe.ouom.neriplayer.platform.youtube.media.isYouTubeMusicSong

/**
 * 「下载前询问音质」打开时还没回答的问题，按先后一个一个问
 *
 * 问题放在进程里而不是界面里，转屏或者切换界面都不会丢
 */
object DownloadQualityQuestions {
    private val waiting = MutableStateFlow<List<DownloadQualityRequest>>(emptyList())
    private val ids = AtomicLong()

    /** 上次选的音质，下次弹出时先选中它。不写回设置，自动下载收藏还是按设置来 */
    @Volatile
    private var last: DownloadAudioQualitySelection? = null

    val requests: StateFlow<List<DownloadQualityRequest>> = waiting.asStateFlow()

    fun answer(context: Context, request: DownloadQualityRequest, quality: DownloadAudioQualitySelection) {
        if (!close(request)) return
        last = quality
        GlobalDownloadManager.startWithQuality(context, request, quality)
    }

    fun dismiss(request: DownloadQualityRequest) {
        close(request)
    }

    /** 真的问了就返回 true，这次下载先放下，回答以后重新开始 */
    internal suspend fun ask(
        context: Context, songs: List<SongItem>, isBatch: Boolean, choice: DownloadQualityChoice, onStarted: () -> Unit = {}
    ): Boolean {
        if (choice != DownloadQualityChoice.Ask || songs.isEmpty()) return false
        if (!asksDownloadAudioQuality(context)) {
            last = null
            return false
        }
        val stored = resolveDownloadAudioQualitySelection(context)
        val use = if (readDownloadFollowPlaybackAudioQualityStartupValue(context)) ModQualityUse.Stream else ModQualityUse.Download
        val platforms = platformsOf(songs)
        val modLevels = modLevelsOf(songs, stored.neteaseQuality, last?.modQualities.orEmpty(), use) { DownloadHosts.sources.modAudio }
        if (platforms.isEmpty() && modLevels.isEmpty()) return false
        val suggested = stored.withLast(last, platforms)
        val request = DownloadQualityRequest(ids.incrementAndGet(), songs, isBatch, platforms, modLevels, suggested, onStarted)
        waiting.update { it + request }
        NPLogger.d(TAG, "下载前询问音质: songs=${songs.size}, platforms=$platforms, mods=${modLevels.size}")
        return true
    }

    /** 重试时不再问，接着用上一次的音质。没打开询问时照旧按设置来 */
    internal suspend fun previousChoice(context: Context, songKey: String): DownloadQualityChoice {
        if (!asksDownloadAudioQuality(context)) return DownloadQualityChoice.FromSettings
        val previous = DownloadExecutionRoomStore.findReadableOperationsBySongKeys(context, listOf(songKey), RETRIED_STATES)[songKey]
        return previous?.downloadAudioQuality?.let(DownloadQualityChoice::Chosen) ?: DownloadQualityChoice.FromSettings
    }

    private fun close(request: DownloadQualityRequest): Boolean =
        waiting.getAndUpdate { all -> all.filterNot { it.id == request.id } }.any { it.id == request.id }
}

/** 重试次数用完的下载已经作废，但选过的音质还在里面 */
private val RETRIED_STATES = REUSABLE_OPERATION_STATES + IN_FLIGHT_OPERATION_STATES +
    listOf(WAITING_STORAGE_MUTATION_OPERATION_STATE, "STOPPED", "INVALID")

/** 只带上这次会显示出来的平台。换源时可能用到没显示的平台，那里要按设置来，不能悄悄沿用上次的 */
internal fun DownloadAudioQualitySelection.withLast(
    last: DownloadAudioQualitySelection?, platforms: List<DownloadQualityPlatform>
): DownloadAudioQualitySelection = if (last == null) this else copy(
    neteaseQuality = if (DownloadQualityPlatform.Netease in platforms) last.neteaseQuality else neteaseQuality,
    youtubeQuality = if (DownloadQualityPlatform.YouTube in platforms) last.youtubeQuality else youtubeQuality,
    biliQuality = if (DownloadQualityPlatform.Bilibili in platforms) last.biliQuality else biliQuality
)

internal fun platformsOf(songs: List<SongItem>): List<DownloadQualityPlatform> =
    songs.mapNotNullTo(sortedSetOf<DownloadQualityPlatform>(), ::platformOf).toList()

/** 和下载时找来源的顺序一致 */
private fun platformOf(song: SongItem): DownloadQualityPlatform? = when {
    song.isServerSong() || song.isModSong() -> null
    isYouTubeMusicSong(song) -> DownloadQualityPlatform.YouTube
    AudioDownloadSourceResolver.isBiliSource(song) -> DownloadQualityPlatform.Bilibili
    else -> DownloadQualityPlatform.Netease
}

/** 每个模组问一次。[last] 是上次给各个模组选的档位，还在的话就先选中它 */
internal suspend fun modLevelsOf(
    songs: List<SongItem>, general: String, last: Map<String, String>, use: ModQualityUse, mods: () -> ModAudioProvider?
): List<ModSourceLevels> = songs.filter(SongItem::isModSong).distinctBy { ModSongRef.from(it)?.modId }.mapNotNull { song ->
    val levels = mods()?.levelsFor(song, general, use) ?: return@mapNotNull null
    val picked = last[levels.modId]
    if (levels.options.any { it.key == picked }) levels.copy(current = picked.orEmpty()) else levels
}
