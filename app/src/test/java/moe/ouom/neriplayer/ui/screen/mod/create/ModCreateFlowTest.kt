package moe.ouom.neriplayer.ui.screen.mod.create

import android.app.Application
import android.os.Looper
import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.mod.authoring.ModAuthoring
import moe.ouom.neriplayer.mod.authoring.ModStarter
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.ui.viewmodel.mod.ModCreateViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 像人一样把新建引导走一遍 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-xhdpi")
class ModCreateFlowTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val create = ModCreateViewModel(ModAuthoring({ File("../np-submodule/NeriPlayer-Core/mod/assets/mod", it).readText() }, { "zh-CN" }))
    private var written: String? = null

    private fun show(starter: String) {
        create.show()
        rule.waitUntil(20_000) { loaded { create.glyphs.isNotEmpty() } }
        rule.setContent {
            MaterialTheme {
                val state = ModStarterPageState(rememberLazyGridState(), remember { ModEntrance() })
                ModCreateContent(create, { _, code -> written = code.script }) { ModStarterGrid(create.starters, state, create::choose) }
            }
        }
        tapInList(starter)
    }

    private fun text(id: Int) = rule.activity.getString(id)

    private fun tapInList(name: String) {
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(name))
        rule.onNodeWithText(name).performClick()
        rule.waitForIdle()
    }

    private fun next() = rule.onNodeWithText(text(CoreCommonR.string.mod_create_next)).performClick().also { rule.waitForIdle() }

    private fun fill(label: Int, value: String) {
        rule.onNodeWithText(text(label)).performScrollTo().performTextInput(value)
        rule.waitForIdle()
    }

    private fun finish(): ModManifest {
        rule.onNodeWithText(text(CoreCommonR.string.mod_create_start)).performClick()
        rule.waitForIdle()
        return ModManifestParser.parse(checkNotNull(written))
    }

    @Test
    fun aMusicSourceFromStartToEnd() {
        show("音源")
        rule.onNodeWithText("探索页多一个标签，可以搜索和播放这个网站上的歌").assertExists()
        next()
        // 作者和标识不用再展开
        fill(CoreCommonR.string.mod_create_name, "My songs")
        fill(CoreCommonR.string.mod_create_author, "neri")
        rule.onNodeWithText(rule.activity.getString(CoreCommonR.string.mod_create_id_suggest, "io.github.neri.my-songs")).performScrollTo().performClick()
        next()
        rule.onNodeWithContentDescription("唱片").performClick()
        rule.onNodeWithContentDescription("唱片").assertIsSelected()
        next()
        fill(CoreCommonR.string.mod_create_hosts, "https://music.example.org/v1/search?q=a")
        rule.onNodeWithText("music.example.org").assertExists()
        next()
        val manifest = finish()
        assertEquals("io.github.neri.my-songs", manifest.id)
        assertEquals("My songs" to "neri", manifest.name to manifest.author)
        assertEquals(create.glyphs.first { it.key == "Album" }.solid, manifest.icon)
        assertEquals(listOf("music.example.org"), manifest.networkHosts)
    }

    @Test
    fun navigationIconsArePickedInThePreview() {
        show("图标和文字")
        repeat(3) { next() }
        rule.onNodeWithText(text(CoreCommonR.string.mod_create_nav_hint)).assertExists()
        rule.onNodeWithContentDescription("唱片").performClick()
        rule.onNodeWithText(rule.activity.getString(moe.ouom.neriplayer.R.string.nav_library)).performClick()
        tapNamed("书签")
        next()
        finish()
        val source = checkNotNull(written)
        assertTrue(source, "neri.ui.icon('nav.home', {" in source && "neri.ui.icon('nav.library', {" in source)
        assertEquals(setOf("nav.home", "nav.library"), create.form.icons.orEmpty().keys)
    }

    private fun tapNamed(name: String) {
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(androidx.compose.ui.test.hasContentDescription(name))
        rule.onNodeWithContentDescription(name).performClick()
        rule.waitForIdle()
    }

    @Test
    fun anIconFromTheClipboardIsUsedOrExplained() {
        show("歌曲菜单")
        repeat(2) { next() }
        rule.onNodeWithText(text(CoreCommonR.string.mod_icon_own)).performClick()
        rule.waitForIdle()
        pasteIcon("https://example.com/icon.png")
        rule.onNodeWithText(text(CoreCommonR.string.mod_icon_problem_none)).assertExists()
        pasteIcon("""<svg viewBox="0 0 48 48" fill="none" stroke="#000" stroke-width="4"><path d="M8 8H40"/></svg>""")
        rule.onNodeWithText(text(CoreCommonR.string.mod_icon_problem_none)).assertDoesNotExist()
        next()
        assertEquals("stroke=2 M4 4H20", finish().icon)
    }

    private fun pasteIcon(text: String) {
        rule.activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("icon", text))
        rule.onNodeWithText(text(CoreCommonR.string.mod_icon_paste)).performClick()
        rule.waitForIdle()
    }

    @Test
    fun aWrongIdHoldsYouBack() {
        show("歌曲菜单")
        next()
        rule.onNodeWithText(create.form.id).performScrollTo().performTextReplacement("Not An Id")
        rule.onNodeWithText(text(CoreCommonR.string.mod_create_id_wrong)).assertExists()
        rule.onNodeWithText(text(CoreCommonR.string.mod_create_next)).assertIsNotEnabled()
    }

    @Test
    fun theCodeCanBeOpenedRightAway() {
        show("歌曲菜单")
        rule.onNodeWithText(text(CoreCommonR.string.mod_create_skip)).performClick()
        rule.waitForIdle()
        assertEquals(ModStarter.KEYS.size, create.starters.size)
        assertEquals("歌曲菜单", ModManifestParser.parse(checkNotNull(written)).name)
    }
}

/** 资料在后台读完以后要回到主线程，测试里主线程的消息得自己放行 */
internal fun loaded(ready: () -> Boolean): Boolean {
    shadowOf(Looper.getMainLooper()).idle()
    return ready()
}
