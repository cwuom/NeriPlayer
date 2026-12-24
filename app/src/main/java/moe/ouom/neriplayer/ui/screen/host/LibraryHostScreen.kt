package moe.ouom.neriplayer.ui.screen.host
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
 * File: moe.ouom.neriplayer.ui.screen.host/LibraryHostScreen
 * Created: 2025/1/17
 */

import android.os.Parcelable
import moe.ouom.neriplayer.ui.navigation.HostSceneRenderer
import moe.ouom.neriplayer.ui.navigation.MainTabReselectEffect
import moe.ouom.neriplayer.ui.navigation.MainTabReselectRequests
import moe.ouom.neriplayer.ui.navigation.PassThroughHostSceneRenderer
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import kotlinx.parcelize.Parcelize
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import moe.ouom.neriplayer.ui.screen.artist.NeteaseArtistDetailScreen
import moe.ouom.neriplayer.ui.screen.artist.BiliUploaderDetailScreen
import moe.ouom.neriplayer.ui.screen.artist.YouTubeMusicCreatorNavigationScreen
import moe.ouom.neriplayer.ui.screen.playlist.LocalArtistDetailScreen
import moe.ouom.neriplayer.ui.screen.playlist.HotPlaylistDetailScreen
import moe.ouom.neriplayer.ui.screen.playlist.LocalPlaylistDetailScreen
import moe.ouom.neriplayer.ui.screen.playlist.NeteaseAlbumDetailScreen
import moe.ouom.neriplayer.ui.screen.playlist.NeteaseCloudScreen
import moe.ouom.neriplayer.ui.screen.playlist.NeteasePlaylistDetailScreen
import moe.ouom.neriplayer.ui.screen.playlist.BiliPlaylistDetailScreen
import moe.ouom.neriplayer.ui.screen.playlist.YouTubeMusicPlaylistDetailScreen
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryTab
import moe.ouom.neriplayer.ui.screen.tab.library.LibraryScreen
import moe.ouom.neriplayer.data.model.NeteaseArtistSummary
import moe.ouom.neriplayer.data.model.BiliUploaderSummary
import moe.ouom.neriplayer.data.model.youtube.music.YouTubeMusicCreatorSummary
import moe.ouom.neriplayer.ui.navigation.biliUploaderSourceRoute
import moe.ouom.neriplayer.ui.viewmodel.tab.AlbumSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.PlaylistSummary
import moe.ouom.neriplayer.ui.viewmodel.tab.BiliPlaylist
import moe.ouom.neriplayer.ui.viewmodel.tab.YouTubeMusicPlaylist
import moe.ouom.neriplayer.ui.viewmodel.playlist.BiliVideoItem
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.stats.PlaybackStatsPeriod
import moe.ouom.neriplayer.data.model.bilibili.video.VideoBasicInfo
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.ui.screen.local.LocalLibraryDetailScene
import moe.ouom.neriplayer.data.local.media.displayCoverUrl
import moe.ouom.neriplayer.data.playlist.usage.PlaylistUsageRepository
import moe.ouom.neriplayer.platform.youtube.api.transport.stableYouTubeMusicId
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.ui.effect.glass.AdvancedGlassSceneMotion
import moe.ouom.neriplayer.ui.effect.glass.advancedGlassHostNavigationTransition
import moe.ouom.neriplayer.ui.effect.glass.animateAdvancedGlassSceneMotion
import moe.ouom.neriplayer.ui.navigation.animateMainTabDetailCloseRootRevealFraction
import moe.ouom.neriplayer.ui.navigation.clipMainTabDetailCloseRoot
import moe.ouom.neriplayer.ui.navigation.rememberMainTabSceneRestoredEntry
import moe.ouom.neriplayer.ui.navigation.shouldSuppressRestoredMainTabHostEntry
import moe.ouom.neriplayer.ui.util.SAVED_TYPE_KEY
import moe.ouom.neriplayer.ui.util.toSaveMap
import moe.ouom.neriplayer.platform.subsonic.repository.ServerAlbum as MusicServerAlbum
import moe.ouom.neriplayer.platform.subsonic.repository.ServerArtist as MusicServerArtist
import moe.ouom.neriplayer.mod.audio.ModPlaylist
import moe.ouom.neriplayer.ui.screen.mod.source.ModPlaylistDetailScreen
import moe.ouom.neriplayer.platform.subsonic.repository.ServerCollectionKind
import moe.ouom.neriplayer.ui.screen.server.album.ServerAlbumDetailScreen
import moe.ouom.neriplayer.ui.screen.server.artist.ServerArtistDetailScreen
import moe.ouom.neriplayer.ui.screen.server.artist.serverArtistDetailKey
import moe.ouom.neriplayer.data.model.netease.podcast.NeteasePodcastRadio

@Parcelize
sealed class LibrarySelectedItem : Parcelable {
    internal abstract fun saveState(): Map<String, Any?>

