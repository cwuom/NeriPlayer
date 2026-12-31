package moe.ouom.neriplayer.kmp

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import moe.ouom.neriplayer.data.model.sync.SyncData
import moe.ouom.neriplayer.data.model.sync.SyncFavoritePlaylist
import moe.ouom.neriplayer.data.model.sync.SyncPlaylist
import moe.ouom.neriplayer.data.model.sync.SyncRecentPlay
import moe.ouom.neriplayer.data.model.sync.SyncRecentPlayDeletion
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.sync.engine.BiliVideoIds
import moe.ouom.neriplayer.data.sync.identity.identity
import moe.ouom.neriplayer.data.sync.identity.stableKey
import moe.ouom.neriplayer.data.sync.model.SyncCausalToken
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncDataset
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncPlaybackSource
import moe.ouom.neriplayer.kmp.library.Database.Companion.FAVORITES_ID
import moe.ouom.neriplayer.kmp.library.SongEdit
import moe.ouom.neriplayer.kmp.library.SongEditStore
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Platform

/** 同步写回只动变了的几行，结果要和整份重写一样 */
class LibrarySyncChangesTest {
    private var time = 1_790_000_000_000L
    private val clock = { time++ }

    private fun track(n: Int, addedAt: Long = 1_000_000L - n, lyric: String = "第 $n 首") = SyncSong(
        id = 1000L + n, name = "歌 $n", artist = "甲", album = "专辑", channelId = "netease", audioId = "${1000 + n}", addedAt = addedAt, matchedLyric = lyric,
        syncMembershipTokens = listOf(SyncCausalToken("other", n + 1L))
    )

    private suspend fun device(name: String) = Device(name, clock).also { it.library.ensureFavorites() }

    private suspend fun Device.write(change: (SyncData) -> SyncData) {
        val own = sync.snapshot()
        SyncDataset(change(own.data), own.playback).use { assertTrue(sync.apply(it, true, sync.mutationVersion())) }
    }

    private suspend fun Device.writes(): Long = context.database.use { changeCount() }

    private suspend fun Device.rows(sql: String): List<String> = context.database.use { query(sql) { it.getText(0) } }

    @Test
    fun syncingAgainWithoutChangesWritesNothing() = runTest {
        val phone = device("手机")
        phone.write { data ->
            data.copy(
                playlists = data.playlists.map { it.copy(songs = List(30, ::track)) } + SyncPlaylist(id = 7, name = "跑步", songs = List(5, ::track), createdAt = 7, modifiedAt = 7),
                favoritePlaylists = listOf(SyncFavoritePlaylist(id = 3, name = "收藏的", source = "netease", trackCount = 2, songs = List(2, ::track), addedTime = 5)),
                recentPlays = List(10) { SyncRecentPlay(1000L + it, track(it), 5_000L - it, "平板", 0L) },
                recentPlayDeletions = listOf(SyncRecentPlayDeletion(99, "netease", null, 9_000, "平板")),
                lyricOverrides = listOf(track(3).copy(lyricSyncRevision = 4, lyricSyncEdited = true))
            )
        }
        phone.write { it }
        val before = phone.writes() to phone.context.revision.value
        val songs = phone.songsOf("跑步")
        phone.write { it }
        assertEquals(before, phone.writes() to phone.context.revision.value)
        phone.write { data -> data.copy(playlists = data.playlists.map { if (it.id == 7L) it.copy(name = "夜跑", modifiedAt = 8) else it }) }
        assertEquals(before.second + 1, phone.context.revision.value)
        assertEquals(listOf("我喜欢的音乐", "夜跑"), phone.names())
        assertEquals(5, songs.size)
        assertEquals(songs, phone.songsOf("夜跑"), "只改了名字，歌都还在，先后也没变")
    }

