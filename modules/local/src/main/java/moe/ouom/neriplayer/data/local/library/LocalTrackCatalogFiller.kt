package moe.ouom.neriplayer.data.local.library

import android.content.Context
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.identity.neteaseSongIdOfLocalCopyOrNull
import moe.ouom.neriplayer.data.local.media.libraryAlbumTitle
import moe.ouom.neriplayer.data.local.playlist.artist.splitLocalArtistNames
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.library.LocalTrackTags
import moe.ouom.neriplayer.data.traffic.isOfflineModeNow
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.netease.mapping.NeteaseAlbumPlacement
import moe.ouom.neriplayer.platform.netease.mapping.parseNeteaseAlbumPlacements

/** 按网易云歌曲编号查它们在专辑里的位置；现在不该联网时返回 null */
typealias AlbumPlacementLookup = suspend (List<Long>) -> Map<Long, NeteaseAlbumPlacement>?

/** 没有网络或者打开了“只听本地音乐”时不去问 */
fun neteaseAlbumPlacementLookup(
    context: Context,
    localOnly: Flow<Boolean>,
    client: () -> NeteaseClient
): AlbumPlacementLookup = { songIds ->
    if (localOnly.first() || context.isOfflineModeNow()) null
    else parseNeteaseAlbumPlacements(client().getSongDetailByIdsCancellable(songIds))
}

/**
 * 给从网易云下载的歌补上文件标签里缺的专辑信息
 *
 * 旧版本下载时没写曲目号，还把单曲的歌手写进了专辑艺术家，专辑里的歌因此既排不对也归不到一起。
 * 这里按文件里记着的歌曲编号查一次，结果只进 [LocalTrackTagStore] 的缓存，不改音频文件；文件变了会重新读、重新查
 */
class LocalTrackCatalogFiller(
    private val store: LocalTrackTagStore,
    private val lookUp: AlbumPlacementLookup,
    private val timeSource: TimeSource.WithComparableMarks = TimeSource.Monotonic
) {
    // 平台上已经没有的歌，这次运行里不再反复去问
    private val missingSongIds = HashSet<Long>()
    private var lastFailure: ComparableTimeMark? = null

    /** 只由索引器按顺序调用，不会有两次同时在跑 */
    suspend fun fill(songs: List<SongItem>) {
        if (lastFailure?.let { it.elapsedNow() < RETRY_INTERVAL } == true) return
        val pending = pendingSongs(songs)
        if (pending.isEmpty()) return
        val found = HashMap<Long, NeteaseAlbumPlacement>()
        try {
            pending.keys.chunked(BATCH_SIZE).forEach { songIds ->
                val placements = lookUp(songIds) ?: return
                missingSongIds += songIds - placements.keys
                found += placements
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            // 查不到只是排序差一点，不能连累标签索引
            lastFailure = timeSource.markNow()
            NPLogger.w(TAG, "look up album placements failed, trying again later: ${error.message}")
        } finally {
            // 每次写入都会让专辑重新聚合一遍，全部查完再一起写；中途断了也留下已经查到的
            store.putPlacements(pending.placementsByKey(found))
            withContext(NonCancellable) { store.persist() }
        }
    }

    private fun pendingSongs(songs: List<SongItem>): Map<Long, List<SongItem>> {
        val records = store.records.value
        return songs.filter { song -> localTrackTagKey(song)?.let(records::get)?.needsPlacement(song) == true }
            .groupBy { it.neteaseSongIdOfLocalCopyOrNull() ?: NO_SONG_ID }
            .filterKeys { it != NO_SONG_ID && it !in missingSongIds }
    }

    /** 同一首歌下载过几份时，每一份都记上 */
    private fun Map<Long, List<SongItem>>.placementsByKey(found: Map<Long, NeteaseAlbumPlacement>): Map<String, NeteaseAlbumPlacement> =
        found.flatMap { (songId, placement) -> get(songId).orEmpty().mapNotNull(::localTrackTagKey).map { it to placement } }.toMap()

    private companion object {
        const val TAG = "LocalTrackCatalogFiller"
        const val BATCH_SIZE = 200
        const val NO_SONG_ID = 0L
        val RETRY_INTERVAL = 5.minutes
    }
}

private fun LocalTrackTagRecord.needsPlacement(song: SongItem): Boolean =
    placement == null && (tags.trackNumber == null || tags.discNumber == null || !tags.namesAlbumArtist(song))

/** 照抄单曲歌手的不算：合辑里每首歌的歌手都不同，看不出它们是同一张 */
private fun LocalTrackTags.namesAlbumArtist(song: SongItem): Boolean =
    albumArtist?.takeIf(String::isNotBlank)?.let { !copiesTrackArtists(song, it) } ?: false

/** 歌曲改到别的专辑以后，查到的位置对它就没有意义了，见 [NeteaseAlbumPlacement.isFor] */
internal fun LocalTrackTags.filledFrom(placement: NeteaseAlbumPlacement, song: SongItem): LocalTrackTags {
    if (!placement.isFor(song.libraryAlbumTitle())) return this
    return copy(
        trackNumber = trackNumber ?: placement.trackNumber,
        discNumber = discNumber ?: placement.discNumber,
        albumArtist = if (namesAlbumArtist(song)) albumArtist else placement.albumArtist ?: albumArtistWithoutCopies()
    )
}

/**
 * 平台没给专辑艺术家时，旧版本照抄的几位歌手当成没写：补上曲目号以后它会把合作曲拆出去，没写反而能靠文件夹归队
 *
 * 只有一位的、文件自己带曲目号的都留着，它们能把同一个文件夹里的同名专辑分开
 */
private fun LocalTrackTags.albumArtistWithoutCopies(): String? =
    albumArtist?.takeIf { trackNumber != null || splitLocalArtistNames(it, "").size == 1 }
