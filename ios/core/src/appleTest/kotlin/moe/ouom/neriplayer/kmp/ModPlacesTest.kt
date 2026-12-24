package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.kmp.mod.HomeFact
import moe.ouom.neriplayer.kmp.mod.ModAbout
import moe.ouom.neriplayer.kmp.mod.ModBar
import moe.ouom.neriplayer.kmp.mod.ModCardItem
import moe.ouom.neriplayer.kmp.mod.ModHomeTurn
import moe.ouom.neriplayer.kmp.mod.ModPageLink
import moe.ouom.neriplayer.kmp.mod.ModPageLook
import moe.ouom.neriplayer.kmp.mod.ModPageSession
import moe.ouom.neriplayer.kmp.mod.ModPageUse
import moe.ouom.neriplayer.kmp.mod.ModPart
import moe.ouom.neriplayer.kmp.mod.ModQuestionKind
import moe.ouom.neriplayer.kmp.mod.ModSource
import moe.ouom.neriplayer.kmp.mod.ModTone
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Platform

/** 模组放在应用各个页面里的东西：卡片、按对象分的菜单和按钮、提示条、弹窗里的一页，还有自由排版的内容 */
internal class ModPlacesTest : ModPlayerCase() {
    private var look: ModPageLook? = null
    private val parts: List<ModPart> get() = look?.parts.orEmpty()
    private val album = CollectionRef(Platform.NETEASE, CollectionKind.ALBUM, "18905", "叶惠美", subtitle = "周杰伦", trackCount = 11)

    private suspend fun opened(link: ModPageLink, use: ModPageUse = ModPageUse.PAGE, run: suspend (ModPageSession) -> Unit) {
        look = null
        val session = core.mods.places.session(link, use)
        val watching = session.observe { look = it }
        session.setShown(true)
        try {
            until("the page is loaded") { look?.isReady == true }
            run(session)
        } finally {
            watching.cancel()
            withContext(main) { session.close() }
        }
    }

    @Test
    fun aCardShowsTheStartOfAPageAboutWhatIsOnScreen() = withPlayer {
        var cards: List<ModCardItem> = emptyList()
        val watching = core.mods.places.observeCards(ModBar.ALBUM) { cards = it }
        val id = install(script("card", listOf("ui.page", "ui.bar"), CARD))
        until("the card is there") { cards.isNotEmpty() }
        val card = cards.single()
        assertEquals("资料" to "card", card.title to card.modName)
        val about = assertNotNull(core.mods.about(album))
        val link = core.mods.places.page(card.page, about)
        opened(link, ModPageUse.CARD) {
            assertEquals("叶惠美 周杰伦 11", (parts.first() as ModPart.Paragraph).text)
            // 只有开头四块，长列表也只留前面几行
            assertEquals(4, parts.size)
            assertEquals(5, parts.filterIsInstance<ModPart.Rows>().single().items.size)
        }
        opened(link) {
            assertEquals(6, parts.size)
            assertEquals(20, parts.filterIsInstance<ModPart.Rows>().single().items.size)
        }
        core.mods.setGranted(id, "ui.bar", false)
        until("the card is gone") { cards.isEmpty() }
        watching.cancel()
    }

    @Test
    fun homeCanBeArrangedOrReplacedAndTakenBack() = withPlayer {
        var turn: ModHomeTurn? = null
        val watching = core.mods.homes.observe { turn = it }
        surface.home = listOf(HomeFact("opened", "继续播放", true), HomeFact("CHARTS", "榜单", false))
        val order = install(script("order", listOf("ui.home"), "neri.ui.home({ order: ['trending'], hidden: ['bilibili'] }); neri.ui.homeSections().then((all) => console.log(JSON.stringify(all)))"), "ui.home")
        until("it arranges Home") { turn?.owner?.modId == order }
        // 写的是安卓的编号，在这里管到好几块
        assertEquals(listOf("CHARTS", "opened"), turn!!.owner!!.arrange(listOf("opened", "BILI_HOT", "CHARTS")))
        until("the script knows what Home has") { said(order).any { "CHARTS" in it && "false" in it } }

        val front = install(script("front", listOf("ui.home", "ui.page"), FRONT), "ui.home")
        until("both ask for it") { turn?.asking?.size == 2 }
        assertEquals(order, turn?.owner?.modId)
        core.mods.homes.choose(front)
        until("the user gave it away") { turn?.owner?.modId == front }
        opened(assertNotNull(turn?.owner?.page), ModPageUse.HOME) { assertEquals("我的首页", look?.title) }
        core.mods.homes.choose(null)
        until("it is the app's own again") { turn?.owner == null }
        watching.cancel()
    }