    @Test
    fun oneNewSongLeavesTheOthersAlone() = runTest {
        val phone = device("手机")
        phone.write { data -> data.copy(playlists = data.playlists.map { it.copy(songs = List(300, ::track)) }) }
        phone.write { it }
        val before = phone.writes()
        phone.write { data -> data.copy(playlists = data.playlists.map { it.copy(songs = listOf(track(900, addedAt = 2_000_000)) + it.songs, modifiedAt = it.modifiedAt + 1) }) }
        assertTrue(phone.writes() - before < 12, "写了 ${phone.writes() - before} 行")
        assertEquals(listOf("1900") + List(300) { "${1000 + it}" }, phone.library.playlistSongs(FAVORITES_ID).map { it.id })
    }

    /** 随便怎么增删改排，写进有内容的曲库和写进空的，读出来都一样 */
    @Test
    fun partialWritesGiveTheSameLibraryAsWritingEverything() = runTest {
        val random = Random(20261227)
        val phone = device("手机")
        var songs = List(12, ::track)
        var fresh = 100
        repeat(12) { round ->
            songs = when (random.nextInt(5)) {
                0 -> songs.shuffled(random)
                1 -> songs.filter { random.nextInt(4) > 0 }
                2 -> songs.toMutableList().apply { add(random.nextInt(size + 1), track(fresh++)) }
                3 -> songs.map { if (random.nextInt(3) == 0) it.copy(matchedLyric = "改过 $round", lyricSyncRevision = round + 1L, lyricSyncEdited = true) else it }
                else -> listOf(track(fresh++)) + songs
            }.mapIndexed { index, song -> song.copy(addedAt = 2_000_000L - index) }
            val lists = listOf(songs, songs.filter { it.id % 2 == 0L }).mapIndexed { index, list -> SyncPlaylist(id = 7L + index, name = "歌单 $index", songs = list, createdAt = 7, modifiedAt = 10L + round) }
            val kept = if (round % 7 == 6) listOf(lists[0], lists[1].copy(isDeleted = true, songs = emptyList())) else lists.shuffled(random)
            val plays = songs.shuffled(random).take(5).mapIndexed { index, song -> SyncRecentPlay(song.id, song, 10_000L * (round + 1) - index, "平板", index * 10L) }
            fun change(data: SyncData) = data.copy(
                playlists = data.playlists.filter { it.id == FAVORITES_ID } + kept, recentPlays = plays,
                favoritePlaylists = songs.take(3).map { SyncFavoritePlaylist(id = it.id, name = it.name, source = "netease", songs = songs.take(2), sortOrder = it.id) }
            )
            val empty = device("空的")
            for (target in listOf(phone, empty)) target.write(::change)
            phone.sync.snapshot().use { mine -> empty.sync.snapshot().use { theirs ->
                fun SyncData.lists() = playlists.filter { it.id != FAVORITES_ID && !it.isDeleted }
                assertEquals(theirs.data.lists(), mine.data.lists(), "第 $round 轮的歌单")
                assertEquals(theirs.data.favoritePlaylists, mine.data.favoritePlaylists, "第 $round 轮的收藏")
                val newest = plays.map { it.song.id }.toSet()
                assertEquals(theirs.data.recentPlays.map { it.copy(deviceId = "") }, mine.data.recentPlays.filter { it.song.id in newest }.map { it.copy(deviceId = "") }, "第 $round 轮的历史")
            } }
            assertEquals(empty.collections.saved(), phone.collections.saved())
        }
    }

    @Test
    fun localFilesKeepTheirPlaceWhenSongsMoveAround() = runTest {
        val phone = device("手机")
        phone.write { data -> data.copy(playlists = data.playlists.map { it.copy(songs = List(4, ::track)) }) }
        phone.library.addToPlaylist(FAVORITES_ID, listOf(song("mp3", platform = Platform.LOCAL)))
        phone.library.reorderPlaylist(FAVORITES_ID, listOf("netease:1000", "netease:1001", "local:mp3", "netease:1002", "netease:1003"))
        phone.write { data ->
            val songs = data.playlists.first().songs.associateBy { it.id }
            data.copy(playlists = data.playlists.map { list -> list.copy(songs = listOf(1003L, 1001L, 1000L).mapIndexed { index, id -> songs.getValue(id).copy(addedAt = 9_000_000L - index) }) })
        }
        assertEquals(listOf("1003", "1001", "mp3", "1000"), phone.library.playlistSongs(FAVORITES_ID).map { it.id })
    }

