package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.stableKey
import moe.ouom.neriplayer.data.model.sync.SyncFavoritePlaylist
import moe.ouom.neriplayer.data.model.sync.SyncPlaybackStatBucket
import moe.ouom.neriplayer.data.model.sync.SyncPlaylistSongDeletion
import moe.ouom.neriplayer.data.model.sync.SyncRecentPlay
import moe.ouom.neriplayer.data.model.sync.SyncRecentPlayDeletion
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.model.sync.SyncTrackStat
import moe.ouom.neriplayer.data.sync.engine.SyncEngine
import moe.ouom.neriplayer.data.sync.engine.SyncFailure
import moe.ouom.neriplayer.data.sync.engine.SyncProblem
import moe.ouom.neriplayer.data.sync.identity.stableKey
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncDataset
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncPlaybackCursor
import moe.ouom.neriplayer.data.sync.store.SyncSecrets
import moe.ouom.neriplayer.kmp.library.CollectionStore
import moe.ouom.neriplayer.kmp.library.Database
import moe.ouom.neriplayer.kmp.library.LibraryContext
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.library.LibrarySync
import moe.ouom.neriplayer.kmp.library.ListeningStore
import moe.ouom.neriplayer.kmp.library.createDatabaseDispatcher
import moe.ouom.neriplayer.kmp.library.createSqliteDriver
import moe.ouom.neriplayer.kmp.library.unpack
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.playback.ListeningSession

/** 一台设备上的整套曲库 */
internal class Device(name: String, clock: () -> Long) {
    private val folder = temporaryDatabasePath() + "-files"
    val context = LibraryContext(Database(temporaryDatabasePath(), createSqliteDriver(), createDatabaseDispatcher()), clock)
    val library = LibraryStore(context)
    val listening = ListeningStore(context)
    val collections = CollectionStore(context)
    val sync = LibrarySync(context, SyncEngine.datasetStore("$folder/cache"), name)
    val engine = SyncEngine("$folder/state", "$folder/cache", object : SyncSecrets {
        private val values = HashMap<String, String>()
        override fun read(name: String): String? = values[name]
        override fun write(name: String, value: String?) { if (value == null) values.remove(name) else values[name] = value }
    }, sync)

    suspend fun names() = library.playlists().filterNot { it.isLocalFiles }.map { it.name }
    suspend fun songsOf(playlist: String) = library.playlistSongs(library.playlists().single { it.name == playlist }.id).map { it.id }
}

class LibrarySyncTest {
    private var time = 1_790_000_000_000L
    private val clock = { time++ }

    @Test
    fun snapshotWrittenToAnEmptyLibraryGivesTheSameContent() = runTest {
        val phone = Device("手机", clock).also { it.fill() }
        val tablet = Device("平板", clock).also { it.library.ensureFavorites() }
        phone.sync.snapshot().use { assertTrue(tablet.sync.apply(it, true, tablet.sync.mutationVersion())) }
        tablet.assertFilled()
    }

    @Test
    fun changesMadeDuringTheMergeAreNotOverwritten() = runTest {
        val phone = Device("手机", clock).also { it.fill() }
        val tablet = Device("平板", clock).also { it.library.ensureFavorites() }
        val before = tablet.sync.mutationVersion()
        tablet.library.createPlaylist("刚建的")
        phone.sync.snapshot().use { assertFalse(tablet.sync.apply(it, true, before)) }
        assertEquals(listOf("我喜欢的音乐", "刚建的"), tablet.names())
    }

    @Test
    fun localFilesStayInPlaceWhenThePlaylistIsRewritten() = runTest {
        val phone = Device("手机", clock).also { it.fill() }
        val id = phone.library.playlists().single { it.name == "跑步" }.id
        phone.library.addToPlaylist(id, listOf(song("mp3", platform = Platform.LOCAL)))
        phone.library.reorderPlaylist(id, listOf("netease:1", "local:mp3", "netease:2", "netease:3"))
        phone.sync.snapshot().use { assertTrue(phone.sync.apply(it, true, phone.sync.mutationVersion())) }
        assertEquals(listOf("1", "mp3", "2", "3"), phone.songsOf("跑步"))
    }

