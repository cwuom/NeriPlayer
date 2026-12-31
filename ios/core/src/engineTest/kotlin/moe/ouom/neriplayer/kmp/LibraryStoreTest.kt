package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.kmp.library.CollectionStore
import moe.ouom.neriplayer.kmp.library.Database
import moe.ouom.neriplayer.kmp.library.DownloadRecord
import moe.ouom.neriplayer.kmp.library.KnownFile
import moe.ouom.neriplayer.kmp.library.LibraryContext
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.library.ListeningStore
import moe.ouom.neriplayer.kmp.library.LocalFile
import moe.ouom.neriplayer.kmp.library.SongEdit
import moe.ouom.neriplayer.kmp.library.SongEditStore
import moe.ouom.neriplayer.kmp.library.createDatabaseDispatcher
import moe.ouom.neriplayer.kmp.library.createSqliteDriver
import moe.ouom.neriplayer.kmp.library.LibraryShelves
import moe.ouom.neriplayer.kmp.library.platformPage
import moe.ouom.neriplayer.kmp.model.ArtistRef
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.playback.ListeningSession

class LibraryStoreTest {
    private var clock = 1_000L
    private fun open(path: String = temporaryDatabasePath()) = Database(path, createSqliteDriver(), createDatabaseDispatcher())
    private fun store(database: Database = open()) = LibraryStore(LibraryContext(database) { clock++ })

    @Test
    fun newSongsGoOnTopAndDuplicatesAreSkipped() = runTest {
        val store = store()
        val id = store.createPlaylist("  跑步  ")
        assertEquals(3, store.addToPlaylist(id, songs(3)))
        assertEquals(1, store.addToPlaylist(id, songs(4)))
        assertEquals(listOf("4", "1", "2", "3"), store.playlistSongs(id).map { it.id })
        store.reorderPlaylist(id, listOf("netease:4", "netease:1", "netease:3", "netease:2"))
        store.removeFromPlaylist(id, listOf("netease:3"))
        assertEquals(listOf("4", "1", "2"), store.playlistSongs(id).map { it.id })
        val saved = store.playlists().single { it.id == id }
        assertEquals("跑步", saved.name)
        assertEquals(3, saved.songCount)
        store.deletePlaylists(listOf(id))
        assertTrue(store.playlists().none { it.id == id })
    }

    @Test
    fun playlistNamesFollowTheSameRulesAsAndroid() = runTest {
        val store = store()
        val id = store.createPlaylist("Rock")
        fun kindOf(name: String) = suspend { assertFailsWith<NeriException> { store.createPlaylist(name) }.kind }
        assertEquals(ErrorKind.NAME_INVALID, kindOf("   ")())
        assertEquals(ErrorKind.NAME_INVALID, kindOf("一二三四五六七八九十十一")())
        listOf("rock ", "我喜欢的音乐", " 本地文件").forEach { assertEquals(ErrorKind.NAME_TAKEN, kindOf(it)()) }
        store.renamePlaylist(id, "ROCK")
        assertEquals("ROCK", store.playlists().single { it.id == id }.name)
        assertEquals(id + 1, store.createPlaylist("第二张").let { minOf(it, id + 1) }, "编号不会重复")
    }

    @Test
    fun savedPlaylistsGetAFreeName() = runTest {
        val store = store()
        assertEquals("一二三四五六七八九十", store.savePlaylist("一二三四五六七八九十十一", songs(2)))
        assertEquals("一二三四五六七八 2", store.savePlaylist("一二三四五六七八九十", songs(1)))
        assertEquals("歌单", store.savePlaylist("  ", emptyList()))
        assertEquals("本地文件 2", store.savePlaylist("本地文件", emptyList()))
        assertEquals(listOf("1", "2"), store.playlistSongs(store.playlists().first { it.songCount == 2 }.id).map { it.id })
    }

    @Test
    fun playlistsCanBeReordered() = runTest {
        val store = store()
        store.ensureFavorites()
        val ids = listOf("一", "二", "三").map { store.createPlaylist(it) }
        store.reorderPlaylists(listOf(ids[2], ids[0], ids[1]))
        assertEquals(listOf("我喜欢的音乐", "三", "一", "二", "本地文件"), store.playlists().map { it.name })
    }

