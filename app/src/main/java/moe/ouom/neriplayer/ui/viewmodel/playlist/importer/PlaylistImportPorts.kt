package moe.ouom.neriplayer.ui.viewmodel.playlist.importer

import android.app.Application
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.local.playlist.system.SystemLocalPlaylists
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.platform.search.api.client.QQMusicSearchApi
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportClientSources
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportEntry
import moe.ouom.neriplayer.platform.playlistimport.enrich.ImportTrackLyrics
import moe.ouom.neriplayer.platform.playlistimport.enrich.ImportTrackMetadata
import moe.ouom.neriplayer.platform.playlistimport.enrich.PlaylistImportEnricher
import moe.ouom.neriplayer.platform.playlistimport.link.PlaylistImportLink
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchCandidate
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchResult
import moe.ouom.neriplayer.platform.playlistimport.match.PlaylistImportMatcher
import moe.ouom.neriplayer.platform.playlistimport.source.PlaylistImportLinkResolver
import moe.ouom.neriplayer.platform.playlistimport.source.RemoteImportPlaylist

/** 导入流程对外部的全部依赖，测试里换成假的 */
internal interface PlaylistImportPorts {
    val maxPlaylistNameLength: Int

    suspend fun resolveLink(link: PlaylistImportLink): RemoteImportPlaylist

    suspend fun match(
        entries: List<PlaylistImportEntry>,
        onResult: suspend (index: Int, result: ImportMatchResult) -> Unit
    )

    suspend fun findMetadata(entry: PlaylistImportEntry, candidate: ImportMatchCandidate): ImportTrackMetadata?

    suspend fun findLyrics(
        entry: PlaylistImportEntry,
        candidate: ImportMatchCandidate,
        metadata: ImportTrackMetadata?
    ): ImportTrackLyrics?

    fun defaultPlaylistName(): String

    /** 「我喜欢的音乐」「本地文件」这类系统歌单的名字不能占用 */
    fun isReservedPlaylistName(name: String): Boolean

    fun findPlaylistIdByName(name: String): Long?

    /** 返回新歌单的 id 和实际写入的歌曲数 */
    suspend fun createPlaylist(name: String, songs: List<SongItem>): Pair<Long, Int>

    /** 返回实际新增的歌曲数，歌单里已有的不重复添加 */
    suspend fun appendToPlaylist(playlistId: Long, songs: List<SongItem>): Int
}

internal class AppPlaylistImportPorts(private val application: Application) : PlaylistImportPorts {
    private val sources by lazy {
        PlaylistImportClientSources(
            neteaseClient = AppContainer.neteaseClient,
            biliClient = AppContainer.biliClient,
            // 容器里的 QQ 接口包在歌词仓库里不对外暴露，这里只借共享的 OkHttp 另建一个
            qqMusicApi = QQMusicSearchApi(AppContainer.sharedOkHttpClient),
            lyricsMatcher = AppContainer.editableLyricsMatcher
        )
    }
    private val matcher by lazy { PlaylistImportMatcher(sources) }
    private val enricher by lazy { PlaylistImportEnricher(sources) }
    private val linkResolver by lazy {
        PlaylistImportLinkResolver(
            httpClient = AppContainer.sharedOkHttpClient,
            neteaseClient = AppContainer.neteaseClient,
            biliClient = AppContainer.biliClient
        )
    }
    private val playlists by lazy { LocalPlaylistRepository.getInstance(application) }

    override val maxPlaylistNameLength: Int get() = LocalPlaylistRepository.MAX_PLAYLIST_NAME_LENGTH

    override suspend fun resolveLink(link: PlaylistImportLink): RemoteImportPlaylist = linkResolver.resolve(link)

    override suspend fun match(
        entries: List<PlaylistImportEntry>,
        onResult: suspend (index: Int, result: ImportMatchResult) -> Unit
    ) = matcher.match(entries, onResult)

    override suspend fun findMetadata(
        entry: PlaylistImportEntry,
        candidate: ImportMatchCandidate
    ): ImportTrackMetadata? = enricher.findMetadata(entry, candidate)

    override suspend fun findLyrics(
        entry: PlaylistImportEntry,
        candidate: ImportMatchCandidate,
        metadata: ImportTrackMetadata?
    ): ImportTrackLyrics? = enricher.findLyrics(entry, candidate, metadata)

    override fun defaultPlaylistName(): String = application.getString(AppR.string.playlist_import_default_name)

    override fun isReservedPlaylistName(name: String): Boolean {
        return SystemLocalPlaylists.matchesReservedName(name, application)
    }

    override fun findPlaylistIdByName(name: String): Long? {
        return playlists.playlists.value.firstOrNull { it.name.equals(name, ignoreCase = true) }?.id
    }

    override suspend fun createPlaylist(name: String, songs: List<SongItem>): Pair<Long, Int> {
        val playlist = playlists.createPlaylistWithSongs(name, songs)
        return playlist.id to playlist.songs.size
    }

    override suspend fun appendToPlaylist(playlistId: Long, songs: List<SongItem>): Int {
        return playlists.addSongsToPlaylistAndCount(playlistId, songs)
    }
}
