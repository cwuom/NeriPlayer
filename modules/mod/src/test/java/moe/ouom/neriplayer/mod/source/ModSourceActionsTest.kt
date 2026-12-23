package moe.ouom.neriplayer.mod.source

import java.io.IOException
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.ID
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.neri
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.plain
import moe.ouom.neriplayer.mod.audio.ModAlbum
import moe.ouom.neriplayer.mod.audio.ModArtist
import moe.ouom.neriplayer.mod.audio.ModPlaylist
import moe.ouom.neriplayer.mod.manifest.ModPermission
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 用户在应用里对模组平台做的事：收藏、评论、链接、电台和播放记录 */
class ModSourceActionsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var harness: ModTestHarness
    private val manager get() = harness.manager

    @Before
    fun setUp() {
        HostEngine.require()
        harness = ModTestHarness(folder.root)
    }

    @After
    fun tearDown() {
        if (::harness.isInitialized) harness.close()
    }

    private suspend fun install(methods: String, vararg tags: String = TAGS, grants: Set<ModPermission>? = null) = harness.install(
        neri("const say = (...what) => console.log(what.map((it) => JSON.stringify(it)).join(' '))\n" +
            "neri.source({ name: 'Demo', search: async () => [], $methods })", *tags), grants
    )

    private fun failure(block: suspend () -> Unit): IOException? = try {
        runBlocking { block() }
        null
    } catch (error: IOException) {
        error
    }

    private fun song(id: String, title: String = "晴天"): SongItem = ModSongRef(ID, id).let {
        SongItem(it.numericId, title, "周杰伦", "", 0L, 1_000L, null, it.mediaUri, channelId = ModSongRef.CHANNEL, audioId = it.audioId)
    }

    private val album = ModTarget(ID, ModTargetKind.Album, "9", "叶惠美")

    // ---------- 链接 ----------

    private val links = """
        linkHosts: ['demo.test', '*.demo.test', '*', 'music.163.com'],
        open: async (url) => { say('open', url); return url.includes('song') ? { song: { id: 7, title: '歌' } }
          : url.includes('album') ? { album: { id: 8, title: '专辑', artist: '谁' } }
          : url.includes('artist') ? { artist: { id: 'a', name: '歌手' } } : null },
        link: async (target) => target.id === 'odd' ? 'javascript:alert(1)' : { url: 'https://demo.test/' + target.type + '/' + target.id },
    """

    @Test
    fun aPastedLinkGoesToTheModThatDeclaredItsHost() = runBlocking {
        install(links)
        val links = ModLinks(manager)
        assertTrue(links.recognizes("https://demo.test/song/7"))
        assertEquals("歌", (links.open("https://demo.test/song/7") as ModLinked.Track).song.name)
        val opened = (links.open("https://m.demo.test/album/8") as ModLinked.Collection).target
        assertEquals(ModTarget(ID, ModTargetKind.Album, "8", "专辑", "谁"), opened)
        assertEquals(ModTargetKind.Artist, (links.open("https://demo.test/artist") as ModLinked.Collection).target.kind)
        assertNull(links.open("https://demo.test/other"))
    }

    @Test
    fun linksOfOtherSitesAreNeverShown() = runBlocking {
        install(links)
        val links = ModLinks(manager)
        listOf(
            "https://elsewhere.test/song/7", "https://music.163.com/song?id=7", "https://y.music.163.com/song?id=7", "https://b23.tv/song",
            "https://user:secret@demo.test/song/7", "https://demo.test/song/" + "7".repeat(3_000), "我的密码 song", ""
        ).forEach { url ->
            assertFalse(url, links.recognizes(url))
            assertNull(url, links.open(url))
        }
        assertFalse(harness.log(ID), "open" in harness.log(ID))
    }

    @Test
    fun sharingUsesTheLinkOfTheMod() = runBlocking {
        install(links)
        val links = ModLinks(manager)
        assertTrue(links.canLink(album))
        assertEquals("https://demo.test/album/9", links.link(album))
        assertNull("only web addresses are shared", links.link(album.copy(id = "odd")))
    }

    // ---------- 收藏 ----------

    @Test
    fun aSavedAlbumOrArtistOpensAsWhatItWas() {
        val record = ModAlbum(ID, "9", "叶惠美", artist = "周杰伦", coverUrl = "https://img.test/1.jpg", songCount = 11)
        val singer = ModArtist(ID, "2", "周杰伦", "https://img.test/2.jpg", detail = "歌手")
        assertEquals(record, ModTarget.of(record).toAlbum())
        assertEquals(singer, ModTarget.of(singer).toArtist())
        assertEquals(listOf(ModTargetKind.Album, ModTargetKind.Artist), listOf(ModTarget.of(record).kind, ModTarget.of(singer).kind))
    }

    @Test
    fun savingTellsThePlatformOnce() = runBlocking {
        install("save: async (target, saved) => { say('save', target, saved); if (target.id === 'x') throw new Error('no') }")
        val collections = ModCollections(manager)
        assertTrue(collections.canSave(album))
        assertFalse("a song goes to the favorites", collections.canSave(ModTarget(ID, ModTargetKind.Song, "1")))
        collections.save(album, true)
        assertTrue(harness.log(ID), """"save" {"type":"album","id":"9","title":"叶惠美"} true""" in harness.log(ID))
        assertTrue(failure { collections.save(album.copy(id = "x"), false) } != null)
        assertEquals(1, harness.log(ID).lines().count { "\"x\"" in it })
    }

    @Test
    fun savedAlbumsAndArtistsAreRead() = runBlocking {
        install(
            """
            savedAlbums: async (page) => ({ items: [
              { id: 1, title: '叶惠美', artists: [{ id: 2, name: '周杰伦' }, { id: 3, name: '另一位' }], songCount: 11, coverUrl: 'https://img.test/1.jpg' },
              { id: 1, title: '重复' }, { title: '没有编号' }, { id: 4 }], hasMore: page < 2 }),
            savedArtists: async () => [{ id: 5, name: '周杰伦', coverUrl: 'https://elsewhere.test/1.jpg' }],
            """
        )
        val collections = ModCollections(manager)
        val albums = collections.albums(ID, 1)
        assertTrue(albums.hasMore)
        val album = albums.items.single()
        assertEquals("周杰伦 / 另一位", album.subtitle)
        assertEquals(11, album.songCount)
        assertEquals("https://img.test/1.jpg", plain(album.coverUrl))
        assertFalse(collections.albums(ID, 2).hasMore)
        val artist = collections.artists(ID, 1).items.single()
        assertEquals("周杰伦", artist.title)
        assertNull("a picture from a host the mod may not reach", artist.coverUrl)
        assertEquals(emptyList<ModTarget>(), collections.albums("nobody", 1).items)
    }

    @Test
    fun aPlaylistKeepsWhatIsNeededToOpenItAgain() {
        val playlist = ModPlaylist(ID, "p", "歌单", "说明", "https://img.test/1.jpg", 3)
        assertEquals(playlist.copy(editable = false), ModTarget.of(playlist).toPlaylist())
        assertNull(ModTarget.of(SongItem(1, "晴天", "周杰伦", "Netease", 0, 0, null)))
        assertEquals("s1", ModTarget.of(song("s1"))?.id)
    }

    // ---------- 电台 ----------

    @Test
    fun aStationAsksForMoreWithWhatWasJustPlayed() = runBlocking {
        install("radio: async ({ song, recent }) => { say('radio', song?.id, recent.map((it) => it.id)); return [{ id: 1, title: 'a' }, { id: 1, title: 'a' }, { id: 2, title: 'b' }] }")
        val radio = ModRadio(manager)
        assertTrue(radio.canStart(ID, null))
        assertEquals(listOf("a", "b"), radio.next(ID, song("s"), listOf(song("r1"), song("r2"))).map { it.name })
        radio.next(ID, null, emptyList())
        assertTrue(harness.log(ID), """"radio" "s" ["r1","r2"]""" in harness.log(ID))
    }

    @Test
    fun similarSongsKeepPlayingWithoutAStation() = runBlocking {
        install("similar: async (song) => [{ id: song.id + '+', title: 'next' }]")
        val radio = ModRadio(manager)
        assertFalse("there is nothing to be similar to", radio.canStart(ID, null))
        assertTrue(radio.canStart(ID, song("s")))
        assertEquals(listOf("s+"), radio.next(ID, song("s"), emptyList()).map { ModSongRef.from(it)?.songId })
        assertEquals(listOf("r+"), radio.next(ID, song("s"), listOf(song("r"))).map { ModSongRef.from(it)?.songId })
        assertTrue(failure { radio.next(ID, null, emptyList()) } != null)
    }

    // ---------- 评论 ----------

    @Test
    fun commentsAreReadAsPlainText() = runBlocking {
        install(
            """
            comments: async (target, { page, sort, parent }) => {
              say('comments', target.type, target.id, page, sort, parent)
              return { total: 40, hasMore: true, items: [
                { id: 1, author: { id: 'u', name: '听众', avatarUrl: 'https://img.test/u.jpg' }, text: '<b>好听</b>', time: 1700000000000, likes: 3, liked: true,
                  replyCount: 2, replies: [{ id: 11, author: '别人', text: '同意', replies: [{ id: 111, text: '太深' }] }], quote: { author: '谁', text: '原话' },
                  images: ['https://img.test/p.jpg', 'https://elsewhere.test/p.jpg', 'file:///etc/passwd'] },
                { id: 1, author: '重复', text: '重复' }, { id: 2, author: '空的' }, { author: '没有编号', text: '？' }] }
            },
            """
        )
        val comments = ModComments(manager)
        assertEquals(ModCommentRights(write = false, like = false), comments.rights(ID))
        val page = comments.load(ModTarget.of(song("s"))!!, 2, ModCommentSort.Newest)
        assertTrue(harness.log(ID), """"comments" "song" "s" 2 "new" null""" in harness.log(ID))
        assertEquals(40L, page.total)
        assertTrue(page.hasMore)
        val comment = page.comments.single()
        assertEquals("<b>好听</b>", comment.text)
        assertEquals("https://img.test/u.jpg", plain(comment.avatarUrl))
        assertEquals(listOf("https://img.test/p.jpg"), comment.images.map(::plain))
        assertEquals(ModCommentQuote("谁", "原话"), comment.quote)
        assertEquals(1, comment.replies.size)
        assertEquals("only one level is shown", emptyList<ModComment>(), comment.replies.single().replies)
        assertEquals(listOf(3L, 2L, 1_700_000_000_000L), listOf(comment.likes, comment.replyCount, comment.time))
        assertTrue(comment.liked)
    }

    @Test
    fun writingACommentNeedsASignInAndIsNeverRepeated() = runBlocking {
        val target = ModTarget.of(song("s"))!!
        install(
            """
            login: { submit: async () => ({ name: 'a', session: 1 }) },
            comments: async () => [],
            comment: async (target, text, replyTo) => { say('comment', text, replyTo); throw neri.account.expired() },
            likeComment: async (target, id, liked) => say('likeComment', id, liked),
            """
        )
        val comments = ModComments(manager)
        assertEquals(ModCommentRights(write = true, like = true), comments.rights(ID))
        assertTrue(failure { comments.send(target, "好听", null) } is ModCommentSignInException)
        manager.accounts.login(ID, emptyMap(), emptyList())
        comments.like(target, "1", true)
        assertTrue(harness.log(ID), """"likeComment" "1" true""" in harness.log(ID))
        assertTrue(failure { comments.send(target, "好听", "1") } != null)
        assertEquals(1, harness.log(ID).lines().count { """"comment" "好听" "1"""" in it })
    }

    // ---------- 播放记录 ----------

    @Test
    fun whatWasPlayedIsReportedOnlyAfterTheUserTurnsItOn() = runBlocking {
        install("played: async ({ song, playedMs, completed }) => { say('played', song.id, playedMs, completed); if (song.id === 'x') throw new Error('offline') }")
        val plays = ModPlays(manager)
        assertTrue(ModSync.Plays.offeredBy(manager.find(ID)!!))
        assertFalse(plays.wanted)
        plays.report(song("s"), 5_000, true)
        assertFalse("played" in harness.log(ID))
        manager.setSynced(ID, ModSync.Plays, true)
        assertTrue(plays.wanted)
        plays.report(song("s"), 5_000, true)
        plays.report(harness.services.song, 5_000, true)
        assertEquals(listOf(""""played" "s" 5000 true"""), harness.log(ID).lines().filter { "played" in it })
        plays.report(song("x"), 5_000, false)
        assertEquals("a report that failed is not repeated", 1, harness.log(ID).lines().count { """"played" "x"""" in it })
        manager.setSynced(ID, ModSync.Plays, false)
        assertFalse(plays.wanted)
    }

    @Test
    fun theSwitchSurvivesAnUpdateAndARestart() = runBlocking {
        val body = "played: async () => {}"
        install(body)
        manager.setSynced(ID, ModSync.Plays, true)
        install("$body, name2: 1")
        assertTrue(ModSync.Plays.chosenIn(manager.find(ID)!!))
        assertFalse(ModSync.Likes.chosenIn(manager.find(ID)!!))
        assertFalse(ModSync.Likes.offeredBy(manager.find(ID)!!))
    }

    // ---------- 权限 ----------

    @Test
    fun nothingIsCalledWithoutThePermission() = runBlocking {
        install(
            "$links save: async () => say('called'), radio: async () => say('called'), similar: async () => say('called'), " +
                "comments: async () => say('called'), comment: async () => say('called'), played: async () => say('called'), like: async () => say('called')",
            grants = emptySet()
        )
        val mod = manager.find(ID)!!
        val target = ModTarget.of(song("s"))!!
        assertFalse(ModLinks(manager).recognizes("https://demo.test/song/7"))
        assertNull(ModLinks(manager).link(album))
        ModCollections(manager).save(album, true)
        assertFalse(ModRadio(manager).canStart(ID, song("s")))
        assertNull(ModComments(manager).rights(ID))
        assertTrue(failure { ModComments(manager).load(target, 1, ModCommentSort.Hot) } != null)
        assertTrue(failure { ModComments(manager).send(target, "x", null) } != null)
        assertTrue(failure { ModRadio(manager).next(ID, song("s"), emptyList()) } != null)
        manager.setSynced(ID, ModSync.Plays, true)
        manager.setSynced(ID, ModSync.Likes, true)
        assertFalse(mod.syncs(ModSync.Likes) || ModSync.Plays.offeredBy(mod))
        ModPlays(manager).report(song("s"), 5_000, true)
        assertFalse(harness.log(ID), "called" in harness.log(ID))
    }

    private companion object {
        val TAGS = arrayOf("permission source", "permission account", "permission network img.test")
    }
}
