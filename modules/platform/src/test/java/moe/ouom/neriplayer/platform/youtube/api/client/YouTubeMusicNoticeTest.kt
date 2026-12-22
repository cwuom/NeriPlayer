package moe.ouom.neriplayer.platform.youtube.api.client

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class YouTubeMusicNoticeTest {
    @Test
    fun `reads the message of a page that has nothing else`() {
        val message = """{"text":{"runs":[{"text":"In your area, "},{"text":"only for Premium members."}]}}"""

        assertEquals("In your area, only for Premium members.", page("""{"itemSectionRenderer":{"contents":[{"messageRenderer":$message}]}}""").youTubeMusicNotice()?.text)
        assertEquals("In your area, only for Premium members.", page("""{"messageRenderer":$message}""").youTubeMusicNotice()?.text)
        assertEquals("Unavailable", page("""{"messageRenderer":{"text":{"simpleText":" Unavailable "}}}""").youTubeMusicNotice()?.text)
    }

    @Test
    fun `signing in is suggested only when the button of the message leads there`() {
        assertEquals(true, signInCanHelp("""{"command":{"browseEndpoint":{"browseId":"SPunlimited"}}}"""))
        assertEquals(true, signInCanHelp("""{"navigationEndpoint":{"signInEndpoint":{"hack":true}}}"""))
        assertEquals(false, signInCanHelp("""{"command":{"browseEndpoint":{"browseId":"FEmusic_home"}}}"""))
        assertEquals(false, signInCanHelp("""{"text":{"simpleText":"OK"}}"""))
        assertEquals(false, page("""{"messageRenderer":{"text":{"simpleText":"Not available here"}}}""").youTubeMusicNotice()?.signInCanHelp)
    }

    private fun signInCanHelp(button: String) = page(
        """{"messageRenderer":{"text":{"simpleText":"Notice"},"button":{"buttonRenderer":$button}}}"""
    ).youTubeMusicNotice()?.signInCanHelp

    @Test
    fun `ignores ordinary shelves and empty messages`() {
        assertNull(page("""{"musicCarouselShelfRenderer":{"contents":[]}}""").youTubeMusicNotice())
        assertNull(page("""{"itemSectionRenderer":{"contents":[{"messageRenderer":{}}]}}""").youTubeMusicNotice())
        assertNull(page("""{"messageRenderer":{"text":{"runs":[{"text":" "}]}}}""").youTubeMusicNotice())
        assertNull(JSONObject("{}").youTubeMusicNotice())
    }

    private fun page(section: String) = JSONObject(
        """{"contents":{"singleColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"content":""" +
            """{"sectionListRenderer":{"contents":[$section]}}}}]}}}"""
    )
}
