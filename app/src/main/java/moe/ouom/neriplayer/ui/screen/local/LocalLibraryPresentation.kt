package moe.ouom.neriplayer.ui.screen.local

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.res.stringResource
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.library.LOCAL_FOLDER_TREE_TOP_PATH
import moe.ouom.neriplayer.data.local.library.LOCAL_UNKNOWN_ALBUM_KEY
import moe.ouom.neriplayer.data.local.library.LocalStorageVolume
import moe.ouom.neriplayer.data.local.library.localDirectoryPathInVolume
import moe.ouom.neriplayer.data.local.library.localDirectoryVolumeRoot
import moe.ouom.neriplayer.data.local.library.localStorageVolumeOf
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.library.LocalAlbumSummary
import moe.ouom.neriplayer.data.model.library.LocalLibrarySnapshot
import moe.ouom.neriplayer.data.model.playlist.LocalArtistSummary
import moe.ouom.neriplayer.ui.util.rememberLocalArtistDisplayCoverUrl

/** 没法归到任何目录的歌曲在文件夹视图里占的位置，不是真实路径 */
internal const val LOCAL_FOLDER_OTHER_LOCATIONS = "?other"

/**
 * 本地页的专辑、文件夹入口要打开详情页，而详情页的导航在外层的媒体库宿主里
 *
 * 中间隔着的几层界面参数表已经很长，这里用 CompositionLocal 把入口直接交到列表手上
 */
internal class LocalLibraryBrowser(
    val openAlbum: (LocalAlbumSummary) -> Unit,
    val openFolder: (path: String) -> Unit,
    val openImport: () -> Unit
)

internal val LocalLocalLibraryBrowser = staticCompositionLocalOf<LocalLibraryBrowser?> { null }

internal fun LocalAlbumSummary.displayTitle(context: Context): String =
    title.ifEmpty { context.getString(AppR.string.local_album_unknown) }

/** 专辑的歌手一栏：合辑显示“群星”，完全没有歌手信息的显示“未知艺术家” */
internal fun LocalAlbumSummary.displayArtist(context: Context): String = when {
    artist.isNotEmpty() -> artist
    variousArtists -> context.getString(AppR.string.local_album_various_artists)
    isUnknown -> ""
    else -> context.getString(CoreCommonR.string.music_unknown_artist)
}

/**
 * 详情页打开后专辑的归类可能因为标签读完而变化，所以先认当初点开的那首歌现在在哪张专辑里
 *
 * 不能先认标识：一张专辑拆开后，原来的标识可能还在，指的却是剩下的那几首。
 * “未知专辑”只有一个，标识不会变，始终留在原处
 */
internal fun LocalLibrarySnapshot.resolveAlbum(key: String, anchorSongKey: String?): LocalAlbumSummary? {
    val anchored = anchorSongKey?.takeIf { it.isNotEmpty() && key != LOCAL_UNKNOWN_ALBUM_KEY }
        ?.let { anchor -> albums.firstOrNull { album -> album.songs.any { it.stableKey() == anchor } } }
    return anchored ?: findAlbum(key)
}

/** 「全部位置」和「其他位置」是归类出来的，没有对应的真实目录 */
internal fun isRealLocalFolder(path: String): Boolean =
    path != LOCAL_FOLDER_TREE_TOP_PATH && path != LOCAL_FOLDER_OTHER_LOCATIONS

internal fun localFolderDisplayName(context: Context, path: String, name: String): String = when {
    path == LOCAL_FOLDER_TREE_TOP_PATH -> context.getString(AppR.string.local_folder_all_storage)
    path == LOCAL_FOLDER_OTHER_LOCATIONS -> context.getString(AppR.string.local_folder_other_locations)
    else -> when (localStorageVolumeOf(path)) {
        LocalStorageVolume.PRIMARY -> context.getString(AppR.string.local_folder_internal_storage)
        LocalStorageVolume.REMOVABLE ->
            context.getString(AppR.string.local_folder_removable_storage, path.substringAfterLast('/'))
        null -> name
    }
}

/** 给人看的完整位置：`内部存储 › Music › Album`，不把 `/storage/emulated/0` 直接摆出来 */
internal fun localFolderDisplayPath(context: Context, path: String): String {
    if (path == LOCAL_FOLDER_TREE_TOP_PATH || path == LOCAL_FOLDER_OTHER_LOCATIONS) {
        return localFolderDisplayName(context, path, "")
    }
    val volumeRoot = localDirectoryVolumeRoot(path)
    val volumeName = localFolderDisplayName(context, volumeRoot, volumeRoot)
    val inVolume = localDirectoryPathInVolume(path)
    if (inVolume.isEmpty()) return volumeName
    return (sequenceOf(volumeName) + inVolume.splitToSequence('/')).joinToString(LOCAL_FOLDER_PATH_SEPARATOR)
}

/** 目录所在的位置（不含它自己），用在名字已经单独显示的地方；存储卷本身没有上一级，返回 null */
internal fun localFolderParentDisplayPath(context: Context, path: String): String? {
    if (path == LOCAL_FOLDER_TREE_TOP_PATH || path == LOCAL_FOLDER_OTHER_LOCATIONS) return null
    val volumeRoot = localDirectoryVolumeRoot(path)
    if (path == volumeRoot || !path.startsWith(volumeRoot)) return null
    return localFolderDisplayPath(context, path.substringBeforeLast('/'))
}

private const val LOCAL_FOLDER_PATH_SEPARATOR = " › "

/**
 * 专辑、文件夹没有自己的封面，从里面的歌曲取一张
 *
 * 歌手封面已经有一套“先用现成的、没有再读内嵌封面”的解析和缓存，这里把歌曲包成同样的形状直接复用
 */
@Composable
internal fun rememberLocalSongsCoverUrl(key: String, songs: List<SongItem>): String? {
    val unknownArtist = stringResource(CoreCommonR.string.music_unknown_artist)
    val coverSource = remember(key, songs, unknownArtist) {
        // 名字只用来区分缓存；封面只需要前几首，文件夹里可能有上千首
        LocalArtistSummary(name = "$unknownArtist\u001F$key", songs = songs.take(COVER_CANDIDATE_SONGS))
    }
    return rememberLocalArtistDisplayCoverUrl(coverSource)
}

/** 列表里的卡片和详情页头部用同一个键，点进去时封面直接命中缓存，不会先闪一下占位图 */
internal fun localAlbumCoverKey(albumKey: String): String = "album:$albumKey"

internal fun localFolderCoverKey(path: String): String = "folder:$path"

private const val COVER_CANDIDATE_SONGS = 6
