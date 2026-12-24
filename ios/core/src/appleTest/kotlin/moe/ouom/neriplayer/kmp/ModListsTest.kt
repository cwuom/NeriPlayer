package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.kmp.library.Database
import moe.ouom.neriplayer.kmp.library.Database.Companion.FAVORITES_ID
import moe.ouom.neriplayer.kmp.library.SongEdit
import moe.ouom.neriplayer.kmp.library.createDatabaseDispatcher
import moe.ouom.neriplayer.kmp.library.createSqliteDriver
import moe.ouom.neriplayer.kmp.library.value
import moe.ouom.neriplayer.kmp.mod.ModArranging
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.DetailSection
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.SearchKind
import moe.ouom.neriplayer.kmp.model.SearchPage
import moe.ouom.neriplayer.kmp.model.SectionKind
import moe.ouom.neriplayer.kmp.model.Shelf
import moe.ouom.neriplayer.kmp.model.ShelfId
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.playback.AudioEngine
import moe.ouom.neriplayer.kmp.playback.EngineItem
import moe.ouom.neriplayer.kmp.playback.RepeatMode

/** 模组改搜索、歌单、首页，以及歌名和封面。改的只是显示，存下来的都要是原来的 */
internal class ModListsTest : ModTestCase() {
    /** 一装上就开始放 */
    private inner class Starter : AudioEngine by SilentEngine() {
        var token = 0L

        override fun load(item: EngineItem, startMs: Long, autoplay: Boolean) {
            token = item.token
            core.player.onPlaybackChanged(item.token, playing = autoplay, buffering = false)
        }
    }

    private fun song(id: Int, title: String = "歌 $id", platform: Platform = Platform.NETEASE) =
        Song(platform, id = "$id", title = title, artist = "歌手", album = "专辑", durationMs = 200_000, coverUrl = "https://p1.music.126.net/$id.jpg")

    private fun file(name: String) = Song(Platform.LOCAL, id = name, title = name, artist = "歌手", durationMs = 200_000, relativePath = "$name.mp3")

    private fun script(id: String, permission: String, body: String) =
        "/**\n * @neri 1\n * @id com.example.$id\n * @name $id\n * @permission $permission\n */\n" + body.trimIndent()

    private fun said(id: String): List<String> = core.mods.logs(id).asReversed().map { it.message }

    /** 另开一个连接去看，存进去的到底是什么 */
    private val saved by lazy { Database("$folder/library.db", createSqliteDriver(), createDatabaseDispatcher()) }

    private suspend fun queueSaved(): String = saved.use { value("playback_queue") }.orEmpty()

    @Test
    fun aModChangesTheWordsAndTheResultsOfASearch() = withMods {
        val id = install(
            script(
                "search", "search.modify",
                """
                let asked = 0
                neri.hook('search.query', ({ source, query }) => source === 'netease' ? query + ' 现场 ' + ++asked : undefined)
                neri.hook('search.results', ({ source, query, items }) => {
                  console.log(source + ' ' + query + ' ' + items.length)
                  return items.filter((it) => !/伴奏/.test(it.title)).map((it) => ({ ...it, title: it.title.replace('【4K】', '') })).reverse()
                })
                """
            ), "search.modify"
        )
        val words = mutableListOf<String>()
        suspend fun search(platform: Platform, isFirstPage: Boolean, vararg found: Song) =
            core.mods.lists.search(platform, "server", "歌", isFirstPage) { words += it; SearchPage(found.toList(), hasMore = true) }

        val first = search(Platform.NETEASE, true, song(1, "【4K】甲"), song(2, "乙 伴奏"), song(3))
        assertEquals(listOf("歌 3", "甲"), first.songs.map { it.title })
        assertTrue(first.hasMore)
        search(Platform.NETEASE, false, song(4))
        search(Platform.NETEASE, true, song(4))
        // 服务器上的是用户自己的歌
        val own = listOf(song(5, "【4K】", Platform.SUBSONIC))
        assertEquals(own, search(Platform.SUBSONIC, true, *own.toTypedArray()).songs)
        assertEquals(listOf("歌 现场 1", "歌 现场 1", "歌 现场 2", "歌"), words)
        assertEquals("netease 歌 3", said(id).first())

        answer = """{"code":200,"result":{"songCount":2,"songs":[
            {"id":1,"name":"【4K】晴天","ar":[{"id":1,"name":"周杰伦"}],"al":{"id":1,"name":"叶惠美"},"dt":269000},
            {"id":2,"name":"晴天 伴奏","ar":[{"id":1,"name":"周杰伦"}],"al":{"id":1,"name":"叶惠美"},"dt":269000}]}}"""
        val shown = core.catalog.search(Platform.NETEASE, "晴天", SearchKind.SONGS, 0, null, null).songs.single()
        assertEquals("晴天", shown.title)
        // 搜到以后收藏、存成歌单、下载，留下的都是平台上的歌名
        core.setFavorite(shown, true)
        assertEquals("【4K】晴天", core.playlistSongs(FAVORITES_ID).single().title)
        assertEquals("【4K】晴天", core.originals(listOf(shown)).single().title)
        // 用户自己改过歌名以后，以用户的为准
        core.details.save(shown, SongEdit(title = "晴天（我的）"))
        assertEquals("晴天（我的）", core.catalog.search(Platform.NETEASE, "晴天", SearchKind.SONGS, 0, null, null).songs.single().title)
    }