    @Test
    fun menusOnlyListWhatFitsAndSayWhatWasChosen() = withPlayer {
        val id = install(script("menus", listOf("ui.menu", "ui.bar"), MENUS))
        until("the menus are there") { core.mods.menu(core.mods.about(file("甲"))).isNotEmpty() }
        assertEquals(listOf("看歌"), core.mods.menu(core.mods.about(file("甲"))).map { it.title })
        val several = core.mods.about(listOf(file("甲"), file("乙")))
        assertEquals(listOf("看几首"), core.mods.menu(several).map { it.title })
        core.mods.runMenu(core.mods.menu(several).single(), several)
        until("the songs arrived") { "songs 甲,乙" in said(id) }
        val about = assertNotNull(core.mods.about(album))
        core.mods.runMenu(core.mods.menu(about).single(), about)
        until("the album arrived") { "album netease 18905 叶惠美" in said(id) }
        // 本地歌单也是歌单，账号自己的列表不告诉模组
        val local = ModAbout.playlist(7, "通勤", 3)
        core.mods.runMenu(core.mods.menu(local).single(), local)
        until("the playlist arrived") { "playlist local 7 通勤" in said(id) }
        assertNull(core.mods.about(CollectionRef(Platform.BILIBILI, CollectionKind.WATCH_LATER, "1", "稍后再看")))
    }

    @Test
    fun aSnackbarCanBePressedAndTheNextOneWaits() = withPlayer {
        val id = install(script("snack", listOf("ui.menu", "ui.toast"), SNACK))
        runOnlyMenu(file("甲"))
        until("the first one is shown") { surface.snacks.isNotEmpty() }
        val first = surface.snacks.single()
        assertEquals("移出了 3 首" to "撤销", first.text to first.action)
        assertEquals(ModTone.SUCCESS to 8.0, first.tone to first.seconds)
        first.press()
        until("the button ran") { "undone" in said(id) }
        until("the second one is shown") { surface.snacks.size == 2 }
        assertNull(surface.snacks.last().action)
        surface.snacks.last().dismiss()
    }

    @Test
    fun aDialogCanHoldAPageAndGivesBackWhatWasFilledIn() = withPlayer {
        val id = install(script("asking", listOf("ui.menu", "ui.dialog", "ui.page"), DIALOG), "ui.dialog")
        runOnlyMenu(file("甲"))
        until("the question is shown") { surface.question != null }
        val question = surface.question!!
        opened(assertNotNull(question.page), ModPageUse.DIALOG) { session ->
            question.session = session
            session.setSwitch("quiet", true)
            session.type("word", "夜曲")
            question.confirm()
            until("the answer arrives") { said(id).any { it.startsWith("answer") } }
        }
        assertEquals("answer true 夜曲", said(id).first { it.startsWith("answer") })
    }