    @Test
    fun playlistCoversAreDistinctAndFollowTheOrder() = runTest {
        val store = store()
        val empty = store.createPlaylist("空")
        val id = store.createPlaylist("拼图")
        val covers = listOf("a", "a", null, "b", "c", "d", "e")
        store.addToPlaylist(id, covers.mapIndexed { index, cover -> song("$index").copy(coverUrl = cover) })
        assertEquals(listOf("a", "b", "c", "d"), store.playlists().single { it.id == id }.covers)
        assertEquals("a", store.playlists().single { it.id == id }.coverUrl)
        assertNull(store.playlists().single { it.id == empty }.coverUrl)
    }

    @Test
    fun favoritesPutTheNewestFirstAndCannotBeDeleted() = runTest {
        val store = store()
        store.ensureFavorites()
        store.ensureFavorites()
        val id = store.playlists().single { it.isFavorites }.id
        songs(3).forEach { store.setFavorite(it, true) }
        store.setFavorite(song("2"), false)
        assertEquals(listOf("3", "1"), store.playlistSongs(id).map { it.id })
        assertEquals(setOf("netease:1", "netease:3"), store.favoriteKeys())
        store.deletePlaylists(listOf(id))
        store.renamePlaylist(id, "改名")
        assertEquals("我喜欢的音乐", store.playlists().single { it.isFavorites }.name)
    }

    @Test
    fun historyKeepsEverySongOnceWithTheNewestFirst() = runTest {
        val store = store()
        repeat(3) { store.recordPlay(song("1")) }
        for (i in 2..700) store.recordPlay(song(i.toString()))
        store.recordPlay(song("2"))
        assertEquals(listOf("2", "700"), store.recentlyPlayed(2).map { it.song.id })
        assertEquals(700, store.recentlyPlayed(1_000).size, "和安卓一样不设上限")
        store.removeFromHistory(listOf("netease:2"))
        assertEquals("700", store.recentlyPlayed(1).single().song.id)
        store.clearHistory()
        assertTrue(store.recentlyPlayed(10).isEmpty())
    }

    /** 列歌的页面看 revision，跟着重新读。只是又听了一首、又打开了一次，歌单里的歌没有变 */
    @Test
    fun playingOrOpeningSomethingDoesNotCountAsAChangeToTheLibrary() = runTest {
        val context = LibraryContext(open()) { clock++ }
        val store = LibraryStore(context)
        val id = store.createPlaylist("跑步")
        store.addToPlaylist(id, songs(3))
        val before = context.revision.value
        store.recordPlay(song("1"))
        assertEquals(before to 1L, context.revision.value to context.visits.value)
        CollectionStore(context).recordOpen(store.playlists().single { it.id == id })
        assertEquals(before to 2L, context.revision.value to context.visits.value)
        val listening = ListeningStore(context)
        val session = ListeningSession()
        repeat(3) { listening.record(song("1"), 20_000, session) }
        assertEquals(before to 3L, context.revision.value to context.visits.value, "算作一次播放时通知一次")
        store.setFavorite(song("1"), true)
        assertEquals(3L, context.visits.value)
        assertTrue(context.revision.value > before)
    }

    /** 歌手和专辑那两栏按库里存的资料整理，资料换了就要重新整理 */
    @Test
    fun playingASongWithNewDetailsCountsAsAChangeToTheLibrary() = runTest {
        val context = LibraryContext(open()) { clock++ }
        val store = LibraryStore(context)
        store.addToPlaylist(store.createPlaylist("跑步"), songs(3))
        val before = context.revision.value
        store.recordPlay(song("1").copy(artist = "改了名的歌手"))
        assertEquals(before + 1, context.revision.value)
        store.recordPlay(song("1").copy(artist = "改了名的歌手"))
        store.recordPlay(song("新来的"))
        assertEquals(before + 1, context.revision.value)
        // 刚放几秒就暂停的，只写听了多久，资料一样会换
        ListeningStore(context).record(song("2").copy(artist = "改了名的歌手"), 5_000, ListeningSession())
        assertEquals(before + 2, context.revision.value)
    }