    @Test
    fun aModArrangesPlaylists() = withMods {
        var arranging = ModArranging()
        val watching = core.mods.lists.observe { arranging = it }
        until("nobody arranges") { arranging == ModArranging() }
        val id = install(
            script(
                "tidy", "lists.modify",
                """
                neri.hook('playlist.load', ({ source, id, title, items }) => {
                  console.log(source + '/' + id + '/' + title)
                  return items.filter((it) => !/伴奏/.test(it.title)).map((it) => ({ ...it, title: '净 ' + it.title, coverUrl: 'https://example.com/x.jpg' })).reverse()
                })
                """
            ), "lists.modify"
        )
        until("playlists are arranged") { arranging.playlists != 0 }
        val before = arranging
        assertEquals(0, before.shelves)
        val songs = listOf(song(1), song(2, "二 伴奏"), song(3))
        suspend fun open(platform: Platform, kind: CollectionKind, collection: String, ownerId: String = "") =
            core.mods.lists.playlist(CollectionRef(platform, kind, collection, "名字", ownerId = ownerId), songs).map { it.title }

        val renamed = listOf("净 歌 3", "净 歌 1")
        assertEquals(renamed, open(Platform.NETEASE, CollectionKind.PLAYLIST, "7"))
        assertEquals(renamed, open(Platform.NETEASE, CollectionKind.ALBUM, "8"))
        assertEquals(renamed, open(Platform.YOUTUBE, CollectionKind.PLAYLIST, "PL1"))
        assertEquals(renamed, open(Platform.MOD, CollectionKind.PLAYLIST, "com.example.studio:top"))
        // 视频收藏夹和本地歌单只能挑选和排序
        assertEquals(listOf("歌 3", "歌 1"), open(Platform.BILIBILI, CollectionKind.FAVORITE_FOLDER, "9"))
        assertEquals(listOf("歌 3", "歌 1"), open(Platform.BILIBILI, CollectionKind.FAVORITE_FOLDER, "9", ownerId = "5"))
        assertEquals(listOf("歌 3", "歌 1"), core.mods.lists.localPlaylist(12, "本地", songs).map { it.title })
        // 歌手页和视频的分集不是歌单
        assertEquals(songs.map { it.title }, open(Platform.NETEASE, CollectionKind.ARTIST, "1"))
        assertEquals(songs.map { it.title }, open(Platform.BILIBILI, CollectionKind.VIDEO, "BV1"))
        // 换封面要另一项权限
        assertEquals(song(3).coverUrl, core.mods.lists.playlist(CollectionRef(Platform.NETEASE, CollectionKind.PLAYLIST, "7", ""), songs).first().coverUrl)
        val server = CollectionRef(Platform.SUBSONIC, CollectionKind.PLAYLIST, "home/3", "服务器")
        core.mods.lists.playlist(server, songs)
        val asked = said(id)
        assertEquals(
            listOf(
                "netease/7/名字", "netease/album-8/名字", "youtube/PL1/名字", "com.example.studio/top/名字",
                "bilibili/created_favorite-9/名字", "bilibili/collected_favorite-9/名字", "local/12/本地", "netease/7/"
            ), asked.dropLast(1)
        )
        assertTrue(Regex("server/[0-9a-f]{32}/服务器").matches(asked.last()), asked.last())

        core.mods.setOn(id, false)
        until("nobody arranges any more") { arranging == ModArranging() }
        assertSame(songs, core.mods.lists.localPlaylist(12, "本地", songs))
        core.mods.setOn(id, true)
        until("the lists are asked about again") { arranging.playlists > before.playlists }
        watching.cancel()
    }

