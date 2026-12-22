package moe.ouom.neriplayer.data.local.media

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
 * File: moe.ouom.neriplayer.data.local.media/LocalSongAlbumDisplay
 * Updated: 2026/3/23
 */

import android.content.Context
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.identity.remoteNeteaseSongIdOrNull
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.SongSourceTags

internal fun normalizeLocalAlbumIdentity(
    album: String?,
    usesFallbackAlbum: Boolean,
    stripManagedSourcePrefix: Boolean = false
): String {
    val normalized = album?.trim().orEmpty()
    if (normalized.isBlank() || usesFallbackAlbum) return LocalSongSupport.LOCAL_ALBUM_IDENTITY

    // 只有带受管下载来源身份的歌曲才清理历史来源前缀
    val withoutSourcePrefix = if (stripManagedSourcePrefix && hasLegacySourceAlbumPrefix(normalized)) {
        normalized.substring(LOCAL_SOURCE_ALBUM_PREFIX.length)
            .trim()
            .trimStart('-', ':', '_', '|')
            .trim()
    } else {
        normalized
    }
    return withoutSourcePrefix.ifBlank { LocalSongSupport.LOCAL_ALBUM_IDENTITY }
}

private fun hasLegacySourceAlbumPrefix(album: String): Boolean =
    album.startsWith(LOCAL_SOURCE_ALBUM_PREFIX, ignoreCase = true) &&
        album.getOrNull(LOCAL_SOURCE_ALBUM_PREFIX.length)?.isWhitespace() != true

internal fun isNeteaseManagedSourceStableKey(sourceStableKey: String?): Boolean {
    val parts = sourceStableKey.orEmpty().trim().split('|', limit = 3)
    return parts.size == 3 &&
        parts[0].toLongOrNull() != null &&
        parts[1].equals("netease", ignoreCase = true) &&
        parts[2].isBlank()
}

/** 歌单排序、行内提示和本地专辑页共用的标题，保留原始 album 供旧歌曲识别来源 */
fun SongItem.libraryAlbumTitle(): String {
    val name = album.trim()
    val netease = name.startsWith(LOCAL_SOURCE_ALBUM_PREFIX, ignoreCase = true)
    if (netease && !hasNeteaseAlbumSource()) return name
    val prefix = EXPLICIT_ALBUM_SOURCE.find(name)
    val title = when {
        prefix != null -> name.substring(prefix.range.last + 1)
        netease -> normalizeLocalAlbumIdentity(name, usesFallbackAlbum = false, stripManagedSourcePrefix = true)
        else -> name
    }
    return title.takeUnless(LocalSongSupport::isPlaceholderAlbum).orEmpty()
}

// 收藏导入会把 Netease 直接拼在专辑名前，普通本地文件里的同名开头要保留
private fun SongItem.hasNeteaseAlbumSource(): Boolean =
    channelId.equals(SongSourceTags.NETEASE, ignoreCase = true) ||
        isNeteaseManagedSourceStableKey(sourceStableKey) ||
        (channelId.isNullOrBlank() && remoteNeteaseSongIdOrNull() != null)

fun SongItem.displayAlbum(context: Context): String = displayAlbum(context, null)

// 批量发布车机队列时复用同一份本地专辑别名，避免为每首歌重新读取语言设置
fun SongItem.displayAlbum(context: Context, localAlbumNames: Set<String>?): String {
    val normalized = album.trim()
    if (normalized.isBlank()) return normalized
    val names = localAlbumNames ?: LocalFilesPlaylist.candidateNames(context)
    val local = !localFilePath.isNullOrBlank() || LocalSongSupport.isLocalSong(album, mediaUri, albumId, names)
    val displayValue = if (local) {
        normalizeLocalAlbumIdentity(
            album = normalized,
            usesFallbackAlbum = false,
            stripManagedSourcePrefix = isNeteaseManagedSourceStableKey(sourceStableKey)
        )
    } else {
        normalized
    }
    return if (LocalSongSupport.isKnownLocalAlbum(displayValue, names)) {
        context.getString(CoreCommonR.string.local_files)
    } else {
        displayValue
    }
}

private const val LOCAL_SOURCE_ALBUM_PREFIX = SongSourceTags.NETEASE
private val EXPLICIT_ALBUM_SOURCE = Regex(
    """^(?:$LOCAL_SOURCE_ALBUM_PREFIX|(?:网易云|QQ)(?:音乐)?)\s*[-:：_|]+\s*""",
    RegexOption.IGNORE_CASE
)