    @Test
    fun missingLocalFilesDisappearEverywhere() = runTest {
        val store = store()
        val a = song("a", platform = Platform.LOCAL).copy(relativePath = "a.mp3")
        val b = song("b", platform = Platform.LOCAL).copy(relativePath = "b.mp3")
        store.syncLocalFiles(listOf(LocalFile(a, "a.mp3", 10, 1), LocalFile(b, "b.mp3", 20, 2)), setOf("a.mp3", "b.mp3"))
        store.setFavorite(a, true)
        store.recordPlay(a)
        assertEquals("10:1", store.localFileStamps()["a.mp3"])
        store.syncLocalFiles(listOf(LocalFile(b, "b.mp3", 21, 3)), setOf("b.mp3"))
        assertEquals(listOf("b"), store.localSongs().map { it.id })
        assertEquals("21:3", store.localFileStamps()["b.mp3"])
        assertTrue(store.favoriteKeys().isEmpty())
        assertTrue(store.recentlyPlayed(5).isEmpty())
    }

    @Test
    fun movedOrRenamedFilesAreStillTheSameSong() = runTest {
        val context = LibraryContext(open()) { clock++ }
        val store = LibraryStore(context)
        fun file(path: String, size: Long, seconds: Int) = LocalFile(
            song("hash-$path", platform = Platform.LOCAL).copy(title = path, relativePath = path, durationMs = seconds * 1000L), path, size, 1
        )
        suspend fun keys() = store.localSongs().associate { it.relativePath to it.key }
        assertTrue(store.isNew())
        store.ensureFavorites()
        assertFalse(store.isNew())
        store.syncLocalFiles(listOf(file("a.mp3", 10, 100), file("b.mp3", 20, 200)), setOf("a.mp3", "b.mp3"))
        val before = keys()
        val queued = store.localSongs().first { it.relativePath == "a.mp3" }
        store.setFavorite(queued, true)

        // 挪进文件夹，原来的位置又放了一首别的
        store.syncLocalFiles(listOf(file("日语/a.mp3", 10, 100), file("a.mp3", 30, 300)), setOf("日语/a.mp3", "a.mp3", "b.mp3"))
        assertEquals(before["a.mp3"], keys()["日语/a.mp3"])
        assertEquals(setOf(before["a.mp3"]), store.favoriteKeys())
        assertEquals("日语/a.mp3", store.localPath(before.getValue("a.mp3")))
        assertEquals(mapOf(queued.key to KnownFile("日语/a.mp3", "10:1")), store.localFiles(listOf(queued.key, "missing")))
        assertEquals(3, keys().values.toSet().size, "新来的那首要有自己的标识")

        val scanned = keys()
        store.recordPlay(queued.copy(artist = "更新的歌手"))
        assertEquals(scanned, keys())
        assertEquals("更新的歌手", store.recentlyPlayed(1).single().song.artist)
        ListeningStore(context).record(queued, 30_000, ListeningSession())
        assertEquals(scanned, keys())
        assertEquals(1, store.recentlyPlayed(1).single().playCount)
        store.addToPlaylist(store.createPlaylist("队列"), listOf(queued))
        assertEquals(scanned, keys())
        SongEditStore(context).save(queued, SongEdit(title = "自定义标题"))
        assertEquals(scanned, keys())
        val hidden = store.hideLocalSongs(listOf(queued.key))
        assertNull(store.localPath(queued.key))
        assertTrue(store.localFiles(listOf(queued.key)).isEmpty())
        store.recordPlay(queued)
        assertEquals("日语/a.mp3", store.recentlyPlayed(1).single().song.relativePath)
        assertEquals("自定义标题", store.recentlyPlayed(1).single().song.title)
        store.unhideLocalSongs(hidden)
        assertEquals(scanned, keys())
        assertEquals(setOf(queued.key), store.favoriteKeys())

        // 两个文件对调名字
        val middle = keys()
        store.syncLocalFiles(listOf(file("b.mp3", 30, 300), file("a.mp3", 20, 200)), setOf("日语/a.mp3", "a.mp3", "b.mp3"))
        assertEquals(middle["a.mp3"] to middle["b.mp3"], keys().let { it["b.mp3"] to it["a.mp3"] })

        // 原地改过标签，大小变了也还是它
        val swapped = keys()
        store.syncLocalFiles(listOf(file("b.mp3", 31, 300)), setOf("日语/a.mp3", "a.mp3", "b.mp3"))
        assertEquals(swapped, keys())

        store.recordPlay(queued)
        val deleted = assertNotNull(store.localPath(queued.key))
        store.syncLocalFiles(emptyList(), setOf("日语/a.mp3", "a.mp3", "b.mp3") - deleted)
        assertNull(store.localPath(queued.key))
        assertEquals(middle["a.mp3"], keys()["b.mp3"])
        assertTrue(store.recentlyPlayed(1).isEmpty())
        assertTrue(store.favoriteKeys().isEmpty())
        assertEquals(2, store.localSongs().size)
    }