    @Test
    fun playsForgottenElsewhereAreRemovedUnlessPlayedAgain() = runTest {
        val phone = device("手机")
        phone.write { data -> data.copy(recentPlays = List(3) { SyncRecentPlay(1000L + it, track(it), 1_000L + it, "平板", 0L) }) }
        phone.library.recordPlay(phone.library.recentlyPlayed(5).single { it.song.id == "1001" }.song)
        phone.write { data ->
            data.copy(recentPlays = data.recentPlays.filter { it.song.id == 1001L }, recentPlayDeletions = List(2) { SyncRecentPlayDeletion(data.recentPlays.first { play -> play.song.id == 1000L + it }.song.id, "netease", null, 5_000, "平板") })
        }
        val identities = phone.sync.snapshot().use { data -> data.data.recentPlays.map { it.song.id } }
        assertEquals(setOf(1001L, 1002L), identities.toSet(), "又听过的和没删过的要留着")
    }

    /** 同一个视频在两份记录里编号写法不同，删掉的是其中一份。留下的那份没被删过，就不能跟着没了 */
    @Test
    fun aPlayUnderAnotherIdentityIsNotForgotten() = runTest {
        val phone = device("手机")
        val old = SyncSong(id = 170_001, name = "视频", artist = "甲", album = "Bilibili||", channelId = "bilibili", audioId = "170001")
        val new = old.copy(audioId = BiliVideoIds.toBvid(170_001))
        assertNotEquals(old.stableKey(), new.stableKey())
        phone.write { it.copy(recentPlays = listOf(SyncRecentPlay(old.id, old, 1_000, "平板", 0L))) }
        val gone = old.identity()
        phone.write { it.copy(recentPlays = listOf(SyncRecentPlay(new.id, new, 2_000, "平板", 30L)), recentPlayDeletions = listOf(SyncRecentPlayDeletion(gone.id, gone.album, gone.mediaUri, 5_000, "平板"))) }
        assertEquals(listOf(2_000L), phone.sync.snapshot().use { data -> data.data.recentPlays.map { it.playedAt } })
        phone.write { it.copy(recentPlays = emptyList(), recentPlayDeletions = listOf(SyncRecentPlayDeletion(new.identity().id, new.identity().album, new.identity().mediaUri, 5_000, "平板"))) }
        assertEquals(emptyList(), phone.sync.snapshot().use { it.data.recentPlays })
    }

    /** 旧版本留下的删除记录用的是没有整理过的编号，合并时算数，写回来也要算数 */
    @Test
    fun aDeletionUnderTheRawNumberStillCounts() = runTest {
        val phone = device("手机")
        val video = SyncSong(id = 7, name = "视频", artist = "甲", album = "Bilibili|8", channelId = "bilibili", audioId = BiliVideoIds.toBvid(170_001))
        val raw = SyncRecentPlayDeletion(video.id, video.album, null, 5_000, "旧手机")
        assertNotEquals(raw.stableKey(), video.stableKey())
        phone.write { it.copy(recentPlays = listOf(SyncRecentPlay(video.id, video, 1_000, "平板", 0L))) }
        phone.write { it.copy(recentPlays = emptyList(), recentPlayDeletions = listOf(raw)) }
        assertEquals(emptyList(), phone.library.recentlyPlayed(5))
    }

    /** 歌单已经写进去了，后面的统计才出错。下次同步没有东西要写，这次不说的话页面一直是旧的 */
    @Test
    fun pagesHearAboutPlaylistsEvenWhenTheStatisticsFail() = runTest {
        val phone = device("手机")
        val before = phone.context.revision.value
        val own = phone.sync.snapshot()
        val broken = object : SyncPlaybackSource by own.playback {
            override fun openTracks(): Nothing = error("读不了")
        }
        val changed = own.data.copy(playlists = own.data.playlists + SyncPlaylist(id = 7, name = "跑步", songs = List(2, ::track), createdAt = 7, modifiedAt = 7))
        SyncDataset(changed, broken).use { assertTrue(runCatching { phone.sync.apply(it, true, phone.sync.mutationVersion()) }.isFailure) }
        assertEquals(listOf("我喜欢的音乐", "跑步"), phone.names())
        assertEquals(before + 1, phone.context.revision.value)
    }

