package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.kmp.mod.ModSource
import moe.ouom.neriplayer.kmp.mod.ModSourceLogin
import moe.ouom.neriplayer.kmp.mod.ModTroubleKind
import moe.ouom.neriplayer.kmp.mod.ModHomeShelf
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.SearchKind
import moe.ouom.neriplayer.kmp.model.SearchPage
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.NeriException

/** 搜索页和媒体库里浏览模组的音源，改它账号里的歌单 */
internal class ModBrowseTest : ModTestCase() {
    private var sources: List<ModSource> = emptyList()

    private fun browsing(block: suspend () -> Unit) = withMods {
        val watching = core.mods.sources.observe { sources = it }
        try {
            block()
        } finally {
            watching.cancel()
        }
    }

    private suspend fun search(source: String, query: String, cursor: String? = null): SearchPage =
        core.catalog.search(Platform.MOD, query, SearchKind.SONGS, 0, cursor, source)

    private suspend fun playlists() = core.remotePlaylists(Platform.MOD, STUDIO_ID)

    private suspend fun titles(ref: CollectionRef) = core.catalog.detail(ref).songs.map { it.title }

    @Test
    fun onlyRunningModsWithTheRightAreSources() = browsing {
        until("the list arrives") { shown.isNotEmpty() }
        assertEquals(emptyList(), sources)
        install(STUDIO)
        until("the source appears") { sources.size == 1 }
        val source = sources.single()
        assertEquals("录音室" to "录音室", source.name to source.family)
        assertTrue(source.canSearch && source.canExplore && source.hasPlaylists && source.canCreate && source.canAdd && source.canRemove)
        // 登录的权限要用户自己给，没给之前登录不了
        assertEquals(ModSourceLogin.NOT_ALLOWED, source.login)
        core.mods.setGranted(STUDIO_ID, "account", true)
        until("signing in is possible") { sources.single().login == ModSourceLogin.MISSING }
        core.mods.logins.signIn(STUDIO_ID, mapOf("name" to "小明"))
        until("the account is shown") { sources.single().accountName == "小明" }
        assertEquals(ModSourceLogin.NOT_NEEDED, sources.single().login)
        core.mods.setGranted(STUDIO_ID, "source", false)
        until("the source is gone") { sources.isEmpty() }
    }

    @Test
    fun searchingGoesOnUntilThereIsNothingNew() = browsing {
        install(STUDIO)
        val first = search(STUDIO_ID, "夜")
        assertEquals(listOf("夜 1", "夜 2"), first.songs.map { it.title })
        assertEquals(Platform.MOD to "mod:${ModSongRef(STUDIO_ID, "夜-1").audioId}", first.songs[0].let { it.platform to it.key })
        assertEquals(1_500L to "https://img.example.com/a.jpg#neri-mod=com.example.studio", first.songs[0].let { it.durationMs to it.coverUrl })
        // 名单外的封面不要
        assertNull(first.songs[1].coverUrl)
        val second = search(STUDIO_ID, "夜", first.cursor)
        assertEquals(listOf("夜 3", "夜 4"), second.songs.map { it.title })
        // 脚本说后面还有，却一直给最后一页
        val last = search(STUDIO_ID, "夜", second.cursor)
        assertEquals(false to null, last.hasMore to last.cursor)
        // 重新搜一次从头开始，刚才见过的也算新的
        assertTrue(search(STUDIO_ID, "夜").hasMore)
    }

    @Test
    fun theFrontPageHasPlaylistsAndSongs() = browsing {
        install(STUDIO)
        val (lists, tracks) = core.mods.sources.explore(STUDIO_ID, null, null).sections
        assertEquals("歌单" to "单曲", lists.title to tracks.title)
        assertEquals(listOf("别人的歌单"), lists.collections.map { it.title })
        assertEquals(listOf("新歌"), tracks.songs.map { it.title })
        val open = core.catalog.detail(lists.collections.single())
        assertEquals("说明" to 2, open.description to open.ref.trackCount)
        assertEquals(false, open.ref.isEditable)
    }

