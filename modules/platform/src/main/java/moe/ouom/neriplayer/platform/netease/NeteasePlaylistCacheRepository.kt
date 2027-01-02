package moe.ouom.neriplayer.platform.netease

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
 * File: moe.ouom.neriplayer.platform.netease/NeteasePlaylistCacheRepository
 * Created: 2026/7/9
 */

import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.netease.cache.CachedNeteasePlaylistHeader
import moe.ouom.neriplayer.data.model.netease.cache.CachedNeteaseArtist
import moe.ouom.neriplayer.data.model.netease.cache.CachedNeteasePlaylistTrack
import moe.ouom.neriplayer.data.model.netease.cache.CachedNeteasePlaylistDetail
import android.content.Context
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.store.PlatformPlaylistCacheArtistRecord
import moe.ouom.neriplayer.data.local.database.store.PlatformPlaylistCacheRecord
import moe.ouom.neriplayer.data.local.database.store.PlatformPlaylistCacheRoomStore
import moe.ouom.neriplayer.data.local.database.store.PlatformPlaylistCacheTrackRecord

/** 缓存歌单里的一首歌，[playlistId] 为空时不知道是哪个歌单 */
data class CachedPlaylistSong(val song: SongItem, val playlistId: Long?, val playlistTitle: String?)