    /** 同步完重读改过的歌名时，用户正好又改了一首，不能被读到的旧名字盖回去 */
    @Test
    fun aNameChangedWhileReloadingIsKept() = runBlocking<Unit> {
        val phone = device("手机")
        val edits = SongEditStore(phone.context)
        val songs = songs(400)
        phone.library.addToPlaylist(FAVORITES_ID, songs)
        edits.saveAll(songs) { _, _ -> SongEdit(title = "旧", lyric = "词".repeat(2_000)) }
        repeat(40) { round ->
            val loading = async { edits.loadRenamed() }
            repeat(round % 8) { yield() }
            edits.save(songs[round], SongEdit(title = "新 $round"))
            loading.await()
            assertEquals("新 $round", edits.decorate(songs[round]).title)
        }
    }

    /** 平台列表里的歌名从内存里取，它换新比同步的通知晚。换了不再说一次的话，开着的页面一直是旧名字 */
    @Test
    fun pagesHearAboutNamesChangedElsewhere() = runTest {
        val phone = device("手机")
        val edits = SongEditStore(phone.context)
        phone.write { data -> data.copy(playlists = data.playlists.map { it.copy(songs = listOf(track(1).copy(customName = "新名字"))) }) }
        val before = phone.context.revision.value
        edits.loadRenamed()
        assertEquals("新名字", edits.decorate(song("1001")).title)
        assertEquals(before + 1, phone.context.revision.value)
        edits.loadRenamed()
        assertEquals(before + 1, phone.context.revision.value, "没变就不用说")
        edits.save(song("1001"), SongEdit(title = "自己改的", lyric = "词"))
        val own = phone.context.revision.value
        edits.loadRenamed()
        assertEquals(own, phone.context.revision.value, "自己刚改的也已经说过了")
    }

    /** 同一个视频两种编号的记录会归到同一首歌，只有较早的那份改过名字 */
    @Test
    fun aNameInTheOlderOfTwoPlaysIsShown() = runTest {
        val phone = device("手机")
        val old = SyncSong(id = 170_001, name = "视频", artist = "甲", album = "Bilibili||", channelId = "bilibili", audioId = "170001")
        val new = old.copy(audioId = BiliVideoIds.toBvid(170_001))
        val plays = listOf(SyncRecentPlay(new.id, new, 2_000, "平板", 0L), SyncRecentPlay(old.id, old.copy(customName = "新名字"), 1_000, "电脑", 0L))
        phone.write { it.copy(recentPlays = plays) }
        assertEquals(listOf("新名字" to 2_000L), phone.library.recentlyPlayed(5).map { it.song.title to it.lastPlayedAt })
        val before = phone.context.revision.value
        phone.write { it.copy(recentPlays = plays) }
        assertEquals(before, phone.context.revision.value, "两份都没变，不用再写一遍")
    }

    /** 从结果里少一首，别的设备会当成是在这台上删掉的 */
    @Test
    fun songsWithADamagedRecordAreStillSynced() = runTest {
        val phone = device("手机")
        phone.write { data ->
            data.copy(
                playlists = data.playlists.map { it.copy(songs = List(3, ::track)) },
                recentPlays = List(3) { SyncRecentPlay(1000L + it, track(it), 5_000L - it, "平板", 0L) }
            )
        }
        phone.context.database.use {
            val damaged = byteArrayOf(0x0A, 0x7F)
            execute("UPDATE playlist_items SET sync = ? WHERE song_key = 'netease:1001'", damaged)
            execute("UPDATE history SET sync = ? WHERE song_key = 'netease:1001'", damaged)
        }
        phone.sync.snapshot().use { data ->
            assertEquals(listOf(1000L, 1001L, 1002L), data.data.playlists.single().songs.map { it.id })
            assertEquals(listOf(1000L, 1001L, 1002L), data.data.recentPlays.map { it.song.id })
        }
    }

