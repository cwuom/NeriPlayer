package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.kmp.mod.ModBar
import moe.ouom.neriplayer.kmp.mod.ModBarItem
import moe.ouom.neriplayer.kmp.mod.ModGestureArea
import moe.ouom.neriplayer.kmp.mod.ModMore
import moe.ouom.neriplayer.kmp.mod.ModPageLink
import moe.ouom.neriplayer.kmp.mod.ModPageLook
import moe.ouom.neriplayer.kmp.mod.ModPageUse
import moe.ouom.neriplayer.kmp.mod.ModPageSession
import moe.ouom.neriplayer.kmp.mod.ModPart
import moe.ouom.neriplayer.kmp.mod.ModPlayerSpot
import moe.ouom.neriplayer.kmp.mod.ModSource

/** 模组自己的页面、顶栏按钮、标签、弹窗、进度和手势，从脚本一直走到界面拿到的数据 */
internal class ModPagesTest : ModPlayerCase() {
    private var bar: List<ModBarItem> = emptyList()
    private var look: ModPageLook? = null
    private val parts: List<ModPart> get() = look?.parts.orEmpty()

    private inline fun <reified T : ModPart> part(key: String): T = parts.first { it.key == key } as T

    private suspend fun opened(link: ModPageLink, use: suspend (ModPageSession) -> Unit) {
        val session = core.mods.places.session(link, ModPageUse.PAGE)
        val watching = session.observe { look = it }
        session.setShown(true)
        try {
            use(session)
        } finally {
            watching.cancel()
            withContext(main) { session.close() }
        }
    }

    @Test
    fun aPageIsOpenedFromTheBarAndAnswersEveryControl() = withPlayer {
        val watching = core.mods.places.observe(ModBar.LIBRARY) { bar = it }
        val id = install(PAGE)
        until("the button is there") { bar.isNotEmpty() }
        assertEquals("统计" to "3", bar.single().title to bar.single().badge)
        core.mods.places.press(bar.single(), null)
        val link = surface.pages.single()
        assertEquals(listOf("统计", "细节"), mod(id).pages.map { it.title })

        opened(link) { session ->
            until("the page is loaded") { look?.isReady == true }
            assertEquals("page", session.owner)
            assertEquals("听歌统计", look?.title)
            assertEquals("你好", (parts.first() as ModPart.Paragraph).text)
            assertEquals(false, part<ModPart.Toggle>("quiet").isOn)

            session.setSwitch("quiet", true)
            until("the switch reached the script") { "quiet true" in said(id) }
            until("the page shows the switch on") { part<ModPart.Toggle>("quiet").isOn }
            assertTrue(part<ModPart.Toggle>("quiet").isOn)

            session.setNumber("size", 33.4)
            until("the slider was rounded") { "size 35" in said(id) }

            session.pick("kind", 1)
            until("the choice reached the script") { "kind artist" in said(id) }

            session.type("word", "夜")
            session.type("word", "夜曲")
            until("only the last text is told") { "word 夜曲" in said(id) }
            assertFalse("word 夜" in said(id))
            assertEquals("夜曲", session.textOf("word"))

            // 还没停笔就点了按钮，脚本先看到输入的内容
            session.type("word", "晴天")
            session.act(assertNotNull((parts.first { it is ModPart.Buttons } as ModPart.Buttons).items.first().press))
            until("the button ran") { said(id).any { it.startsWith("saved") } }
            assertEquals("saved 晴天", said(id).first { it.startsWith("saved") })
            until("the page was changed by the script") { (parts.first() as ModPart.Paragraph).text == "存好了" }

            val rows = part<ModPart.Rows>("rows")
            assertEquals(listOf("第 1 行", "第 2 行"), rows.items.map { it.title })
            assertEquals(ModMore.READY, rows.more)
            session.more("rows")
            until("the next rows are there") { part<ModPart.Rows>("rows").items.size == 4 }
            assertEquals(ModMore.NONE, part<ModPart.Rows>("rows").more)

            session.act(assertNotNull(part<ModPart.Rows>("rows").items.first().press))
            until("another page was opened") { surface.pages.size == 2 }
        }
        opened(surface.pages.last()) {
            until("the other page got what was passed on") { (parts.firstOrNull() as? ModPart.Paragraph)?.text == "第 1 行的细节" }
        }

        core.mods.setGranted(id, "ui.bar", false)
        until("the button is gone") { bar.isEmpty() }
        watching.cancel()
    }