    @Test
    fun manualOrderReachesTheOtherDevice() = runTest {
        val phone = Device("手机", clock).also { it.fill() }
        val id = phone.library.playlists().single { it.name == "跑步" }.id
        phone.library.reorderPlaylist(id, listOf("netease:3", "netease:1"))
        phone.library.addToPlaylist(id, listOf(song("8"), song("9")))
        val old = phone.library.playlists().single { it.name == "旧的" }.id
        phone.library.reorderPlaylists(listOf(old, id))
        val tablet = Device("平板", clock).also { it.library.ensureFavorites() }
        phone.sync.snapshot().use { assertTrue(tablet.sync.apply(it, true, tablet.sync.mutationVersion())) }
        for (device in listOf(phone, tablet)) {
            assertEquals(listOf("8", "9", "3", "1", "2"), device.songsOf("跑步"))
            assertEquals(listOf("我喜欢的音乐", "旧的", "跑步"), device.names())
        }
    }

    /** 云端可能还留着上一次加入的记录，少报一次取消，那首歌就会合并回来 */
    @Test
    fun everyCancelledFavoriteIsReported() = runTest {
        val phone = Device("手机", clock).also { it.library.ensureFavorites() }
        val liked = song("7")
        suspend fun token() = phone.sync.snapshot().use { it.data.playlists.first().songs.single().syncMembershipTokens.single() }
        suspend fun cancelled() = phone.sync.snapshot().use { it.data.playlistSongDeletions.single().removedMembershipTokens.toSet() }
        phone.library.setFavorite(liked, true)
        val first = token()
        phone.library.setFavorite(liked, false)
        phone.library.setFavorite(liked, true)
        val second = token()
        assertEquals(setOf(first), cancelled())
        phone.library.setFavorite(liked, false)
        assertEquals(setOf(first, second), cancelled())
    }

    @Test
    fun songsFromOtherDevicesKeepTheirIdentityWhenRemoved() = runTest {
        val tablet = Device("平板", clock).also { it.library.ensureFavorites() }
        // 早期安卓版不写来源，专辑名前面带着平台
        val old = SyncSong(id = 5, name = "老歌", artist = "甲", album = "Netease叶惠美")
        val own = tablet.sync.snapshot()
        val data = own.data.copy(
            playlists = own.data.playlists.map { it.copy(songs = listOf(old.copy(addedAt = 9))) },
            recentPlays = listOf(SyncRecentPlay(old.id, old, time, "手机", 0L))
        )
        SyncDataset(data, own.playback).use { assertTrue(tablet.sync.apply(it, true, tablet.sync.mutationVersion())) }
        assertEquals(listOf("5"), tablet.library.recentlyPlayed(5).map { it.song.id })
        tablet.library.removeFromHistory(listOf("netease:5"))
        tablet.library.setFavorite(song("5"), false)
        tablet.sync.snapshot().use {
            assertEquals(old.stableKey(), it.data.recentPlayDeletions.single().stableKey())
            assertEquals(old.stableKey(), it.data.playlistSongDeletions.single().identity().stableKey())
        }
    }

