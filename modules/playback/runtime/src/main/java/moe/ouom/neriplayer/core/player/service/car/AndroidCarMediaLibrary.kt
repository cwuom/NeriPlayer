package moe.ouom.neriplayer.core.player.service.car

import android.content.ContentResolver
import android.content.Context
import android.media.MediaDescription
import android.media.browse.MediaBrowser
import android.media.session.MediaSession
import android.net.Uri
import android.os.Bundle
import androidx.annotation.DrawableRes
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.service.car.artwork.CarArtworkProvider
import moe.ouom.neriplayer.core.player.service.car.library.CarLibraryItem
import moe.ouom.neriplayer.core.player.service.car.library.CarLibrarySnapshot
import moe.ouom.neriplayer.core.player.service.car.library.CarLibraryLabels
import moe.ouom.neriplayer.core.player.service.car.library.CarMediaIds
import moe.ouom.neriplayer.core.player.service.car.library.CarMediaLibrary
import moe.ouom.neriplayer.data.history.toSongItem
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.playlist.system.LocalFilesPlaylist
import moe.ouom.neriplayer.data.local.playlist.system.SystemLocalPlaylists
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.displayAlbum
import moe.ouom.neriplayer.data.local.media.displayName
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.locale.LanguageManager

internal fun androidCarMediaLibrary(context: Context): CarMediaLibrary {
    val localizedContext = LanguageManager.applyLanguage(context)
    val labels = CarLibraryLabels(
        root = localizedContext.getString(CoreCommonR.string.app_name),
        queue = localizedContext.getString(CoreCommonR.string.playlist_queue),
        playlists = localizedContext.getString(CoreCommonR.string.library_favorite_tab_playlists),
        history = localizedContext.getString(CoreCommonR.string.recent_title),
        offline = localizedContext.getString(CoreCommonR.string.local_files),
    )
    if (!PlayerDependencies.isInitialized()) return CarMediaLibrary(CarLibrarySnapshot(), labels)
    val playlists = PlayerManager.playlistsFlow.value
    val offline = LocalFilesPlaylist.firstOrNull(playlists, context)?.songs.orEmpty() +
        PlayerDependencies.downloads.downloadedSongs()
    return CarMediaLibrary(CarLibrarySnapshot(
        queue = PlayerManager.currentQueueFlow.value,
        // 系统歌单按当前语言显示，存下来的名字是建歌单那时的语言
        playlists = playlists.map { playlist ->
            SystemLocalPlaylists.displayName(playlist.id, playlist.name, localizedContext)?.let { playlist.copy(name = it) } ?: playlist
        },
        history = PlayerDependencies.repositories.playHistoryRepo.historyFlow.value.map { it.toSongItem() },
        offlineSongs = offline.distinctBy { it.stableKey() },
    ), labels)
}

/** 按说出来的话在自己的曲库里找歌，和车机媒体中心的语音搜索同一套规则。曲库大时要一会儿，不要在主线程上找 */
fun findCarLibrarySongs(context: Context, words: String): List<SongItem> =
    androidCarMediaLibrary(context).resolveSearch(words)?.songs.orEmpty()

internal fun CarLibraryItem.toAndroidMediaItem(context: Context): MediaBrowser.MediaItem {
    return MediaBrowser.MediaItem(
        toMediaDescription(LanguageManager.applyLanguage(context)),
        if (isPlayable) MediaBrowser.MediaItem.FLAG_PLAYABLE else MediaBrowser.MediaItem.FLAG_BROWSABLE,
    )
}

/** 车机把最外层的几栏画成标签，要求单色矢量图 */
@DrawableRes
internal fun carTabIcon(mediaId: String): Int? = when (mediaId) {
    CarMediaIds.QUEUE -> CoreCommonR.drawable.ic_car_tab_queue
    CarMediaIds.PLAYLISTS -> CoreCommonR.drawable.ic_car_tab_playlists
    CarMediaIds.HISTORY -> CoreCommonR.drawable.ic_car_tab_recent
    CarMediaIds.OFFLINE -> CoreCommonR.drawable.ic_car_tab_files
    else -> null
}