class NeteasePlaylistCacheRepository private constructor(
    private val roomStore: PlatformPlaylistCacheRoomStore,
    private val cacheDir: File
) {
    private val gson = Gson()

    constructor(context: Context) : this(
        roomStore = PlatformPlaylistCacheRoomStore(
            NeriUserDataDatabase.getInstance(context.applicationContext)
        ),
        cacheDir = File(context.applicationContext.filesDir, CACHE_DIR_NAME)
    )

    constructor(
        context: Context,
        database: NeriUserDataDatabase,
        cacheDir: File = File(context.applicationContext.filesDir, CACHE_DIR_NAME)
    ) : this(
        roomStore = PlatformPlaylistCacheRoomStore(database),
        cacheDir = cacheDir
    )

    fun read(
        playlistId: Long,
        radarCacheContext: String? = null
    ): CachedNeteasePlaylistDetail? {
        val cacheKey = neteaseRadarPlaylistCacheKey(playlistId, radarCacheContext)
        readRoom(cacheKey)?.toNeteasePlaylistDetail()?.let { return it }
        val file = cacheFile(playlistId)
        if (!file.exists()) return null
        return runCatching {
            readLegacyFile(file, playlistId)
                ?.takeIf { cache ->
                    neteaseRadarPlaylistCacheKey(
                        playlistId = cache.playlistId,
                        radarCacheContext = cache.radarCacheContext
                    ) == cacheKey
                }
                ?.also(::saveRoomAndDeleteLegacy)
        }.onFailure { error ->
            NPLogger.w(TAG, "Failed to read NetEase playlist cache: playlistId=$playlistId", error)
        }.getOrNull()
    }

    fun save(cache: CachedNeteasePlaylistDetail) {
        runCatching {
            saveRoom(cache)
            deleteLegacyFile(cacheFile(cache.playlistId))
        }.onFailure { error ->
            NPLogger.w(TAG, "Failed to save NetEase playlist cache: playlistId=${cache.playlistId}", error)
        }
    }

    fun saveIfNewer(cache: CachedNeteasePlaylistDetail) {
        runCatching {
            saveRoomIfNewer(cache)
            deleteLegacyFile(cacheFile(cache.playlistId))
        }.onFailure { error ->
            NPLogger.w(TAG, "Failed to update NetEase playlist cache: playlistId=${cache.playlistId}", error)
        }
    }

    fun clear(
        playlistId: Long,
        radarCacheContext: String? = null
    ) {
        runCatching {
            clearRoom(neteaseRadarPlaylistCacheKey(playlistId, radarCacheContext))
            if (radarCacheContext.isNullOrBlank()) {
                cacheFile(playlistId).delete()
            }
        }.onFailure { error ->
            NPLogger.w(TAG, "Failed to clear NetEase playlist cache: playlistId=$playlistId", error)
        }
    }

    fun importLegacyCaches() {
        val files = cacheDir.listFiles { file ->
            file.isFile && file.name.endsWith(".json")
        }.orEmpty()
        files.forEach { file ->
            runCatching {
                readLegacyFile(file, expectedPlaylistId = null)
                    ?.also { cache -> saveRoomIfNewerAndDeleteLegacy(cache, file) }
            }.onFailure { error ->
                NPLogger.w(TAG, "Failed to import NetEase playlist cache: file=${file.name}", error)
            }
        }
    }

    /** 在缓存过的歌单里按编号或歌名找歌 */
    suspend fun findSongs(songIds: Collection<Long>, names: Collection<String>): List<CachedPlaylistSong> =
        roomStore.findTracks(PLATFORM, songIds, names).mapNotNull { found ->
            found.track.toSongItem()?.let { CachedPlaylistSong(it, found.playlistId, found.playlistTitle) }
        }

    /** 缓存歌单里存过的副标题。几个歌单里写的不一样时，用最近打开过的 */
    suspend fun findSubtitles(songIds: Collection<Long>): Map<Long, String> =
        findSongs(songIds, emptyList()).asReversed()
            .mapNotNull { found -> found.song.subtitle?.takeIf(String::isNotBlank)?.let { found.song.id to it } }.toMap()

    private fun PlatformPlaylistCacheTrackRecord.toSongItem(): SongItem? {
        val songId = itemId?.takeIf { it > 0L } ?: return null
        return SongItem(
            id = songId,
            name = name,
            subtitle = subtitle,
            artist = artist,
            album = album,
            albumId = albumId ?: 0L,
            durationMs = durationMs,
            coverUrl = coverUrl,
            originalCoverUrl = coverUrl,
            channelId = PLATFORM,
            audioId = audioId ?: songId.toString(),
            addedAt = addedAt
        )
    }

    private fun readRoom(cacheKey: String): PlatformPlaylistCacheRecord? {
        return runBlocking(Dispatchers.IO) {
            roomStore.read(PLATFORM, cacheKey)
        }
    }

    private fun saveRoom(cache: CachedNeteasePlaylistDetail) {
        runBlocking(Dispatchers.IO) {
            roomStore.replace(cache.toRecord())
        }
    }

    private fun saveRoomIfNewer(cache: CachedNeteasePlaylistDetail) {
        runBlocking(Dispatchers.IO) {
            roomStore.replaceIfNewer(cache.toRecord())
        }
    }

    private fun clearRoom(cacheKey: String) {
        runBlocking(Dispatchers.IO) {
            roomStore.clear(PLATFORM, cacheKey)
        }
    }

    private fun saveRoomAndDeleteLegacy(cache: CachedNeteasePlaylistDetail) {
        saveRoom(cache)
        deleteLegacyFile(cacheFile(cache.playlistId))
    }

    private fun saveRoomIfNewerAndDeleteLegacy(
        cache: CachedNeteasePlaylistDetail,
        file: File
    ) {
        saveRoomIfNewer(cache)
        deleteLegacyFile(file)
    }

    private fun readLegacyFile(
        file: File,
        expectedPlaylistId: Long?
    ): CachedNeteasePlaylistDetail? {
        return gson.fromJson(file.readText(Charsets.UTF_8), CachedNeteasePlaylistDetail::class.java)
            ?.takeIf { cache -> expectedPlaylistId == null || cache.playlistId == expectedPlaylistId }
    }

    private fun deleteLegacyFile(file: File) {
        if (file.exists() && !file.delete()) {
            NPLogger.w(TAG, "Failed to delete legacy NetEase playlist cache: file=${file.name}")
        }
        deleteCacheDirIfEmpty()
    }

    private fun deleteCacheDirIfEmpty() {
        if (cacheDir.isDirectory && cacheDir.listFiles().orEmpty().isEmpty()) {
            cacheDir.delete()
        }
    }

    private fun cacheFile(playlistId: Long): File {
        return File(cacheDir, "playlist_$playlistId.json")
    }

    private fun CachedNeteasePlaylistDetail.toRecord(): PlatformPlaylistCacheRecord {
        return PlatformPlaylistCacheRecord(
            platform = PLATFORM,
            cacheKey = neteaseRadarPlaylistCacheKey(playlistId, radarCacheContext),
            sourceId = playlistId,
            title = header.name,
            coverUrl = header.coverUrl,
            playCount = header.playCount,
            trackCount = header.trackCount,
            totalCount = tracks.size,
            signaturePrimary = recentTrackSignature,
            signatureSecondary = radarCacheContext,
            savedAtMs = savedAtMs,
            tracks = tracks.map { track ->
                PlatformPlaylistCacheTrackRecord(
                    itemId = track.id,
                    name = track.name,
                    subtitle = track.subtitle,
                    artist = track.artist,
                    album = track.album,
                    albumId = track.albumId,
                    durationMs = track.durationMs,
                    coverUrl = track.coverUrl,
                    audioId = track.audioId,
                    addedAt = track.addedAt,
                    artists = track.artists.map { artist ->
                        PlatformPlaylistCacheArtistRecord(
                            id = artist.id,
                            name = artist.name
                        )
                    }
                )
            }
        )
    }

    private fun PlatformPlaylistCacheRecord.toNeteasePlaylistDetail(): CachedNeteasePlaylistDetail {
        val playlistId = sourceId ?: cacheKey.toLong()
        return CachedNeteasePlaylistDetail(
            playlistId = playlistId,
            header = CachedNeteasePlaylistHeader(
                id = playlistId,
                name = title.orEmpty(),
                coverUrl = coverUrl.orEmpty(),
                playCount = playCount ?: 0L,
                trackCount = trackCount
            ),
            recentTrackSignature = signaturePrimary.orEmpty(),
            radarCacheContext = signatureSecondary,
            tracks = tracks.map { track ->
                CachedNeteasePlaylistTrack(
                    id = track.itemId ?: 0L,
                    name = track.name,
                    subtitle = track.subtitle,
                    artist = track.artist,
                    album = track.album,
                    albumId = track.albumId ?: 0L,
                    durationMs = track.durationMs,
                    coverUrl = track.coverUrl,
                    audioId = track.audioId,
                    artists = track.artists.map { artist ->
                        CachedNeteaseArtist(
                            id = artist.id,
                            name = artist.name
                        )
                    },
                    addedAt = track.addedAt
                )
            },
            savedAtMs = savedAtMs
        )
    }

    private companion object {
        const val PLATFORM = "netease"
        const val TAG = "NeteasePlaylistCache"
        const val CACHE_DIR_NAME = "netease_playlist_cache"
    }
}