    /** 刚挪过去的文件一时读不出来。这时把歌清掉，等读出来就是一首新的，歌单、喜欢和历史都没了 */
    @Test
    fun aMovedFileThatCannotBeReadYetKeepsWhatWasSaved() = runTest {
        for (isHidden in listOf(false, true)) {
            val store = store()
            store.ensureFavorites()
            store.syncLocalFiles(listOf(copyOf("晴天.mp3"), copyOf("别的.mp3").copy(sizeBytes = 30)), setOf("晴天.mp3", "别的.mp3"))
            val saved = store.localSongs().single { it.relativePath == "晴天.mp3" }
            store.setFavorite(saved, true)
            store.recordPlay(saved)
            if (isHidden) store.hideLocalSongs(listOf(saved.key))
            store.syncLocalFiles(emptyList(), setOf("新/晴天.mp3"), setOf(10L))
            assertEquals(setOf(saved.key), store.favoriteKeys())
            assertEquals(listOf(saved.key), store.recentlyPlayed(5).map { it.song.key })
            assertFalse("别的.mp3" in store.localFileStamps(), "大小对不上的照样清掉")
            store.syncLocalFiles(listOf(copyOf("新/晴天.mp3")), setOf("新/晴天.mp3"), emptySet())
            assertEquals("新/晴天.mp3", store.localPath(saved.key))
            assertEquals(setOf(saved.key), store.favoriteKeys())
            // 真的删掉了，别的文件读不出来也不留着
            store.syncLocalFiles(emptyList(), setOf("录音.wav"), setOf(99L))
            assertTrue(store.favoriteKeys().isEmpty() && store.recentlyPlayed(5).isEmpty())
        }
    }

    /** 分段的录音常常一样大、一样长，文件名只差序号。删掉一段不能把它的收藏转给另一段 */
    @Test
    fun numberedPartsAreNotCopiesOfEachOther() = runTest {
        for ((gone, left) in listOf("Track 01" to "Track 02", "第二段 2" to "第二段 3", "Live 09" to "Live")) {
            val store = store()
            store.ensureFavorites()
            val files = listOf(gone, left).map { copyOf("$it.wav") }
            store.syncLocalFiles(files, files.mapTo(HashSet()) { it.relativePath })
            store.setFavorite(store.localSongs().single { it.title == gone }, true)
            store.syncLocalFiles(emptyList(), setOf("$left.wav"))
            assertEquals(emptySet(), store.favoriteKeys(), gone)
        }
    }

    /** 移走的歌还在歌单里。它的位置上换了一首别的，歌单里那首不能变成新来的 */
    @Test
    fun aFilePutWhereAHiddenSongWasIsAnotherSong() = runTest {
        for (isRetagged in listOf(false, true)) {
            val store = store()
            store.syncLocalFiles(listOf(copyOf("a.mp3")), setOf("a.mp3"))
            val hidden = store.localSongs().single()
            val list = store.createPlaylist("跑步")
            store.addToPlaylist(list, listOf(hidden))
            store.hideLocalSongs(listOf(hidden.key))
            val arrived = copyOf("a.mp3", title = "新来的").let { it.copy(sizeBytes = 11, song = it.song.copy(durationMs = if (isRetagged) 200_000 else 90_000)) }
            store.syncLocalFiles(listOf(arrived), setOf("a.mp3"))
            val found = store.localSongs().single()
            assertEquals(isRetagged, found.key == hidden.key)
            assertEquals(if (isRetagged) listOf("新来的") else emptyList(), store.playlistSongs(list).map { it.title })
        }
    }

