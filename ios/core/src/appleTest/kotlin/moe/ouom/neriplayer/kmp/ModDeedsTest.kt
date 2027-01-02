package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.kmp.comments.CommentSort
import moe.ouom.neriplayer.kmp.library.Database
import moe.ouom.neriplayer.kmp.mod.ModLevelChoice
import moe.ouom.neriplayer.kmp.mod.ModNoticeKind
import moe.ouom.neriplayer.kmp.mod.ModQualityChoice
import moe.ouom.neriplayer.kmp.mod.ModQualityPlace
import moe.ouom.neriplayer.kmp.mod.ModRadioState
import moe.ouom.neriplayer.kmp.mod.ModSource
import moe.ouom.neriplayer.kmp.mod.ModSyncChoice
import moe.ouom.neriplayer.kmp.mod.ModSyncKind
import moe.ouom.neriplayer.kmp.model.AudioQuality
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException

/** 对模组平台上的内容做的事：喜欢、上报、电台、评论、链接、收藏和单独选音质 */
internal class ModDeedsTest : ModPlayerCase() {
    private fun modSong(id: String) = song(ModSongRef(ID, id).audioId).copy(platform = Platform.MOD, title = id)
    private fun page(kind: CollectionKind, id: String) = CollectionRef(Platform.MOD, kind, "$ID:$id", "标题 $id", "副标题", null, 3)

    /** 脚本把每次被问到的都记进日志 */
    private fun asked(what: String) = said(ID).filter { it.startsWith("$what ") }

    private suspend fun start(song: Song) = withContext(main) { core.player.play(listOf(song), 0, shuffle = false) }

    private suspend fun isPlaying(id: String) = until("$id plays") { core.player.current.song?.id == ModSongRef(ID, id).audioId }

    @Test
    fun likingASongIsPassedOnOnlyWhenTheUserWantsIt() = withPlayer {
        install(PLATFORM)
        until("both switches are offered and off") {
            mod(ID).syncs == listOf(ModSyncChoice(ModSyncKind.LIKES, false), ModSyncChoice(ModSyncKind.PLAYS, false))
        }
        core.setFavorite(modSong("a"), true)
        core.setFavorite(song("1"), true)
        delay(200)
        assertEquals(emptyList(), asked("like"))
        core.mods.deeds.setSynced(ID, ModSyncKind.LIKES, true)
        until("what was already there is told") { asked("like") == listOf("like a true") }
        core.setFavorite(modSong("b"), true)
        until("a new one follows") { asked("like").last() == "like b true" }
        core.setFavorite(modSong("a"), false)
        until("taking it back follows too") { asked("like").last() == "like a false" }
        // 在平台那边喜欢的歌，放到它时会补进收藏
        start(modSong("theirs"))
        until("the heart is copied over") { core.playlistSongs(Database.FAVORITES_ID).any { it.title == "theirs" } }
        assertEquals(3, asked("like").size, "这首平台已经知道，不用再告诉它")
        core.setFavorite(modSong("broken"), true)
        until("the user hears about it") { surface.notices.any { it.kind == ModNoticeKind.NOT_LIKED } }
        assertTrue(core.playlistSongs(Database.FAVORITES_ID).any { it.title == "broken" })
        core.mods.deeds.setSynced(ID, ModSyncKind.LIKES, false)
        until("it is off") { mod(ID).syncs.none { it.isOn } }
        val before = asked("like").size
        core.setFavorite(modSong("c"), true)
        delay(300)
        assertEquals(before, asked("like").size)
    }

    @Test
    fun aHeardSongIsReportedToItsOwnPlatform() = withPlayer {
        install(PLATFORM)
        core.mods.deeds.setSynced(ID, ModSyncKind.PLAYS, true)
        until("it is on") { mod(ID).syncs.last().isOn }
        delay(100)
        start(modSong("a"))
        isPlaying("a")
        until("it sounds") { core.player.current.stream != null }
        listen(0..8)
        play("甲")
        until("the platform hears of it") { asked("played").isNotEmpty() }
        listen(0..5)
        play("乙")
        delay(300)
        val (_, id, ms, completed) = asked("played").single().split(' ')
        assertEquals("a" to "false", id to completed)
        assertTrue(ms.toLong() in 5_000L..9_000L, ms)
    }