    @Test
    fun aRicherSourceHasKindsTopicsSuggestionsAndPagesOfItsOwn() = browsing {
        var shelves: List<ModHomeShelf> = emptyList()
        val watching = core.mods.sources.observeHome { shelves = it }
        install(SHOP)
        until("the source appears") { sources.size == 1 }
        val source = sources.single()
        assertEquals(listOf(SearchKind.SONGS to "", SearchKind.ALBUMS to "", SearchKind.ARTISTS to "音乐人"), source.kinds.map { it.type to it.title })
        assertEquals(listOf("华语", "欧美"), source.topics.map { it.title })
        assertTrue(source.canSuggest)
        assertEquals(listOf("晴天 周杰伦"), core.mods.sources.suggest(SHOP_ID, "晴天"))

        val first = core.mods.sources.explore(SHOP_ID, source.topics[1].id, null)
        assertEquals(listOf("欧美 1"), first.sections.map { it.title })
        val second = core.mods.sources.explore(SHOP_ID, source.topics[1].id, assertNotNull(first.next))
        assertEquals(listOf("欧美 2") to null, second.sections.map { it.title } to second.next)

        core.mods.sources.refreshHome(isForced = true)
        until("the home shelf is there") { shelves.isNotEmpty() }
        assertEquals(Triple("mod:$SHOP_ID:new", "新专辑", listOf("叶惠美")), shelves.single().let { shelf -> Triple(shelf.key, shelf.section.title, shelf.section.collections.map { it.title }) })

        val albums = core.catalog.searchMods(SHOP_ID, source.kinds[1].id, "叶", null).collections
        assertEquals(listOf(CollectionKind.ALBUM to "叶惠美"), albums.map { it.kind to it.title })
        val album = core.catalog.detail(albums.single())
        assertEquals("第四张专辑" to listOf("晴天", "东风破"), album.description to album.songs.map { it.title })
        val (sunny, broken) = album.songs
        assertEquals(listOf("无损" to "primary"), sunny.badges.map { it.text to it.tone })
        assertEquals("这首歌下架了", broken.blockedReason)

        val artist = core.catalog.detail(core.catalog.searchMods(SHOP_ID, source.kinds[2].id, "周", null).collections.single())
        assertEquals("歌手" to listOf("晴天", "东风破"), artist.description to artist.songs.map { it.title })
        assertEquals(listOf(listOf("叶惠美")), artist.sections.map { section -> section.collections.map { it.title } })
        watching.cancel()
    }

    @Test
    fun aFailureSaysWhy() = browsing {
        install(STUDIO)
        assertFailsWith<NeriException> { search(STUDIO_ID, "坏") }
        assertEquals(ModTroubleKind.OTHER, core.mods.sources.trouble(STUDIO_ID)?.kind)
        assertTrue("维护中" in core.mods.sources.trouble(STUDIO_ID)!!.detail)
        search(STUDIO_ID, "夜")
        assertNull(core.mods.sources.trouble(STUDIO_ID))
    }

    @Test
    fun playlistsInTheAccountCanBeEdited() = browsing {
        install(STUDIO)
        assertEquals(listOf("收藏"), playlists().map { it.title })
        val created = core.mods.sources.create(STUDIO_ID, " 夜跑 ")
        assertEquals(listOf("收藏", "夜跑"), playlists().map { it.title })
        val target = playlists().last()
        assertEquals(created.key, target.key)
        assertTrue(target.isEditable)

        val own = search(STUDIO_ID, "夜").songs[0]
        // 别处来的歌：一首在这个音源里有，一首没有
        val same = Song(Platform.NETEASE, "9", "晴天", "周杰伦", durationMs = 269_000)
        val report = core.mods.sources.add(target, listOf(own, same, song("1")))
        assertEquals(2 to 1, report.added to report.missing)
        assertEquals(listOf("夜 1", "晴天"), titles(target))
        // 歌单页一次取一页，后面的跟着游标取
        val page = core.catalog.detail(target)
        assertNull(page.next)

        core.mods.sources.remove(target, listOf(own))
        assertEquals(listOf("晴天"), titles(target))
    }

    @Test
    fun songsOfAModAreLikedAndKeptInPlaylists() = browsing {
        install(STUDIO)
        val song = search(STUDIO_ID, "夜").songs[0]
        core.setFavorite(song, true)
        val name = core.savePlaylist("模组的歌", listOf(song))
        val saved = core.playlists().first { it.name == name }
        assertEquals(listOf(song.key), core.playlistSongs(saved.id).map { it.key })
        val liked = core.playlists().first { it.isFavorites }
        assertEquals(listOf("夜 1"), core.playlistSongs(liked.id).map { it.title })
        // 卸载以后歌还在歌单里，只是放不了
        core.mods.uninstall(STUDIO_ID)
        until("the mod is gone") { shown.none { it.id == STUDIO_ID } }
        assertEquals(listOf(song.key), core.playlistSongs(saved.id).map { it.key })
    }

    @Test
    fun aScriptAddsThePlatformsItPlays() = browsing {
        answer = """{"code":200,"result":{"songs":[{"id":5,"name":"晴天","ar":[{"id":1,"name":"周杰伦"}],"al":{"id":2,"name":"叶惠美"},"dt":269000}]}}"""
        install(SCRIPT)
        until("the platforms appear") { sources.size == 2 }
        assertEquals(listOf("kg", "wy"), sources.map { it.platform })
        assertEquals(setOf("测试源"), sources.map { it.family }.toSet())
        assertTrue(sources.all { it.canSearch && !it.hasPlaylists && it.name.isEmpty() })
        val found = search(sources.last().id, "晴天")
        assertEquals("netease:5", found.songs.single().key)
    }

