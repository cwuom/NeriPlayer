package moe.ouom.neriplayer.ui.screen.mod.page

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.Duration
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.crash.ExceptionHandler
import moe.ouom.neriplayer.core.download.host.media.AndroidLocalMediaCovers
import moe.ouom.neriplayer.core.download.host.media.AndroidLocalMediaDownloads
import moe.ouom.neriplayer.data.local.media.source.CrashLogCleanup
import moe.ouom.neriplayer.data.local.media.source.LocalMediaHostAccess
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.mod.manifest.ModIconLayer
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModPageSpec
import moe.ouom.neriplayer.mod.page.ChartBlock
import moe.ouom.neriplayer.mod.page.ChartKind
import moe.ouom.neriplayer.mod.page.ChartSeries
import moe.ouom.neriplayer.mod.page.ChartSlice
import moe.ouom.neriplayer.mod.page.ChipsBlock
import moe.ouom.neriplayer.mod.page.CoversBlock
import moe.ouom.neriplayer.mod.page.GridBlock
import moe.ouom.neriplayer.mod.page.HeadingBlock
import moe.ouom.neriplayer.mod.page.HeroBlock
import moe.ouom.neriplayer.mod.page.IconBlock
import moe.ouom.neriplayer.mod.page.ImageBlock
import moe.ouom.neriplayer.mod.page.ListBlock
import moe.ouom.neriplayer.mod.page.ModBlock
import moe.ouom.neriplayer.mod.page.ModPageAction
import moe.ouom.neriplayer.mod.page.ModPageButton
import moe.ouom.neriplayer.mod.page.ModPageOption
import moe.ouom.neriplayer.mod.page.ModPageState
import moe.ouom.neriplayer.mod.page.PageColor
import moe.ouom.neriplayer.mod.page.PageCover
import moe.ouom.neriplayer.mod.page.PageEdges
import moe.ouom.neriplayer.mod.page.PageGradient
import moe.ouom.neriplayer.mod.page.PageParagraph
import moe.ouom.neriplayer.mod.page.PageRow
import moe.ouom.neriplayer.mod.page.PageSpan
import moe.ouom.neriplayer.mod.page.PageSwipe
import moe.ouom.neriplayer.mod.page.PagerBlock
import moe.ouom.neriplayer.mod.page.PagerPage
import moe.ouom.neriplayer.mod.page.ParagraphKind
import moe.ouom.neriplayer.mod.page.SongsBlock
import moe.ouom.neriplayer.mod.page.SwitchBlock
import moe.ouom.neriplayer.mod.page.TextBlock
import moe.ouom.neriplayer.mod.page.ViewAlign
import moe.ouom.neriplayer.mod.page.ViewBlock
import moe.ouom.neriplayer.mod.page.ViewLayout
import moe.ouom.neriplayer.mod.page.ViewSize
import moe.ouom.neriplayer.mod.page.ViewStyle
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalSongMenuMods
import moe.ouom.neriplayer.ui.screen.mod.source.ModSongRows
import moe.ouom.neriplayer.ui.screen.mod.source.SongPageTools
import moe.ouom.neriplayer.ui.screen.playlist.FavoriteSongLookup
import moe.ouom.neriplayer.ui.screen.tab.explore.ExploreSongRowActions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 每一种内容块画得出来、点得到，点了以后交给模组的是对的 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-xhdpi")
class PageBlocksTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val fake = FakeModPages()
    private val star = ModIcon(listOf(ModIconLayer("M4 4H20V20H4Z")))

    /** 歌曲行找封面时会问本地文件的封面在哪 */
    @Before
    fun setUp() = LocalMediaHostAccess.bind(AndroidLocalMediaDownloads, AndroidLocalMediaCovers, CrashLogCleanup(ExceptionHandler::clearCrashLogs))

    private fun show(vararg blocks: ModBlock, content: @Composable () -> Unit = { ModPageScreen(fake.link, {}, false, fake.mods) }) {
        put(*blocks)
        rule.setContent { MaterialTheme { Surface { CompositionLocalProvider(LocalSongMenuMods provides fake.mods, content = content) } } }
        settle()
    }

    private fun put(vararg blocks: ModBlock) {
        fake.state.value = ModPageState("报告", blocks.toList(), ready = true)
    }

    private fun settle(millis: Long = 900) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))
        rule.waitForIdle()
    }

    private fun tap(run: Long) = ModPageAction(run = run)
    private fun pressed(run: Long) = runBlocking { verify(fake.view).press(run, null) }
    private fun untouched(run: Long) = runBlocking { verify(fake.view, never()).press(run, null) }
    private fun option(name: String) = ModPageOption(JsonPrimitive(name), name)
    private fun text(name: String, key: String = name) = TextBlock(key, name)

    /** 画在屏幕上的样子，用来看颜色 */
    private fun picture(): Bitmap {
        val view = rule.activity.window.decorView
        return Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { rule.runOnUiThread { view.draw(Canvas(it)) } }
    }

    @Test
    fun aViewIsTappedAsAWholeAndItsButtonsOnTheirOwn() {
        show(
            ViewBlock(
                "v", ViewLayout.Row, ViewStyle(padding = PageEdges(16f, 16f, 16f, 16f), gap = 12f, color = PageColor(role = "primary")),
                listOf(IconBlock("i", star, title = "星星", action = tap(3)), text("今日推荐").copy(box = ViewStyle(weight = 1f))),
                action = tap(1), longAction = tap(2), title = "打开推荐"
            ),
            ViewBlock("plain", inside = listOf(text("只是看看")))
        )
        rule.onNodeWithContentDescription("打开推荐").performClick()
        settle()
        pressed(1)
        rule.onNodeWithContentDescription("打开推荐").performTouchInput { longClick() }
        settle()
        pressed(2)
        rule.onNodeWithContentDescription("星星", useUnmergedTree = true).performClick()
        settle()
        pressed(3)
        rule.onNodeWithText("只是看看").assertIsDisplayed()
    }

    @Test
    fun theFourLayoutsPutThingsWhereTheyBelong() {
        fun pair(name: String) = listOf(text("$name 一"), text("$name 二"))
        fun line(name: String, layout: ViewLayout, style: ViewStyle = ViewStyle()) = ViewBlock(name, layout, style, pair(name))
        show(
            line("竖", ViewLayout.Column, ViewStyle(gap = 8f)), line("横", ViewLayout.Row, ViewStyle(gap = 8f)),
            line("叠", ViewLayout.Stack), line("流", ViewLayout.Flow),
            ViewBlock("窄", style = ViewStyle(width = ViewSize(part = 0.5f), align = ViewAlign.Stretch), inside = listOf(text("占一半")))
        )
        fun bounds(name: String) = rule.onNodeWithText(name).getBoundsInRoot()
        assertTrue(bounds("竖 二").top > bounds("竖 一").bottom)
        assertTrue(bounds("横 二").left > bounds("横 一").right)
        assertEquals(bounds("横 二").top, bounds("横 一").top)
        assertEquals(bounds("叠 二"), bounds("叠 一"))
        assertTrue(bounds("流 二").left >= bounds("流 一").right)
        assertTrue("half of the page: ${bounds("占一半").width}", bounds("占一半").width in 170.dp..206.dp)
    }

    @Test
    fun colorsAndMotionAreDrawn() {
        val red = PageColor(argb = 0xFFFF0000.toInt())
        val card = ViewBlock("card", style = ViewStyle(height = ViewSize(dp = 200f), color = red), bleed = true, animate = true)
        show(card)
        val before = picture()
        val (x, y) = before.width / 2 to rowOf(before, 0xFFFF0000.toInt())
        assertTrue("the red card is on the page", y > 0)
        assertEquals("it reaches the edge of the screen", 0xFFFF0000.toInt(), before.getPixel(1, y + 20))
        put(card.copy(style = card.style.copy(color = PageColor(argb = 0xFF0000FF.toInt()), corners = listOf(20f, 20f, 20f, 20f))))
        settle(2_000)
        assertEquals("it ends up in the new color", 0xFF0000FF.toInt(), picture().getPixel(x, y + 100))
        put(
            ViewBlock(
                "fade", style = ViewStyle(height = ViewSize(dp = 200f), gradient = PageGradient(listOf(red, PageColor(argb = 0xFF0000FF.toInt())), 0f)), bleed = true
            )
        )
        settle(2_000)
        val fade = picture()
        val (left, right) = fade.getPixel(4, y + 100) to fade.getPixel(fade.width - 5, y + 100)
        assertTrue("red on the left", AndroidColor.red(left) > 200 && AndroidColor.blue(left) < 60)
        assertTrue("blue on the right", AndroidColor.blue(right) > 200 && AndroidColor.red(right) < 60)
    }

    private fun rowOf(picture: Bitmap, color: Int): Int = (0 until picture.height).firstOrNull { picture.getPixel(picture.width / 2, it) == color } ?: -1

    @Test
    fun chipsTellWhichOnesArePicked() {
        show(
            ChipsBlock("one", listOf("慢歌", "快歌").map(::option), picked = listOf(JsonPrimitive("慢歌"))),
            ChipsBlock("many", listOf("华语", "日语").map(::option), multiple = true, picked = listOf(JsonPrimitive("华语")), wrap = true)
        )
        rule.onNodeWithText("慢歌").assertIsOn()
        rule.onNodeWithText("快歌").assertIsOff().performClick()
        rule.onNodeWithText("日语").performClick()
        settle()
        verify(fake.view).edit("one", JsonPrimitive("快歌"))
        verify(fake.view).edit("many", JsonArray(listOf(JsonPrimitive("华语"), JsonPrimitive("日语"))))
    }

    private fun pager(value: String? = null) = PagerBlock(
        "p", listOf("单曲", "专辑", "歌手").map { PagerPage("p/$it", option(it), listOf(text("$it 的内容"))) }, value?.let(::JsonPrimitive), sticky = true
    )

    @Test
    fun aPagerTurnsWithItsTabsAndByHand() {
        show(HeadingBlock("h", "标题"), pager())
        rule.onNodeWithText("单曲 的内容").assertIsDisplayed()
        rule.onNodeWithText("专辑 的内容").assertDoesNotExist()
        rule.onNodeWithText("歌手").performClick()
        settle(2_000)
        verify(fake.view).edit("p", JsonPrimitive("歌手"))
        rule.onNodeWithText("单曲 的内容").performTouchInput { swipeLeft() }
        settle(2_000)
        verify(fake.view).edit("p", JsonPrimitive("专辑"))
        put(HeadingBlock("h", "标题"), pager("专辑"))
        settle()
        rule.onNodeWithText("专辑 的内容").assertIsDisplayed().performTouchInput { swipeRight() }
        settle(2_000)
        verify(fake.view).edit("p", JsonPrimitive("单曲"))
    }

    /** 手指松开以后、换页之前，脚本可能又送来少了几页的内容，排在后面的那一页不能顶替 */
    @Test
    fun aPageThatWentAwayWhileTurningIsNotOpened() {
        show(HeadingBlock("h", "标题"), pager())
        rule.mainClock.autoAdvance = false
        rule.onNodeWithText("单曲 的内容").performTouchInput { swipeLeft() }
        put(HeadingBlock("h", "标题"), pager().let { it.copy(pages = it.pages - it.pages[1]) })
        rule.mainClock.autoAdvance = true
        settle(2_000)
        rule.onNodeWithText("单曲 的内容").assertIsDisplayed()
        listOf("专辑", "歌手").forEach { verify(fake.view, never()).edit("p", JsonPrimitive(it)) }
    }

    /** 没写编号的页按位置编号，少了中间一页，后面那页的编号就和它一样了 */
    @Test
    fun aPageThatTookTheNumberOfAnotherOneIsNotOpened() {
        fun numbered(vararg titles: String) = PagerBlock(
            "p", titles.mapIndexed { at, title -> PagerPage("p/$at", ModPageOption(JsonPrimitive(at), title), listOf(text("$title 的内容"))) }, null, sticky = true
        )
        show(HeadingBlock("h", "标题"), numbered("单曲", "专辑", "歌手"))
        rule.mainClock.autoAdvance = false
        rule.onNodeWithText("单曲 的内容").performTouchInput { swipeLeft() }
        put(HeadingBlock("h", "标题"), numbered("单曲", "歌手"))
        rule.mainClock.autoAdvance = true
        settle(2_000)
        verify(fake.view, never()).edit("p", JsonPrimitive(1))
        rule.onNodeWithText("单曲 的内容").assertIsDisplayed().performTouchInput { swipeLeft() }
        settle(2_000)
        verify(fake.view).edit("p", JsonPrimitive(1))
    }

    @Test
    fun aRowOffersItsMenuButtonsAndSwipe() {
        val row = PageRow(
            "1", "晴天", action = tap(1), menu = listOf(ModPageButton("复制歌名", action = tap(2))), buttons = listOf(ModPageButton("播放", star, action = tap(3))),
            swipe = PageSwipe(ModPageButton("收藏", star, action = tap(4)), ModPageButton("移除", action = tap(5)))
        )
        show(ListBlock("l", listOf(row)))
        rule.onNodeWithContentDescription("播放", useUnmergedTree = true).performClick()
        rule.onNodeWithContentDescription(rule.activity.getString(CoreCommonR.string.cd_more), useUnmergedTree = true).performClick()
        settle()
        rule.onNodeWithText("复制歌名", useUnmergedTree = true).performClick()
        settle()
        listOf(3L, 2L).forEach(::pressed)
        untouched(1)
        rule.onNodeWithText("晴天").performTouchInput { swipeLeft() }
        settle(2_000)
        pressed(5)
        rule.onNodeWithText("晴天").performTouchInput { swipeRight() }
        settle(2_000)
        pressed(4)
        rule.onNodeWithText("晴天").performClick()
        settle()
        pressed(1)
    }

    @Test
    fun aSwipeIsAlsoAnActionForScreenReaders() {
        show(ListBlock("l", listOf(PageRow("1", "晴天", swipe = PageSwipe(end = ModPageButton("移除", action = tap(5)))))))
        val actions = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions), useUnmergedTree = true)
            .onFirst().fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty()
        assertEquals(listOf("移除"), actions.map { it.label })
        rule.runOnUiThread { actions.single().action() }
        settle()
        pressed(5)
    }

    /** 模组把“移除”停用的时候，滑一下或者从读屏里都不能删掉东西 */
    @Test
    fun aSwipeThatIsOffDoesNothing() {
        val off = ModPageButton("移除", enabled = false, action = tap(5))
        show(ListBlock("l", listOf(PageRow("1", "晴天", action = tap(1), swipe = PageSwipe(ModPageButton("收藏", action = tap(4)), off)))))
        rule.onNodeWithText("晴天").performTouchInput { swipeLeft() }
        settle(2_000)
        untouched(5)
        val actions = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions), useUnmergedTree = true)
            .onFirst().fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty()
        assertEquals(listOf("收藏"), actions.map { it.label })
        rule.onNodeWithText("晴天").performTouchInput { swipeRight() }
        settle(2_000)
        pressed(4)
    }

    @Test
    fun aHeroShowsEverythingItWasGiven() {
        show(HeroBlock("h", "晚安电台", "每天更新", listOf("128 首", "6 小时"), "适合睡前听的歌", icon = star, buttons = listOf(ModPageButton("播放全部", action = tap(1)))))
        for (words in listOf("晚安电台", "每天更新", "适合睡前听的歌")) rule.onNodeWithText(words, substring = true, useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("播放全部").performClick()
        settle()
        pressed(1)
    }

    @Test
    fun chartsAreDrawnAndReadAloud() {
        val blue = PageColor(argb = 0xFF0000FF.toInt())
        show(
            ChartBlock("area", ChartKind.Area, listOf(ChartSeries("本周", listOf(32f, 48f, 20f), blue)), labels = listOf("一", "二", "三"), unit = " 分钟"),
            ChartBlock("donut", ChartKind.Donut, slices = listOf(ChartSlice("流行", 60f, "", blue), ChartSlice("摇滚", 40f, "", null)), center = "6 小时")
        )
        rule.onNodeWithContentDescription("本周 20–48 分钟", substring = true).assertIsDisplayed()
        rule.onNodeWithContentDescription("流行 60", substring = true).assertIsDisplayed()
        rule.onNodeWithText("6 小时", useUnmergedTree = true).assertIsDisplayed()
        settle(2_000)
        val picture = picture()
        val blues = (0 until picture.height step 2).sumOf { y -> (0 until picture.width step 2).count { x -> picture.getPixel(x, y) == 0xFF0000FF.toInt() } }
        assertTrue("the line and the ring are there: $blues", blues > 400)
    }

    @Test
    fun coversHaveABadgeAndAButtonOfTheirOwn() {
        val covers = (1..6).map { PageCover("$it", "第 $it 张", badge = if (it == 1) "新" else "", action = tap(it.toLong()), overlay = ModPageButton("播放 $it", action = tap(it + 10L))) }
        show(CoversBlock("shelf", "covers", covers, rows = 2), CoversBlock("grid", "covers", covers.take(2).map { it.copy(title = it.title + "大", badge = "") }, grid = true))
        rule.onNodeWithText("新", useUnmergedTree = true).assertIsDisplayed()
        val (first, second) = listOf("第 1 张", "第 2 张").map { rule.onNodeWithText(it, useUnmergedTree = true).getBoundsInRoot() }
        assertEquals("two rows: the second stands below the first", first.left, second.left)
        rule.onAllNodes(hasContentDescription("播放 2"), useUnmergedTree = true).onFirst().performClick()
        settle()
        pressed(12)
        untouched(2)
    }

    @Test
    fun songsPlayFromTheOneThatWasTapped() {
        val songs = (1..7L).map { SongItem(it, "歌 $it", "歌手", "专辑", 1, 200_000, null) }
        val played = ArrayList<Pair<Int, Int>>()
        val rows = ModSongRows({ false }, favoriteEnabled = true, offlineMode = false) { _, all, index -> ExploreSongRowActions({ played += index to all.size }, {}, {}, {}, {}, {}, {}) }
        show {
            val scene = rememberPageScene(rememberModPage(fake.link, mods = fake.mods), emptyList(), 411.dp, remember { SnackbarHostState() }, false)
            val withSongs = PageScene(scene.page, scene.running, false, scene.width, rows, scene.turns, scene.list, scene.inset)
            Column {
                PageChild(SongsBlock("shelf", songs, rows = 3), withSongs)
                PageChild(SongsBlock("list", songs.take(1).map { it.copy(name = "单独一首") }, action = tap(9)), withSongs)
            }
        }
        val bounds = listOf("歌 1", "歌 3", "歌 4").map { rule.onNodeWithText(it, useUnmergedTree = true).getUnclippedBoundsInRoot() }
        assertEquals("three songs share a column", bounds[0].left, bounds[1].left)
        assertTrue("the next column begins on the screen", bounds[2].left - bounds[0].left in 300.dp..395.dp)
        rule.onNodeWithText("歌 2", useUnmergedTree = true).performClick()
        assertEquals(listOf(1 to 7), played)
        rule.onNodeWithText("单独一首", useUnmergedTree = true).performClick()
        settle()
        assertEquals("the mod answers this one itself", 1, played.size)
        runBlocking { verify(fake.view).press(eq(9L), any()) }
    }

    /** 和首页的榜单一样，一页四首，左右翻 */
    @Test
    fun songsTurnPageByPage() {
        val songs = (1..9L).map { SongItem(it, "歌 $it", "歌手", "专辑", 1, 200_000, null) }
        val played = ArrayList<Pair<Int, Int>>()
        val rows = ModSongRows({ false }, favoriteEnabled = true, offlineMode = false, SongPageTools(FavoriteSongLookup(emptyList()), {}, {})) { _, all, index ->
            ExploreSongRowActions({ played += index to all.size }, {}, {}, {}, {}, {}, {})
        }
        show {
            val scene = rememberPageScene(rememberModPage(fake.link, mods = fake.mods), emptyList(), 411.dp, remember { SnackbarHostState() }, false)
            PageChild(SongsBlock("list", songs, paged = true), PageScene(scene.page, scene.running, false, scene.width, rows, scene.turns, scene.list, scene.inset))
        }
        val bounds = listOf("歌 1", "歌 4").map { rule.onNodeWithText(it, useUnmergedTree = true).getUnclippedBoundsInRoot() }
        assertEquals("four songs below each other", bounds[0].left, bounds[1].left)
        assertTrue(bounds[1].top > bounds[0].bottom)
        rule.onNodeWithText("歌 3", useUnmergedTree = true).performClick()
        assertEquals(listOf(2 to 9), played)
        rule.onNodeWithText("歌 1", useUnmergedTree = true).performTouchInput { swipeLeft(startX = 600f, endX = 0f) }
        settle()
        rule.onNodeWithText("歌 5", useUnmergedTree = true).assertIsDisplayed()
    }

    /** 内容块只占一小条时按它自己的宽度排，不能照着整个屏幕分成三列 */
    @Test
    fun songPagesFitThePlaceTheyAreIn() {
        assertEquals(listOf(1, 1, 2, 3, 3), listOf(120.dp, 363.dp, 552.dp, 792.dp, 1_400.dp).map(::songPageColumns))
    }

    @Test
    fun songPagesCanGoWithoutNumbers() {
        val songs = (1..2L).map { SongItem(it, "歌 $it", "歌手", "专辑", 1, 200_000, null) }
        val rows = ModSongRows({ false }, favoriteEnabled = true, offlineMode = false, SongPageTools(FavoriteSongLookup(emptyList()), {}, {})) { _, _, _ ->
            ExploreSongRowActions({}, {}, {}, {}, {}, {}, {})
        }
        show {
            val scene = rememberPageScene(rememberModPage(fake.link, mods = fake.mods), emptyList(), 411.dp, remember { SnackbarHostState() }, false)
            val shown = PageScene(scene.page, scene.running, false, scene.width, rows, scene.turns, scene.list, scene.inset)
            Column { listOf(true, false).forEach { PageChild(SongsBlock("$it", songs, numbered = it, paged = true), shown) } }
        }
        rule.onNodeWithText("1", useUnmergedTree = true).assertIsDisplayed()
        assertEquals(2, rule.onAllNodesWithText("歌 1", useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    /** 图和说明一起占一半，图不能再缩一半 */
    @Test
    fun aPictureWithACaptionIsAsWideAsItAskedFor() {
        val style = ViewStyle(width = ViewSize(part = 0.5f))
        val pictures = listOf("", "说明").map { ImageBlock("p$it", null, ratio = 1f, caption = it, action = tap(1), box = style) }
        show(*pictures.map { ViewBlock("row${it.key}", ViewLayout.Row, inside = listOf(it), scroll = true) }.toTypedArray())
        val shown = rule.onAllNodes(hasClickAction() and SemanticsMatcher.keyNotDefined(SemanticsProperties.Role)).fetchSemanticsNodes()
        val widths = shown.map { it.size.width }
        assertEquals("$widths", 2, widths.size)
        assertEquals("$widths", widths[0].toFloat(), widths[1].toFloat(), 1f)
    }

    /** 弹窗和卡片里每一块都占满一行，写了一半的图还是一半 */
    @Test
    fun aPictureWithACaptionStaysNarrowWhereBlocksFillTheLine() {
        val picture = ImageBlock("p", null, ratio = 1f, caption = "说明", action = tap(1), box = ViewStyle(width = ViewSize(part = 0.5f)))
        show { ModBlockColumn(listOf(picture), rememberModPage(fake.link, mods = fake.mods), offlineMode = false, Modifier.width(300.dp)) }
        val shown = rule.onAllNodes(hasClickAction() and SemanticsMatcher.keyNotDefined(SemanticsProperties.Role)).fetchSemanticsNodes().single()
        assertEquals(150f, shown.size.width / rule.density.density, 1f)
    }

    @Test
    fun aHeadingWithSomethingToOpenCanBeTapped() {
        show(HeadingBlock("plain", "只是标题"), HeadingBlock("more", "全部歌单", action = tap(7)))
        rule.onNodeWithText("只是标题").assertHasNoClickAction()
        rule.onNodeWithText("全部歌单").assertHasClickAction().performClick()
        settle()
        pressed(7)
    }

    /** 横着滑的里面再放一个横着滑的，不能因为量不出宽度就崩溃 */
    @Test
    fun aRowSlidesSideways() {
        fun row(id: String, inside: List<ModBlock>) = ViewBlock(id, ViewLayout.Row, inside = inside, scroll = true)
        val cards = (1..6).map { ViewBlock("c$it", style = ViewStyle(width = ViewSize(dp = 160f)), inside = listOf(text("卡片 $it")), action = tap(it.toLong())) }
        val half = ViewBlock("half", style = ViewStyle(width = ViewSize(part = 0.5f)), inside = listOf(text("一半")))
        show(row("cards", cards), row("outer", listOf(half, row("inner", listOf(text("里面")))) + cards.map { it.copy(key = "x${it.key}", inside = emptyList()) }))
        rule.onNodeWithText("里面", useUnmergedTree = true).assertExists()
        rule.onNodeWithText("卡片 6").assertDoesNotExist()
        rule.onNodeWithText("卡片 1").performTouchInput { swipeLeft(startX = 300f, endX = -900f) }
        settle()
        rule.onNodeWithText("卡片 4").assertIsDisplayed().performClick()
        settle()
        pressed(4)
    }

    /** 模糊以后边上的颜色也要留在圆角里面 */
    @Test
    fun aBlurredViewStaysInsideItsCorners() {
        val style = ViewStyle(width = ViewSize(part = 1f), height = ViewSize(dp = 80f), color = PageColor(argb = 0xFF0000FF.toInt()), blur = 24f)
        show(ViewBlock("photo", style = style, inside = listOf(text("模糊"))), text("下面"))
        val below = rule.onNodeWithText("下面", useUnmergedTree = true).getBoundsInRoot()
        val picture = picture()
        val density = rule.density.density
        val row = ((below.top.value + 2) * density).toInt().coerceAtMost(picture.height - 1)
        assertTrue("nothing leaks out below", (0 until picture.width step 4).none { x -> picture.getPixel(x, row).let { it and 0xFF > 200 && (it shr 16 and 0xFF) < 120 } })
    }

    /** 圆角外面、方框里面的那一点要露出页面的底色，没写圆角的就是图自己的颜色 */
    @Test
    fun aBlurredViewIsCutToItsRoundCorners() {
        val square = ViewStyle(width = ViewSize(part = 1f), height = ViewSize(dp = 80f), color = PageColor(argb = 0xFF0000FF.toInt()), blur = 24f)
        show(
            ViewBlock("round", style = square.copy(corners = List(4) { 40f }), inside = listOf(text("圆的"))),
            ViewBlock("square", style = square, inside = listOf(text("方的")))
        )
        val picture = picture()
        val density = rule.density.density
        fun at(name: String, x: Dp, y: Dp): Int {
            val box = rule.onNodeWithText(name, useUnmergedTree = true).getBoundsInRoot()
            return picture.getPixel(((box.left + x).value * density).toInt(), ((box.top + y).value * density).toInt())
        }
        val page = at("圆的", (-4).dp, 40.dp)
        assertEquals("the corner shows the page behind it", page, at("圆的", 3.dp, 3.dp))
        assertNotEquals("the middle is filled", page, at("圆的", 40.dp, 60.dp))
        assertNotEquals("without corners it is filled up to the edge", page, at("方的", 3.dp, 3.dp))
    }

    @Test
    fun theMarginOfThePageIsTheOneItAskedFor() {
        fun left(inset: Float?): Dp {
            fake.installed.value = listOf(fake.mod(contributions = ModContributions(pages = listOf(ModPageSpec("report", "听歌报告", inset = inset)))))
            settle()
            return rule.onNodeWithText("一段话", useUnmergedTree = true).getUnclippedBoundsInRoot().left
        }
        show(text("一段话"))
        assertEquals("words stand a little further in than cards", 20.dp, left(null))
        assertEquals("a page that lines itself up gets what it wrote", 32.dp, left(32f))
        assertEquals("never glued to the edge", 8.dp, left(1f))
    }

    @Test
    fun aGridHoldsAnyBlock() {
        show(GridBlock("g", (1..5).map { ViewBlock("v$it", inside = listOf(text("格子 $it")), action = tap(it.toLong())) }))
        val bounds = (1..5).map { rule.onNodeWithText("格子 $it", useUnmergedTree = true).getBoundsInRoot() }
        assertEquals("two per row on a phone", bounds[0].top, bounds[1].top)
        assertTrue(bounds[2].top > bounds[1].top && bounds[4].top > bounds[3].top)
        rule.onNodeWithText("格子 5").performClick()
        settle()
        pressed(5)
    }

    @Test
    fun wordsInATextCanBeTapped() {
        val spans = listOf(PageSpan("看看 "), PageSpan("听过的歌", bold = true, action = tap(1)), PageSpan(" 或者 "), PageSpan("说明", url = "https://example.com/news"))
        val rich = listOf(PageParagraph(spans), PageParagraph(listOf(PageSpan("更新")), ParagraphKind.Heading, 2), PageParagraph(listOf(PageSpan("第一条")), ParagraphKind.Item, marker = "•"))
        show(TextBlock("t", "看看", rich = rich), TextBlock("code", "npm", rich = listOf(PageParagraph(listOf(PageSpan("引用")), ParagraphKind.Quote), PageParagraph(listOf(PageSpan("代码")), ParagraphKind.Code))))
        listOf("更新", "第一条", "•", "引用", "代码").forEach { rule.onNodeWithText(it, useUnmergedTree = true).assertIsDisplayed() }
        val links = checkNotNull(rule.onNodeWithText("看看 听过的歌 或者 说明").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text)).single()
            .getLinkAnnotations(0, 20).map { it.item as LinkAnnotation.Clickable }
        rule.runOnUiThread { links.forEach { it.linkInteractionListener?.onClick(it) } }
        settle()
        pressed(1)
        verify(fake.mods).openLink("a.b", "https://example.com/news")
    }

    @Test
    fun aStickyHeadingWaitsAtTheTop() {
        show(HeadingBlock("h", "一直看得见", sticky = true), ListBlock("l", (1..60).map { PageRow("$it", "第 $it 行") }))
        rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("第 50 行"))
        settle()
        rule.onNodeWithText("第 50 行").assertIsDisplayed()
        rule.onNodeWithText("一直看得见").assertIsDisplayed()
    }

    @Test
    fun aColumnDrawsBlocksInsideOtherPlaces() {
        val blocks = listOf(
            HeadingBlock("h", "在卡片里"), SwitchBlock("quiet", "安静"), pager(),
            ListBlock("l", (1..80).map { PageRow("$it", "第 $it 行", action = tap(it.toLong())) }),
            CoversBlock("c", "covers", listOf(PageCover("1", "封面")), grid = true), GridBlock("g", listOf(text("格子"))),
            CoversBlock("s", "covers", listOf(PageCover("1", "一排")), rows = 1)
        )
        show { ModBlockColumn(blocks, rememberModPage(fake.link, mods = fake.mods), offlineMode = false) }
        for (words in listOf("在卡片里", "安静", "单曲 的内容", "第 1 行", "第 50 行")) rule.onNodeWithText(words).assertExists()
        rule.onNodeWithText("第 51 行").assertDoesNotExist()
        listOf("封面", "格子", "一排").forEach { rule.onNodeWithText(it, useUnmergedTree = true).assertExists() }
        rule.onNodeWithText("安静").performClick()
        rule.onNodeWithText("专辑").performClick()
        settle()
        verify(fake.view).edit("quiet", JsonPrimitive(true))
        verify(fake.view).edit("p", JsonPrimitive("专辑"))
    }
}
