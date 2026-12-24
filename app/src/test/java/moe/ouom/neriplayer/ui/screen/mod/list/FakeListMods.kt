package moe.ouom.neriplayer.ui.screen.mod.list

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.MutableStateFlow
import moe.ouom.neriplayer.core.mod.AppMods
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.hook.ModLists
import moe.ouom.neriplayer.mod.manifest.ModHook
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.store.ModAnswerer
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalSongMenuMods
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.mockito.stubbing.Answer

/** 一个会整理歌单的模组，不用启动脚本引擎。[revision] 变了就是用户改了它的设置 */
internal class FakeListMods(private val arrange: (List<SongItem>, revision: Int) -> List<SongItem>) {
    private val mod = InstalledMod(ModManifestParser.parse("/**\n * @neri 1\n * @id a.b\n * @name Demo\n */"), sha256 = "1", enabled = true)
    private val installed = MutableStateFlow(listOf(mod))
    val asked = CopyOnWriteArrayList<String>()
    val titles = CopyOnWriteArrayList<String>()
    private val manager = mock(ModManager::class.java, Answer { call ->
        when (call.method.name) {
            "getMods", "getSteadyMods" -> installed
            "answering" -> installed.value.map { ModAnswerer(it.id, it.sha256, listOf(ModHook.LoadPlaylist), it.grants, it.accountName, it.settingsRevision) }
            else -> RETURNS_DEFAULTS.answer(call)
        }
    })

    @Suppress("UNCHECKED_CAST")
    private val lists = mock(ModLists::class.java, Answer { call ->
        if (call.method.name != "playlist") return@Answer RETURNS_DEFAULTS.answer(call)
        asked += "${call.arguments[0]}/${call.arguments[1]}"
        titles += call.arguments[2] as String
        arrange(call.arguments[3] as List<SongItem>, installed.value.single().settingsRevision)
    })
    private val mods = mock(AppMods::class.java).also {
        `when`(it.manager).thenReturn(manager)
        `when`(it.lists).thenReturn(lists)
    }

    fun change(transform: (InstalledMod) -> InstalledMod) {
        installed.value = installed.value.map(transform)
    }

    @Composable
    fun Provide(content: @Composable () -> Unit) = CompositionLocalProvider(LocalSongMenuMods provides mods, content = content)
}
