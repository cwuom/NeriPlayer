package moe.ouom.neriplayer.ui.screen.mod.list

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.model.SongItem
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class ModPlaylistOrderTest {
    @get:Rule val compose = createComposeRule()
    private val songs = List(3) { SongItem(it.toLong(), "song $it", "artist", "album", 1L, 200_000L, null) }

    @Test
    fun anOpenPlaylistIsArrangedAgainWhenTheModAnswersDifferently() {
        val mods = FakeListMods { items, revision -> if (revision == 0) items.reversed() else items.drop(revision) }
        var shown = emptyList<SongItem>()
        var title by mutableStateOf("list")
        compose.setContent { mods.Provide { shown = rememberModPlaylist(ShownPlaylist("netease", "1", title), songs) } }
        compose.waitUntil { shown == songs.reversed() }

        mods.change { it.copy(accountName = null, activatedAt = 5L) }
        compose.waitForIdle()
        assertEquals("nothing that matters to its answers has changed", listOf("netease/1"), mods.asked)

        mods.change { it.copy(settingsRevision = 1) }
        compose.waitUntil { shown == songs.drop(1) }
        assertEquals(2, mods.asked.size)

        compose.runOnIdle { title = "renamed" }
        compose.waitForIdle()
        compose.waitUntil { mods.titles.last() == "renamed" }
    }
}