    /** 只有一 P 的视频有新旧两种编号，收藏里不能出现两遍，用哪种都取消得掉 */
    @Test
    fun oneVideoIsOneFavoriteUnderEitherNumber() = runTest {
        val whole = song("BV1", platform = Platform.BILIBILI).copy(durationMs = 200_000)
        val part = whole.copy(partId = 8, durationMs = 199_500)
        val another = whole.copy(partId = 9, durationMs = 60_000)
        for ((saved, tapped) in listOf(whole to part, part to whole)) {
            val store = store()
            store.ensureFavorites()
            store.setFavorite(saved, true)
            store.setFavorite(tapped, true)
            assertEquals(setOf(saved.key), store.favoriteKeys())
            store.setFavorite(another, true)
            store.setFavorite(tapped, false)
            assertEquals(setOf(another.key), store.favoriteKeys(), "多 P 里的另一段不算")
        }
    }

    /** 用一个文件盖掉另一个：被盖掉的那首没有了，另一首还是原来那首。以前每次扫描都会失败 */
    @Test
    fun aFileMovedOverAnotherOneReplacesIt() = runTest {
        val store = store()
        fun file(path: String, size: Long, modified: Long) =
            LocalFile(song("hash-$path", platform = Platform.LOCAL).copy(title = path, relativePath = path, durationMs = size * 1000), path, size, modified)
        for (size in listOf(10L, 20L)) {
            store.syncLocalFiles(listOf(file("a.mp3", 10, 1), file("b.mp3", size, 1)), setOf("a.mp3", "b.mp3"))
            val (a, b) = listOf("a.mp3", "b.mp3").map { path -> store.localSongs().first { it.relativePath == path } }
            val list = store.createPlaylist("队列$size")
            store.addToPlaylist(list, listOf(a, b))
            store.syncLocalFiles(listOf(file("b.mp3", 10, 2)), setOf("b.mp3"))
            // 两份一样时看不出是不是真的盖过，位置没变的那首就还是它自己
            val left = if (size == 10L) b else a
            assertEquals(listOf(left.key), store.localSongs().map { it.key })
            assertEquals("b.mp3", store.localPath(left.key))
            assertEquals(listOf(left.key), store.playlistSongs(list).map { it.key })
            store.syncLocalFiles(emptyList(), emptySet())
        }
    }

    private fun copyOf(path: String, modified: Long = 1, title: String = path.substringBefore('.')) = LocalFile(
        song("hash-$path", platform = Platform.LOCAL).copy(title = title, relativePath = path, durationMs = 200_000), path, 10, modified
    )

    /** 同一首歌存了两份，删掉一份。不管用的是哪一份、另一份又有没有被碰过，留下的那份都接得上 */
    @Test
    fun deletingOneOfTwoCopiesKeepsWhatWasSaved() = runTest {
        val (first, second) = listOf("晴天.mp3", "晴天 2.mp3")
        val unrelated = copyOf("别的.mp3").copy(sizeBytes = 30)
        for (saved in listOf(first, second)) for (changed in listOf(emptyList(), listOf(unrelated), listOf(copyOf(second, modified = 2)))) {
            val case = "用的是 $saved，扫描到 ${changed.map { it.relativePath }}"
            val context = LibraryContext(open()) { clock++ }
            val store = LibraryStore(context)
            store.ensureFavorites()
            store.syncLocalFiles(listOf(copyOf(first), copyOf(second)), setOf(first, second))
            val copy = store.localSongs().single { it.relativePath == saved }
            val list = store.createPlaylist("跑步")
            store.setFavorite(copy, true)
            store.addToPlaylist(list, listOf(song("1"), copy))
            store.recordPlay(copy)
            ListeningStore(context).record(copy, 60_000, ListeningSession())
            SongEditStore(context).save(copy, SongEdit(artist = "周杰伦", lyricOffsetMs = 300))
            val movesEdit = store.syncLocalFiles(changed, setOf(second) + changed.map { it.relativePath })
            assertEquals(saved == first, movesEdit, case)
            val left = store.localSongs().single { it.relativePath == second }
            assertEquals(setOf(left.key), store.favoriteKeys(), case)
            assertEquals(listOf(song("1").key, left.key), store.playlistSongs(list).map { it.key }, case)
            assertEquals(listOf(left.key), store.recentlyPlayed(5).map { it.song.key }, case)
            assertEquals(60_000L to 1, ListeningStore(context).record(left)?.let { it.heardMs to it.playCount }, case)
            assertEquals(listOf(left.key to 60_000L), ListeningStore(context).report(null, 5).songs.map { it.song.key to it.heardMs }, case)
            assertEquals("周杰伦" to 300L, SongEditStore(context).edit(left.key)?.let { it.artist to it.lyricOffsetMs }, case)
            assertEquals("晴天 2" to "周杰伦", left.title to left.artist, case)
        }
    }

