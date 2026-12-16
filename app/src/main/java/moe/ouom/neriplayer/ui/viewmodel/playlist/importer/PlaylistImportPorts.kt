package moe.ouom.neriplayer.ui.viewmodel.playlist.importer

import android.app.Application
import java.io.IOException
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

/** 一次写入的实际结果：写到了哪张歌单、它现在叫什么、真正新增了哪些歌 */
internal class PlaylistImportSaveOutcome(
    val playlistId: Long,
    val playlistName: String,
    /** true 表示追加到了已有的歌单 */
    val appended: Boolean,
    val addedSongs: List<SongItem>
)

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

    /** 只用来在界面上提示「会追加到已有歌单」，真正写到哪里由 [savePlaylist] 在写入时决定 */
    fun findPlaylistIdByName(name: String): Long?

    /** 有同名歌单就追加（已有的歌不重复添加），没有就新建 */
    suspend fun savePlaylist(name: String, songs: List<SongItem>): PlaylistImportSaveOutcome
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

    override suspend fun savePlaylist(name: String, songs: List<SongItem>): PlaylistImportSaveOutcome {
        // 歌单还没从磁盘读完时列表是空的，这时按名字找一定找不到，会多建出一张同名歌单
        if (!playlists.awaitInitialized()) throw IOException("local playlists unavailable")
        val existingId = findPlaylistIdByName(name)
        if (existingId != null) {
            val added = playlists.addSongsToPlaylistWithResult(existingId, songs).addedSongs
            // 写完再看一眼：歌单在这期间被改了名就报它现在的名字，被删掉了就落到下面新建一张
            val target = playlists.playlists.value.firstOrNull { it.id == existingId }
            if (target != null) return PlaylistImportSaveOutcome(target.id, target.name, appended = true, added)
        }
        // 撞名时仓库会给新歌单加后缀，所以名字以它返回的为准
        val playlist = playlists.createPlaylistWithSongs(name, songs)
        return PlaylistImportSaveOutcome(playlist.id, playlist.name, appended = false, playlist.songs)
    }
}