    @Parcelize
    data class Local(val playlistId: Long) : LibrarySelectedItem() {
        override fun saveState() = hashMapOf(SAVED_TYPE_KEY to "local", "playlistId" to playlistId)
    }
    @Parcelize
    data class LocalArtist(val artistName: String) : LibrarySelectedItem() {
        override fun saveState() = hashMapOf(SAVED_TYPE_KEY to "localArtist", "artistName" to artistName)
    }
    /** [anchorSongKey] 是点开时专辑里的一首歌：标签读完后专辑的归类标识可能变，靠它还能找回同一张 */
    @Parcelize
    data class LocalAlbum(val albumKey: String, val anchorSongKey: String? = null) : LibrarySelectedItem() {
        override fun saveState() = hashMapOf(
            SAVED_TYPE_KEY to "localAlbum", "albumKey" to albumKey, "anchorSongKey" to anchorSongKey
        )
    }
    @Parcelize
    data class LocalFolder(val path: String) : LibrarySelectedItem() {
        override fun saveState() = hashMapOf(SAVED_TYPE_KEY to "localFolder", "path" to path)
    }
    /** 扫描结果页；扫描状态在 ViewModel 里，恢复时没有结果就自己退回 */
    @Parcelize
    data object LocalImport : LibrarySelectedItem() {
        override fun saveState() = hashMapOf<String, Any?>(SAVED_TYPE_KEY to "localImport")
    }
    @Parcelize
    data class ServerAlbum(
        val profileId: String,
        val albumId: String,
        val name: String,
        val artist: String,
        val coverUrl: String?,
        val songCount: Int,
        val kind: ServerCollectionKind = ServerCollectionKind.ALBUM
    ) : LibrarySelectedItem() {
        constructor(album: MusicServerAlbum) : this(
            album.profileId, album.id, album.name, album.artist, album.coverUrl, album.songCount, album.kind
        )

        fun summary() = MusicServerAlbum(profileId, albumId, name, artist, coverUrl, songCount, kind)

        override fun saveState() = hashMapOf(
            SAVED_TYPE_KEY to "serverAlbum", "profileId" to profileId, "albumId" to albumId,
            "name" to name, "artist" to artist, "coverUrl" to coverUrl, "songCount" to songCount
        ).apply { if (kind != ServerCollectionKind.ALBUM) put("kind", kind.name) }
    }
    @Parcelize
    data class ServerArtist(
        val profileId: String,
        val artistId: String,
        val name: String,
        val coverUrl: String?,
        val albumCount: Int,
        val fallbackCoverUrl: String? = null
    ) : LibrarySelectedItem() {
        constructor(artist: MusicServerArtist) : this(
            artist.profileId, artist.id, artist.name, artist.coverUrl, artist.albumCount, artist.fallbackCoverUrl
        )

        fun summary() = MusicServerArtist(profileId, artistId, name, coverUrl, albumCount, fallbackCoverUrl)

        override fun saveState() = hashMapOf(
            SAVED_TYPE_KEY to "serverArtist", "profileId" to profileId, "artistId" to artistId,
            "name" to name, "coverUrl" to coverUrl, "albumCount" to albumCount
        ).apply { fallbackCoverUrl?.let { put("fallbackCoverUrl", it) } }
    }
    @Parcelize
    data class ModSongs(
        val modId: String,
        val playlistId: String,
        val title: String,
        val description: String,
        val coverUrl: String?,
        val editable: Boolean
    ) : LibrarySelectedItem() {
        constructor(playlist: ModPlaylist) :
            this(playlist.modId, playlist.id, playlist.title, playlist.description, playlist.coverUrl, playlist.editable)

        fun playlist() = ModPlaylist(modId, playlistId, title, description, coverUrl, editable = editable)

        override fun saveState() = hashMapOf(
            SAVED_TYPE_KEY to "modPlaylist", "modId" to modId, "playlistId" to playlistId,
            "title" to title, "description" to description, "coverUrl" to coverUrl, "editable" to editable
        )
    }
    @Parcelize
    data class Hot(val monthly: Boolean) : LibrarySelectedItem() {
        override fun saveState() = hashMapOf(SAVED_TYPE_KEY to "hot", "monthly" to monthly)
    }
    @Parcelize
    data class Netease(val playlist: PlaylistSummary) : LibrarySelectedItem() {
        override fun saveState() = hashMapOf(SAVED_TYPE_KEY to "netease", "playlist" to playlist.toSaveMap())
    }
    @Parcelize
    data class NeteaseAlbum(val album: AlbumSummary) : LibrarySelectedItem() {
        override fun saveState() = hashMapOf(SAVED_TYPE_KEY to "neteaseAlbum", "album" to album.toSaveMap())
    }
    @Parcelize
    data object NeteaseCloud : LibrarySelectedItem() {
        override fun saveState() = hashMapOf(SAVED_TYPE_KEY to "neteaseCloud")
    }
    @Parcelize
    data object NeteasePodcastDiscover : LibrarySelectedItem() {
        override fun saveState() = hashMapOf(SAVED_TYPE_KEY to "neteasePodcastDiscover")
    }
    @Parcelize
    data class NeteasePodcast(val radio: NeteasePodcastRadio) : LibrarySelectedItem() {
        override fun saveState() = hashMapOf(
            SAVED_TYPE_KEY to "neteasePodcast",
            "radioId" to radio.id,
            "radioName" to radio.name,
            "coverUrl" to radio.coverUrl,
            "creatorName" to radio.creatorName,
            "description" to radio.description,
            "category" to radio.category,
            "programCount" to radio.programCount,
            "subCount" to radio.subCount,
            "playCount" to radio.playCount,
            "rcmdText" to radio.rcmdText
        )
    }
    @Parcelize
    data class NeteaseArtist(val artist: NeteaseArtistSummary) : LibrarySelectedItem() {
        override fun saveState() = hashMapOf(
            SAVED_TYPE_KEY to "neteaseArtist",
            "artistId" to artist.id,
            "artistName" to artist.name
        )
    }
    @Parcelize
    data class NeteaseArtistAlbum(
        val artist: NeteaseArtistSummary,
        val album: AlbumSummary
    ) : LibrarySelectedItem() {
        override fun saveState() = hashMapOf(
            SAVED_TYPE_KEY to "neteaseArtistAlbum",
            "artistId" to artist.id,
            "artistName" to artist.name,
            "album" to album.toSaveMap()
        )
    }
    @Parcelize
    data class Bili(val playlist: BiliPlaylist) : LibrarySelectedItem() {
        override fun saveState() = hashMapOf(SAVED_TYPE_KEY to "bili", "playlist" to playlist.toSaveMap())
    }
    @Parcelize
    data class YouTubeMusic(val playlist: YouTubeMusicPlaylist) : LibrarySelectedItem() {
        override fun saveState() = hashMapOf(SAVED_TYPE_KEY to "ytmusic", "playlist" to playlist.toSaveMap())
    }
    @Parcelize
    data class BiliUploader(val uploader: BiliUploaderSummary) : LibrarySelectedItem() {
        override fun saveState() = hashMapOf(
            SAVED_TYPE_KEY to "biliArtist",
            "mid" to uploader.mid,
            "name" to uploader.name,
            "avatar" to uploader.avatarUrl
        )
    }
    @Parcelize
    data class YouTubeCreator(
        val browseId: String,
        val title: String,
        val subtitle: String,
        val coverUrl: String
    ) : LibrarySelectedItem() {
        fun summary() = YouTubeMusicCreatorSummary(browseId, title, subtitle, coverUrl)

        override fun saveState() = hashMapOf(
            SAVED_TYPE_KEY to "youtubeArtist",
            "browseId" to browseId,
            "title" to title,
            "subtitle" to subtitle,
            "coverUrl" to coverUrl
        )
    }
}