    @Test
    fun aModArrangesTheHomePage() = withMods {
        val id = install(
            script(
                "home", "lists.modify",
                """
                neri.hook('recommend.results', ({ source, section, type, items }) => {
                  console.log([source, section, type, items.length].join(' '))
                  if (section === 'top_hot') return []
                  return items.filter((it) => it.title !== '不要').map((it) => ({ ...it, title: '改 ' + it.title }))
                })
                """
            ), "lists.modify"
        )
        val lists = core.mods.lists
        fun card(title: String) = CollectionRef(Platform.NETEASE, CollectionKind.PLAYLIST, title, title)
        assertEquals(listOf("改 歌 1"), lists.shelf(Shelf(ShelfId.DAILY_SONGS, songs = listOf(song(1), song(2, "不要")))).songs.map { it.title })
        assertEquals(emptyList(), lists.shelf(Shelf(ShelfId.HOT_SONGS, songs = listOf(song(1)))).songs)
        // 卡片只能挑选和排序
        assertEquals(listOf("好听"), lists.shelf(Shelf(ShelfId.RECOMMENDED_PLAYLISTS, listOf(card("不要"), card("好听")))).collections.map { it.title })
        assertEquals(listOf("歌 1"), lists.shelf(Shelf(ShelfId.BILI_HOT, songs = listOf(song(1), song(2, "不要")))).songs.map { it.title })
        val server = Shelf(ShelfId.SERVER_RANDOM, songs = listOf(song(1, "不要", Platform.SUBSONIC)))
        assertSame(server, lists.shelf(server))
        assertEquals(emptyList(), lists.youtubeSection(DetailSection(SectionKind.entries.last(), listOf(card("不要")), title = "今日")).collections)
        assertEquals(
            listOf(
                "netease daily_recommend songs 2", "netease top_hot songs 1", "netease personalized playlists 2", "bilibili music_hot playlists 2", "youtube 今日 playlists 1"
            ), said(id)
        )
    }

    @Test
    fun theNamesOfTheSongsBeingPlayedAreCorrectedAndPutBack() = withMods {
        val speaker = Starter()
        withContext(main) { core.player.attach(speaker) }
        val id = install(
            script(
                "names", "metadata.modify",
                """
                neri.hook('metadata.load', ({ song }) => {
                  console.log('asked ' + song.title)
                  return /官方/.test(song.title) ? { title: song.title.replace('官方 MV ', '') } : undefined
                })
                """
            ), "metadata.modify"
        )
        fun queue() = core.player.current.queue.songs.map { it.title }
        withContext(main) { core.player.play(listOf("官方 MV 甲", "乙", "官方 MV 丙").map(::file), 1, shuffle = false) }
        // 正在放的不用改，后面那首提前改好
        until("the next song is corrected") { queue() == listOf("官方 MV 甲", "乙", "丙") }
        assertEquals("乙", core.player.current.song?.title)
        withContext(main) { core.player.previous() }
        until("the current song is corrected") { core.player.current.song?.title == "甲" }
        assertEquals(3, said(id).count { it.startsWith("asked") }, said(id).toString())
        // 历史和存下来的队列里仍是原来的
        withContext(main) { for (second in 1L..60L) core.player.onProgress(speaker.token, second * 1_000, 200_000) }
        until("the play is recorded") { core.recentlyPlayed(5).isNotEmpty() }
        assertEquals("官方 MV 甲", core.recentlyPlayed(1).single().song.title)
        withContext(main) { core.player.setRepeat(RepeatMode.ALL) }
        until("the queue is saved") { "ALL" in queueSaved() }
        assertTrue("官方 MV 甲" in queueSaved() && "官方 MV 丙" in queueSaved())
        assertFalse("\"甲\"" in queueSaved() || "\"丙\"" in queueSaved())

        // 改过名的歌再由用户编辑，只留下用户改的那一样
        val shown = core.player.current.queue.songs.first()
        val edited = core.details.save(shown, SongEdit(artist = "我写的"))
        assertEquals("甲" to "我写的", edited.title to edited.artist)
        assertEquals("官方 MV 甲" to "我写的", core.originals(listOf(edited)).single().run { title to artist })

        core.mods.setOn(id, false)
        until("the old names are back") { queue() == listOf("官方 MV 甲", "乙", "官方 MV 丙") }
        assertEquals("我写的", core.player.current.queue.songs.first().artist)
        core.mods.setOn(id, true)
        until("the name is corrected again") { core.player.current.song?.title == "甲" }
    }
}
