package moe.ouom.neriplayer.mod.dialog

import java.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.mod.ModTestHarness.Companion.neri
import moe.ouom.neriplayer.mod.authoring.icon.ModGlyph
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.store.InstalledMod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ModDialogTest {
    private val manifest = ModManifestParser.parse(neri("", "permission ui.dialog", "permission network img.example.org"))
    private val mod = InstalledMod(manifest, "", enabled = true, grants = manifest.permissions.toSet())
    private var glyphReads = 0
    private val reader = ModDialogReader {
        glyphReads++
        listOf(ModGlyph("Delete", "app", "删除", "Delete", outline = "M1 1H2Z", solid = "M3 3H4Z"))
    }

    private fun read(text: String) = reader.dialog(mod, Json.parseToJsonElement(text))

    private fun refusal(text: String) = assertThrows(IOException::class.java) { read(text) }.message.orEmpty()

    @Test
    fun aFormStartsWithItsDefaults() {
        val dialog = read(
            """{"title":"设置","fields":[
                {"key":"on","type":"switch","title":"开关"},
                {"key":"count","type":"slider","title":"数量","min":2,"max":9},
                {"type":"heading","title":"其他"},
                {"key":"size","type":"select","title":"大小","options":[{"value":"s","title":"小"},{"value":"l","title":"大"}]},
                {"key":"name","type":"text","title":"名字"},
                {"key":"mood","type":"text","title":"心情","default":"好"}
            ]}"""
        )
        assertEquals(
            mapOf(
                "on" to JsonPrimitive(false), "count" to JsonPrimitive(2.0), "size" to JsonPrimitive("s"),
                "name" to JsonPrimitive(""), "mood" to JsonPrimitive("好")
            ),
            dialog.defaults()
        )
        assertEquals(ModDialogField.Heading("其他"), dialog.fields[2])
        assertEquals(manifest, dialog.owner)
    }

    @Test
    fun aListAnswersWithItsValueOrItsTitle() {
        val dialog = read(
            """{"title":"选一个","items":[{"type":"heading","title":"分组"},{"title":"甲","value":{"id":1}},{"title":"乙","detail":"说明","value":null}]}"""
        )
        assertEquals(listOf("\"分组\"", """{"id":1}""", "\"乙\""), dialog.items.map { it.answer.toString() })
        assertEquals(listOf(true, false, false), dialog.items.map(ModDialogItem::heading))
        assertEquals("说明", dialog.items.last().detail)
    }

    @Test
    fun aSliderStartsInsideItsRange() {
        fun start(default: String) =
            read("""{"title":"a","fields":[{"key":"k","type":"slider","title":"t","min":1,"max":5,"default":$default}]}""").defaults().getValue("k").content
        assertEquals("3", start("3"))
        for (wrong in listOf("1e300", "-1", "6", "\"x\"")) assertEquals(wrong, "1.0", start(wrong))
    }

    @Test
    fun longTextIsCut() {
        val long = "长".repeat(5_000)
        val dialog = read("""{"title":"$long","message":"$long","confirm":"$long","cancel":"$long","items":[{"title":"$long","detail":"$long"}],"buttons":[{"title":"$long"}]}""")
        assertEquals(listOf(100, 4_000, 20, 20), listOf(dialog.title, dialog.message, dialog.confirm, dialog.cancel).map(String::length))
        assertEquals(100 to 100, dialog.items.single().let { it.title.length to it.detail.length })
        assertEquals("the whole text is handed back", 5_000, dialog.items.single().answer.toString().length - 2)
        assertEquals(20, dialog.buttons.single().title.length)
    }

    @Test
    fun aChoiceKnowsWhatIsPickedAndHowMany() {
        val single = read("""{"title":"a","fields":[{"key":"k","type":"choice","title":"选","options":[{"title":"甲"},{"title":"乙","value":2}],"default":2}]}""")
        assertEquals(ModDialogField.Choice::class, single.fields.single()::class)
        single.choices.single().let {
            assertEquals(listOf(false, 1, 1), listOf(it.multiple, it.min, it.max))
            assertEquals(setOf(1), it.picked)
        }
        val many = read(
            """{"title":"a","fields":[{"key":"k","type":"choice","title":"选","multiple":true,"max":2,
                "options":[{"type":"heading","title":"甲"},{"title":"甲"},{"title":"乙"},{"title":"丙"}],"default":["甲","丙","没有了","乙"]}]}"""
        ).choices.single()
        assertEquals("a heading is never picked, what is gone is left out, and no more than allowed", setOf(1, 3), many.picked)
        assertEquals(listOf(true, 0, 2), listOf(many.multiple, many.min, many.max))
    }

    @Test
    fun aChoiceThatCannotBeAnsweredIsRefused() {
        fun choice(more: String, options: String = """[{"title":"甲"}]""") =
            """{"title":"a","fields":[{"key":"k","type":"choice","title":"选","options":$options$more}]}"""
        val impossible = "the choice k needs options, and min and max within their number"
        for (text in listOf(
            choice("", "[]"), choice("", """[{"type":"heading","title":"只有标题"}]"""), choice(""","min":2"""), choice(""","multiple":true,"min":-1"""),
            choice(""","multiple":true,"min":1,"max":0""")
        )) assertEquals(text, impossible, refusal(text))
        assertEquals("multiple is true or false", refusal(choice(""","multiple":"yes"""")))
        assertEquals("min is a whole number", refusal(choice(""","min":1.5""")))
        assertEquals("the default of a choice with multiple is a list", refusal(choice(""","multiple":true,"default":"甲"""")))
        assertEquals("invalid dialog field: 1", refusal("""{"title":"a","fields":[{"key":"1","type":"choice","title":"选","options":[{"title":"甲"}]}]}"""))
    }

    @Test
    fun aSheetWithAnIconAPictureAndButtons() {
        val dialog = read(
            """{"title":"删除吗","style":"sheet","icon":"Delete","image":{"url":"https://img.example.org/a.jpg","shape":"square","description":"封面"},
                "buttons":[{"title":"删除","value":"gone","tone":"danger"},{"title":"留着","tone":"normal"}],"items":[{"title":"甲","icon":"Delete"}]}"""
        )
        assertEquals(ModDialogStyle.Sheet, dialog.style)
        assertEquals("M1 1H2Z", (dialog.icon as ModDialogIcon.Drawn).icon.layers.single().path)
        assertEquals("M1 1H2Z", dialog.items.single().icon?.layers?.single()?.path)
        assertEquals("the names are read once for a dialog", 1, glyphReads)
        assertEquals(ModDialogImage("https://img.example.org/a.jpg#neri-mod=com.example.test", wide = false, "封面"), dialog.image)
        assertEquals(
            listOf(ModDialogButton("删除", JsonPrimitive("gone"), danger = true), ModDialogButton("留着", JsonPrimitive("留着"))), dialog.buttons
        )
        val plain = read("""{"title":"a","icon":"mod","image":"https://p1.music.126.net/a.jpg"}""")
        assertEquals(ModDialogIcon.Own, plain.icon)
        assertEquals("a cover of a built-in platform needs no permission", true to "https://p1.music.126.net/a.jpg", plain.image?.let { it.wide to it.url })
        assertEquals("nothing had to be looked up", 1, glyphReads)
        assertNull(read("""{"title":"a","icon":null,"image":null,"items":null}""").icon)
    }

    @Test
    fun anIconMayBeDrawnByTheMod() {
        assertEquals("M1 1h2v2Z", (read("""{"title":"a","icon":"M1 1h2v2Z"}""").icon as ModDialogIcon.Drawn).icon.layers.single().path)
        val layers = """{"layers":[{"path":"M1 1h2v2Z","color":"#FF8800","stroke":2}]}"""
        assertEquals(2f, (read("""{"title":"a","icon":$layers}""").icon as ModDialogIcon.Drawn).icon.layers.single().stroke)
        assertEquals("unknown icon: Trash. The names are in the guide", refusal("""{"title":"a","icon":"Trash"}"""))
        assertEquals("an icon is a name, a path or an object with layers", refusal("""{"title":"a","icon":[]}"""))
        for (broken in listOf(""""M1 1Q"""", """{"layers":[]}""", """{"layers":[{"path":"M1 1h2","color":"red"}]}""", """"M1 1${"h1".repeat(3_000)}"""")) {
            assertEquals(broken.take(40), "an icon of the dialog cannot be drawn", refusal("""{"title":"a","icon":$broken}"""))
        }
    }

    @Test
    fun brokenDialogsAreRefusedWithAReason() {
        for (text in listOf("""{"title":" "}""", """{"message":"没有标题"}""", "7")) assertEquals("a dialog needs a title", refusal(text))
        val full = "a dialog holds up to 500 items and 20 fields"
        val items = List(501) { """{"title":"$it"}""" }
        assertEquals(full, refusal("""{"title":"a","items":$items}"""))
        assertEquals(full, refusal("""{"title":"a","fields":[{"key":"k","type":"choice","title":"选","options":$items}]}"""))
        assertEquals(full, refusal("""{"title":"a","fields":${List(21) { """{"key":"k$it","type":"text","title":"t"}""" }}}"""))
        val types = "It is switch, select, slider, text, choice or heading"
        assertEquals("unknown field type: button. $types", refusal("""{"title":"a","fields":[{"key":"go","type":"button","title":"按钮"}]}"""))
        assertEquals("unknown field type: null. $types", refusal("""{"title":"a","fields":[{"key":"go","title":"按钮"}]}"""))
        assertEquals("invalid dialog field: pick", refusal("""{"title":"a","fields":[{"key":"pick","type":"select","title":"没有选项"}]}"""))
        assertTrue(refusal("""{"title":"a","fields":[{"key":"x","type":"slider","title":"t","min":"many"}]}""").startsWith("invalid dialog field x: "))
        val same = """{"key":"k","type":"text","title":"t"}"""
        assertEquals("two fields of a dialog have the same key", refusal("""{"title":"a","fields":[$same,$same]}"""))
        assertEquals("a field of a dialog is an object with key, type and title", refusal("""{"title":"a","fields":["k"]}"""))
        assertEquals("every heading of a dialog needs a title", refusal("""{"title":"a","fields":[{"type":"heading"}]}"""))
        assertEquals("every item of a dialog needs a title", refusal("""{"title":"a","items":[{"value":1}]}"""))
        assertEquals("items of a dialog is a list", refusal("""{"title":"a","items":{}}"""))
    }

    @Test
    fun wordsTheAppDoesNotKnowAreNamed() {
        assertEquals("unknown dialog style: popup. It is dialog or sheet", refusal("""{"title":"a","style":"popup"}"""))
        assertEquals("unknown item type: button. It is heading or left out", refusal("""{"title":"a","items":[{"title":"b","type":"button"}]}"""))
        assertEquals("unknown button tone: red. It is normal or danger", refusal("""{"title":"a","buttons":[{"title":"b","tone":"red"}]}"""))
        val image = "https://img.example.org/a.jpg"
        assertEquals("unknown image shape: round. It is wide or square", refusal("""{"title":"a","image":{"url":"$image","shape":"round"}}"""))
        assertEquals("an image needs a url", refusal("""{"title":"a","image":{"shape":"wide"}}"""))
        assertEquals(
            "a dialog holds up to 2 buttons besides the cancel button, use items for more",
            refusal("""{"title":"a","buttons":[{"title":"1"},{"title":"2"},{"title":"3"}]}""")
        )
        for (url in listOf("https://other.example.org/a.jpg", "file:///data/a.jpg", "https://covers.invalid/a.jpg")) {
            assertEquals("this image is not on a site the mod may connect to: $url", refusal("""{"title":"a","image":"$url"}"""))
        }
    }

    @Test
    fun aProgressStepKeepsWhatWasNotSaid() {
        fun json(text: String) = Json.parseToJsonElement(text)
        val progress = reader.progress(mod, json("""{"title":"忙","message":"开始","value":0.25,"cancel":"停下","icon":"mod"}"""))
        val first = progress.step.value
        assertEquals(ModProgressStep(0.25f, "开始"), first)
        assertEquals(listOf("忙", "停下", ModDialogIcon.Own), listOf(progress.title, progress.cancel, progress.icon))
        assertEquals(ModProgressStep(0.25f, "第二首"), reader.step(first, json("""{"message":"第二首"}""")))
        assertEquals(ModProgressStep(0.5f, "开始"), reader.step(first, json("""{"value":0.5}""")))
        assertEquals(ModProgressStep(null, "开始"), reader.step(first, json("""{"value":null}""")))
        assertEquals("rounding is not a mistake", 1f, reader.step(first, json("""{"value":1.0000001}""")).value)
        for (wrong in listOf("40", "-0.1", "\"half\"", "[]")) {
            val error = assertThrows(IOException::class.java) { reader.step(first, json("""{"value":$wrong}""")) }
            assertEquals(wrong, "progress goes from 0 to 1, or null when it is not known", error.message)
        }
        assertThrows(IOException::class.java) { reader.step(first, json("7")) }
    }
}