internal data class LibraryNavigationScene(
    val item: LibrarySelectedItem?,
    val navigationDepth: Int
)

private enum class LibraryScrollSource {
    Local,
    Favorite,
    NeteasePlaylist,
    NeteaseAlbum,
    YouTubeMusic,
    Bili
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryHostScreen(
    onSongClick: (List<SongItem>, Int) -> Unit = { _, _ -> },
    onSongClickWithSourceRoute: (List<SongItem>, Int, String?) -> Unit = { songs, index, _ ->
        onSongClick(songs, index)
    },
    onPlayBiliAudioWithSourceRoute: (List<BiliVideoItem>, Int, String?) -> Unit = { videos, index, _ ->
        PlayerManager.playBiliVideoAsAudio(videos, index)
    },
    onPlayBiliPartsWithSourceRoute: (
        VideoBasicInfo,
        Int,
        String,
        String?
    ) -> Unit = { videoInfo, index, coverUrl, _ ->
        PlayerManager.playBiliVideoParts(videoInfo, index, coverUrl)
    },
    neteasePlaylistSourceRoute: (PlaylistSummary) -> String? = { null },
    neteaseAlbumSourceRoute: (AlbumSummary) -> String? = { null },
    biliPlaylistSourceRoute: (BiliPlaylist) -> String? = { null },
    localPlaylistSourceRoute: (Long) -> String? = { null },
    onOpenRecent: () -> Unit,
    onOpenStats: () -> Unit = {},
    reselectRequests: MainTabReselectRequests? = null,
    offlineMode: Boolean = false,
    coherentFeedbackEnabled: Boolean = false,
    renderScene: HostSceneRenderer = PassThroughHostSceneRenderer
) {
    var selected by rememberSaveable(stateSaver = librarySelectedItemSaver) {
        mutableStateOf(null)
    }
    var creatorParents by rememberSaveable(
        stateSaver = listSaver<List<LibrarySelectedItem>, LibrarySelectedItem>(
            save = { it }, restore = { it }
        )
    ) {
        mutableStateOf(emptyList())
    }
    var skipDetailCloseAnimation by rememberSaveable { mutableStateOf(false) }
    var pendingScrollSource by rememberSaveable {
        mutableStateOf<LibraryScrollSource?>(null)
    }
    var pendingListRestoreIndex by rememberSaveable { mutableStateOf<Int?>(null) }
    var pendingListRestoreOffset by rememberSaveable { mutableIntStateOf(0) }
    var pendingTopAppBarHeightOffset by rememberSaveable { mutableFloatStateOf(Float.NaN) }
    var pendingTopAppBarContentOffset by rememberSaveable { mutableFloatStateOf(Float.NaN) }
    // 保存当前选中的标签页类型，避免国际化切换后索引错位；null 时由媒体库打开排序后的第一个
    var selectedTab by rememberSaveable(stateSaver = LibraryTab.Saver) { mutableStateOf<LibraryTab?>(null) }
    val libraryStateHolder = rememberLibraryStateHolder(selected, creatorParents)
    val context = LocalContext.current

    fun openLibrarySelectedItem(item: LibrarySelectedItem) {
        selected = item
    }

    fun closeSelectedDetail() {
        skipDetailCloseAnimation = false
        val parent = creatorParents.lastOrNull()
        if (parent != null) {
            selected = parent
            creatorParents = creatorParents.dropLast(1)
            return
        }
        selected = libraryDetailBackTarget(selected)
    }

    fun openNeteaseArtist(artist: NeteaseArtistSummary) {
        val currentArtist = (selected as? LibrarySelectedItem.NeteaseArtist)?.artist
        if (currentArtist?.id == artist.id) return
        skipDetailCloseAnimation = false
        selected = LibrarySelectedItem.NeteaseArtist(artist)
    }

    fun closeDeletedLocalPlaylist() {
        skipDetailCloseAnimation = true
        selected = null
    }

    LaunchedEffect(selected) {
        if (selected != null) {
            skipDetailCloseAnimation = false
        }
    }

    // 根页面持有分页与各平台列表的选择，回顶交给它判断当前列表
    val libraryRootReselectRequests = remember { MainTabReselectRequests() }
    MainTabReselectEffect(reselectRequests) {
        if (selected != null) {
            skipDetailCloseAnimation = false
            creatorParents = emptyList()
            selected = null
        } else {
            libraryRootReselectRequests.dispatch()
        }
    }

    // 保存各个列表的滚动状态
    val localListSaver: Saver<LazyListState, *> = LazyListState.Saver
    val favoriteListSaver: Saver<LazyListState, *> = LazyListState.Saver
    val neteaseAlbumSaver: Saver<LazyListState, *> = LazyListState.Saver
    val neteaseListSaver: Saver<LazyListState, *> = LazyListState.Saver
    val youtubeMusicListSaver: Saver<LazyListState, *> = LazyListState.Saver
    val biliListSaver: Saver<LazyListState, *> = LazyListState.Saver
    val qqMusicListSaver: Saver<LazyListState, *> = LazyListState.Saver

    val localListState = rememberSaveable(saver = localListSaver) {
        LazyListState(firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 0)
    }
    val favoriteListState = rememberSaveable(saver = favoriteListSaver) {
        LazyListState(firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 0)
    }
    val neteaseListState = rememberSaveable(saver = neteaseListSaver) {
        LazyListState(firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 0)
    }
    val podcastListState = rememberSaveable(saver = neteaseListSaver) {
        LazyListState(firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 0)
    }
    val neteaseAlbumState = rememberSaveable(saver = neteaseAlbumSaver) {
        LazyListState(firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 0)
    }
    val youtubeMusicListState = rememberSaveable(saver = youtubeMusicListSaver) {
        LazyListState(firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 0)
    }
    val biliListState = rememberSaveable(saver = biliListSaver) {
        LazyListState(firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 0)
    }
    val qqMusicListState = rememberSaveable(saver = qqMusicListSaver) {
        LazyListState(firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 0)
    }
    val topAppBarState = rememberTopAppBarState()
    fun listStateFor(source: LibraryScrollSource): LazyListState = when (source) {
        LibraryScrollSource.Local -> localListState
        LibraryScrollSource.Favorite -> favoriteListState
        LibraryScrollSource.NeteasePlaylist -> neteaseListState
        LibraryScrollSource.NeteaseAlbum -> neteaseAlbumState
        LibraryScrollSource.YouTubeMusic -> youtubeMusicListState
        LibraryScrollSource.Bili -> biliListState
    }

    fun captureLibraryScrollPosition(source: LibraryScrollSource) {
        val position = listStateFor(source).captureHostScrollPosition()
        pendingScrollSource = source
        pendingListRestoreIndex = position.index
        pendingListRestoreOffset = position.offset
        pendingTopAppBarHeightOffset = topAppBarState.heightOffset
        pendingTopAppBarContentOffset = topAppBarState.contentOffset
    }

    fun sourceForFavoriteAwareDestination(
        regularSource: LibraryScrollSource
    ): LibraryScrollSource = if (selectedTab == LibraryTab.FAVORITE) {
        LibraryScrollSource.Favorite
    } else {
        regularSource
    }

    val navigationTransition = rememberHostPredictiveBackTransition(
        targetState = libraryNavigationScene(selected, creatorParents),
        backEnabled = selected != null,
        backTargetState = resolveLibraryBackScene(selected, creatorParents),
        onBack = { closeSelectedDetail() },
        label = "library_host_switch"
    )

    LaunchedEffect(
        selected,
        pendingScrollSource,
        pendingListRestoreIndex
    ) {
        val source = pendingScrollSource ?: return@LaunchedEffect
        val restoreIndex = pendingListRestoreIndex ?: return@LaunchedEffect
        if (selected != null) return@LaunchedEffect
        listStateFor(source).restoreHostScrollPosition(
            HostScrollPosition(
                index = restoreIndex,
                offset = pendingListRestoreOffset
            )
        )
        if (!pendingTopAppBarHeightOffset.isNaN()) {
            topAppBarState.heightOffset = pendingTopAppBarHeightOffset
        }
        if (!pendingTopAppBarContentOffset.isNaN()) {
            topAppBarState.contentOffset = pendingTopAppBarContentOffset
        }
        pendingScrollSource = null
        pendingListRestoreIndex = null
        pendingListRestoreOffset = 0
        pendingTopAppBarHeightOffset = Float.NaN
        pendingTopAppBarContentOffset = Float.NaN
    }
    val suppressRestoredSceneEntry = rememberMainTabSceneRestoredEntry()
    val detailCloseRootRevealFraction =
        navigationTransition.animateMainTabDetailCloseRootRevealFraction(
            navigationDepth = { item -> item.navigationDepth },
            label = "library_host_detail_close"
        )

    Surface(modifier = Modifier.fillMaxSize(), color = Color.Transparent) {
        navigationTransition.AnimatedContent(
            modifier = Modifier.fillMaxSize(),
            contentKey = { scene ->
                when (val item = scene.item) {
                    is LibrarySelectedItem.NeteaseArtist -> "netease_artist_${item.artist.id}"
                    is LibrarySelectedItem.YouTubeCreator -> youtubeMusicCreatorDetailStateKey(item.summary())
                    is LibrarySelectedItem.BiliUploader -> "bili_uploader_${item.uploader.mid}"
                    is LibrarySelectedItem.ServerArtist -> serverArtistDetailKey(item.summary())
                    else -> item
                }
            },
            transitionSpec = {
                if (
                    shouldSuppressRestoredMainTabHostEntry(
                        restoredEntry = suppressRestoredSceneEntry,
                        initialDepth = initialState.navigationDepth,
                        targetDepth = targetState.navigationDepth
                    )
                ) {
                    EnterTransition.None togetherWith ExitTransition.None
                } else if (targetState.item == null && skipDetailCloseAnimation) {
                    EnterTransition.None togetherWith ExitTransition.None
                } else {
                    advancedGlassHostNavigationTransition(
                        forward = targetState.navigationDepth > initialState.navigationDepth,
                        coherentFeedbackEnabled = coherentFeedbackEnabled,
                        targetContentZIndex = targetState.navigationDepth.toFloat()
                    )
                }.using(SizeTransform(clip = true))
            }
        ) { scene ->
            val current = scene.item
            val suppressRestoredSceneMotion = shouldSuppressRestoredMainTabHostEntry(
                restoredEntry = suppressRestoredSceneEntry,
                initialDepth = navigationTransition.currentState.navigationDepth,
                targetDepth = navigationTransition.targetState.navigationDepth
            )
            val sceneMotion = if (suppressRestoredSceneMotion) {
                AdvancedGlassSceneMotion.None
            } else {
                navigationTransition.animateAdvancedGlassSceneMotion(
                    sceneState = scene,
                    coherentFeedbackEnabled = coherentFeedbackEnabled,
                    navigationDepth = { item -> item.navigationDepth },
                    label = "library_host_scene"
                )
            }
            renderScene(sceneMotion, scene.navigationDepth) {
                Box(modifier = Modifier.fillMaxSize()) {
                    if (current == null) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .clipMainTabDetailCloseRoot(
                                    detailCloseRootRevealFraction
                                )
                        ) {
                            libraryStateHolder.SaveableStateProvider("library_screen") {
                                LibraryBrowserProviders({ item ->
                                    captureLibraryScrollPosition(LibraryScrollSource.Local)
                                    openLibrarySelectedItem(item)
                                }) {
                                val podcastCallbacks = libraryPodcastCallbacks(
                                    hasSelectedDetail = { selected != null },
                                    captureScroll = {
                                        captureLibraryScrollPosition(
                                            sourceForFavoriteAwareDestination(LibraryScrollSource.NeteasePlaylist)
                                        )
                                    },
                                    open = ::openLibrarySelectedItem
                                )
                                LibraryScreen(
                            initialTab = selectedTab,
                            onTabChange = { selectedTab = it },
                            onServerAlbumClick = { album ->
                                skipDetailCloseAnimation = false
                                openLibrarySelectedItem(LibrarySelectedItem.ServerAlbum(album))
                            },
                            onServerArtistClick = { artist ->
                                skipDetailCloseAnimation = false
                                openLibrarySelectedItem(LibrarySelectedItem.ServerArtist(artist))
                            },
                            localListState = localListState,
                            favoriteListState = favoriteListState,
                            neteaseAlbumState = neteaseAlbumState,
                            neteaseListState = neteaseListState,
                            podcastListState = podcastListState,
                            youtubeMusicListState = youtubeMusicListState,
                            biliListState = biliListState,
                            qqMusicListState = qqMusicListState,
                            topAppBarState = topAppBarState,
                            reselectRequests = libraryRootReselectRequests,
                            offlineMode = offlineMode,
                            onLocalPlaylistClick = { playlist ->
                                skipDetailCloseAnimation = false
                                captureLibraryScrollPosition(LibraryScrollSource.Local)
                                openLibrarySelectedItem(LibrarySelectedItem.Local(playlist.id))
                                recordLocalPlaylistOpen(context, playlist)
                            },
                            onLocalArtistClick = { artist ->
                                skipDetailCloseAnimation = false
                                captureLibraryScrollPosition(LibraryScrollSource.Local)
                                openLibrarySelectedItem(LibrarySelectedItem.LocalArtist(artist.name))
                                recordLocalArtistOpen(context, artist)
                            },
                            onHotPlaylistClick = { period ->
                                skipDetailCloseAnimation = false
                                captureLibraryScrollPosition(LibraryScrollSource.Favorite)
                                openLibrarySelectedItem(
                                    LibrarySelectedItem.Hot(
                                        monthly = period == PlaybackStatsPeriod.MONTH
                                    )
                                )
                            },
                            onNeteasePlaylistClick = { playlist ->
                                if (selected != null) return@LibraryScreen
                                skipDetailCloseAnimation = false
                                captureLibraryScrollPosition(
                                    sourceForFavoriteAwareDestination(
                                        LibraryScrollSource.NeteasePlaylist
                                    )
                                )
                                openLibrarySelectedItem(LibrarySelectedItem.Netease(playlist))
                                AppContainer.launchBackgroundIo {
                                    AppContainer.playlistUsageRepo.recordOpen(
                                        id = playlist.id,
                                        name = playlist.name,
                                        picUrl = playlist.picUrl,
                                        trackCount = playlist.trackCount,
                                        source = "netease"
                                    )
                                }
                            },
                            onNeteaseCloudClick = {
                                skipDetailCloseAnimation = false
                                captureLibraryScrollPosition(
                                    sourceForFavoriteAwareDestination(
                                        LibraryScrollSource.NeteasePlaylist
                                    )
                                )
                                openLibrarySelectedItem(LibrarySelectedItem.NeteaseCloud)
                            },
                            onNeteaseAlbumClick = { album ->
                                if (selected != null) return@LibraryScreen
                                skipDetailCloseAnimation = false
                                captureLibraryScrollPosition(
                                    sourceForFavoriteAwareDestination(
                                        LibraryScrollSource.NeteaseAlbum
                                    )
                                )
                                openLibrarySelectedItem(LibrarySelectedItem.NeteaseAlbum(album))
                                AppContainer.launchBackgroundIo {
                                    AppContainer.playlistUsageRepo.recordOpen(
                                        id = album.id,
                                        name = album.name,
                                        picUrl = album.picUrl,
                                        trackCount = album.size,
                                        source = "neteaseAlbum"
                                    )
                                }
                            },
                            onNeteasePodcastClick = podcastCallbacks.first,
                            onNeteasePodcastDiscoverClick = podcastCallbacks.second,
                            onSongClick = { songs, index ->
                                onSongClickWithSourceRoute(songs, index, null)
                            },
                            onNeteaseArtistClick = { artist ->
                                captureLibraryScrollPosition(LibraryScrollSource.Favorite)
                                openNeteaseArtist(artist)
                            },
                            onBiliUploaderClick = { uploader ->
                                captureLibraryScrollPosition(LibraryScrollSource.Favorite)
                                openLibrarySelectedItem(LibrarySelectedItem.BiliUploader(uploader))
                            },
                            onYouTubeMusicCreatorClick = { creator ->
                                captureLibraryScrollPosition(LibraryScrollSource.Favorite)
                                openLibrarySelectedItem(
                                    LibrarySelectedItem.YouTubeCreator(
                                        creator.browseId, creator.title, creator.subtitle, creator.coverUrl
                                    )
                                )
                            },
                            onYouTubeMusicPlaylistClick = { playlist ->
                                skipDetailCloseAnimation = false
                                captureLibraryScrollPosition(
                                    sourceForFavoriteAwareDestination(
                                        LibraryScrollSource.YouTubeMusic
                                    )
                                )
                                openLibrarySelectedItem(LibrarySelectedItem.YouTubeMusic(playlist))
                                AppContainer.launchBackgroundIo {
                                    AppContainer.playlistUsageRepo.recordOpen(
                                        id = stableYouTubeMusicId(
                                            playlist.playlistId.ifBlank { playlist.browseId }
                                        ),
                                        name = playlist.title,
                                        picUrl = playlist.coverUrl,
                                        trackCount = playlist.trackCount,
                                        source = "youtubeMusic",
                                        browseId = playlist.browseId,
                                        playlistId = playlist.playlistId
                                    )
                                }
                            },
                            onBiliWatchLaterClick = { playlist ->
                                skipDetailCloseAnimation = false
                                captureLibraryScrollPosition(
                                    sourceForFavoriteAwareDestination(LibraryScrollSource.Bili)
                                )
                                openLibrarySelectedItem(LibrarySelectedItem.Bili(playlist))
                            },
                            onBiliPlaylistClick = { playlist ->
                                skipDetailCloseAnimation = false
                                captureLibraryScrollPosition(
                                    sourceForFavoriteAwareDestination(LibraryScrollSource.Bili)
                                )
                                openLibrarySelectedItem(LibrarySelectedItem.Bili(playlist))
                                AppContainer.launchBackgroundIo {
                                    AppContainer.playlistUsageRepo.recordOpen(
                                        id = playlist.mediaId,
                                        name = playlist.title,
                                        picUrl = playlist.coverUrl,
                                        trackCount = playlist.count,
                                        source = "bili",
                                        mid = playlist.mid,
                                        fid = playlist.fid,
                                        subtype = playlist.kind.name,
                                        subtitle = playlist.subtitle
                                    )
                                }
                            },
                            onOpenRecent = onOpenRecent,
                            onOpenStats = onOpenStats
                        )
                                }
                        }
                        }
                    } else {
                        when (current) {
                        is LibrarySelectedItem.Local -> {
                            LocalPlaylistDetailScreen(
                                playlistId = current.playlistId,
                                onBack = { closeSelectedDetail() },
                                onDeleted = { closeDeletedLocalPlaylist() },
                                onSongClick = { songs, index ->
                                    onSongClickWithSourceRoute(
                                        songs,
                                        index,
                                        localPlaylistSourceRoute(current.playlistId)
                                    )
                                },
                                offlineMode = offlineMode,
                                onPlayBiliParts = { info, index, coverUrl ->
                                    onPlayBiliPartsWithSourceRoute(
                                        info, index, coverUrl, localPlaylistSourceRoute(current.playlistId)
                                    )
                                }
                            )
                        }

                        is LibrarySelectedItem.LocalArtist -> {
                            LocalArtistDetailScreen(
                                artistName = current.artistName,
                                onBack = { closeSelectedDetail() },
                                onSongClick = onSongClick,
                                offlineMode = offlineMode
                            )
                        }

                        is LibrarySelectedItem.LocalAlbum, is LibrarySelectedItem.LocalFolder, LibrarySelectedItem.LocalImport ->
                            libraryStateHolder.SaveableStateProvider(scene.localLibraryStateKey().orEmpty()) {
                                LocalLibraryDetailScene(
                                    item = current, onBack = { closeSelectedDetail() }, onSongClick = onSongClick, offlineMode = offlineMode,
                                    onOpen = { next -> creatorParents = creatorParents + current; openLibrarySelectedItem(next) },
                                    onNavigateUpTo = { creatorParents = libraryParentsAfterNavigatingUp(creatorParents, it); openLibrarySelectedItem(it) }
                                )
                            }

                        is LibrarySelectedItem.ServerAlbum ->
                            ServerAlbumDetailScreen(current.summary(), { closeSelectedDetail() }, onSongClick, offlineMode)

                        is LibrarySelectedItem.ModSongs ->
                            ModPlaylistDetailScreen(current.playlist(), { closeSelectedDetail() }, onSongClick, offlineMode)

                        is LibrarySelectedItem.ServerArtist -> {
                            libraryStateHolder.SaveableStateProvider(serverArtistDetailKey(current.summary())) {
                                ServerArtistDetailScreen(
                                    artist = current.summary(),
                                    onBack = { closeSelectedDetail() },
                                    onAlbumClick = { album ->
                                        creatorParents = creatorParents + current
                                        openLibrarySelectedItem(LibrarySelectedItem.ServerAlbum(album))
                                    },
                                    onArtistClick = { artist ->
                                        creatorParents = creatorParents + current
                                        openLibrarySelectedItem(LibrarySelectedItem.ServerArtist(artist))
                                    },
                                    offlineMode = offlineMode
                                )
                            }
                        }

                        is LibrarySelectedItem.Hot -> {
                            HotPlaylistDetailScreen(
                                period = current.period(),
                                onBack = { closeSelectedDetail() },
                                onSongClick = onSongClick,
                                offlineMode = offlineMode
                            )
                        }

                        is LibrarySelectedItem.NeteaseAlbum -> {
                            NeteaseAlbumDetailScreen(
                                onBack = { selected = null },
                                onSongClick = { songs, index ->
                                    onSongClickWithSourceRoute(
                                        songs,
                                        index,
                                        neteaseAlbumSourceRoute(current.album)
                                    )
                                },
                                album = current.album,
                                offlineMode = offlineMode
                            )
                        }

                        is LibrarySelectedItem.NeteaseCloud -> {
                            NeteaseCloudScreen(
                                onBack = { selected = null },
                                onSongClick = { songs, index ->
                                    onSongClickWithSourceRoute(songs, index, null)
                                },
                                offlineMode = offlineMode
                            )
                        }

                        is LibrarySelectedItem.NeteasePodcastDiscover,
                        is LibrarySelectedItem.NeteasePodcast -> LibraryPodcastScene(
                            item = current,
                            onBack = { closeSelectedDetail() },
                            onSongClick = onSongClickWithSourceRoute,
                            openRadio = { radio ->
                                if (current is LibrarySelectedItem.NeteasePodcastDiscover) {
                                    creatorParents = creatorParents + current
                                }
                                openLibrarySelectedItem(LibrarySelectedItem.NeteasePodcast(radio))
                            },
                            offlineMode = offlineMode
                        )

                        is LibrarySelectedItem.Netease -> {
                            NeteasePlaylistDetailScreen(
                                playlist = current.playlist,
                                onBack = { selected = null },
                                onSongClick = { songs, index ->
                                    onSongClickWithSourceRoute(
                                        songs,
                                        index,
                                        neteasePlaylistSourceRoute(current.playlist)
                                    )
                                },
                                offlineMode = offlineMode
                            )
                        }

                        is LibrarySelectedItem.NeteaseArtist -> {
                            libraryStateHolder.SaveableStateProvider(
                                "netease_artist_${current.artist.id}"
                            ) {
                                NeteaseArtistDetailScreen(
                                    artist = current.artist,
                                    onBack = { selected = null },
                                    onSongClick = onSongClick,
                                    offlineMode = offlineMode,
                                    onAlbumClick = { album ->
                                        if (selected != current) return@NeteaseArtistDetailScreen
                                        openLibrarySelectedItem(
                                            LibrarySelectedItem.NeteaseArtistAlbum(
                                                current.artist,
                                                album
                                            )
                                        )
                                    }
                                )
                            }
                        }

                        is LibrarySelectedItem.NeteaseArtistAlbum -> {
                            NeteaseAlbumDetailScreen(
                                onBack = {
                                    selected = LibrarySelectedItem.NeteaseArtist(current.artist)
                                },
                                onSongClick = { songs, index ->
                                    onSongClickWithSourceRoute(
                                        songs,
                                        index,
                                        neteaseAlbumSourceRoute(current.album)
                                    )
                                },
                                album = current.album,
                                offlineMode = offlineMode
                            )
                        }

                        is LibrarySelectedItem.YouTubeMusic -> {
                            YouTubeMusicPlaylistDetailScreen(
                                playlist = current.playlist,
                                onBack = { closeSelectedDetail() },
                                onSongClick = onSongClick,
                                offlineMode = offlineMode
                            )
                        }
                        is LibrarySelectedItem.YouTubeCreator -> {
                            libraryStateHolder.SaveableStateProvider(
                                key = youtubeMusicCreatorDetailStateKey(current.summary())
                            ) {
                                YouTubeMusicCreatorNavigationScreen(
                                    creator = current.summary(),
                                    onBack = { closeSelectedDetail() },
                                    onSongClick = onSongClick,
                                    onPlaylistClick = { playlist ->
                                        creatorParents = creatorParents + current
                                        openLibrarySelectedItem(LibrarySelectedItem.YouTubeMusic(playlist))
                                    },
                                    onCreatorClick = { creator ->
                                        if (creator.browseId != current.browseId) {
                                            creatorParents = creatorParents + current
                                            openLibrarySelectedItem(
                                                LibrarySelectedItem.YouTubeCreator(
                                                    creator.browseId, creator.title, creator.subtitle, creator.coverUrl
                                                )
                                            )
                                        }
                                    },
                                    offlineMode = offlineMode
                                )
                            }
                        }
                        is LibrarySelectedItem.BiliUploader -> {
                            libraryStateHolder.SaveableStateProvider(
                                "bili_uploader_${current.uploader.mid}"
                            ) {
                                BiliUploaderDetailScreen(
                                    uploader = current.uploader,
                                    onBack = { closeSelectedDetail() },
                                    onPlayAudio = { videos, index ->
                                        onPlayBiliAudioWithSourceRoute(
                                            videos, index, biliUploaderSourceRoute(current.uploader)
                                        )
                                    },
                                    onPlayParts = { videoInfo, index, coverUrl ->
                                        onPlayBiliPartsWithSourceRoute(
                                            videoInfo, index, coverUrl, biliUploaderSourceRoute(current.uploader)
                                        )
                                    },
                                    onContentClick = { playlist ->
                                        creatorParents = creatorParents + current
                                        openLibrarySelectedItem(LibrarySelectedItem.Bili(playlist))
                                    },
                                    offlineMode = offlineMode
                                )
                            }
                        }

                        is LibrarySelectedItem.Bili -> {
                            BiliPlaylistDetailScreen(
                                playlist = current.playlist,
                                onBack = { closeSelectedDetail() },
                                onPlayAudio = { videos, index ->
                                    onPlayBiliAudioWithSourceRoute(
                                        videos,
                                        index,
                                        biliPlaylistSourceRoute(current.playlist)
                                    )
                                },
                                    onPlayParts = { videoInfo, index, coverUrl ->
                                        onPlayBiliPartsWithSourceRoute(
                                        videoInfo,
                                        index,
                                        coverUrl,
                                            biliPlaylistSourceRoute(current.playlist)
                                        )
                                    },
                                    offlineMode = offlineMode
                                )
                        }
                        }
                    }
                }
            }
        }
    }
}