    /** 两份都放过、都改过：历史留最近一次的进度，时长加在一起，留下的那份自己改过的不动 */
    @Test
    fun whatTheRemainingCopyAlreadyHasIsKept() = runTest {
        val context = LibraryContext(open()) { clock++ }
        val store = LibraryStore(context)
        val listening = ListeningStore(context)
        store.syncLocalFiles(listOf(copyOf("晴天.mp3"), copyOf("晴天 2.mp3")), setOf("晴天.mp3", "晴天 2.mp3"))
        val (gone, left) = listOf("晴天.mp3", "晴天 2.mp3").map { path -> store.localSongs().single { it.relativePath == path } }
        for ((song, position) in listOf(left to 90_000L, gone to 30_000L)) {
            store.recordPlay(song)
            store.rememberPosition(song, position)
            listening.record(song, 60_000, ListeningSession())
            SongEditStore(context).save(song, SongEdit(title = "改过的 ${song.id}"))
        }
        val playedAt = store.recentlyPlayed(1).single().lastPlayedAt
        assertFalse(store.syncLocalFiles(emptyList(), setOf("晴天 2.mp3")))
        assertEquals(listOf(left.key to playedAt), store.recentlyPlayed(5).map { it.song.key to it.lastPlayedAt })
        assertEquals(30_000L, store.rememberedPosition(left))
        assertEquals(120_000L to 2, listening.record(left)?.let { it.heardMs to it.playCount })
        assertEquals("改过的 ${left.id}", store.localSongs().single().title)
    }

    /** 歌曲和它的伴奏大小、时长可能一样，删掉一首不能算到另一首头上 */
    @Test
    fun anotherSongOfTheSameSizeInheritsNothing() = runTest {
        val store = store()
        store.ensureFavorites()
        store.syncLocalFiles(listOf(copyOf("晴天.mp3"), copyOf("晴天 (伴奏).mp3")), setOf("晴天.mp3", "晴天 (伴奏).mp3"))
        store.setFavorite(store.localSongs().single { it.title == "晴天 (伴奏)" }, true)
        store.syncLocalFiles(emptyList(), setOf("晴天.mp3"))
        assertEquals(listOf("晴天"), store.localSongs().map { it.title })
        assertTrue(store.favoriteKeys().isEmpty())
    }

    @Test
    fun downloadsSurviveReopeningAndOrphansAreRemoved() = runTest {
        val path = temporaryDatabasePath()
        val store = store(open(path))
        store.saveDownload(DownloadRecord(song("7"), "7.flac", 99, "audio/flac", "LOSSLESS"))
        store.recordPlay(song("8"))
        store.clearHistory()
        store.removeOrphans()
        val again = store(open(path))
        assertEquals("7.flac", again.download("netease:7")?.fileName)
        assertNull(again.download("netease:8"))
        again.removeDownload("netease:7")
        assertTrue(again.downloads().isEmpty())
    }

    /** 单 P 视频的编号里有时带着那一 P。歌单里是一种、下载时是另一种，刚启动又没有网也要找得到。别的 P 是另一首，不能拿来放 */
    @Test
    fun aVideoDownloadedUnderItsOtherNumberIsStillFound() = runTest {
        val video = song("BV1GJ411x7h7", platform = Platform.BILIBILI).copy(durationMs = 213_000)
        val part = video.copy(partId = 11, durationMs = 212_000)
        val longVideo = video.copy(durationMs = 900_000)
        val another = video.copy(id = "BV1GJ411x7h")
        for ((downloaded, played, strangers) in listOf(
            Triple(part, video, listOf(part.copy(partId = 12), longVideo, another)),
            Triple(video, part, listOf(another)),
            Triple(longVideo, longVideo, listOf(part, another))
        )) {
            val store = store()
            store.saveDownload(DownloadRecord(downloaded, "video.m4a", 99, "audio/mp4", null))
            assertEquals("video.m4a", store.download(played)?.fileName)
            for (stranger in strangers) assertNull(store.download(stranger), stranger.key)
            assertEquals(mapOf(played.key to "video.m4a"), store.downloadsOf(listOf(played)).mapValues { it.value.fileName })
            assertTrue(store.downloadsOf(strangers).isEmpty())
            store.setDownloadSize(strangers.first(), 7)
            store.setDownloadSize(played, 123)
            assertEquals(123L, store.downloads().single().sizeBytes)
        }
    }