    @Test
    fun aStationGoesOnUntilTheUserPlaysSomethingElse() = withPlayer {
        install(PLATFORM)
        var state = ModRadioState()
        val watching = core.mods.radio.observe { state = it }
        var sources = emptyList<ModSource>()
        val listing = core.mods.sources.observe { sources = it }
        until("the source has a station") { sources.singleOrNull()?.hasRadio == true }
        assertTrue(core.mods.radio.canStart(modSong("a")))
        core.mods.radio.start(modSong("a"))
        until("it plays") { state == ModRadioState(ID, modSong("a")) && core.player.current.song?.title == "from a 0-0" }
        assertEquals(listOf("from a 0-0", "from a 0-1", "from a 0-2"), core.player.current.queue.songs.map { it.title }.take(3))
        withContext(main) { core.player.jumpTo(core.player.current.queue.songs.lastIndex) }
        until("more songs arrive") { core.player.current.queue.songs.size > 3 }
        // 开播就会补一批；补得快时，跳到最后一首又会再要一批，所以只看第二次
        val (opening, refill) = asked("radio")
        assertTrue("recent" !in opening && refill.endsWith("recent 3"), asked("radio").toString())
        play("甲")
        until("it stops by itself") { state == ModRadioState() }
        assertEquals(1, core.player.current.queue.songs.size)
        core.mods.radio.start(modSong("nothing"))
        until("there is nothing to play") { surface.notices.lastOrNull()?.kind == ModNoticeKind.RADIO_EMPTY }
        assertEquals("甲", core.player.current.song?.title)
        core.mods.radio.start(ID, null)
        until("the platform picks on its own") { state.modId == ID && !state.isStarting }
        core.mods.setOn(ID, false)
        withContext(main) { core.player.jumpTo(core.player.current.queue.songs.lastIndex) }
        until("a mod that is off cannot go on") { state == ModRadioState() }
        watching.cancel()
        listing.cancel()
    }

    @Test
    fun aScriptCanStartAndStopItsOwnStation() = withPlayer {
        install(PLATFORM.replace(" * @permission source", " * @permission source\n * @permission player.control\n * @permission ui.menu") + """

            neri.menu({ id: 'go', title: '漫游', onClick: async (song) => {
              if (await neri.player.radio() !== 'off') await neri.player.stopRadio()
              else await neri.player.startRadio(song.title === '甲' ? undefined : song)
              console.log('now ' + await neri.player.radio())
            } })
        """.trimIndent(), "player.control")
        var state = ModRadioState()
        val watching = core.mods.radio.observe { state = it }
        runOnlyMenu(file("甲"))
        until("it plays") { state.modId == ID && !state.isStarting && core.player.current.song?.title == "from all 0-0" }
        val waiting = core.player.current.queue.songs.map { it.key }
        runOnlyMenu(file("甲"))
        until("the script stopped it") { state == ModRadioState() && said(ID).last() == "now off" }
        assertEquals("from all 0-0", core.player.current.song?.title)
        // 停下之前可能又接上了几首
        assertEquals(waiting, core.player.current.queue.songs.map { it.key }.take(waiting.size), "正在放的和排好的都留着")

        runOnlyMenu(modSong("a"))
        until("it follows the song") { core.player.current.song?.title == "from a 0-0" && !state.isStarting }
        core.mods.setGranted(ID, "player.control", false)
        withContext(main) { core.player.jumpTo(core.player.current.queue.songs.lastIndex) }
        until("without the permission it does not go on") { state == ModRadioState() }

        val mute = install(script("mute", listOf("player.control"), "neri.player.startRadio().catch((error) => console.log(error.message))"), "player.control")
        until("a mod without a source has no station") { said(mute).any { "offer radio()" in it } }
        watching.cancel()
    }