    @Test
    fun aPageThatFailsKeepsWhatWasThereAndGoesAwayWithItsMod() = withPlayer {
        val id = install(PAGE)
        until("the pages are listed") { mod(id).pages.isNotEmpty() }
        opened(mod(id).pages.first().link) { session ->
            until("the page is loaded") { look?.isReady == true }
            session.setSwitch("broken", true)
            until("the switch reached the script") { "broken true" in said(id) }
            session.refresh()
            until("the failure is shown") { look?.trouble != null }
            assertTrue(parts.isNotEmpty())
            session.dismissTrouble()
            until("the failure was put away") { look?.trouble == null }
            assertFalse(look!!.isGone)
            core.mods.setOn(id, false)
            until("the page is gone") { look?.isGone == true }
        }
    }

    @Test
    fun aPageCanBeATabOfTheLibrary() = withPlayer {
        var sources: List<ModSource> = emptyList()
        val watching = core.mods.sources.observe { sources = it }
        install(PAGE)
        until("the tab is there") { sources.any { it.page != null } }
        val tab = sources.single { it.page != null }
        assertEquals("榜单" to true, tab.name to tab.hasPlaylists)
        assertFalse(tab.canExplore || tab.canSearch)
        watching.cancel()
    }

    @Test
    fun aSheetWithPicksWaitsUntilEnoughAreChosen() = withPlayer {
        install(script("sheet", listOf("ui.menu", "ui.dialog", "ui.toast"), SHEET), "ui.dialog")
        runOnlyMenu(file("甲"))
        until("the question is shown") { surface.question != null }
        val question = surface.question!!
        assertTrue(question.isSheet)
        assertEquals("sheet", question.modName)
        assertEquals(listOf("移出" to true, "另存" to false), question.answers.map { it.title to it.isDangerous })
        val pick = assertNotNull(question.parts.firstNotNullOf { it.pick })
        assertEquals(listOf("甲", "乙", "丙"), pick.choices.map { it.title })
        assertEquals(listOf(0), question.picked("songs"))
        assertTrue(question.isComplete)
        question.toggle("songs", 0)
        assertFalse(question.isComplete)
        question.toggle("songs", 2)
        question.toggle("songs", 1)
        // 最多两项，第三项点了没反应
        assertFalse(question.canPick("songs", 0))
        question.toggle("songs", 0)
        assertEquals(listOf(1, 2), question.picked("songs"))
        question.press(1)
        until("the answer arrives") { surface.notices.isNotEmpty() }
        assertEquals("save b,c", surface.notices.single().text)
    }

    @Test
    fun workShowsHowFarItIsAndCanBeStopped() = withPlayer {
        val id = install(script("work", listOf("ui.menu", "ui.dialog"), WORK), "ui.dialog")
        runOnlyMenu(file("甲"))
        until("the progress is shown") { surface.work != null }
        val work = surface.work!!
        assertEquals("正在整理" to "work", work.title to work.modName)
        var message: String? = null
        val watching = work.observe { message = it.message }
        until("it moves on") { (message ?: "") >= "第 3 步" }
        work.cancel()
        until("the mod stopped") { said(id).any { it.startsWith("stopped") } }
        until("the progress is gone") { surface.work == null }
        watching.cancel()
    }

    @Test
    fun aModTakesOverGesturesOnThePlayer() = withPlayer {
        var areas: List<ModGestureArea> = emptyList()
        val watching = core.mods.gestures.observe { areas = it }
        val id = install(script("touch", listOf("ui.gesture"), GESTURES), "ui.gesture")
        until("the gestures are known") { areas.isNotEmpty() }
        val cover = areas.first { it.area == "cover" }
        assertEquals(setOf("drag", "doubleTap", "longPress"), cover.wanted)
        // 只听的手势不拦着应用
        assertEquals(setOf("drag", "doubleTap"), cover.taken)
        play("甲")
        playing("甲")
        assertTrue(core.mods.gestures.perform("cover", "drag", "next"))
        assertFalse(core.mods.gestures.perform("cover", "longPress"))
        assertFalse(core.mods.gestures.perform("lyrics", "tap"))
        until("both reached the script") { said(id).containsAll(listOf("drag next", "heard")) }
        assertTrue(core.mods.gestures.perform("cover", "doubleTap"))
        until("the cover was opened") { surface.spots == listOf(ModPlayerSpot.COVER) }
        core.mods.setOn(id, false)
        until("nothing is taken any more") { areas.isEmpty() }
        assertFalse(core.mods.gestures.perform("cover", "drag", "next"))
        assertNull(surface.question)
        watching.cancel()
    }