    /** 手机上一个应用只能同时开着 256 个文件，每次同步漏一个的话，几天后就什么都打不开了 */
    @Test
    fun readingAsideAgainAndAgainLeavesNoFilesOpen() = runTest {
        val phone = device("手机")
        phone.library.addToPlaylist(FAVORITES_ID, songs(3))
        repeat(400) { round ->
            if (round % 10 == 0) phone.library.addToPlaylist(FAVORITES_ID, listOf(song("${100 + round}")))
            phone.context.database.readAside { queryOne("SELECT COUNT(*) FROM playlist_items") { it.getLong(0) } }
        }
        assertTrue(Device("平板", clock).library.isNew(), "还能再打开一个库")
    }

    /** 同步在旁边慢慢读的时候，界面照样读写；它看到的是开始时的样子，也认得出后来变过 */
    @Test
    fun readingAsideDoesNotHoldUpOthers() = runBlocking<Unit> {
        val phone = device("手机")
        phone.library.addToPlaylist(FAVORITES_ID, songs(3))
        val database = phone.context.database
        val counted = "SELECT COUNT(*) FROM playlist_items"
        val aside = database.readAside {
            // 旁边那次还没读完，主队列上的读和写都能做完
            runBlocking {
                assertEquals(3, database.use { queryOne(counted) { it.getLong(0) } })
                phone.library.addToPlaylist(FAVORITES_ID, listOf(song("9")))
            }
            queryOne(counted) { it.getLong(0) }
        }
        assertEquals(3, aside.value)
        assertFalse(database.use { aside.isCurrent(this) })
        val next = async { database.readAside { queryOne(counted) { it.getLong(0) } } }.await()
        assertEquals(4, next.value)
        assertTrue(database.use { next.isCurrent(this) })
        assertTrue(runCatching { database.readAside { execute("DELETE FROM playlist_items") } }.isFailure, "旁边那个连接不能写")
    }

    @Test
    fun savedListFollowsEveryChange() = runTest {
        val phone = device("手机")
        val album = CollectionRef(Platform.NETEASE, CollectionKind.ALBUM, "18905", "叶惠美", coverUrl = "https://p1.music.126.net/a.jpg", trackCount = 11)
        phone.collections.setSaved(album, true, songs(3))
        val saved = phone.collections.saved().single()
        assertEquals(listOf("叶惠美", "https://p1.music.126.net/a.jpg", "11"), listOf(saved.title, saved.coverUrl, "${saved.trackCount}"))
        assertEquals(3, phone.collections.songs(album).size)
        phone.write { data -> data.copy(favoritePlaylists = data.favoritePlaylists + SyncFavoritePlaylist(id = 3, name = "别处收藏的", source = "netease", sortOrder = Long.MAX_VALUE)) }
        assertEquals(listOf("别处收藏的", "叶惠美"), phone.collections.saved().map { it.title })
        assertTrue(runCatching { phone.context.edit { execute("DELETE FROM saved_collections"); error("中途失败") } }.isFailure)
        phone.collections.setSaved(album, false)
        assertEquals(listOf("别处收藏的"), phone.collections.saved().map { it.title })
        phone.write { it.copy(favoritePlaylists = emptyList()) }
        assertEquals(emptyList(), phone.collections.saved())
    }

    @Test
    fun renamedSongsAreReadWithoutTheirLyrics() = runTest {
        val phone = device("手机")
        phone.write { data ->
            data.copy(playlists = data.playlists.map { list ->
                list.copy(songs = listOf(track(1).copy(customName = "新名字", customArtist = "新歌手"), track(2).copy(lyricSyncRevision = 3, lyricSyncEdited = true, matchedLyric = "只改了歌词")))
            })
        }
        val edits = SongEditStore(phone.context)
        val songs = listOf(song("1001"), song("1002"))
        edits.loadRenamed()
        assertEquals(listOf(songs[0].copy(title = "新名字", artist = "新歌手"), songs[1]), edits.decorate(songs))
        assertEquals(2, phone.rows("SELECT song_key FROM song_edits").size)
    }
}
