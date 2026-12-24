package moe.ouom.neriplayer.core.mod

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.audio.ModAddition
import moe.ouom.neriplayer.mod.audio.ModCatalog
import moe.ouom.neriplayer.mod.audio.ModPlaylist
import moe.ouom.neriplayer.mod.audio.ModPlaylistEdits
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.store.InstalledMod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "zh-rCN")
class ModPlaylistKeeperTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val mod = InstalledMod(ModManifest("a.b", ModKind.Neri, "我的模组"), "")
    private val manager = mock(ModManager::class.java)
    private val catalog = mock(ModCatalog::class.java)
    private val edits = mock(ModPlaylistEdits::class.java)
    private val screen = AppModScreen(context)
    private val created = mutableListOf<String>()
    private val keeper = ModPlaylistKeeper(context, manager, catalog, edits, screen, created::add)
    private val songs = listOf(SongItem(1, "晴天", "", "", 0, 1_000, null), SongItem(2, "稻香", "", "", 0, 1_000, null))
    private val mine = ModPlaylist("a.b", "1", "我的", songCount = 3)

    @Before
    fun setUp() = runBlocking {
        `when`(manager.find("a.b")).thenReturn(mod)
        `when`(catalog.playlists("a.b")).thenReturn(listOf(ModPlaylist("a.b", "0", "别人的", editable = false), mine))
        `when`(edits.canCreate(mod)).thenReturn(true)
        Unit
    }

    /** 依次回答弹窗，记下每个弹窗里的选项 */
    private fun answering(vararg answers: JsonElement?, run: suspend ModPlaylistKeeper.() -> String?): Pair<String?, List<List<String>>> {
        val shown = mutableListOf<List<String>>()
        var message: String? = null
        runTest(UnconfinedTestDispatcher()) {
            val result = async { keeper.run() }
            for (answer in answers) screen.ask.value!!.let { ask ->
                shown += listOf(ask.dialog.title) + ask.dialog.items.map { "${it.title}|${it.detail}" } + ask.dialog.settings.map { it.title }
                ask.reply(answer)
            }
            message = result.await()
        }
        return message to shown
    }

    @Test
    fun songsGoIntoThePlaylistTheUserPicked() {
        runBlocking { `when`(edits.add(mine, songs)).thenReturn(ModAddition(2, emptyList())) }
        val (message, shown) = answering(JsonPrimitive(0)) { add("a.b", songs) }
        assertEquals("已添加 2 首到「我的」", message)
        assertEquals("playlists of others are not offered", listOf(listOf("添加到歌单", "新建歌单|", "我的|3 首")), shown)
    }

    @Test
    fun songsThatWereNotFoundAreMentioned() {
        runBlocking { `when`(edits.add(mine, songs)).thenReturn(ModAddition(1, songs.drop(1)), ModAddition(0, songs)) }
        assertEquals("已添加 1 首，还有 1 首没有找到", answering(JsonPrimitive(0)) { add("a.b", songs) }.first)
        assertEquals("这个音源里没有找到同一首歌", answering(JsonPrimitive(0)) { add("a.b", songs) }.first)
    }

    @Test
    fun aNewPlaylistCanBeMadeOnTheWay() {
        val fresh = ModPlaylist("a.b", "9", "跑步")
        runBlocking {
            `when`(edits.create("a.b", "跑步")).thenReturn(fresh)
            `when`(edits.add(fresh, songs)).thenReturn(ModAddition(2, emptyList()))
        }
        val name = JsonObject(mapOf("title" to JsonPrimitive(" 跑步 ")))
        val (message, shown) = answering(JsonPrimitive(-1), name) { add("a.b", songs) }
        assertEquals("已添加 2 首到「跑步」", message)
        assertEquals(listOf("新建歌单", "歌单名称"), shown.last())
        assertEquals("已新建「跑步」", answering(name) { create("a.b") }.first)
        assertEquals("making one on its own is told by whoever asked for it", listOf("a.b"), created)
    }

    @Test
    fun aNewPlaylistIsReportedEvenIfNothingGoesIntoIt() {
        val fresh = ModPlaylist("a.b", "9", "跑步")
        runBlocking {
            `when`(edits.create("a.b", "跑步")).thenReturn(fresh)
            `when`(edits.add(fresh, songs)).thenAnswer { throw IOException("offline") }
        }
        val refusal = answering(JsonPrimitive(-1), JsonObject(mapOf("title" to JsonPrimitive("跑步")))) {
            runCatching { add("a.b", songs) }.exceptionOrNull()?.message
        }
        assertEquals("offline" to listOf("a.b"), refusal.first to created)
    }

    /** 从应用自己的“添加到歌单”里加，不用再问一次是哪个 */
    @Test
    fun theWindowOfTheAppAddsWithoutAskingAgain() {
        val fresh = ModPlaylist("a.b", "9", "跑步")
        runBlocking {
            `when`(edits.add(mine, songs)).thenReturn(ModAddition(2, emptyList()))
            `when`(edits.create("a.b", "跑步")).thenReturn(fresh)
            `when`(edits.add(fresh, songs)).thenReturn(ModAddition(2, emptyList()))
            assertEquals("only the ones that can be changed", listOf(mine), keeper.open("a.b"))
        }
        assertEquals("已添加 2 首到「我的」" to emptyList<List<String>>(), answering { add(mine, songs) })
        assertEquals("已添加 2 首到「跑步」", answering(JsonObject(mapOf("title" to JsonPrimitive("跑步")))) { addToNew("a.b", songs) }.first)
        assertEquals(listOf("a.b"), created)
        assertNull(answering(null) { addToNew("a.b", songs) }.first)
    }

    @Test
    fun closingADialogDoesNothing() {
        assertNull(answering(null) { add("a.b", songs) }.first)
        assertNull(answering(JsonPrimitive(-1), null) { add("a.b", songs) }.first)
        assertNull(answering(JsonObject(mapOf("title" to JsonPrimitive("  ")))) { create("a.b") }.first)
    }

    @Test
    fun aSourceWithoutPlaylistsSaysSo() = runBlocking {
        `when`(edits.canCreate(mod)).thenReturn(false)
        `when`(catalog.playlists("a.b")).thenReturn(emptyList())
        assertTrue(runCatching { keeper.add("a.b", songs) }.exceptionOrNull() is IOException)
        assertTrue(runCatching { keeper.create("gone") }.exceptionOrNull() is IOException)
    }

    private fun fields(title: String, about: String) = JsonObject(mapOf("title" to JsonPrimitive(title), "description" to JsonPrimitive(about)))

    @Test
    fun aPlaylistGetsANewNameAndDescription() {
        val renamed = mine.copy(title = "新的", description = "简单说说")
        val (title, shown) = answering(fields(" 新的 ", "简单说说")) { rename(mine)?.also { assertEquals(renamed, it) }?.title }
        assertEquals("新的", title)
        assertEquals(listOf(listOf("重命名歌单", "歌单名称", "简介")), shown)
        runBlocking { verify(edits).rename(mine, "新的", "简单说说") }
    }

    @Test
    fun anEmptyNameKeepsTheOldOne() {
        assertEquals("我的", answering(fields("  ", "说明")) { rename(mine)?.title }.first)
        runBlocking { verify(edits).rename(mine, "我的", "说明") }
    }

    @Test
    fun nothingIsSentWhenNothingChanged() {
        assertNull(answering(fields("我的", "")) { rename(mine)?.title }.first)
        assertNull(answering(null) { rename(mine)?.title }.first)
        verifyNoInteractions(edits)
    }

    @Test
    fun aDeletedPlaylistIsNamed() = runBlocking {
        assertEquals("已删除「我的」", keeper.delete(mine))
        verify(edits).delete(mine)
    }

    @Test
    fun removedSongsAreCounted() = runBlocking {
        assertEquals("已移出 2 首", keeper.remove(mine, songs))
        verify(edits).remove(mine, songs)
    }
}
