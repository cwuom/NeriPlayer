package moe.ouom.neriplayer.platform.youtube.playlist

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
 * File: moe.ouom.neriplayer.platform.youtube.playlist/YouTubeMusicPlaylistCacheRepository
 * Created: 2026/7/2
 */

import moe.ouom.neriplayer.data.model.youtube.cache.CachedYouTubeMusicPlaylistTrack
import moe.ouom.neriplayer.data.model.youtube.cache.CachedYouTubeMusicPlaylistDetail
import android.content.Context
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeContentLabel
import moe.ouom.neriplayer.platform.youtube.settings.YouTubeContentPreferences
import moe.ouom.neriplayer.platform.youtube.settings.YouTubeContentSettings
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.store.PlatformPlaylistCacheRecord
import moe.ouom.neriplayer.data.local.database.store.PlatformPlaylistCacheRoomStore
import moe.ouom.neriplayer.data.local.database.store.PlatformPlaylistCacheTrackRecord
import java.util.Locale
import java.io.File
import java.security.MessageDigest

class YouTubeMusicPlaylistCacheRepository private constructor(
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

    fun read(browseId: String, includeHiddenTracks: Boolean = false): CachedYouTubeMusicPlaylistDetail? {
        val settings = YouTubeContentSettings.preferences.value
        val system = YouTubeContentSettings.systemLocale()
        val unfiltered = readRoom(browseId)?.toYouTubeMusicPlaylistDetail()?.forPreferences(settings, system, includeHiddenTracks)
        if (includeHiddenTracks && unfiltered != null) return unfiltered
        if (settings.hideExplicit || settings.hideMusicVideos) {
            val filtered = readRoom(filteredCacheKey(browseId))?.toYouTubeMusicPlaylistDetail()?.forPreferences(settings, system)
            return if (filtered != null && (unfiltered == null || filtered.savedAtMs >= unfiltered.savedAtMs)) filtered else unfiltered
        }
        if (unfiltered != null) return unfiltered
        if (!settings.acceptsLegacyCache) return null
        val file = cacheFile(browseId)
        if (!file.exists()) return null
        return runCatching {
            readLegacyFile(file, browseId)?.also(::saveRoomAndDeleteLegacy)
        }.onFailure { error ->
            NPLogger.w(TAG, "Failed to read YouTube Music playlist cache: browseId=$browseId", error)
        }.getOrNull()
    }

    fun save(cache: CachedYouTubeMusicPlaylistDetail) {
        runCatching {
            saveRoom(cache)
            deleteLegacyFile(cacheFile(cache.browseId))
        }.onFailure { error ->
            NPLogger.w(TAG, "Failed to save YouTube Music playlist cache: browseId=${cache.browseId}", error)
        }
    }

    fun clear(browseId: String) {
        runCatching {
            clearRoom(browseId)
            clearRoom(filteredCacheKey(browseId))
            cacheFile(browseId).delete()
        }.onFailure { error ->
            NPLogger.w(TAG, "Failed to clear YouTube Music playlist cache: browseId=$browseId", error)
        }
    }

    fun importLegacyCaches() {
        val files = cacheDir.listFiles { file ->
            file.isFile && file.name.endsWith(".json")
        }.orEmpty()
        files.forEach { file ->
            runCatching {
                readLegacyFile(file, expectedBrowseId = null)
                    ?.also { cache -> saveRoomIfNewerAndDeleteLegacy(cache, file) }
            }.onFailure { error ->
                NPLogger.w(TAG, "Failed to import YouTube Music playlist cache: file=${file.name}", error)
            }
        }
    }

    // 缓存只用于加速和离线兜底，读库失败按没有缓存处理；详情页请求失败后还会再读一次缓存，这里抛出会让应用直接闪退
    private fun readRoom(browseId: String): PlatformPlaylistCacheRecord? {
        return try {
            runBlocking(Dispatchers.IO) {
                roomStore.read(PLATFORM, browseId)
            }
        } catch (error: Exception) {
            NPLogger.w(TAG, "Failed to read YouTube Music playlist cache: cacheKey=$browseId", error)
            null
        }
    }

    private fun saveRoom(cache: CachedYouTubeMusicPlaylistDetail) {
        runBlocking(Dispatchers.IO) {
            roomStore.replace(cache.toRecord())
        }
    }

    private fun saveRoomIfNewer(cache: CachedYouTubeMusicPlaylistDetail) {
        runBlocking(Dispatchers.IO) {
            roomStore.replaceIfNewer(cache.toRecord())
        }
    }

    private fun clearRoom(cacheKey: String) {
        runBlocking(Dispatchers.IO) {
            roomStore.clear(PLATFORM, cacheKey)
        }
    }

    private fun saveRoomAndDeleteLegacy(cache: CachedYouTubeMusicPlaylistDetail) {
        saveRoom(cache)
        deleteLegacyFile(cacheFile(cache.browseId))
    }

    private fun saveRoomIfNewerAndDeleteLegacy(
        cache: CachedYouTubeMusicPlaylistDetail,
        file: File
    ) {
        saveRoomIfNewer(cache)
        deleteLegacyFile(file)
    }

    private fun readLegacyFile(
        file: File,
        expectedBrowseId: String?
    ): CachedYouTubeMusicPlaylistDetail? {
        return gson.fromJson(file.readText(Charsets.UTF_8), CachedYouTubeMusicPlaylistDetail::class.java)
            ?.takeIf { cache -> expectedBrowseId == null || cache.browseId == expectedBrowseId }
    }

    private fun deleteLegacyFile(file: File) {
        if (file.exists() && !file.delete()) {
            NPLogger.w(TAG, "Failed to delete legacy YouTube Music playlist cache: file=${file.name}")
        }
        deleteCacheDirIfEmpty()
    }

    private fun deleteCacheDirIfEmpty() {
        if (cacheDir.isDirectory && cacheDir.listFiles().orEmpty().isEmpty()) {
            cacheDir.delete()
        }
    }

    private fun cacheFile(browseId: String): File {
        return File(cacheDir, "${sha256(browseId)}.json")
    }

    private fun sha256(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return digest.joinToString(separator = "") { byte -> "%02x".format(byte) }
    }

    private fun CachedYouTubeMusicPlaylistDetail.toRecord(): PlatformPlaylistCacheRecord {
        return PlatformPlaylistCacheRecord(
            platform = PLATFORM,
            cacheKey = if (containsUnfilteredTracks) browseId else filteredCacheKey(browseId),
            alternateKey = playlistId,
            title = title,
            subtitle = subtitle,
            creatorName = creatorName,
            coverUrl = coverUrl,
            trackCount = trackCount,
            totalCount = tracks.size,
            signaturePrimary = firstPageSignature,
            signatureSecondary = catalogSignature(),
            savedAtMs = savedAtMs,
            tracks = tracks.map { track ->
                PlatformPlaylistCacheTrackRecord(
                    itemKey = track.videoId,
                    name = track.name,
                    artist = track.artist,
                    album = track.albumName,
                    durationMs = track.durationMs,
                    coverUrl = track.coverUrl
                )
            }
        )
    }

    private fun PlatformPlaylistCacheRecord.toYouTubeMusicPlaylistDetail(): CachedYouTubeMusicPlaylistDetail {
        val labels = signatureSecondary.orEmpty().substringAfter('|', "")
        return CachedYouTubeMusicPlaylistDetail(
            browseId = cacheKey.removeSuffix(FILTERED_CACHE_SUFFIX),
            playlistId = alternateKey.orEmpty(),
            title = title.orEmpty(),
            subtitle = subtitle.orEmpty(),
            creatorName = creatorName,
            coverUrl = coverUrl.orEmpty(),
            trackCount = trackCount,
            firstPageSignature = signaturePrimary.orEmpty(),
            catalogKey = signatureSecondary?.substringBefore('|'),
            filteredEmpty = labels == "!",
            tracks = tracks.mapIndexed { index, track ->
                CachedYouTubeMusicPlaylistTrack(
                    videoId = track.itemKey.orEmpty(),
                    contentLabel = labels.getOrNull(index)?.let { code -> YouTubeContentLabel.entries.firstOrNull { it.cacheCode == code } },
                    name = track.name,
                    artist = track.artist,
                    albumName = track.album,
                    durationMs = track.durationMs,
                    coverUrl = track.coverUrl.orEmpty()
                )
            },
            savedAtMs = savedAtMs
        )
    }

    private companion object {
        // keep the full offline playlist when a filtered request refreshes
        const val FILTERED_CACHE_SUFFIX = "|filtered"
        fun filteredCacheKey(browseId: String): String = browseId + FILTERED_CACHE_SUFFIX
        const val PLATFORM = "youtube_music"
        const val TAG = "YouTubeMusicPlaylistCache"
        const val CACHE_DIR_NAME = "youtube_music_playlist_cache"
    }
}

private fun CachedYouTubeMusicPlaylistDetail.catalogSignature(): String? {
    val key = catalogKey ?: return null
    if (filteredEmpty) return "$key|!"
    if (tracks.none { it.contentLabel != null }) return "$key|"
    return buildString {
        append(key)
        append('|')
        tracks.forEach { append(it.contentLabel?.cacheCode ?: '-') }
    }
}

internal fun CachedYouTubeMusicPlaylistDetail.forPreferences(
    preferences: YouTubeContentPreferences,
    system: Locale,
    includeHiddenTracks: Boolean = false
): CachedYouTubeMusicPlaylistDetail? {
    val desired = preferences.catalogKey(system)
    if (catalogKey == desired || (catalogKey == null && preferences.acceptsLegacyCache)) return this
    val unfiltered = preferences.copy(hideExplicit = false, hideMusicVideos = false).catalogKey(system)
    if (catalogKey != unfiltered) return null
    if (includeHiddenTracks) return this
    val visible = tracks.filterNot { preferences.hides(it.contentLabel) }
    return copy(
        tracks = visible, trackCount = visible.size, catalogKey = desired,
        filteredEmpty = visible.isEmpty() && tracks.isNotEmpty()
    )
}