    /** 同步来的那种编号没有专辑和 UP 主，只能认歌名。改过歌名的要按原来的认 */
    @Test
    fun aRenamedVideoIsStillFoundUnderItsOtherNumber() = runTest {
        val video = song("BV1GJ411x7h7", platform = Platform.BILIBILI).copy(durationMs = 213_000, title = "视频的名字")
        val part = video.copy(partId = 11, durationMs = 212_000, album = "", artists = emptyList())
        for ((renamed, other) in listOf(part to video, video to part)) {
            val context = LibraryContext(open()) { clock++ }
            val store = LibraryStore(context)
            val edits = SongEditStore(context)
            store.ensureFavorites()
            store.saveDownload(DownloadRecord(video, "video.m4a", 99, "audio/mp4", null))
            store.setFavorite(other, true)
            val shown = edits.save(renamed, SongEdit(title = "我起的名字"))
            assertEquals("video.m4a", store.download(if (renamed == part) shown else part)?.fileName)
            assertEquals(1, store.downloadsOf(listOf(if (renamed == part) shown else part)).size)
            assertTrue(edits.isSameVideo(shown, other) && edits.isSameVideo(other, shown))
            assertEquals(0, store.addFavorites(listOf(shown)).first)
            store.setFavorite(shown, false)
            assertTrue(store.favoriteKeys().isEmpty())
        }
    }

    @Test
    fun searchHistoryIsRecentFirstAndUnique() = runTest {
        val store = store()
        listOf("a", "b", "a ", " ").forEach { store.rememberSearch(it) }
        assertEquals(listOf("a", "b"), store.searchHistory())
        repeat(30) { store.rememberSearch("q$it") }
        assertEquals(20, store.searchHistory().size)
        store.clearSearchHistory()
        assertTrue(store.searchHistory().isEmpty())
    }

    @Test
    fun failedTransactionLeavesNothingBehind() = runTest {
        val database = open()
        val store = store(database)
        val id = store.createPlaylist("x")
        assertFailsWith<NeriException> {
            database.transaction {
                execute("UPDATE playlists SET name = 'broken' WHERE id = ?", id)
                execute("INSERT INTO missing_table VALUES (1)")
            }
        }
        assertEquals("x", store.playlists().first().name)
        store.renamePlaylist(id, "y")
        assertEquals("y", store.playlists().first().name)
    }

    @Test
    fun localSongsAreGroupedByFolder() = runTest {
        val store = store()
        fun file(path: String) = LocalFile(song(path, platform = Platform.LOCAL).copy(relativePath = path), path, 1, 1)
        store.syncLocalFiles(listOf(file("根目录.mp3"), file("日语/一.mp3")), setOf("根目录.mp3", "日语/一.mp3"))
        store.syncLocalFiles(listOf(file("日语/二.mp3"), file("日语/现场/三.mp3")), setOf("根目录.mp3", "日语/一.mp3", "日语/二.mp3", "日语/现场/三.mp3"))
        val shelves = LibraryShelves(store.librarySongs())
        val index = shelves.index()
        val folders = index.folders.associateBy { it.path }
        assertEquals(setOf("", "日语", "日语/现场"), folders.keys)
        assertEquals("", index.folderRoot)
        assertEquals("现场" to 1, folders.getValue("日语/现场").let { it.name to it.songCount })
        assertEquals(3 to 1, folders.getValue("日语").let { it.songCount to it.folderCount }, "歌曲数连子文件夹一起算")
        val page = assertNotNull(shelves.folderPage("日语"))
        assertEquals(listOf("日语/一.mp3", "日语/二.mp3"), page.songs.map { it.id })
        assertEquals(listOf("现场"), page.folders.map { it.name })
        assertEquals("日语/现场/三.mp3", page.allSongs.last().id)
        assertNull(shelves.folderPage("没有这个"))
        store.syncLocalFiles(emptyList(), setOf("日语/一.mp3", "日语/现场/三.mp3"))
        assertEquals("日语", LibraryShelves(store.librarySongs()).index().folderRoot, "一路只有一个文件夹时直接从里面开始")
    }