    @Test
    fun commentsOfAModAreShownLikeTheOthers() = withPlayer {
        install(PLATFORM)
        until("it can comment") { core.comments.isAvailable(modSong("a")) }
        val rights = assertNotNull(core.comments.modRights(modSong("a")))
        assertTrue(rights.canWrite && rights.canLike && !rights.needsSignIn)
        assertNull(core.comments.modRights(song("1")))
        val first = core.comments.page(modSong("a"), CommentSort.HOT, 1, null)
        assertEquals(12L to true, first.total to first.hasMore)
        val comment = first.comments.first()
        assertEquals(listOf("小明", "好听", "4", "2"), listOf(comment.userName, comment.text, comment.likes.toString(), comment.replyCount.toString()))
        assertEquals("回复 c1", core.comments.replies(modSong("a"), "c1", 1, null).comments.single().text)
        core.comments.setLiked(modSong("a"), "c1", true, "")
        core.comments.send(modSong("a"), "我也喜欢", "c1", null, "")
        until("both arrive") { asked("comment") == listOf("comment 我也喜欢 c1") && asked("likeComment") == listOf("likeComment c1 true") }
        assertEquals(ErrorKind.MOD, assertFailsWith<NeriException> { core.comments.page(modSong("broken"), CommentSort.NEWEST, 1, null) }.kind)
    }

    @Test
    fun writingNeedsAnAccountWhenThePlatformHasThem() = withPlayer {
        install(PLATFORM.replace("  name: '示例音乐',", "  name: '示例音乐',\n  login: { fields: [{ key: 'user', title: '名字' }], submit: async ({ user }) => ({ name: user, session: {} }) },").replace(" * @permission source", " * @permission source\n * @permission account"), "account")
        until("it can comment") { core.comments.modRights(modSong("a"))?.needsSignIn == true }
        assertEquals("好听", core.comments.page(modSong("a"), CommentSort.HOT, 1, null).comments.single().text)
        assertEquals(ErrorKind.LOGIN_REQUIRED, assertFailsWith<NeriException> { core.comments.send(modSong("a"), "你好", null, null, "") }.kind)
        assertEquals(emptyList(), mod(ID).syncs, "没登录就没有账号可以同步")
        assertFailsWith<NeriException> { core.resolveForDownload(modSong("guests"), AudioQuality.HIGH) }
        val follow = assertNotNull(core.mods.deeds.follow(modSong("guests")))
        assertTrue(follow.isLogin)
        core.mods.deeds.run(follow)
        until("the sign-in opens") { surface.signIns == listOf(ID) }
        core.mods.logins.signIn(ID, mapOf("user" to "小明"))
        until("the account counts") { core.comments.modRights(modSong("a"))?.needsSignIn == false && mod(ID).syncs.size == 2 }
        core.comments.send(modSong("a"), "你好", null, null, "")
        assertEquals(1, asked("comment").size)
    }

    @Test
    fun linksGoBothWays() = withPlayer {
        install(PLATFORM)
        until("it can link") { core.mods.deeds.canLink(page(CollectionKind.ALBUM, "9")) }
        assertEquals("https://www.example.com/song/a", core.mods.deeds.link(modSong("a")))
        assertEquals("https://www.example.com/album/9", core.mods.deeds.link(page(CollectionKind.ALBUM, "9")))
        assertNull(core.mods.deeds.link(modSong("broken")))
        assertNull(core.mods.deeds.link(song("1")))
        val shared = assertNotNull(core.catalog.openLink("快来听《a》https://www.example.com/song/a （来自示例音乐）"))
        assertEquals(modSong("a").key, shared.song?.key)
        assertEquals("open https://www.example.com/song/a", asked("open").single(), "别的文字不能给它看")
        val album = assertNotNull(core.catalog.openLink("https://www.example.com/album/9")?.collection)
        assertEquals(Triple(CollectionKind.ALBUM, "$ID:9", "专辑 9"), Triple(album.kind, album.id, album.title))
        assertNull(core.catalog.openLink("https://www.example.com/other/9"))
        assertNull(core.catalog.openLink("https://elsewhere.example.com/song/a"))
    }

