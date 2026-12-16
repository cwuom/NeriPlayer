package moe.ouom.neriplayer.data.local.audioimport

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
 * File: moe.ouom.neriplayer.data.local.audioimport/LocalAudioImportManager
 * Updated: 2026/3/23
 */

import android.content.Context
import android.net.Uri
import java.io.File
// 门面成员与顶层实现同名，别名让成员调用到顶层实现而不是递归调用自己
import moe.ouom.neriplayer.data.local.audioimport.buildQuickImportedSong as buildQuickSong
import moe.ouom.neriplayer.data.local.audioimport.copyNearbySidecars as copyImportSidecars
import moe.ouom.neriplayer.data.local.audioimport.hydrateLocalSongCoverMetadata as hydrateSongCoverMetadata
import moe.ouom.neriplayer.data.local.audioimport.hydrateLocalSongIdentityMetadata as hydrateSongIdentityMetadata
import moe.ouom.neriplayer.data.local.audioimport.hydrateLocalSongMetadata as hydrateSongMetadata
import moe.ouom.neriplayer.data.local.audioimport.hydrateLocalSongTextMetadata as hydrateSongTextMetadata
import moe.ouom.neriplayer.data.local.audioimport.importExternalSongs as importExternalAudio
import moe.ouom.neriplayer.data.local.audioimport.isMediaStoreRowInFolderScope as isMediaStoreRowInSelectedFolder
import moe.ouom.neriplayer.data.local.audioimport.mergeImportedSongMetadata as mergeSongMetadata
import moe.ouom.neriplayer.data.local.audioimport.needsLocalIdentityMetadataProbe as needsIdentityMetadataProbe
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.local.LocalAudioImportResult
import moe.ouom.neriplayer.data.model.local.LocalAudioScanProgress

object LocalAudioImportManager {
    private val scanner = LocalAudioImportScanner(LocalAudioImportScanIds())

    suspend fun importExternalSongs(context: Context, uris: List<Uri>): LocalAudioImportResult =
        importExternalAudio(context, uris)

    suspend fun scanFolderSongs(
        context: Context,
        folderUri: Uri,
        onProgress: (LocalAudioScanProgress) -> Unit = {}
    ): LocalAudioImportResult = scanner.scanFolderSongs(context, folderUri, onProgress)

    suspend fun scanDeviceSongs(
        context: Context,
        onProgress: (LocalAudioScanProgress) -> Unit = {}
    ): LocalAudioImportResult = scanner.scanDeviceSongs(context, onProgress)

    /** 列出来源内的全部歌曲交给 [selection] 过目，只为留下的歌曲读取标签；[folderUri] 为空时扫描全盘 */
    internal suspend fun scanSelectedSongs(
        context: Context,
        folderUri: Uri?,
        selection: ScannedSongSelection
    ): LocalAudioImportResult = if (folderUri == null) {
        scanner.scanDeviceSongs(context, selection = selection)
    } else {
        scanner.scanFolderSongs(context, folderUri, selection = selection)
    }

    fun isMediaStoreRowInFolderScope(
        rowRelativePath: String?,
        selectedRelativePath: String
    ): Boolean = isMediaStoreRowInSelectedFolder(rowRelativePath, selectedRelativePath)

    fun buildQuickImportedSong(
        seed: QuickImportedSongSeed,
        unknownArtistLabel: String
    ): SongItem = buildQuickSong(seed, unknownArtistLabel)

    fun mergeImportedSongMetadata(
        quickSong: SongItem,
        detailedSong: SongItem
    ): SongItem = mergeSongMetadata(quickSong, detailedSong)

    fun hydrateLocalSongMetadata(
        context: Context,
        song: SongItem,
        includeEmbeddedAssets: Boolean = true
    ): SongItem = hydrateSongMetadata(context, song, includeEmbeddedAssets)

    fun hydrateLocalSongIdentityMetadata(
        context: Context,
        song: SongItem
    ): SongItem = hydrateSongIdentityMetadata(context, song)

    fun needsLocalIdentityMetadataProbe(song: SongItem): Boolean = needsIdentityMetadataProbe(song)

    fun hydrateLocalSongTextMetadata(
        context: Context,
        song: SongItem,
        resolveCoverFallback: Boolean = true,
        includeEmbeddedFallback: Boolean = true,
        includeEmbeddedCoverFallback: Boolean = true,
        resolveDurationFallback: Boolean = true
    ): SongItem = hydrateSongTextMetadata(
        context, song, resolveCoverFallback, includeEmbeddedFallback,
        includeEmbeddedCoverFallback, resolveDurationFallback
    )

    fun hydrateLocalSongCoverMetadata(
        context: Context,
        song: SongItem
    ): SongItem = hydrateSongCoverMetadata(context, song)

    fun copyNearbySidecars(sourceFile: File, targetFile: File) = copyImportSidecars(sourceFile, targetFile)

    internal suspend fun scanFolderSongsWithMediaStoreResultForTest(
        context: Context,
        folderUri: Uri,
        mediaStoreResult: LocalAudioImportResult?,
        onProgress: (LocalAudioScanProgress) -> Unit = {}
    ): LocalAudioImportResult = scanner.scanFolderSongsWithMediaStoreResultForTest(
        context, folderUri, mediaStoreResult, onProgress
    )
}
