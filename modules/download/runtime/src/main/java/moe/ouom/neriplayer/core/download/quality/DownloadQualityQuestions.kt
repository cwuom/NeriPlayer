package moe.ouom.neriplayer.core.download.quality

import android.content.Context
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNot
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

    /** 从当前时间数起，进程重启后也不会和以前的重号。弹窗按编号恢复没选完的内容 */
    private val ids = AtomicLong(System.currentTimeMillis())

    /** 上次选的音质，下次弹出时先选中它。不写回设置，自动下载收藏还是按设置来。和 [waiting] 一起改，所以都要加锁 */
    private var last = LastQualityPicks()

    val requests: StateFlow<List<DownloadQualityRequest>> = waiting.asStateFlow()

    fun answer(context: Context, request: DownloadQualityRequest, quality: DownloadAudioQualitySelection) {
        synchronized(this) {
            if (waiting.value.none { it.id == request.id }) return
            last = last.with(request, quality)
            // 排在后面的还没弹出来，也要先选中刚选的这一档
            waiting.update { all -> all.filterNot { it.id == request.id }.map { it.suggesting(last) } }
        }
        GlobalDownloadManager.startWithQuality(context, request, quality)
    }

    fun dismiss(request: DownloadQualityRequest) = synchronized(this) {
        waiting.update { all -> all.filterNot { it.id == request.id } }
    }

    /** 跟着「下载前询问音质」的开关走。一关掉就忘记上次选的，再打开时从设置里的音质选起 */
    suspend fun followSetting(asking: Flow<Boolean>) = asking.filterNot { it }.collect { synchronized(this) { last = LastQualityPicks() } }

    /** 真的问了就返回 true，这次下载先放下，回答以后重新开始 */
    internal suspend fun ask(
        context: Context, songs: List<SongItem>, isBatch: Boolean, choice: DownloadQualityChoice, onStarted: () -> Unit = {}
    ): Boolean {
        if (choice != DownloadQualityChoice.Ask || songs.isEmpty()) return false
        if (!asksDownloadAudioQuality(context)) return false
        val stored = resolveDownloadAudioQualitySelection(context)
        val use = if (readDownloadFollowPlaybackAudioQualityStartupValue(context)) ModQualityUse.Stream else ModQualityUse.Download
        val platforms = platformsOf(songs)
        val modLevels = modLevelsOf(songs, stored.neteaseQuality, use) { DownloadHosts.sources.modAudio }
        if (platforms.isEmpty() && modLevels.isEmpty()) return false
        val request = DownloadQualityRequest(ids.incrementAndGet(), songs, isBatch, platforms, modLevels, stored, onStarted)
        synchronized(this) { waiting.update { it + request.suggesting(last) } }
        NPLogger.d(TAG, "下载前询问音质: songs=${songs.size}, platforms=$platforms, mods=${modLevels.size}")
        return true
    }

    /** 重试时不再问，接着用上一次的音质。没打开询问时照旧按设置来 */
    internal suspend fun previousChoice(context: Context, songKey: String): DownloadQualityChoice {
        if (!asksDownloadAudioQuality(context)) return DownloadQualityChoice.FromSettings
        val previous = DownloadExecutionRoomStore.findReadableOperationsBySongKeys(context, listOf(songKey), RETRIED_STATES)[songKey]
        return previous?.downloadAudioQuality?.let(DownloadQualityChoice::Chosen) ?: DownloadQualityChoice.FromSettings
    }
}

/** 重试次数用完的下载已经作废，但选过的音质还在里面 */
private val RETRIED_STATES = REUSABLE_OPERATION_STATES + IN_FLIGHT_OPERATION_STATES +
    listOf(WAITING_STORAGE_MUTATION_OPERATION_STATE, "STOPPED", "INVALID")

/** 每个平台和模组上次选的档位。没问过的不在里面，那些还是按设置来 */
internal data class LastQualityPicks(
    val platforms: Map<DownloadQualityPlatform, String> = emptyMap(),
    val mods: Map<String, String> = emptyMap()
) {
    /** 只记 [request] 显示过的，[quality] 里其余的只是从设置带来的，记下来会盖掉以前真正选过的 */
    fun with(request: DownloadQualityRequest, quality: DownloadAudioQualitySelection) = LastQualityPicks(
        platforms + request.platforms.associateWith { platform ->
            when (platform) {
                DownloadQualityPlatform.Netease -> quality.neteaseQuality
                DownloadQualityPlatform.YouTube -> quality.youtubeQuality
                DownloadQualityPlatform.Bilibili -> quality.biliQuality
            }
        },
        mods + quality.modQualities.filterKeys { modId -> request.mods.any { it.modId == modId } }
    )
}

/** 先选中 [last] 里的档位，模组已经没有那一档时保持原样 */
internal fun DownloadQualityRequest.suggesting(last: LastQualityPicks): DownloadQualityRequest = copy(
    suggested = suggested.withLast(last.platforms.filterKeys(platforms::contains)),
    mods = mods.map { mod ->
        val picked = last.mods[mod.modId]
        if (picked != null && mod.options.any { it.key == picked }) mod.copy(current = picked) else mod
    }
)

/** [shown] 只能有这次会显示出来的平台。换源时可能用到没显示的平台，那里要按设置来，不能悄悄沿用上次的 */
private fun DownloadAudioQualitySelection.withLast(shown: Map<DownloadQualityPlatform, String>) = copy(
    neteaseQuality = shown[DownloadQualityPlatform.Netease] ?: neteaseQuality,
    youtubeQuality = shown[DownloadQualityPlatform.YouTube] ?: youtubeQuality,
    biliQuality = shown[DownloadQualityPlatform.Bilibili] ?: biliQuality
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

/** 每个模组问一次 */
internal suspend fun modLevelsOf(
    songs: List<SongItem>, general: String, use: ModQualityUse, mods: () -> ModAudioProvider?
): List<ModSourceLevels> = songs.filter(SongItem::isModSong).distinctBy { ModSongRef.from(it)?.modId }
    .mapNotNull { song -> mods()?.levelsFor(song, general, use) }