    @Test
    fun savedAlbumsAreKeptAndTold() = withPlayer {
        install(PLATFORM)
        until("it is ready") { core.mods.deeds.canLink(page(CollectionKind.ALBUM, "9")) }
        listOf(page(CollectionKind.PLAYLIST, "p"), page(CollectionKind.ALBUM, "9"), page(CollectionKind.ARTIST, "x")).forEach {
            core.setCollectionSaved(it, true)
            core.subscribe(it, true)
        }
        assertEquals(listOf("save playlist p true", "save album 9 true", "save artist x true"), asked("save"))
        val kept = core.savedCollections()
        assertEquals(setOf("$ID:p", "$ID:9", "$ID:x"), kept.map { it.id }.toSet())
        assertEquals(page(CollectionKind.ALBUM, "9"), kept.first { it.kind == CollectionKind.ALBUM })
        core.setCollectionSaved(page(CollectionKind.ALBUM, "9"), false)
        core.subscribe(page(CollectionKind.ALBUM, "9"), false)
        assertEquals(2, core.savedCollections().size)
        assertEquals("save album 9 false", asked("save").last())
        // 自己的歌单本来就在账号里
        core.subscribe(page(CollectionKind.PLAYLIST, "mine").copy(isEditable = true), true)
        assertEquals(4, asked("save").size)
        core.subscribe(page(CollectionKind.ALBUM, "broken"), true)
        until("the user hears about it") { surface.notices.lastOrNull()?.kind == ModNoticeKind.NOT_SAVED }
        val albums = core.mods.sources.saved(ID, isArtists = false, page = 1)
        assertEquals(listOf("专辑 1") to true, albums.collections.map { it.title } to albums.hasMore)
        assertEquals(CollectionKind.ARTIST, core.mods.sources.saved(ID, isArtists = true, page = 1).collections.single().kind)
    }

    @Test
    fun aSourceKeepsItsOwnQuality() = withPlayer {
        install(PLATFORM)
        var choices = emptyList<ModQualityChoice>()
        val watching = core.mods.deeds.observeQualities { choices = it }
        until("its levels are listed") { choices.isNotEmpty() }
        val levels = choices.single().levels
        assertEquals(listOf("compact" to "省流量", "standard" to null, "lossless" to null, "master" to "母带"), levels.map { it.id to it.title })
        assertEquals(ModLevelChoice("standard", null, null, AudioQuality.STANDARD), levels[1])
        start(modSong("a"))
        until("it plays at the level of the app") { core.player.current.stream?.quality == AudioQuality.HIGH || asked("url").isNotEmpty() }
        until("it is loaded") { core.player.current.stream != null }
        core.mods.deeds.setQuality(ID, ModQualityPlace.WIFI, "master")
        until("the song is changed over at once") { core.player.current.stream?.levelId == "master" }
        assertEquals("母带", core.player.current.stream?.levelName)
        assertEquals("a", core.player.current.song?.title)
        core.mods.deeds.setQuality(ID, ModQualityPlace.DOWNLOAD, "compact")
        until("both are remembered") { choices.single().picked == mapOf(ModQualityPlace.WIFI to "master", ModQualityPlace.DOWNLOAD to "compact") }
        assertEquals("compact", core.resolveForDownload(modSong("a"), AudioQuality.LOSSLESS).levelId)
        core.mods.deeds.setQuality(ID, ModQualityPlace.WIFI, null)
        until("it follows the app again") { core.player.current.stream?.levelId != "master" && core.player.current.stream != null }
        assertEquals(setOf(ModQualityPlace.DOWNLOAD), choices.single().picked.keys)
        watching.cancel()
    }

    @Test
    fun whatTheSourceSaysComesWithAButton() = withPlayer {
        install(PLATFORM)
        start(modSong("preview"))
        until("the preview is explained") { surface.notices.any { it.kind == ModNoticeKind.FROM_SOURCE } }
        val notice = surface.notices.single()
        assertEquals("正在试听" to "了解会员", notice.text to notice.follow?.title)
        core.mods.deeds.run(assertNotNull(notice.follow))
        until("the address is shown first") { surface.question != null }
        surface.question!!.confirm()
        until("the page opens") { surface.opened == listOf("https://www.example.com/plans") }
        assertFailsWith<NeriException> { core.resolveForDownload(modSong("members"), AudioQuality.HIGH) }
        assertEquals("了解会员", core.mods.deeds.follow(modSong("members"))?.title)
        assertNull(core.mods.deeds.follow(modSong("a")))
    }

