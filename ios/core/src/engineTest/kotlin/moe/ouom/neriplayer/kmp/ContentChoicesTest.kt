package moe.ouom.neriplayer.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.put
import moe.ouom.neriplayer.engine.network.NetworkRules
import moe.ouom.neriplayer.engine.youtube.CatalogRules
import moe.ouom.neriplayer.kmp.model.AudioQuality
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.youtube.ContentChoices
import moe.ouom.neriplayer.kmp.youtube.YouTubeApi
import moe.ouom.neriplayer.kmp.youtube.YouTubeRules

class ContentChoicesTest {
    private var choices = ContentChoices()
    private fun row(id: String, type: String, isExplicit: Boolean = false): String {
        val badge = if (isExplicit) ""","badges":[{"musicInlineBadgeRenderer":{"icon":{"iconType":"MUSIC_EXPLICIT_BADGE"}}}]""" else ""
        val watch = """{"watchEndpoint":{"videoId":"$id","watchEndpointMusicSupportedConfigs":{"watchEndpointMusicConfig":{"musicVideoType":"$type"}}}}"""
        val overlay = """{"musicItemThumbnailOverlayRenderer":{"content":{"musicPlayButtonRenderer":{"playNavigationEndpoint":$watch}}}}"""
        return """{"musicResponsiveListItemRenderer":{"overlay":$overlay,"flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"$id"}]}}}]$badge}}"""
    }

    private val page = """{"contents":[${row("audio", "MUSIC_VIDEO_TYPE_ATV")},${row("clip", "MUSIC_VIDEO_TYPE_OMV")},${row("rude", "MUSIC_VIDEO_TYPE_ATV", isExplicit = true)}]}"""
    private val http = FakeHttp { page }
    private val api = YouTubeApi(http).also { it.preferences = YouTubeRules { choices } }

    private suspend fun shown(): List<String> {
        val answer = api.music("browse") { put("browseId", "FEmusic_home") }.toString()
        return listOf("audio", "clip", "rude").filter { "\"$it\"" in answer }
    }

    @Test
    fun languageAndCountryAreSentWithEveryRequest() = runTest {
        choices = ContentChoices(youtube = CatalogRules("ja", "JP"))
        shown()
        val body = http.requests.last().body?.decodeToString().orEmpty()
        assertTrue("\"hl\":\"ja\"" in body && "\"gl\":\"JP\"" in body, body)
    }

    @Test
    fun unwantedItemsAreLeftOut() = runTest {
        assertEquals(listOf("audio", "clip", "rude"), shown())
        choices = ContentChoices(youtube = CatalogRules(hideMusicVideos = true))
        assertEquals(listOf("audio", "rude"), shown())
        choices = ContentChoices(youtube = CatalogRules(hideExplicit = true, hideMusicVideos = true))
        assertEquals(listOf("audio"), shown())
    }

    @Test
    fun nothingIsSentWhenYouTubeIsOff() = runTest {
        choices = ContentChoices(usesYouTube = false)
        assertEquals(ErrorKind.UNAVAILABLE, assertFailsWith<NeriException> { shown() }.kind)
        assertEquals(ErrorKind.UNAVAILABLE, assertFailsWith<NeriException> { api.resolve(song("abc", platform = Platform.YOUTUBE), AudioQuality.HIGH) }.kind)
        assertTrue(http.requests.isEmpty())
        val covers = listOf("https://i.ytimg.com/vi/abc/hqdefault.jpg", "https://lh3.googleusercontent.com/abc=w544", "https://yt3.ggpht.com/abc")
        assertTrue(covers.none(choices::allowsCover) && covers.all(ContentChoices()::allowsCover))
        assertTrue(choices.allowsCover("https://p1.music.126.net/abc.jpg"))
    }

    @Test
    fun addressesAreCheckedLikeOnAndroid() {
        val proxy = assertNotNull(NetworkRules.proxy(isSocks = false, host = "proxy.example", port = "8080"))
        assertEquals("http://proxy.example:8080", proxy.uri)
        assertEquals(proxy, NetworkRules.savedProxy(proxy.uri))
        assertNull(NetworkRules.proxy(isSocks = false, host = "proxy.example", port = "70000"))
        assertNull(NetworkRules.savedProxy("http://user:pass@proxy.example:1"))
        assertTrue(NetworkRules.providers.all { provider -> provider.servers.isNotEmpty() && NetworkRules.resolver(provider.url) == provider })
        assertFalse(NetworkRules.providers.isEmpty())
        assertNull(NetworkRules.resolver("http://plain.example/dns-query"))
    }
}
