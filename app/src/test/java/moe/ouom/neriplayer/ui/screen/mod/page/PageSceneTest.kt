package moe.ouom.neriplayer.ui.screen.mod.page

import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.core.mod.ModPageLink
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.page.CoversBlock
import moe.ouom.neriplayer.mod.page.DividerBlock
import moe.ouom.neriplayer.mod.page.HeadingBlock
import moe.ouom.neriplayer.mod.page.InputBlock
import moe.ouom.neriplayer.mod.page.ListBlock
import moe.ouom.neriplayer.mod.page.PageCoverShape
import moe.ouom.neriplayer.mod.page.PageInputKind
import moe.ouom.neriplayer.mod.page.PageRow
import moe.ouom.neriplayer.mod.page.SpaceBlock
import moe.ouom.neriplayer.mod.page.SwitchBlock
import moe.ouom.neriplayer.mod.page.TextBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageSceneTest {
    @Test
    fun rowsAndControlsNextToEachOtherShareACard() {
        val slots = pageSlots(
            listOf(
                HeadingBlock("h"), SwitchBlock("s"), ListBlock("l", listOf(PageRow("1"))), ListBlock("empty"), SwitchBlock("t"),
                InputBlock("find", "search", PageInputKind.Search), DividerBlock("d"), SpaceBlock("x"), TextBlock("p")
            )
        )
        fun joined(key: String) = slots.first { it.block.key == key }.let { it.joinsPrevious to it.joinsNext }
        assertEquals(false to true, joined("s"))
        assertEquals("a list without entries has no card", true to false, joined("l"))
        assertEquals(false to false, joined("t"))
        assertEquals("a search field stands alone", false to false, joined("find"))
        assertEquals(listOf(4.dp, 8.dp, 0.dp, 12.dp, 12.dp, 12.dp, 16.dp, 0.dp, 0.dp), slots.map { it.gap })
        assertTrue(pageSlots(emptyList()).isEmpty())
    }

    @Test
    fun coversAndFiguresFillTheWidth() {
        fun columns(width: Int, shape: PageCoverShape) = coverColumns(width.dp - PageInset * 2, CoversBlock("c", "covers", grid = true, shape = shape))
        assertEquals(listOf(2, 3, 2), PageCoverShape.entries.map { columns(411, it) })
        assertEquals(listOf(5, 6, 4), PageCoverShape.entries.map { columns(840, it) })
        assertEquals("a narrow window still shows two", 2, columns(200, PageCoverShape.Wide))
        assertEquals(listOf(1, 2, 3, 2, 2), (1..5).map { statColumns(411.dp, it) })
        assertEquals(listOf(1, 2, 3, 4, 4), (1..5).map { statColumns(840.dp, it) })
        assertEquals("nothing to show does not divide by zero", 1, statColumns(411.dp, 0))
    }

    @Test
    fun aLinkSurvivesTheAddress() {
        val link = ModPageLink("a.b", ModPageTarget("artist", buildJsonObject { put("artist", "周杰伦 & Co. / 50% {x}?") }))
        assertEquals(link, ModPageLink.decode(link.encode()))
        val list = ModPageLink("a.b", ModPageTarget(playlist = buildJsonObject { put("id", JsonPrimitive(7)) }))
        assertEquals(list, ModPageLink.decode(list.encode()))
        assertNull(ModPageLink.decode("{}"))
        assertNull(ModPageLink.decode("mod"))
    }
}
