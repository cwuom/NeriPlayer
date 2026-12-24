package moe.ouom.neriplayer.mod.page

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.mod.manifest.ModIconLayer
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.store.InstalledMod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LayoutReaderTest {
    private val notes = mutableListOf<String>()
    private val mod = InstalledMod(ModManifest("com.example.test", ModKind.Neri, "Test"), "")
    private val star = ModIcon(listOf(ModIconLayer("M1 1H2V2Z")))
    private val reader = BlockReader(mod, { emptyList() }, notes::add, { name -> star.takeIf { name == "star" } })

    private fun read(json: String): List<ModBlock> = runBlocking { reader.blocks(Json.parseToJsonElement(json) as JsonArray) }
    private inline fun <reified T : ModBlock> one(json: String): T = read("[$json]").single() as T
    private fun change(block: ModBlock, json: String): ModBlock = runBlocking { reader.change(block, Json.parseToJsonElement(json) as JsonObject) }

    @Test
    fun aViewHoldsAnyBlockAndItsStyleIsReadPieceByPiece() {
        val view = one<ViewBlock>(
            """{"type":"view","id":"box","layout":"row","animate":true,"onClick":{"@":3},"onLongClick":{"@":4},
              "style":{"padding":[8,16],"gap":12,"align":"center","justify":"between","width":"fill","height":120,"weight":2,"ratio":1.5,
              "color":"primary/0.4","gradient":{"colors":["primary","#FF0000"],"angle":45},"border":{"width":2,"color":"outline"},"corner":[1,2,3,4],
              "shadow":6,"alpha":0.5,"rotate":-10,"scale":1.2,"offset":[3,-4]},
              "items":["plain",false,[{"type":"text","text":"big","size":28,"weight":700,"color":"#80112233"}],{"type":"icon","icon":{"layers":[{"path":"star"}]},"size":40},{"type":"heading","text":"x"}]}"""
        )
        assertEquals(ViewLayout.Row, view.layout)
        assertEquals(listOf("box/text#0", "box/text#1", "box/icon#0", "box/heading#0"), view.inside.map(ModBlock::key))
        val style = view.style
        assertEquals(PageEdges(16f, 8f, 16f, 8f), style.padding)
        assertEquals(listOf(ViewSize(part = 1f), ViewSize(dp = 120f)), listOf(style.width, style.height))
        assertEquals(PageColor("primary", alpha = 0.4f), style.color)
        assertEquals(PageGradient(listOf(PageColor("primary"), PageColor(argb = 0xFFFF0000.toInt())), 45f), style.gradient)
        assertEquals(PageBorder(2f, PageColor("outline")), style.border)
        assertEquals(listOf(1f, 2f, 3f, 4f), style.corners)
        assertEquals(listOf(12f, 2f, 1.5f, 6f, 0.5f, -10f, 1.2f, 3f, -4f), with(style) { listOf(gap, weight, ratio, shadow, alpha, rotate, scale, offsetX, offsetY) })
        assertEquals(ViewAlign.Center to ViewJustify.Between, style.align to style.justify)
        assertEquals(PageTextLook(28f, 700, PageColor(argb = 0x80112233.toInt())), (view.inside[1] as TextBlock).look)
        assertEquals("a name becomes the drawing of the app", star, (view.inside[2] as IconBlock).icon)

        val moved = change(view, """{"style":{"alpha":0,"corner":"full","width":null}}""") as ViewBlock
        assertEquals("the rest of the style stays", style.copy(alpha = 0f, corners = List(4) { ViewStyle.FULL_CORNER }, width = null), moved.style)
        assertSame(view.inside, moved.inside)
        assertEquals(ViewStyle.Plain, (change(view, """{"style":null}""") as ViewBlock).style)
        assertTrue(notes.toString(), notes.isEmpty())
    }

    @Test
    fun aRowCanSlideAndPicturesCanBeBlurred() {
        val row = one<ViewBlock>("""{"type":"view","layout":"row","scroll":true,"style":{"blur":12},"items":["a"]}""")
        assertTrue(row.scroll && row.slides)
        assertEquals(12f, row.style.blur)
        assertFalse((change(row, """{"scroll":false}""") as ViewBlock).slides)
        assertFalse("only rows slide", one<ViewBlock>("""{"type":"view","scroll":true}""").slides)
        assertEquals("a blur this wide costs too much", 64f, one<ViewBlock>("""{"type":"view","style":{"blur":999}}""").style.blur)
        assertTrue(notes.toString(), notes.isEmpty())
    }

    @Test
    fun otherWaysToWriteAStyle() {
        fun style(json: String) = one<ViewBlock>("""{"type":"view","style":$json}""").style
        assertEquals(PageEdges(5f, 5f, 5f, 5f), style("""{"padding":5}""").padding)
        assertEquals(PageEdges(4f, 1f, 2f, 3f), style("""{"padding":[1,2,3,4]}""").padding)
        assertEquals(PageEdges(9f, 0f, 7f, 2f), style("""{"padding":{"left":9,"horizontal":7,"bottom":2}}""").padding)
        assertEquals(ViewSize(part = 0.5f), style("""{"width":"50%"}""").width)
        assertNull(style("""{"width":"wrap"}""").width)
        assertEquals(PageBorder(1f, PageColor("outlineVariant")), style("""{"border":1}""").border)
        assertEquals(2, style("""{"gradient":["primary","tertiary"]}""").gradient?.colors?.size)
        assertNull("one color is not a gradient", style("""{"gradient":["primary"]}""").gradient)
        assertEquals(ViewStyle.Plain, style("""{"padding":"x","width":[],"corner":"round","offset":[1],"border":"thin","alpha":"no"}"""))
        assertEquals("far too much is held back", ViewStyle(weight = 100f, scale = 4f, alpha = 1f, shadow = 32f), style("""{"weight":1e9,"scale":99,"alpha":5,"shadow":900}"""))
        style("""{"color":"rebeccapurple"}""")
        assertTrue("rebeccapurple" in notes.single())
    }

    @Test
    fun whatIsInsideHasItsOwnNumbersAndALimit() {
        val nested = (1..20).fold("""{"type":"text","text":"deep"}""") { inside, _ -> """{"type":"view","items":[$inside]}""" }
        val blocks = read("[$nested,{\"type\":\"view\",\"id\":\"a\",\"items\":[{\"type\":\"text\",\"id\":\"same\"}]},{\"type\":\"text\",\"id\":\"same\"}]").everyBlock().toList()
        assertEquals("every key is there once", blocks.size, blocks.map(ModBlock::key).toSet().size)
        assertTrue(notes.any { "nested up to 8" in it })
        val many = one<ViewBlock>("""{"type":"view","items":[${List(1_500) { "\"x\"" }.joinToString()}]}""")
        assertEquals(1_000, many.inside.size)
        assertTrue(notes.any { "1000 nested" in it })
    }

    @Test
    fun aPagerKeepsItsPagesAndChipsTheirChoice() {
        val pager = one<PagerBlock>(
            """{"type":"pager","id":"p","sticky":true,"value":"b","onChange":{"@":1},"pages":[{"id":"a","title":"A","blocks":["one"]},{"id":"b","title":"B","blocks":[{"type":"switch","id":"s"}]},{"title":"C"},{"id":"a"}]}"""
        )
        assertEquals(listOf("A", "B", "C"), pager.pages.map { it.option.title })
        assertEquals("p/b" to 1, pager.page?.key to pager.index)
        assertEquals("a value that is gone shows the first page", 0, (pager.with(JsonPrimitive("zzz")) as PagerBlock).index)
        val switched = listOf<ModBlock>(pager).replacing("s") { (it as SwitchBlock).copy(value = true) }.single() as PagerBlock
        assertEquals(true, (switched.pages[1].blocks.single() as SwitchBlock).isOn)
        assertSame("the other page was not touched", pager.pages[0], switched.pages[0])

        val chips = one<ChipsBlock>("""{"type":"chips","multiple":true,"options":["a","b"],"value":["b"]}""")
        assertEquals(JsonArray(listOf(JsonPrimitive("b"), JsonPrimitive("a"))), chips.toggled(chips.options[0]))
        assertEquals(JsonArray(emptyList()), chips.toggled(chips.options[1]))
        val single = change(chips, """{"multiple":false,"value":"a"}""") as ChipsBlock
        assertEquals(JsonPrimitive("b"), single.toggled(single.options[1]))
        assertEquals(JsonNull, single.toggled(single.options[0]))
        assertNull("no value means the app remembers it", one<ChipsBlock>("""{"type":"chips","options":["a"]}""").given)
    }

    @Test
    fun heroGridAndChart() {
        val hero = one<HeroBlock>(
            """{"type":"hero","title":"T","detail":"D","facts":["1",2,{}],"description":"long","shape":"round","icon":{"layers":[{"path":"star"}]},"buttons":[{"title":"Play","onClick":{"@":1}}]}"""
        )
        assertEquals(listOf("1", "2"), hero.facts)
        assertEquals(star to PageCoverShape.Round, hero.icon to hero.shape)
        assertEquals("T", hero.title)
        val grid = one<GridBlock>("""{"type":"grid","columns":99,"minWidth":1,"items":["a","b"]}""")
        assertEquals(8 to 48f, grid.columns to grid.minWidth)
        val line = one<ChartBlock>("""{"type":"chart","kind":"area","labels":["a","b"],"series":[{"title":"s","values":[1,"x",3],"color":"tertiary"}],"height":9}""")
        assertEquals(listOf(1f, 0f, 3f), line.series.single().values)
        assertEquals(0f..3f to 80f, line.range() to line.height)
        assertEquals("all the same still has a height", 2f..3f, line.copy(series = emptyList(), min = 2f, max = 2f).range())
        val donut = one<ChartBlock>("""{"type":"chart","kind":"donut","items":[{"title":"a","value":3},{"title":"b","value":1},{"title":"c","value":-5}]}""")
        assertEquals(listOf(0.75f, 0.25f, 0f), donut.shares())
        assertEquals(listOf(0f), ChartBlock("x", slices = listOf(ChartSlice("a", 0f, "", null))).shares())
    }

    @Test
    fun richTextRowsAndCovers() {
        val words = one<TextBlock>("""{"type":"text","markdown":true,"text":"# Hi\n**bold** text"}""")
        assertEquals(listOf(ParagraphKind.Heading, ParagraphKind.Body), words.rich.map(PageParagraph::kind))
        assertEquals("only the text changes, it is still read the same way", "new", (change(words, """{"text":"*new*"}""") as TextBlock).rich.single().text)
        assertTrue((change(words, """{"markdown":false}""") as TextBlock).rich.isEmpty())
        val spans = one<TextBlock>("""{"type":"text","spans":[{"text":"a","bold":true},{"text":"b","url":"javascript:x"},{"text":"c","url":"https://example.com/"},{"text":"d","onClick":{"@":9}}]}""")
        assertEquals("abcd", spans.text)
        assertEquals(listOf(null, null, "https://example.com/", null), spans.rich.single().spans.map(PageSpan::url))
        assertEquals(9L, spans.rich.single().spans.last().action?.run)
        assertEquals(ViewStyle(alpha = 0.5f) to PageTextStyle.Title, one<TextBlock>("""{"type":"text","style":{"alpha":0.5,"text":"title"}}""").let { it.box to it.style })

        val row = one<ListBlock>(
            """{"type":"list","items":[{"title":"r","menu":[{"title":"m"}],"buttons":[{"title":"1"},{"title":"2"},{"title":"3"},{"title":"4"}],"swipe":{"title":"Remove","style":"danger","onClick":{"@":1}}}]}"""
        ).items.single()
        assertEquals(1 to 3, row.menu.size to row.buttons.size)
        assertEquals("Remove", row.swipe?.end?.title)
        val both = one<ListBlock>("""{"type":"list","items":[{"title":"r","swipe":{"start":{"title":"a"},"end":{"title":"b"}}},{"title":"s","swipe":{"title":"nothing to do"}}]}""").items
        assertEquals("a" to "b", both[0].swipe?.start?.title to both[0].swipe?.end?.title)
        assertNull(both[1].swipe)
        val cover = one<CoversBlock>("""{"type":"covers","rows":9,"items":[{"title":"c","badge":"NEW","overlay":{"title":"Play","open":"p"}}]}""")
        assertEquals(5, cover.rows)
        assertEquals("NEW" to "p", cover.items.single().let { it.badge to it.overlay?.action?.open?.page })
        assertEquals(3, one<SongsBlock>("""{"type":"songs","rows":3}""").rows)
        assertTrue(one<HeadingBlock>("""{"type":"heading","sticky":true}""").sticky && one<TabsBlock>("""{"type":"tabs","sticky":true}""").sticky)
    }
}
