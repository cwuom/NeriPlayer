package moe.ouom.neriplayer.engine.imports

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.bilibili.search.SearchVideoItem
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchRequest
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchSource
import moe.ouom.neriplayer.data.model.lyrics.matching.RankedEditableLyricMatch
import moe.ouom.neriplayer.data.model.music.SongSearchInfo
import moe.ouom.neriplayer.engine.network.TrafficCount
import moe.ouom.neriplayer.engine.network.TrafficSource
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliClient
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.buildBiliSongAlbum
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportDraft
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportEntry
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportOrder
import moe.ouom.neriplayer.platform.playlistimport.enrich.PlaylistImportEnrichSources
import moe.ouom.neriplayer.platform.playlistimport.enrich.PlaylistImportEnricher
import moe.ouom.neriplayer.platform.playlistimport.link.PlaylistImportLink
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchCandidate
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchConfidence
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchResult
import moe.ouom.neriplayer.platform.playlistimport.match.PlaylistImportMatcher
import moe.ouom.neriplayer.platform.playlistimport.match.PlaylistImportSearchSources
import moe.ouom.neriplayer.platform.playlistimport.source.PlaylistImportLinkResolver
import moe.ouom.neriplayer.platform.playlistimport.source.RemoteImportPlaylist
import moe.ouom.neriplayer.platform.playlistimport.text.PlaylistImportMerger
import moe.ouom.neriplayer.platform.playlistimport.text.parsePlaylistImportText
import moe.ouom.neriplayer.platform.search.api.client.QQMusicSearchApi

enum class ImportLineOrder { AUTO, TITLE_FIRST, ARTIST_FIRST }

/** 从文本里认出来的东西，歌单链接还没有展开 */
class ImportDraft internal constructor(internal val source: PlaylistImportDraft) {
    val name: String? get() = source.name
    val titles: List<Pair<String, String>> get() = source.entries.map { it.title to it.artist }
    val links: Int get() = source.links.size
    val duplicates: Int get() = source.duplicateCount
    val truncated: Int get() = source.truncatedCount
    val isTitleFirst: Boolean get() = source.resolvedOrder == PlaylistImportOrder.TITLE_FIRST
    val leadingTitle: String? get() = source.leadingTitle
}

/** 展开所有链接后待匹配的歌 */
class ImportPlan internal constructor(internal val entries: List<PlaylistImportEntry>, val name: String?, val truncated: Int, val failedLinks: Int) {
    val size: Int get() = entries.size
    fun title(index: Int): String = entries[index].title
    fun artist(index: Int): String = entries[index].artist
}

class ImportOption internal constructor(internal val candidate: ImportMatchCandidate, val payload: Any) {
    val score: Int get() = candidate.score
    val isCertain: Boolean get() = candidate.confidence == ImportMatchConfidence.HIGH
    val isDoubtful: Boolean get() = candidate.confidence == ImportMatchConfidence.LOW
}

/** 一首歌的匹配结果，[options] 里把握最大的在最前 */
class ImportMatch internal constructor(internal val entry: PlaylistImportEntry, val options: List<ImportOption>, val selectedByDefault: Boolean) {
    val title: String get() = entry.title
    val artist: String get() = entry.artist
    val raw: String get() = entry.raw
}

/** 用正经的歌名、歌手和封面换掉视频标题和截图 */
class ImportNames(val title: String, val artist: String, val coverUrl: String?)

/** 外部歌单导入：认文本、展开链接、打分和挑选都是安卓那一份规则 */
class PlaylistImporter(private val catalog: ImportCatalog) {
    private val http = TrafficCount.client(TrafficSource.CONTENT).callTimeout(CALL_TIMEOUT_S, TimeUnit.SECONDS).build()
    private val qq = QQMusicSearchApi(http)
    private val bridge = Bridge(catalog, qq)
    private val matcher = PlaylistImportMatcher(bridge)
    private val enricher = PlaylistImportEnricher(bridge)
    private val resolver = PlaylistImportLinkResolver(http, NeteaseClient(bridge), BiliClient(bridge))

    fun read(text: String, order: ImportLineOrder, firstLineIsSong: Boolean): ImportDraft =
        ImportDraft(parsePlaylistImportText(text, PlaylistImportOrder.valueOf(order.name), firstLineIsSong))

