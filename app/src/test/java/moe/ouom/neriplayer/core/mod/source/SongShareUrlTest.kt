package moe.ouom.neriplayer.core.mod.source

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.manifest.ModSourceSpec
import moe.ouom.neriplayer.mod.source.ModTarget
import moe.ouom.neriplayer.mod.store.InstalledMod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.mockito.stubbing.Answer
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35])
class SongShareUrlTest {
    private val asked = mutableListOf<Any?>()
    private val actions = mock(ModSourceActions::class.java, Answer { call ->
        asked += call.arguments[0]
        "https://www.example.com/song/7"
    })
    private val mods = mock(AppMods::class.java).also { `when`(it.sources).thenReturn(actions) }
    private val ref = ModSongRef("a.b", "7")
    private val song = SongItem(ref.numericId, "晴天", "", "", 0, 0, null, channelId = ModSongRef.CHANNEL, audioId = ref.audioId)

    @Test
    fun onlySongsOfModsAskTheirMod() = runBlocking {
        val native = SongItem(186016, "晴天", "", "netease", 0, 0, null, channelId = "netease", audioId = "186016")
        assertEquals(songShareUrl(native, listOf(native), null), songShareUrl(native, listOf(native), mods))
        assertEquals("nobody is asked", 0, asked.size)
        assertEquals("https://www.example.com/song/7", songShareUrl(song, listOf(song), mods))
        assertNull("mods are not there yet", songShareUrl(song, listOf(song), null))
    }

    @Test
    fun aSourceWithoutLinksOrSwitchesIsLeftAlone() = runBlocking {
        val mod = InstalledMod(
            ModManifestParser.parse("/**\n * @neri 1\n * @id a.b\n * @name Demo\n * @permission source\n */"), "", enabled = true, grants = setOf("source"),
            contributions = ModContributions(source = ModSourceSpec("Demo", methods = listOf("like")))
        )
        val installed = MutableStateFlow(listOf(mod))
        val manager = mock(ModManager::class.java, Answer { call ->
            when (call.method.name) {
                "getMods" -> installed
                "find" -> installed.value.first()
                else -> throw AssertionError("${call.method.name} was called")
            }
        })
        val context = ApplicationProvider.getApplicationContext<Application>()
        val sources = ModSourceActions(context, CoroutineScope(Dispatchers.Unconfined), manager)
        assertNull(sources.linkOf(ModTarget.of(song)))
        assertNull(sources.linkOf(null))
        assertEquals(emptySet<String>(), sources.withSyncedLikes())
        installed.value = listOf(mod.copy(synced = setOf("likes")))
        assertEquals(setOf("a.b"), sources.withSyncedLikes())
    }
}