    @Test
    fun blocksCanBePutInsideEachOther() = withPlayer {
        val id = install(script("layout", listOf("ui.page", "ui.share"), LAYOUT), "ui.share")
        until("the pages are listed") { mod(id).pages.isNotEmpty() }
        opened(mod(id).pages.single().link) { session ->
            val hero = parts[0] as ModPart.Hero
            assertEquals("年度回顾" to listOf("365 天"), hero.title to hero.facts)

            val box = parts[1] as ModPart.Box
            assertTrue(box.bleeds)
            assertEquals(2, box.parts.size)
            session.act(assertNotNull(box.press))
            until("the whole box can be pressed") { "box" in said(id) }

            val chips = parts[2] as ModPart.Chips
            assertEquals(listOf(0), chips.picked)
            session.pick(chips.key, 1)
            until("both are picked") { (parts[2] as ModPart.Chips).picked == listOf(0, 1) }

            // 只给出正看着的那一页
            assertEquals("第一页", ((parts[3] as ModPart.Pager).parts.single() as ModPart.Paragraph).text)
            session.pick(parts[3].key, 1)
            until("the second page is shown") { ((parts[3] as ModPart.Pager).parts.single() as ModPart.Paragraph).text == "第二页" }

            val chart = parts[4] as ModPart.Chart
            assertEquals(listOf(0.75, 0.25), chart.shares)
            assertTrue(parts[5].isSticky)

            val spans = (parts[6] as ModPart.Paragraph).rich.single().spans
            assertEquals(listOf("看看", "网站"), spans.map { it.text })
            assertTrue(spans[0].isBold)
            session.act(spans[1])
            until("the address is shown first") { surface.question != null }
            assertEquals(ModQuestionKind.OPEN_PAGE to "https://example.com/a?b=1", surface.question?.kind to surface.question?.message)
            assertEquals(emptyList(), surface.opened)
            surface.question?.confirm()
            until("the page is opened") { surface.opened == listOf("https://example.com/a?b=1") }

            val row = (parts[7] as ModPart.Rows).items.single()
            assertEquals(listOf("置顶", "移走", "改名"), row.menu.map { it.title })
            assertEquals(listOf("加歌"), row.buttons.map { it.title })
            session.act(assertNotNull(row.buttons.single().press))
            until("the small button ran") { "add" in said(id) }
        }
        assertFalse(look!!.isGone)
    }

    @Test
    fun aPageCanLookLikeTheHomePage() = withPlayer {
        val id = install(script("front", listOf("ui.page"), NEAT))
        until("the pages are listed") { mod(id).pages.isNotEmpty() }
        val link = mod(id).pages.single().link
        opened(link) { session ->
            assertEquals(24.0, look!!.inset)
            val heading = parts[0] as ModPart.Heading
            session.act(assertNotNull(heading.press))
            until("the whole line can be pressed") { "more" in said(id) }

            // 首尾留的空跟着一起滑，不能算在外面那一层上
            val row = parts[1] as ModPart.Box
            assertEquals(listOf(4f, 20f, 4f, 20f), row.slidingEdges?.run { listOf(top, right, bottom, left) })
            assertEquals(0f to 6f, row.style.padding.left to row.style.blur)
            assertNull((parts[2] as ModPart.Box).slidingEdges, "竖着排的不会左右滑")
        }
        opened(link, ModPageUse.CARD) { assertNull(look!!.inset, "放在别的页面里时跟着那一页") }
    }

    @Test
    fun aSourceCanDrawItsOwnTab() = withPlayer {
        var sources = emptyList<ModSource>()
        val listing = core.mods.sources.observe { sources = it }
        install(script("painter", listOf("ui.page", "ui.bar", "source"), PAINTER))
        until("the source is there") { sources.isNotEmpty() }
        val source = sources.single()
        assertEquals("mine" to null, source.libraryPage?.target?.page to source.explorePage)
        assertNull(source.page, "标签还是音源的")
        opened(assertNotNull(source.libraryPage)) { session ->
            // 只露出前面 28 首，点了还是放整整一组
            assertEquals(30 to 28, (parts.single() as ModPart.Songs).let { it.songs.size to it.paged })
            assertEquals(listOf("load 1"), said(source.id))
            session.renew()
            until("it is loaded again") { said(source.id) == listOf("load 1", "load 2") }
        }
        listing.cancel()
    }

