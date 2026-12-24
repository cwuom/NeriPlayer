package moe.ouom.neriplayer.ui.viewmodel.mod

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModEditorRulesTest {
    @Test
    fun minifiedScriptsAreNotOpened() {
        assertTrue(isEditable("const a = 1\n".repeat(1_000)))
        assertFalse(isEditable("a".repeat(4_001)))
        assertFalse(isEditable("const a = 1\n".repeat(30_000)))
    }

    @Test
    fun aDraftShowsItsName() {
        assertEquals("我的 模组", nameOf("/**\n * @neri 1\n * @name 我的 模组 \n */"))
        assertEquals("", nameOf("const name = 1"))
    }

    @Test
    fun answersAreEasyToRead() {
        assertEquals("undefined", readable(null))
        assertEquals("undefined", readable(JsonNull))
        assertEquals("plain text has no quotes", "[00:01]a", readable(JsonPrimitive("[00:01]a")))
        assertEquals("{\n  \"id\": 1\n}", readable(Json.parseToJsonElement("""{"id":1}""")))
        assertTrue(readable(JsonPrimitive("a".repeat(20_000))).length < 9_000)
    }
}
