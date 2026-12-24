package moe.ouom.neriplayer.ui.screen.mod.source.saved

import android.app.Application
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.core.mod.source.ModSaves
import moe.ouom.neriplayer.core.mod.source.toFavorite
import moe.ouom.neriplayer.core.mod.source.toModTarget
import moe.ouom.neriplayer.data.playlist.favorite.FavoritePlaylistRepository
import moe.ouom.neriplayer.mod.source.ModCollections
import moe.ouom.neriplayer.mod.source.ModTarget
import moe.ouom.neriplayer.mod.source.ModTargetKind
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.stubbing.Answer
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "zh-rCN")
class ModSaveButtonTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val album = ModTarget("a.b", ModTargetKind.Album, "x-1", "专辑", "歌手")
    private val favorites get() = FavoritePlaylistRepository.getInstance(context)

    @Before
    fun allowTheUserDatabase() {
        context.applicationInfo.processName = Application.getProcessName()
    }

    /** 平台拒绝了也留在应用的收藏里，再点一次才拿掉 */
    @Test
    fun aTapSavesInTheAppAndAnotherOneTakesItBack() {
        val refused = mutableListOf<String?>()
        val collections = mock(ModCollections::class.java, Answer { call -> if (call.method.name == "canSave") true else throw IOException("no") })
        val saves = ModSaves(collections, { favorites }) { _, error -> refused += error.message }
        val scope = CoroutineScope(Dispatchers.IO)
        rule.setContent { MaterialTheme { Row { ModSaveButton(album) { target, saved -> scope.launch { saves.set(target, saved) } } } } }
        fun wait(description: String) =
            rule.waitUntil(10_000L) { rule.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty() }

        wait("收藏")
        rule.onNodeWithContentDescription("收藏").performClick()
        wait("取消收藏")
        val kept = with(album.toFavorite()) { favorites.getFavorite(id, source) }
        assertEquals(album, kept?.toModTarget())
        rule.onNodeWithContentDescription("取消收藏").performClick()
        wait("收藏")
        rule.waitUntil(10_000L) { refused.size == 2 }
        assertEquals(listOf<String?>("no", "no"), refused)
    }
}