    private companion object {
        val PAGE = """
            /**
             * @neri 1
             * @id com.example.page
             * @name page
             * @permission ui.page
             * @permission ui.bar
             */
            let quiet = false, broken = false, word = '', note = '你好'
            const items = Array.from({ length: 4 }, (_, at) => ({ title: '第 ' + (at + 1) + ' 行', open: { page: 'detail', params: { row: at + 1 } } }))
            neri.ui.page({
              id: 'main', title: '统计',
              load: async (params, page) => {
                if (broken) throw new Error('坏了')
                return { title: '听歌统计', blocks: [
                  { type: 'text', id: 'note', text: note },
                  { type: 'switch', id: 'quiet', title: '安静', onChange: (value) => { console.log('quiet ' + value) } },
                  { type: 'switch', id: 'broken', title: '弄坏', onChange: (value) => { broken = value; console.log('broken ' + value) } },
                  { type: 'slider', id: 'size', title: '大小', min: 0, max: 100, step: 5, onChange: (value) => { console.log('size ' + value) } },
                  { type: 'select', id: 'kind', title: '种类', options: [{ value: 'song', title: '歌曲' }, { value: 'artist', title: '歌手' }], onChange: (value) => { console.log('kind ' + value) } },
                  { type: 'input', id: 'word', title: '词', onChange: (value) => { word = value; console.log('word ' + value) } },
                  { type: 'button', title: '保存', onClick: (page) => { console.log('saved ' + word); page.update('note', { text: '存好了' }) } },
                  { type: 'list', id: 'rows', items: items.slice(0, 2), more: () => ({ items: items.slice(2) }) },
                ] }
              },
            })
            neri.ui.page({ id: 'detail', title: '细节', load: ({ row }) => ['第 ' + row + ' 行的细节'] })
            neri.ui.page({ id: 'inner', title: '只给卡片用', hidden: true, load: () => [] })
            neri.ui.button({ id: 'main', place: 'library.top', title: '统计', badge: 3, page: 'main' })
            neri.ui.tab({ id: 'charts', place: 'library', title: '榜单', page: 'main' })
        """.trimIndent()

        const val SHEET = """
            neri.menu({ id: 'go', title: '整理', onClick: async () => {
              const answer = await neri.ui.dialog({
                style: 'sheet', title: '移出重复的歌', icon: 'QueueMusic',
                fields: [{ type: 'heading', title: '通勤' }, { key: 'songs', type: 'choice', title: '选中的会移出', multiple: true, min: 1, max: 2,
                  options: [{ title: '甲', value: 'a' }, { title: '乙', value: 'b' }, { title: '丙', value: 'c' }], default: ['a'] }],
                buttons: [{ title: '移出', value: 'remove', tone: 'danger' }, { title: '另存', value: 'save' }],
              })
              neri.ui.toast(answer ? answer.button + ' ' + answer.values.songs.join(',') : '没有回答')
            } })
        """

        const val WORK = """
            neri.menu({ id: 'go', title: '整理', onClick: async () => {
              const progress = neri.ui.progress({ title: '正在整理', value: 0 })
              for (let step = 1; step < 200; step++) {
                if (!progress.update(step / 200, '第 ' + step + ' 步')) { console.log('stopped'); return }
                await new Promise((resolve) => setTimeout(resolve, 60))
              }
              progress.close()
            } })
        """

        const val GESTURES = """
            neri.gesture({ area: 'cover', kind: 'drag', onGesture: ({ direction }) => console.log('drag ' + direction) })
            neri.gesture({ area: 'cover', kind: 'doubleTap', replace: true, onGesture: () => neri.ui.show('cover') })
            neri.gesture({ area: 'cover', kind: 'longPress', replace: false, onGesture: () => console.log('heard') })
        """
    }
}