    private companion object {
        const val CARD = """
            neri.ui.page({ id: 'info', title: '资料', load: ({ album }) => [
              album ? album.title + ' ' + album.creator + ' ' + album.songCount : '没有',
              { type: 'list', items: Array.from({ length: 20 }, (_, at) => ({ title: '第 ' + at + ' 行' })) },
              '三', '四', '五', '六'
            ] })
            neri.ui.card({ place: 'album', page: 'info', title: '资料' })
        """

        const val NEAT = """
            neri.ui.page({ id: 'front', title: '首页', inset: 24, load: () => [
              { type: 'heading', text: '每日推荐', onClick: () => console.log('more') },
              { type: 'view', layout: 'row', scroll: true, style: { gap: 12, padding: [4, 20], blur: 6 }, items: ['左', '右'] },
              { type: 'view', scroll: true, items: ['上', '下'] }
            ] })
        """

        const val PAINTER = """
            const track = (n) => ({ id: String(n), title: '第 ' + n + ' 首', artist: '歌手' })
            neri.source({ name: '画家', url: async () => ({ url: 'https://cdn.example.com/a.mp3' }), playlists: async () => [],
              playlist: async () => ({ items: [track(0)], hasMore: false }) })
            let loads = 0
            neri.ui.page({ id: 'mine', title: '媒体库', load: () => console.log('load ' + ++loads) || [{ type: 'songs', paged: true, items: Array.from({ length: 30 }, (_, n) => track(n)) }] })
            neri.ui.tab({ place: 'library', page: 'mine', source: true })
        """

        const val FRONT = "neri.ui.page({ id: 'front', title: '我的首页', load: () => ['你好'] }); neri.ui.home('front')"

        const val MENUS = """
            neri.menu({ id: 'song', title: '看歌', onClick: (song) => console.log('song ' + song.title) })
            neri.menu({ id: 'songs', title: '看几首', targets: 'songs', onClick: (songs) => console.log('songs ' + songs.map((song) => song.title).join(',')) })
            neri.menu({ id: 'list', title: '看列表', targets: ['playlist', 'album'], onClick: (about, target) => console.log([target, about.platform, about.id, about.title].join(' ')) })
        """

        const val SNACK = """
            neri.menu({ id: 'go', title: '整理', onClick: () => {
              neri.ui.snackbar({ text: '移出了 3 首', tone: 'success', duration: 'long', action: { title: '撤销', onClick: () => console.log('undone') } })
              setTimeout(() => neri.ui.snackbar({ text: '第二条' }), 300)
            } })
        """

        const val DIALOG = """
            neri.menu({ id: 'go', title: '整理', onClick: async () => {
              const answer = await neri.ui.dialog({ title: '怎么整理', blocks: [
                { type: 'switch', id: 'quiet', title: '安静' }, { type: 'input', id: 'word', title: '词' }
              ] })
              console.log('answer ' + answer.quiet + ' ' + answer.word)
            } })
        """

        const val LAYOUT = """
            neri.ui.page({ id: 'main', title: '排版', load: () => [
              { type: 'hero', title: '年度回顾', facts: ['365 天'] },
              { type: 'view', layout: 'row', bleed: true, style: { gap: 8, padding: 12, color: 'primary/0.4' }, items: ['左', { type: 'text', text: '右', weight: 1 }], onClick: () => console.log('box') },
              { type: 'chips', id: 'kinds', multiple: true, options: [{ value: 'a', title: '一' }, { value: 'b', title: '二' }], value: ['a'] },
              { type: 'pager', id: 'pages', pages: [{ title: '一', blocks: ['第一页'] }, { title: '二', blocks: ['第二页'] }] },
              { type: 'chart', kind: 'donut', items: [{ title: '国语', value: 3 }, { title: '粤语', value: 1 }] },
              { type: 'heading', text: '停在顶上', sticky: true },
              { type: 'text', spans: [{ text: '看看', bold: true }, { text: '网站', url: 'https://example.com/a?b=1' }] },
              { type: 'list', items: [{ title: '一行', swipe: { start: { title: '置顶', onClick: () => {} }, end: { title: '移走', onClick: () => {} } },
                menu: [{ title: '改名', onClick: () => {} }], buttons: [{ title: '加歌', onClick: () => console.log('add') }] }] }
            ] })
        """
    }
}