    private companion object {
        const val SHOP_ID = "com.example.shop"
        val SHOP = """
            /**
             * @neri 1
             * @id com.example.shop
             * @name 唱片店
             * @permission source
             */
            const songs = [
              { id: '1', title: '晴天', artists: [{ id: 'jay', name: '周杰伦' }], album: { id: 'ye', title: '叶惠美' }, badges: [{ text: '无损', tone: 'primary' }] },
              { id: '2', title: '东风破', artist: '周杰伦', disabled: '这首歌下架了' }
            ]
            const album = { id: 'ye', title: '叶惠美', artist: '周杰伦', songCount: 2 }
            neri.source({
              name: '唱片店', url: () => 'https://a.example.com/a.mp3',
              searchKinds: ['songs', 'albums', { id: 'people', type: 'artists', title: '音乐人' }],
              search: (query, page, kind) => kind === 'albums' ? [album] : kind === 'people' ? [{ id: 'jay', name: '周杰伦' }] : songs,
              suggest: (text) => [text + ' 周杰伦'],
              tags: ['华语', { id: 'west', title: '欧美' }],
              explore: ({ tag, page }) => ({ items: [{ title: (tag === 'west' ? '欧美 ' : '全部 ') + page, type: 'songs', items: songs }], hasMore: page < 2 }),
              home: () => [{ id: 'new', title: '新专辑', type: 'albums', items: [album] }],
              album: () => ({ items: songs, description: '第四张专辑' }),
              artist: (id) => ({ name: '周杰伦', description: '歌手', tabs: ['songs', 'albums'] }),
              artistItems: (id, tab) => tab === 'albums' ? [album] : songs
            })
        """.trimIndent()
        const val STUDIO_ID = "com.example.studio"
        val STUDIO = """
            /**
             * @neri 1
             * @id com.example.studio
             * @name 录音室模组
             * @permission network *.example.com
             * @permission source
             * @permission account
             */
            const track = (id, title, more) => ({ id, title, artist: '歌手', ...more })
            const lists = [{ id: 'a:1', title: '收藏', songs: [] }]
            const known = new Map([['qt', track('qt', '晴天', { artist: '周杰伦', durationMs: 269000 })]])
            neri.source({
              name: '录音室',
              login: { fields: [{ key: 'name', title: '名字' }], submit: ({ name }) => ({ name, session: { name } }) },
              search: async (query, page) => {
                if (query === '坏') throw new Error('维护中')
                if (query.startsWith('晴天')) return [known.get('qt')]
                const from = Math.min(page, 2) * 2 - 1
                const items = [from, from + 1].map((number) => track(query + '-' + number, query + ' ' + number, {
                  durationMs: 1500, coverUrl: number % 2 ? 'https://img.example.com/a.jpg' : 'https://other.com/a.jpg'
                }))
                items.forEach((item) => known.set(item.id, item))
                return { items, hasMore: true }
              },
              explore: () => [
                { title: '歌单', items: [{ id: 'x', title: '别人的歌单', description: '说明', songCount: 2, editable: false }] },
                { title: '单曲', type: 'songs', items: [track('n', '新歌')] },
                { title: '空的', items: [] }
              ],
              playlists: () => lists.map(({ id, title, songs }) => ({ id, title, songCount: songs.length })),
              playlist: (id, page) => ({ items: page === 1 ? lists.find((list) => list.id === id)?.songs ?? [track('n', '新歌')] : [], hasMore: false }),
              create: (title) => { lists.push({ id: 'b:' + lists.length, title, songs: [] }); return lists.at(-1).id },
              add: (id, songs) => { lists.find((list) => list.id === id).songs.push(...songs.map((song) => known.get(song.id))) },
              remove: (id, songs) => {
                const list = lists.find((item) => item.id === id)
                list.songs = list.songs.filter((item) => !songs.some((song) => song.id === item.id))
              }
            })
        """.trimIndent()
        val SCRIPT = """
            /**
             * @name 测试源
             */
            lx.on('request', async () => 'https://a.example.com/a.mp3')
            lx.send('inited', { sources: {
              kg: { type: 'music', actions: ['musicUrl'], qualitys: ['128k'] },
              wy: { type: 'music', actions: ['musicUrl'], qualitys: ['128k'] },
              kw: { type: 'music', actions: ['musicUrl'], qualitys: ['128k'] }
            } })
        """.trimIndent()
    }
}
