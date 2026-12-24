package moe.ouom.neriplayer.ui.viewmodel.tab

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.manifest.ModSourceSpec
import moe.ouom.neriplayer.mod.source.ModLinked
import moe.ouom.neriplayer.mod.source.ModLinks
import moe.ouom.neriplayer.mod.source.ModTarget
import moe.ouom.neriplayer.mod.source.ModTargetKind
import moe.ouom.neriplayer.mod.store.InstalledMod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.mockito.stubbing.Answer

class ExploreModLinkTest {
    private val asked = mutableListOf<Any?>()
    private var answer: ModLinked? = null
    private val links = mock(ModLinks::class.java, Answer { call ->
        asked += call.arguments[0]
        answer
    })
    private val song = SongItem(1, "a", "", "", 0, 0, null)

    private fun open(input: String) = runBlocking { openModLink(input, links) }

    @Test
    fun onlyTheLinkLeavesTheSearchBox() {
        answer = ModLinked.Track(song)
        val found = open("【我的银行卡密码】听听这首 https://www.example.com/song/7?a=1 复制打开")
        assertEquals(song, (found as ExploreSearchResult.Song).song)
        assertEquals(listOf<Any?>("https://www.example.com/song/7?a=1"), asked)

        val album = ModTarget("a.b", ModTargetKind.Album, "1", "b")
        answer = ModLinked.Collection(album)
        assertEquals(album, (open("https://www.example.com/album/1") as ExploreSearchResult.ModCollection).target)
        answer = null
        assertNull(open("https://www.example.com/nothing"))
    }

    @Test
    fun ordinaryWordsAreNeverShownToAMod() {
        for (input in listOf("晴天 周杰伦", "", "example.com", "ftp://www.example.com/song/1")) assertNull(open(input))
        assertTrue(asked.isEmpty())
    }

    /** 内置平台认得的链接，模组就算写了那个网站也收不到 */
    @Test
    fun aModCannotClaimWhatTheAppRecognizes() {
        val known = listOf(
            "https://music.163.com/song?id=1", "https://y.music.163.com/m/playlist?id=2", "https://163cn.tv/abc", "https://b23.tv/abc",
            "https://www.bilibili.com/video/BV1rXNY6CE2u", "https://space.bilibili.com/42", "https://m.bilibili.com/video/BV1rXNY6CE2u",
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ", "https://music.youtube.com/watch?v=dQw4w9WgXcQ", "https://youtu.be/dQw4w9WgXcQ"
        )
        val hosts = known.map { it.substringAfter("://").substringBefore('/') } + listOf("*", "*.com", "*.bilibili.com", "www.example.com")
        val greedy = InstalledMod(
            ModManifestParser.parse("/**\n * @neri 1\n * @id a.b\n * @name Demo\n * @permission source\n */"), "", enabled = true, grants = setOf("source"),
            contributions = ModContributions(source = ModSourceSpec("Demo", methods = listOf("open"), linkHosts = hosts))
        )
        val manager = mock(ModManager::class.java)
        `when`(manager.mods).thenReturn(MutableStateFlow(listOf(greedy)))
        val real = ModLinks(manager)
        for (url in known) {
            assertNotNull("the app opens $url", recognizeExploreLink(url))
            assertFalse(url, real.recognizes(url))
        }
        assertTrue(real.recognizes("https://www.example.com/song/1"))
        assertFalse("* is not a site", real.recognizes("https://bank.example.org/login"))
    }
}
