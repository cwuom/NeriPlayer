package moe.ouom.neriplayer.mod.page

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.store.InstalledMod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BlockReaderTest {
    private val notes = mutableListOf<String>()
    private val mod = InstalledMod(ModManifest("com.example.test", ModKind.Neri, "Test"), "")
    private val reader = BlockReader(mod, { emptyList() }, notes::add)

    private fun read(json: String): List<ModBlock> = runBlocking { reader.blocks(Json.parseToJsonElement(json) as JsonArray) }
    private fun one(json: String): ModBlock = read("[$json]").single()
    private fun change(block: ModBlock, json: String): ModBlock = runBlocking { reader.change(block, Json.parseToJsonElement(json) as JsonObject) }

    @Test
    fun everyKindIsReadAndChangedByTheSameRules() {
        val slider = one("""{"type":"slider","title":"Volume","min":10,"max":20,"value":99,"step":-1,"unit":"%","onChange":{"@":4}}""") as SliderBlock
        assertEquals(SliderBlock("slider#0", "Volume", value = 20f, min = 10f, max = 20f, unit = "%", onChange = 4L), slider)
        assertEquals("what is not mentioned stays", slider.copy(value = 12f), change(slider, """{"value":12}"""))
        assertEquals("null goes back to nothing", slider.copy(onChange = null), change(slider, """{"onChange":null}"""))
        assertEquals("limits the wrong way round", 6f, (one("""{"type":"slider","min":5,"max":1}""") as SliderBlock).max)

        val progress = one("""{"type":"progress","value":3}""") as ProgressBlock
        assertEquals(1f, progress.value)
        assertNull((change(progress, """{"value":null}""") as ProgressBlock).value)
        assertEquals(1f, (change(progress, """{"title":"x"}""") as ProgressBlock).value)

        val select = one("""{"type":"select","options":["a",{"value":2,"title":"Two"},{"value":2},{}],"value":2}""") as SelectBlock
        assertEquals(listOf("a" to "a", "2" to "Two"), select.options.map { it.value.content to it.title })
        assertEquals(JsonPrimitive(2), select.value)

        val note = one("""{"type":"note","tone":"WARNING","text":"x","button":{"title":"Go","open":"b","style":"primary"}}""") as NoteBlock
        assertEquals(PageTone.Warning, note.tone)
        assertEquals("b", note.button?.action?.open?.page)
        assertEquals(PageButtonStyle.Primary, note.button?.style)
        val picture = one("""{"type":"image","open":"b"}""") as ImageBlock
        assertEquals("b", picture.action?.open?.page)
        assertNull("null takes the link away", (change(picture, """{"open":null}""") as ImageBlock).action)
        assertEquals(PageTone.Info, (change(note, """{"tone":"unheard"}""") as NoteBlock).tone)

        val heading = one("""{"type":"heading","text":"Mine","open":"all"}""") as HeadingBlock
        assertEquals("all", heading.action?.open?.page)
        assertNull((change(heading, """{"open":null}""") as HeadingBlock).action)
        assertNull("words alone cannot be tapped", (one("""{"type":"heading","text":"x"}""") as HeadingBlock).action)
        val songs = one("""{"type":"songs","paged":true}""") as SongsBlock
        assertTrue(songs.paged && !(change(songs, """{"paged":false}""") as SongsBlock).paged)

        val button = one("""{"type":"button","title":"Save","onClick":{"@":1}}""") as ButtonsBlock
        assertEquals(listOf(ModPageButton("Save", enabled = false, action = ModPageAction(1L))), (change(button, """{"enabled":false}""") as ButtonsBlock).items)

        val bars = one("""{"type":"bars","items":[{"title":"a","value":2},{"title":"b","value":-4},{"title":"c","value":1,"label":"1 h"}]}""") as BarsBlock
        assertEquals(listOf(1f, 0f, 0.5f), bars.items.map(bars::fraction))
        assertEquals(0.5f, bars.copy(max = 4f).fraction(bars.items[0]))
        assertEquals(0f, BarsBlock("x").fraction(PageBar("a", 1f, "")))

        assertEquals(PageInputKind.Search, (one("""{"type":"search"}""") as InputBlock).kind)
        val input = one("""{"type":"input","kind":"password"}""") as InputBlock
        assertEquals(PageInputKind.Password, input.kind)
        assertNull("nothing written is not the same as empty", input.value)
        assertEquals("", (change(input, """{"value":""}""") as InputBlock).value)
        assertEquals(200f, (one("""{"type":"space","size":9999}""") as SpaceBlock).size)
        assertEquals("divider", one("""{"type":"divider"}""").type)
        assertTrue(notes.toString(), notes.isEmpty())
    }

    @Test
    fun nothingTheScriptSendsBreaksThePage() {
        val blocks = read("""[1,null,"x",[],{"type":7},{"type":"list","items":7},{"type":"list","id":"a","items":[null,[1],3,{"title":{},"icon":"M0 0","coverUrl":5,"onClick":"no","open":[]}]},{"type":"heading","id":"a"}]""")
        assertEquals(listOf("list#0", "a", "heading#0"), blocks.map(ModBlock::key))
        assertEquals(listOf(PageRow("row#0", "3"), PageRow("row#1")), (blocks[1] as ListBlock).items)
        val many = read(JsonArray(List(300) { JsonObject(mapOf("type" to JsonPrimitive("divider"))) }).toString())
        assertEquals(BlockReader.MAX_BLOCKS, many.size)
        assertEquals(300, many.size + 100)
        assertTrue(notes.any { "of 300" in it } && notes.any { "'7'" in it } && notes.any { "open needs" in it })
        val long = one("""{"type":"text","text":"${"x".repeat(20_000)}","style":"code"}""") as TextBlock
        assertEquals(10_000, long.text.length)
        val params = """{"page":"b","params":{"x":"${"y".repeat(9_000)}"}}"""
        assertNull("parameters end up in the address of the page", BlockReader.targetOf(Json.parseToJsonElement(params)))
    }

    @Test
    fun iconsAndPagesOfAListAreAppended() = runBlocking {
        val list = one("""{"type":"list","items":[{"id":"a","title":"A","icon":{"layers":[{"path":"M0 0"}]},"danger":true}],"more":{"@":3}}""") as ListBlock
        assertEquals("M0 0", list.items.single().icon?.layers?.single()?.path)
        assertEquals(ModPaging(3L), list.paging)
        val longer = reader.append(list, Json.parseToJsonElement("""["b",{"id":"a","title":"again"}]"""), null) as ListBlock
        assertEquals(listOf("a", "row#1", "row#2"), longer.items.map(PageRow::key))
        val covers = one("""{"type":"covers","grid":true,"shape":"round","items":[{"title":"x","open":{"playlist":{"id":"1","title":"t","more":1}}}]}""") as CoversBlock
        assertEquals(PageCoverShape.Round, covers.shape)
        assertEquals(setOf("id", "title"), covers.items.single().action?.open?.playlist?.keys)
        val songs = reader.append(SongsBlock("s"), JsonArray(emptyList()), ModPaging(1L)) as SongsBlock
        assertEquals(ModPaging(1L), songs.paging)
        assertEquals(2, (reader.append(covers, Json.parseToJsonElement("""[{"title":"y"}]"""), null) as CoversBlock).size)
    }
}
