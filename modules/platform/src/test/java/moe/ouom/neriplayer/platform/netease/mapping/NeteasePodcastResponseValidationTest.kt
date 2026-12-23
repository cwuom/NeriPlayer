package moe.ouom.neriplayer.platform.netease.mapping

import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class NeteasePodcastResponseValidationTest {

    @Test
    fun `hot radios reject business errors`() {
        val error = assertThrows(JSONException::class.java) {
            NeteasePodcastMapping.parseValidatedRadioPage("""{"code":405}""")
        }
        assertEquals(true, error.message?.contains("code=405"))
    }

    @Test
    fun `hot radios reject missing radio array`() {
        assertThrows(JSONException::class.java) {
            NeteasePodcastMapping.parseValidatedRadioPage("""{"code":200,"result":{}}""")
        }
    }

    @Test
    fun `hot radios accept a valid empty page`() {
        val page = NeteasePodcastMapping.parseValidatedRadioPage(
            """{"code":200,"result":{"djRadios":[],"hasMore":false}}"""
        )
        assertEquals(emptyList<Any>(), page.items)
        assertEquals(false, page.hasMore)
    }
}
