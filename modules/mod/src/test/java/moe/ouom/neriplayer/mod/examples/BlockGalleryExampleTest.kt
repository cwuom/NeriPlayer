package moe.ouom.neriplayer.mod.examples

import java.io.File
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.mod.HostEngine
import moe.ouom.neriplayer.mod.ModTestHarness
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.page.ChartBlock
import moe.ouom.neriplayer.mod.page.HeroBlock
import moe.ouom.neriplayer.mod.page.IconBlock
import moe.ouom.neriplayer.mod.page.ListBlock
import moe.ouom.neriplayer.mod.page.ModPageView
import moe.ouom.neriplayer.mod.page.PageColor
import moe.ouom.neriplayer.mod.page.TextBlock
import moe.ouom.neriplayer.mod.page.ViewBlock
import moe.ouom.neriplayer.mod.page.everyBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 内容块样本里的每一段都读得懂、点得动 */
class BlockGalleryExampleTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Before
    fun engine() = HostEngine.require()

    private inline fun <reified T> ModPageView.all(): List<T> = state.value.blocks.everyBlock().filterIsInstance<T>().toList()

    @Test
    fun everyPartIsReadAndAnswers() = runBlocking {
        ModTestHarness(folder.root).use { harness ->
            val mod = harness.install(File(System.getProperty("neri.mod.docs"), "examples/block-gallery.js").readText())
            val page = harness.manager.pages.open(mod.id, ModPageTarget("gallery"))
            page.load()
            assertEquals(listOf("hero", "chips", "pager"), page.state.value.blocks.map { it.type })
            assertEquals(ModPageTarget("about"), page.all<HeroBlock>().single().buttons.single().action?.open)
            assertTrue("every icon has a known name", page.all<IconBlock>().all { it.icon != null })
            assertEquals(2, page.all<ChartBlock>().size)
            assertTrue("the headings, lists and quotes were understood", page.all<TextBlock>().any { it.rich.size >= 5 })

            fun card() = page.all<ViewBlock>().first { it.key == "spring" }
            page.press(checkNotNull(card().action?.run))
            assertEquals(PageColor(role = "tertiaryContainer") to 1.04f, card().style.color to card().style.scale)
            assertEquals("what was not mentioned stays", 14f, card().style.gap)

            fun rows() = page.all<ListBlock>().first { it.key == "rows" }.items
            page.press(checkNotNull(rows().first().swipe?.end?.action?.run))
            assertEquals(listOf("稻香", "夜曲", "七里香", "彩虹"), rows().map { it.title })
            page.press(checkNotNull(rows().first().swipe?.start?.action?.run))
            assertEquals("已收藏", rows().first().value)
            page.press(checkNotNull(rows().last().menu.last().action?.run))
            assertEquals(5, rows().size)
            page.close()
            val complaints = harness.manager.logs.of(mod.id).filter { it.level == 'e' || it.level == 'w' }
            assertTrue(complaints.joinToString { it.message }, complaints.isEmpty())
        }
    }
}