    /** 旧桌面版把电脑上的文件路径写进了云端，旧版手机又原样存了下来 */
    @Test
    fun pathsFromAnOldDesktopStayOnThisDevice() = runTest {
        val phone = Device("手机", clock).also { it.fill() }
        val paths = listOf("local:D:\\音乐\\甲.flac", "E:/music/b.mp3", "\\\\nas\\c.mp3")
        // 最后一首带着网易云的编号，在手机上认作网易云的歌，地址却是电脑上的
        val files = paths.mapIndexed { index, path -> SyncSong(id = 900L + index, name = "文件$index", artist = "甲", album = "专辑", mediaUri = path, addedAt = 9L + index) } +
            SyncSong(id = 950, name = "文件3", artist = "甲", album = "Netease", channelId = "netease", audioId = "950", mediaUri = "D:\\d.mp3", addedAt = 20)
        val first = files.first()
        val own = phone.sync.snapshot()
        val leaked = own.data.copy(
            playlists = own.data.playlists.map { if (it.name == "跑步") it.copy(songs = it.songs + files) else it },
            recentPlays = own.data.recentPlays + SyncRecentPlay(first.id, first, time, "电脑", 0L),
            recentPlayDeletions = listOf(SyncRecentPlayDeletion(songId = 950, album = "专辑", mediaUri = paths[1], deletedAt = 5)),
            playlistSongDeletions = listOf(SyncPlaylistSongDeletion(playlistId = 7, songId = 951, album = "专辑", mediaUri = paths[2], deletedAt = 5)),
            lyricOverrides = listOf(first.copy(lyricSyncRevision = 3))
        )
        SyncDataset(leaked, own.playback).use { assertTrue(phone.sync.apply(it, true, phone.sync.mutationVersion())) }
        val identity = "0|专辑|${paths[0]}"
        phone.sync.restoreStatistics(
            listOf(SyncTrackStat(identityKey = identity, name = "文件", totalListenMs = 9, playCount = 1, lastPlayedAt = time)),
            listOf(SyncPlaybackStatBucket(identityKey = identity, dayStartAt = 0, name = "文件", totalListenMs = 9, playCount = 1, lastPlayedAt = time)), 0
        )
        val kept = phone.songsOf("跑步")
        assertEquals(7, kept.size)

        repeat(2) {
            phone.sync.snapshot().use { sent ->
                val text = sent.data.toString()
                assertFalse(listOf("甲.flac", "b.mp3", "c.mp3", "d.mp3").any { it in text }, text)
                // 认得出是网易云的那首照常同步，只是不带路径
                val online = sent.data.playlists.single { it.name == "跑步" }.songs.single { it.id == 950L }
                assertEquals(null, online.mediaUri)
                assertEquals(1, sent.playback.openTracks().count())
                assertEquals(1, sent.playback.openBuckets().count())
                assertTrue(phone.sync.apply(sent, true, phone.sync.mutationVersion()))
            }
            assertEquals(kept, phone.songsOf("跑步"), "没删过的歌不能自己消失")
        }
    }

    /** 不再同步的电脑文件，也不能从这台设备收藏的歌单里消失；别处加的、删的照常收下 */
    @Test
    fun savedPlaylistsKeepTheirComputerFilesHere() = runTest {
        val phone = Device("手机", clock).also { it.fill() }
        fun online(id: Long) = SyncSong(id = id, name = "歌$id", artist = "甲", album = "Netease", channelId = "netease", audioId = "$id", addedAt = id)
        val file = SyncSong(id = 900, name = "文件", artist = "甲", album = "专辑", mediaUri = "local:D:\\音乐\\甲.flac", addedAt = 9)
        val saved = SyncFavoritePlaylist(id = 77, name = "收藏的歌单", source = "netease", songs = listOf(online(1), file, online(2)), addedTime = 5)
        suspend fun stored() = phone.context.database.use {
            queryOne("SELECT payload FROM saved_collections WHERE id = 77") { checkNotNull(SyncFavoritePlaylist.serializer().unpack(it.getBlob(0))) }!!
        }
        phone.sync.snapshot().use { own ->
            SyncDataset(own.data.copy(favoritePlaylists = listOf(saved)), own.playback).use { assertTrue(phone.sync.apply(it, true, phone.sync.mutationVersion())) }
        }
        repeat(2) {
            phone.sync.snapshot().use { sent ->
                assertEquals(listOf(1L, 2L), sent.data.favoritePlaylists.single { it.id == 77L }.songs.map { it.id })
                assertTrue(phone.sync.apply(sent, true, phone.sync.mutationVersion()))
            }
            assertEquals(saved, stored())
        }
        phone.sync.snapshot().use { sent ->
            val changed = saved.copy(songs = listOf(online(3), online(1)), modifiedAt = 8)
            SyncDataset(sent.data.copy(favoritePlaylists = listOf(changed)), sent.playback).use { assertTrue(phone.sync.apply(it, true, phone.sync.mutationVersion())) }
        }
        assertEquals(listOf(3L, 1L, 900L), stored().songs.map { it.id })
        phone.sync.snapshot().use { sent ->
            SyncDataset(sent.data.copy(favoritePlaylists = listOf(saved.copy(songs = emptyList(), isDeleted = true, modifiedAt = 9))), sent.playback)
                .use { assertTrue(phone.sync.apply(it, true, phone.sync.mutationVersion())) }
        }
        assertTrue(stored().songs.isEmpty(), "整张取消收藏了")
    }