private fun carResourceUri(context: Context, @DrawableRes id: Int): Uri = Uri.Builder()
    .scheme(ContentResolver.SCHEME_ANDROID_RESOURCE)
    .authority(context.packageName)
    .appendPath(context.resources.getResourceTypeName(id))
    .appendPath(context.resources.getResourceEntryName(id))
    .build()

private fun CarLibraryItem.toMediaDescription(
    context: Context,
    localAlbumNames: Set<String>? = null
): MediaDescription {
    val builder = MediaDescription.Builder()
        .setMediaId(mediaId)
        .setTitle(title.take(CAR_MEDIA_TEXT_LIMIT))
        .setSubtitle(subtitle?.take(CAR_MEDIA_TEXT_LIMIT))
        .setDescription((song?.displayAlbum(context, localAlbumNames) ?: description)?.take(CAR_MEDIA_TEXT_LIMIT))
        .setExtras(Bundle().apply {
            putInt("android.media.browse.CONTENT_STYLE_PLAYABLE_HINT", 1)
            putInt("android.media.browse.CONTENT_STYLE_BROWSABLE_HINT", 1)
        })
    val tabIcon = carTabIcon(mediaId)
    if (tabIcon != null) builder.setIconUri(carResourceUri(context, tabIcon))
    else coverSong?.let { builder.setIconUri(CarArtworkProvider.uriFor(context, it)) }
    return builder.build()
}

/**
 * 构建车机会话队列。
 *
 * [currentItemTitleOverride] / [currentItemSubtitleOverride] 覆盖队列当前项的标题与副标题,
 * 用来和 session metadata 对齐。
 *
 * AOSP 蓝牙栈的 MediaPlayerWrapper.isMetadataSynced() 会比较队列当前项与当前 metadata,
 * 不一致时不立即下发, 而是等 CALLBACK_TIMEOUT_MS(2 秒), 期间的更新都会被丢弃。
 * 蓝牙歌词下 metadata 的 title 是随进度变化的歌词, 队列项的 title 固定是歌名, 两者不可能一致。
 */
internal fun carMediaSessionQueue(
    context: Context,
    songs: List<SongItem>,
    selectedIndex: Int,
    currentItemTitleOverride: String? = null,
    currentItemSubtitleOverride: String? = null,
): List<MediaSession.QueueItem> {
    val window = carQueueWindow(carQueueEntries(songs), selectedIndex)
    if (window.isEmpty()) return emptyList()
    val localized = LanguageManager.applyLanguage(context)
    val localAlbumNames = LocalFilesPlaylist.candidateNames(localized)
    return window.map { entry ->
        val song = entry.song
        val isCurrent = entry.index == selectedIndex
        val item = CarLibraryItem(
            mediaId = CarMediaIds.song(CarMediaIds.QUEUE, entry.index, song.stableKey()),
            title = if (isCurrent) currentItemTitleOverride ?: song.displayName() else song.displayName(),
            subtitle = if (isCurrent) {
                currentItemSubtitleOverride ?: song.displayArtist()
            } else {
                song.displayArtist()
            },
            description = song.album,
            song = song,
        )
        MediaSession.QueueItem(item.toMediaDescription(localized, localAlbumNames), entry.id)
    }
}

internal fun carBrowserRootId(rootHints: Bundle?, supportedFlags: Int?): String {
    val flags = supportedFlags ?: 0
    if (flags and MediaBrowser.MediaItem.FLAG_BROWSABLE != 0 && flags and MediaBrowser.MediaItem.FLAG_PLAYABLE == 0) {
        return CarMediaIds.ROOT
    }
    return carRequestedBrowserRootId(rootHints)
}

internal fun carRequestedBrowserRootId(rootHints: Bundle?): String = when {
    rootHints?.getBoolean("android.service.media.extra.OFFLINE", false) == true -> CarMediaIds.OFFLINE
    rootHints?.getBoolean("android.service.media.extra.RECENT", false) == true -> CarMediaIds.HISTORY
    else -> CarMediaIds.ROOT
}

private const val CAR_MEDIA_TEXT_LIMIT = 512