    private companion object {
        const val ID = "com.example.platform"
        val PLATFORM = """
            /**
             * @neri 1
             * @id com.example.platform
             * @name 示例音乐
             * @permission source
             * @permission network www.example.com cdn.example.com
             */
            const SITE = 'https://www.example.com'
            const PLANS = { title: '了解会员', url: SITE + '/plans' }
            const note = (...words) => console.log(words.join(' '))
            const track = (id) => ({ id, title: id, artists: [{ id: 'x', name: '歌手' }], durationMs: 200000 })
            const album = (id) => ({ id, title: '专辑 ' + id, songCount: 3 })
            const artist = (id) => ({ id, name: '歌手 ' + id })
            neri.source({
              name: '示例音乐',
              qualities: [{ id: 'compact', title: '省流量' }, 'standard', 'lossless', { id: 'master', title: '母带', like: 'hires' }],
              search: async () => ({ items: [], hasMore: false }),
              url: async (song, quality, { reason }) => {
                note('url', song.id, quality, reason)
                if (song.id === 'members') throw neri.source.refused({ reason: 'member', message: '这首歌要开通会员', action: PLANS })
                if (song.id === 'guests') throw neri.source.refused({ reason: 'login', message: '登录以后才能听' })
                const url = 'https://cdn.example.com/' + song.id + '-' + quality + '.mp3'
                if (song.id !== 'preview') return { url, quality }
                return { url, quality, preview: { startMs: 0, endMs: 30000 }, notice: { text: '正在试听', action: PLANS } }
              },
              like: async (song, liked) => {
                if (song.id === 'broken') throw new Error('no')
                note('like', song.id, liked)
              },
              liked: async (songs) => songs.map((song) => song.id === 'theirs'),
              played: async ({ song, playedMs, completed }) => note('played', song.id, playedMs, completed),
              radio: async ({ song, recent }) => {
                note('radio', song ? song.id : 'null', recent.length ? 'recent ' + recent.length : '')
                if (song && song.id === 'nothing') return []
                return [0, 1, 2].map((n) => track('from ' + (song ? song.id : 'all') + ' ' + recent.length + '-' + n))
              },
              comments: async (what, { page, sort, parent }) => {
                if (what.id === 'broken') throw new Error('no comments')
                if (parent) return { items: [{ id: 'r1', author: '小红', text: '回复 ' + parent }], hasMore: false }
                return { items: [{ id: 'c1', author: { id: 'u', name: '小明' }, text: '好听', likes: 4, replyCount: 2, time: 1700000000000 }], total: 12, hasMore: page < 2 }
              },
              comment: async (what, text, replyTo) => {
                note('comment', text, replyTo)
              },
              likeComment: async (what, id, liked) => note('likeComment', id, liked),
              link: ({ type, id }) => {
                if (id === 'broken') throw new Error('no link')
                return SITE + '/' + type + '/' + id
              },
              linkHosts: ['www.example.com'],
              open: async (url) => {
                note('open', url)
                const [type, id] = new URL(url).pathname.split('/').slice(1)
                if (type === 'song') return { song: track(id) }
                return type === 'album' ? { album: album(id) } : null
              },
              album: async (id) => ({ ...album(id), items: [track('a')], hasMore: false }),
              artist: async (id) => ({ ...artist(id), tabs: ['songs'] }),
              artistItems: async () => ({ items: [track('a')], hasMore: false }),
              playlists: async () => [],
              playlist: async (id) => ({ items: [track('a')], hasMore: false }),
              savedAlbums: async (page) => ({ items: [album('1')], hasMore: true }),
              savedArtists: async (page) => ({ items: [artist('1')], hasMore: false }),
              save: async (what, saved) => {
                if (what.id === 'broken') throw new Error('no')
                note('save', what.type, what.id, saved)
              },
            })
        """.trimIndent()
    }
}