    private suspend fun <T> SyncPlaybackCursor<T>.count(): Int = try {
        var total = 0
        while (true) total += nextPage().ifEmpty { break }.size
        total
    } finally {
        close()
    }

    /** 走真正的 WebDAV 传输和归档格式，服务器见 tools/webdav-test-server.py */
    @Test
    fun twoDevicesAgreeThroughAWebDavServer() = runTest {
        val url = optionalService("NERI_WEBDAV_URL") ?: return@runTest
        val path = "round-trip-${temporaryDatabasePath().hashCode().toUInt()}"
        val phone = Device("手机", clock).also { it.fill() }
        val tablet = Device("平板", clock).also { it.library.ensureFavorites() }
        val refused = tablet.engine.connectWebDav(url, path, "neri", "wrong").exceptionOrNull() as SyncFailure
        assertEquals(SyncProblem.SIGN_IN_FAILED, refused.problem)
        for (device in listOf(phone, tablet)) {
            device.engine.connectWebDav(url, path, "neri", "neri-test").getOrThrow()
            device.engine.syncWebDav().getOrThrow()
        }
        tablet.assertFilled()

        // 两边各改一处，再各同步一轮，最后应当一致
        val running = tablet.library.playlists().single { it.name == "跑步" }.id
        tablet.library.removeFromPlaylist(running, listOf("netease:2"))
        tablet.listening.record(song("1"), 40_000, ListeningSession(running))
        phone.library.addToPlaylist(running, listOf(song("9")))
        phone.library.deletePlaylists(listOf(phone.library.playlists().single { it.name == "旧的" }.id))
        val video = song("BV1GJ411x7h7", platform = Platform.BILIBILI)
        for (favorite in listOf(false, true, false)) phone.library.setFavorite(video, favorite)
        for (device in listOf(phone, tablet, phone)) device.engine.syncWebDav().getOrThrow()
        for (device in listOf(phone, tablet)) {
            assertEquals(listOf("我喜欢的音乐", "跑步"), device.names())
            assertEquals(listOf("9", "1", "3"), device.songsOf("跑步"))
            assertEquals(emptyList(), device.songsOf("我喜欢的音乐"))
            val report = device.listening.report(null, 10)
            // 手机上还听过一首本地文件，只算在手机自己的总数里
            assertEquals(if (device === phone) 3 to 160_000L else 2 to 100_000L, report.playCount to report.totalMs)
            assertEquals(2, device.library.playlists().single { it.id == running }.playCount)
        }
    }

    private suspend fun Device.fill() {
        library.ensureFavorites()
        val running = library.createPlaylist("跑步")
        library.createPlaylist("旧的")
        library.addToPlaylist(running, songs(3))
        library.setFavorite(song("BV1GJ411x7h7", platform = Platform.BILIBILI), true)
        library.recordPlay(song("1"))
        library.recordPlay(song("2"))
        listening.record(song("1"), 60_000, ListeningSession(running))
        listening.record(song("mp3", platform = Platform.LOCAL), 60_000, ListeningSession())
        collections.setSaved(album, true)
        collections.recordOpen(album)
    }

    private suspend fun Device.assertFilled() {
        assertEquals(setOf("我喜欢的音乐", "跑步", "旧的"), names().toSet())
        assertEquals(listOf("1", "2", "3"), songsOf("跑步"))
        assertEquals(listOf("BV1GJ411x7h7"), songsOf("我喜欢的音乐"))
        assertEquals(listOf("2", "1"), library.recentlyPlayed(5).map { it.song.id })
        val report = listening.report(null, 10)
        assertEquals(1 to 60_000L, report.playCount to report.totalMs, "本地文件的统计不离开本机")
        assertEquals(listOf(album.key), collections.saved().map { it.key })
        assertEquals("叶惠美", collections.recent(5).single().title)
        assertEquals(1, library.playlists().single { it.name == "跑步" }.playCount)
    }

    private val album = CollectionRef(Platform.NETEASE, CollectionKind.ALBUM, "18905", "叶惠美", trackCount = 11)
}