    @Test
    fun libraryIsGroupedByArtistAndAlbum() = runTest {
        val store = store()
        fun entry(id: String, artist: String, album: String, platform: Platform = Platform.NETEASE) =
            song(id, platform = platform).copy(artist = artist, artists = artist.split("/").map { ArtistRef("9$it", it) }, album = album, albumId = "5")
        store.setFavorite(entry("1", "A/B", "First"), true)
        store.saveDownload(DownloadRecord(entry("2", "a", "first"), "2.mp3", 1, null, null))
        store.addToPlaylist(store.createPlaylist("x"), listOf(entry("1", "A/B", "First"), entry("3", "C", "First"), entry("4", "UP", "视频", Platform.BILIBILI)))
        store.recordPlay(entry("5", "Z", "只听过"))
        val shelves = LibraryShelves(store.librarySongs())
        val index = shelves.index()
        assertEquals(4, index.songs.size)
        assertEquals(mapOf("A" to 2, "B" to 1, "C" to 1, "UP" to 1), index.artists.associate { it.name.uppercase() to it.songCount })
        assertEquals(listOf(1, 2), index.albums.map { it.songCount }.sorted(), "同名专辑按歌手分开，B 站视频不算专辑")
        val group = shelves.songsBy("a")
        assertEquals(setOf("1", "2"), group.map { it.id }.toSet())
        assertEquals("9A", group.sortedBy { it.id }.platformPage(CollectionKind.ARTIST, "A")?.id)
        assertEquals("5", shelves.album("", "First", "C").songs.platformPage(CollectionKind.ALBUM, "First")?.id)
    }

    /** 合辑里每首的歌手不同，仍然是一张；多碟的按碟分开 */
    @Test
    fun importedAlbumsFollowTheirTags() = runTest {
        val store = store()
        fun file(path: String, artist: String, album: String, position: Int, year: Int = 0, owner: String = "") = LocalFile(
            song(path, platform = Platform.LOCAL).copy(relativePath = path, artist = artist, album = album, albumPosition = position), path, 1, 1, owner, year
        )
        val files = listOf(
            file("合辑/CD2/a.mp3", "甲", "年度精选", 2001, 2020), file("合辑/CD1/b.mp3", "乙", "年度精选", 1002, 2020),
            file("合辑/CD1/c.mp3", "丙 feat. 丁", "年度精选", 1001, 2020), file("散的.mp3", "", "", 0)
        )
        store.syncLocalFiles(files, files.mapTo(HashSet()) { it.relativePath })
        store.setFavorite(song("9").copy(artist = "戊", album = "年度精选"), true)
        val shelves = LibraryShelves(store.librarySongs())
        val index = shelves.index()
        val compilation = index.albums.single { it.name == "年度精选" && it.artist.isEmpty() }
        assertEquals(3 to 2020, compilation.songCount to compilation.year)
        val page = shelves.album(compilation.key, "", "")
        assertEquals(listOf("合辑/CD1/c.mp3", "合辑/CD1/b.mp3", "合辑/CD2/a.mp3"), page.songs.map { it.id })
        assertEquals(listOf(1, 1, 2), page.discs)
        assertEquals(page.songs, shelves.album("", "年度精选", "丁").songs, "从歌曲打开时认得出合辑")
        assertEquals(listOf("9"), shelves.album("", "年度精选", "戊").songs.map { it.id })
        assertEquals("", index.albums.single { it.songCount == 1 && it.artist.isEmpty() }.name, "没写专辑的单独一组")
        assertTrue(index.artists.any { it.name == "丁" })
    }

    /** 局域网房间里的封面离开就删了，存进来只会是一张打不开的图 */
    @Test
    fun roomCoversAreNeverSaved() = runTest {
        val store = store()
        store.recordPlay(song("1").copy(coverUrl = "https://p1.music.126.net/a.jpg"))
        for (id in listOf("1", "2")) store.recordPlay(song(id).copy(coverUrl = "file:///var/caches/lan-covers/$id.png"))
        val covers = store.recentlyPlayed(10).associate { it.song.id to it.song.coverUrl }
        assertEquals(mapOf("1" to "https://p1.music.126.net/a.jpg", "2" to null), covers)
    }
}