    /** 个别链接打不开时照常导入其余的，数量记在 [ImportPlan.failedLinks] */
    suspend fun open(draft: ImportDraft): ImportPlan {
        val merger = PlaylistImportMerger(draft.source.entries)
        var name = draft.name
        var failed = 0
        var missing = 0
        for (link: PlaylistImportLink in draft.source.links) {
            try {
                val playlist = resolver.resolve(link)
                if (name.isNullOrBlank()) name = playlist.name.trim().ifEmpty { null }
                missing += maxOf(0, playlist.declaredCount - playlist.entries.size)
                merger.add(playlist.entries)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                failed++
            }
        }
        return ImportPlan(merger.entries, name, draft.truncated + merger.truncatedCount + missing, failed)
    }

    suspend fun match(plan: ImportPlan, onResult: suspend (index: Int, match: ImportMatch) -> Unit) =
        matcher.match(plan.entries) { index, result -> onResult(index, result.toMatch()) }

    private fun ImportMatchResult.toMatch() = ImportMatch(
        entry, candidates.distinctBy { it.key }.mapNotNull { candidate -> bridge.payload(candidate)?.let { ImportOption(candidate, it) } }, selectedByDefault
    )

    suspend fun names(match: ImportMatch, option: ImportOption): ImportNames? =
        enricher.findMetadata(match.entry, option.candidate)?.let { ImportNames(it.title, it.artist, it.coverUrl) }

    /** 在安卓的歌曲模型和调用方自己的歌曲之间换算 */
    internal class Bridge(private val catalog: ImportCatalog, private val qq: QQMusicSearchApi) : PlaylistImportSearchSources, PlaylistImportEnrichSources {
        private val payloads = java.util.concurrent.ConcurrentHashMap<String, Any>()

        fun payload(candidate: ImportMatchCandidate): Any? = payload(candidate.song)

        fun payload(song: SongItem): Any? = payloads[song.key()]

        suspend fun list(load: suspend ImportCatalog.() -> ImportTrackList?): RemoteImportPlaylist? {
            val list = catalog.load() ?: return null
            val entries = list.tracks.map { track ->
                val song = track.toSongItem()
                PlaylistImportEntry(
                    title = track.title, artist = track.artist, album = track.album, durationMs = track.durationMs,
                    neteaseSongId = track.id.takeIf { track.bvid == null }, biliBvid = track.bvid, resolvedSong = song, raw = track.title
                )
            }
            return RemoteImportPlaylist(name = list.name, entries = entries, declaredCount = maxOf(list.declaredCount, entries.size))
        }

        override suspend fun searchNetease(keyword: String): List<SongItem> = catalog.searchNetease(keyword).map { it.toSongItem() }
        override suspend fun loadNeteaseSongs(ids: List<Long>): List<SongItem> = catalog.neteaseSongs(ids).map { it.toSongItem() }
        override suspend fun loadBiliVideo(bvid: String, page: Int?): SongItem? = catalog.biliVideo(bvid, page)?.toSongItem()

        override suspend fun searchBili(keyword: String): List<SearchVideoItem> = catalog.searchBili(keyword).map { track ->
            track.toSongItem()
            SearchVideoItem(
                aid = track.id, bvid = track.bvid.orEmpty(), titleHtml = track.title, titlePlain = track.title, author = track.artist, mid = 0L,
                coverUrl = track.coverUrl.orEmpty(), durationSec = (track.durationMs / 1000).toInt(), play = track.plays, pubdate = null
            )
        }

        override suspend fun loadQQSong(mid: String): PlaylistImportEntry? {
            val metadata = qq.getSongMetadata(mid)
            val details = metadata.details
            if (details.songName.isBlank()) return null
            return PlaylistImportEntry(
                title = details.songName, artist = details.singer, album = details.album, durationMs = metadata.durationMs,
                qqSongMid = mid, coverUrl = details.coverUrl, raw = details.songName
            )
        }

        override suspend fun searchQQ(keyword: String): List<SongSearchInfo> = qq.search(keyword, page = 1)

        /** 歌词由播放页按歌名现找，不在导入时存一份 */
        override suspend fun matchLyrics(request: EditableLyricMatchRequest, source: EditableLyricMatchSource): List<RankedEditableLyricMatch> = emptyList()

        private fun ImportTrack.toSongItem(): SongItem = SongItem(
            id = id, name = title, artist = artist, albumId = 0L, durationMs = durationMs, coverUrl = coverUrl,
            album = if (bvid == null) album else buildBiliSongAlbum(part, bvid),
            channelId = if (bvid == null) "netease" else "bilibili", audioId = id.toString(), subAudioId = part?.toString()
        ).also { payloads[it.key()] = payload }

        private fun SongItem.key() = "$channelId:$id:${subAudioId.orEmpty()}"
    }

    private companion object {
        const val CALL_TIMEOUT_S = 20L
    }
}
