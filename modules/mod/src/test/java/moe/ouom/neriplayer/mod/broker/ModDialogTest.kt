package moe.ouom.neriplayer.mod.broker

import java.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ModDialogTest {
    private fun read(text: String) = ModDialog.read(Json.parseToJsonElement(text))

    private fun refusal(text: String) = assertThrows(IOException::class.java) { read(text) }.message.orEmpty()

    @Test
    fun aFormStartsWithItsDefaults() {
        val dialog = read(
            """{"title":"设置","fields":[
                {"key":"on","type":"switch","title":"开关"},
                {"key":"count","type":"slider","title":"数量","min":2,"max":9},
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
    }

    @Test
    fun aListAnswersWithItsValueOrItsTitle() {
        val dialog = read("""{"title":"选一个","items":[{"title":"甲","value":{"id":1}},{"title":"乙","detail":"说明"}]}""")
        assertEquals(listOf("""{"id":1}""", "\"乙\""), dialog.items.map { it.answer.toString() })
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
        val dialog = read("""{"title":"$long","message":"$long","confirm":"$long","cancel":"$long","items":[{"title":"$long","detail":"$long"}]}""")
        assertEquals(listOf(100, 4_000, 20, 20), listOf(dialog.title, dialog.message, dialog.confirm, dialog.cancel).map(String::length))
        assertEquals(100 to 100, dialog.items.single().let { it.title.length to it.detail.length })
    }

    @Test
    fun brokenDialogsAreRefusedWithAReason() {
        assertEquals("a dialog needs a title", refusal("""{"title":" "}"""))
        assertEquals("invalid dialog:", refusal("""{"message":"没有标题"}""").take(15))
        assertEquals("invalid dialog:", refusal("7").take(15))
        val items = List(501) { """{"title":"$it"}""" }
        assertEquals("a dialog holds up to 500 items or 20 fields", refusal("""{"title":"a","items":$items}"""))
        val fields = List(21) { """{"key":"k$it","type":"text","title":"t"}""" }
        assertEquals("a dialog holds up to 500 items or 20 fields", refusal("""{"title":"a","fields":$fields}"""))
        assertEquals("invalid dialog field: go", refusal("""{"title":"a","fields":[{"key":"go","type":"button","title":"按钮"}]}"""))
        assertEquals("invalid dialog field: pick", refusal("""{"title":"a","fields":[{"key":"pick","type":"select","title":"没有选项"}]}"""))
    }
}
