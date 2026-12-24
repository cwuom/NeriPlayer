package moe.ouom.neriplayer.data.local.playlist.system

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
 * File: moe.ouom.neriplayer.data.local.playlist.system/LocalFilesPlaylist
 * Updated: 2026/3/23
 */

import android.content.Context
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.locale.LocalizedPlaceholders
import moe.ouom.neriplayer.data.model.playlist.DISPLAY_ORDER_SONG_ORDER_VERSION
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.common.locale.LanguageManager

object LocalFilesPlaylist {
    const val SYSTEM_ID = -1002L

    private const val CANONICAL_ZH_NAME = "本地文件"
    private const val CANONICAL_EN_NAME = "Local Files"

    /** 存储、备份和同步用的名字，旧版本和其他设备靠它认出这个歌单，不能跟着界面改 */
    fun currentName(context: Context): String = localizedString(context, CoreCommonR.string.local_files)

    /** 界面上显示的名字：导入的歌曲都在「文件夹」里，这个歌单打开后只有已下载的 */
    fun displayName(context: Context): String = localizedString(context, CoreCommonR.string.local_downloaded_songs)

    private fun localizedString(context: Context, nameRes: Int): String =
        LanguageManager.localizedContext(context, LanguageManager.getCurrentLanguage(context)).getString(nameRes)

    fun candidateNames(context: Context? = null): Set<String> {
        return buildSystemPlaylistCandidateNames(
            canonicalChineseName = CANONICAL_ZH_NAME,
            canonicalEnglishName = CANONICAL_EN_NAME,
            localizedName = runCatching {
                context?.let(::currentName) ?: CANONICAL_ZH_NAME
            }.getOrDefault(CANONICAL_ZH_NAME),
            translations = LocalizedPlaceholders.localFiles
        )
    }

    fun matches(name: String?, context: Context? = null): Boolean {
        if (name.isNullOrBlank()) return false
        return candidateNames(context).any { it.equals(name, ignoreCase = true) }
    }

    /** 用户新建、改名时不能用的名字；[matches] 还用来识别本地歌曲的占位专辑，所以不把显示名并进去 */
    fun isReservedName(name: String, context: Context): Boolean =
        matches(name, context) || displayName(context).equals(name, ignoreCase = true)

    fun firstOrNull(playlists: List<LocalPlaylist>, context: Context? = null): LocalPlaylist? {
        return playlists.firstOrNull { it.id == SYSTEM_ID || (it.id < 0 && matches(it.name, context)) }
    }

    fun isSystemPlaylist(playlist: LocalPlaylist, context: Context): Boolean {
        return playlist.id == SYSTEM_ID || (playlist.id < 0 && matches(playlist.name, context))
    }

    fun merge(playlists: List<LocalPlaylist>, context: Context): LocalPlaylist {
        val deduper = SystemPlaylistSongDeduper(
            playlists.sumOf { playlist -> playlist.songs.size }
        )
        playlists.forEach { playlist ->
            deduper.addAll(playlist.songs)
        }

        val songs = deduper.takeSongs()
        return LocalPlaylist(
            id = SYSTEM_ID,
            name = currentName(context),
            songs = songs,
            modifiedAt = playlists.maxOfOrNull { it.modifiedAt } ?: System.currentTimeMillis(),
            customCoverUrl = null,
            songOrderVersion = DISPLAY_ORDER_SONG_ORDER_VERSION
        )
    }
}
