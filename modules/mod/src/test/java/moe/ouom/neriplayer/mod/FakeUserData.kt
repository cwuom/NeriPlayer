package moe.ouom.neriplayer.mod

import java.io.IOException
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.broker.ModLibraryPlaylist
import moe.ouom.neriplayer.mod.broker.ModLyrics
import moe.ouom.neriplayer.mod.broker.data.ModCollection
import moe.ouom.neriplayer.mod.broker.data.ModCollectionKind
import moe.ouom.neriplayer.mod.broker.data.ModConsent
import moe.ouom.neriplayer.mod.broker.data.ModConsentRequest
import moe.ouom.neriplayer.mod.broker.data.ModDownload
import moe.ouom.neriplayer.mod.broker.data.ModDownloadPage
import moe.ouom.neriplayer.mod.broker.data.ModDownloads
import moe.ouom.neriplayer.mod.broker.data.ModHistory
import moe.ouom.neriplayer.mod.broker.data.ModHistoryQuery
import moe.ouom.neriplayer.mod.broker.data.ModHistorySummary
import moe.ouom.neriplayer.mod.broker.data.ModLibraryEdits
import moe.ouom.neriplayer.mod.broker.data.ModPlatformShelves
import moe.ouom.neriplayer.mod.broker.data.ModPlayedDay
import moe.ouom.neriplayer.mod.broker.data.ModPlayedGroup
import moe.ouom.neriplayer.mod.broker.data.ModPlayedSong
import moe.ouom.neriplayer.mod.broker.data.ModPlays
import moe.ouom.neriplayer.mod.broker.data.ModSavedCollections
import moe.ouom.neriplayer.mod.broker.data.ModUserData

/** 收听记录、下载、收藏和平台内容的替身。改动记进 [calls]，[agrees] 决定用户同不同意 */
internal class FakeUserData(private val calls: MutableList<String>, private val agrees: () -> Boolean) {
    val asked = CopyOnWriteArrayList<ModConsentRequest>()
    val queries = CopyOnWriteArrayList<ModHistoryQuery>()
    val heard = List(5) { song(100L + it, "听过 $it") }
    val files = CopyOnWriteArrayList(List(5) { song(200L + it, "下载 $it") })
    val saved = CopyOnWriteArrayList(
        listOf(
            ModCollection("netease", ModCollectionKind.Playlist, "9", "别人的歌单", "某人", 2, "https://p/9.jpg", 1_000L),
            ModCollection("youtube", ModCollectionKind.Artist, "UC1", "歌手", savedAt = 2_000L)
        )
    )

    fun song(id: Long, name: String) =
        SongItem(id, name, "歌手", "专辑", 0, 200_000, "https://c/$id.jpg", channelId = "netease", audioId = "$id")

    private val history = object : ModHistory {
        override suspend fun summary(query: ModHistoryQuery) = ModHistorySummary(
            5, 1, 1, 15, 3_000_000, 4, 1_000L, List(7) { it * 10L }, List(24) { it * 5L }, undated = true
        ).also { queries += query }
        override suspend fun records(query: ModHistoryQuery) =
            page(query) { index, song -> ModPlayedSong(song, plays(index), LocalDate.of(2026, 3, 20).minusDays(index.toLong()).toString()) }
        override suspend fun songs(query: ModHistoryQuery) = page(query) { index, song -> ModPlayedSong(song, plays(index)) }
        override suspend fun artists(query: ModHistoryQuery) =
            page(query) { index, song -> ModPlayedGroup(song.artist, 2, plays(index).count, 1_000, "file:///sdcard/a.jpg") }
        override suspend fun albums(query: ModHistoryQuery) =
            page(query) { index, song -> ModPlayedGroup(song.album, 2, plays(index).count, 1_000, song.coverUrl) }
        override suspend fun days(query: ModHistoryQuery) = page(query) { index, _ -> ModPlayedDay("2026-03-${20 - index}", 1, 2, 3) }
        override suspend fun of(songs: List<SongItem>) =
            songs.map { song -> heard.indexOfFirst { it.id == song.id }.takeIf { it >= 0 }?.let(::plays) }

        private fun plays(index: Int) = ModPlays(9L - index, 1_000L * (9 - index), 0L, 2_000L + index)
        private fun <T> page(query: ModHistoryQuery, describe: (Int, SongItem) -> T): List<T> {
            queries += query
            return heard.mapIndexed(describe).drop(query.after).take(query.limit)
        }
    }

    private val downloads = object : ModDownloads {
        override suspend fun list(query: String, after: Int, limit: Int): ModDownloadPage {
            val found = files.filter { query in it.name }
            return ModDownloadPage(found.drop(after).take(limit).map { ModDownload(it, 10, "flac", 5) }, found.size, found.size * 10L)
        }
        override suspend fun has(songs: List<SongItem>) = songs.map { song -> files.any { it.id == song.id } }
        override suspend fun start(songs: List<SongItem>) = songs.size.also { calls += "download:${names(songs)}" }
        override suspend fun delete(songs: List<SongItem>): Int {
            calls += "deleteFiles:${names(songs)}"
            files.removeAll { file -> songs.any { it.id == file.id } }
            return songs.size
        }
    }

    private val playlists = object : ModLibraryEdits {
        override suspend fun own(playlistId: Long): ModLibraryPlaylist {
            if (playlistId == 1L) throw IOException("this one belongs to the app")
            return ModLibraryPlaylist(playlistId, "歌单 $playlistId", 3, favorites = false)
        }
        override suspend fun rename(playlistId: Long, title: String) = title.take(10).also { calls += "rename:$playlistId:$title" }
        override suspend fun reorder(playlistId: Long, songs: List<SongItem>) { calls += "reorder:$playlistId:${names(songs)}" }
        override suspend fun delete(playlistId: Long) { calls += "deletePlaylist:$playlistId" }
    }

    private val collections = object : ModSavedCollections {
        override suspend fun all() = saved.toList()
        override suspend fun songs(item: ModCollection) =
            if (saved.any(item::sameAs)) heard.take(2) else throw IOException("${item.id} is not saved")
        override suspend fun save(item: ModCollection, songs: List<SongItem>) {
            calls += "save:${item.platform}:${item.kind.id}:${item.id}:${item.title}:${songs.size}"
            saved += item
        }
        override suspend fun remove(item: ModCollection) {
            calls += "unsave:${item.platform}:${item.kind.id}:${item.id}"
            saved.removeAll(item::sameAs)
        }
    }

    private val shelves = object : ModPlatformShelves {
        override suspend fun offers(platform: String) = listOf("playlists", "daily", "lyrics")
        override suspend fun collections(platform: String, what: String) =
            if (what == "playlists") listOf(ModCollection(platform, ModCollectionKind.Playlist, "season:3", "合集", "某人", 5, "http://c/3.jpg"))
            else throw IOException("$platform has no $what to list")
        override suspend fun tracks(platform: String, what: String) = heard.take(3)
        override suspend fun songs(item: ModCollection) = heard.take(4)
        override suspend fun song(platform: String, id: String) = heard.firstOrNull { "${it.id}" == id }
        override suspend fun lyrics(platform: String, id: String) = if (id == "100") ModLyrics("[00:01.00]词", "[00:01.00]lyric", null) else null
    }

    val all = ModUserData(
        history, downloads, playlists, collections, shelves, ModConsent { _, request -> agrees().also { asked += request } }
    )

    private fun names(songs: List<SongItem>) = songs.joinToString(",") { it.name }
}
