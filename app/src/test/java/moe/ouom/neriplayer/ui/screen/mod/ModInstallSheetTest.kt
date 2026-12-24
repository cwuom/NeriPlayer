package moe.ouom.neriplayer.ui.screen.mod

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import moe.ouom.neriplayer.mod.ModInstallPreview
import moe.ouom.neriplayer.mod.manifest.ModManifestParser
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.pack.ModPackage
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/** 安装以前就能看到 ZIP 里有什么 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "en-rUS-w411dp-h891dp")
class ModInstallSheetTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val script = "/**\n * @neri 1\n * @id com.example.pack\n * @name Pack\n * @permission ui.toast\n */\n"
    private val installed = mutableListOf<Set<ModPermission>>()

    private fun show(code: ModPackage) {
        val preview = ModInstallPreview(ModManifestParser.parse(code.script), code, installed = null)
        rule.setContent { NeriTheme(false, false, false, "4F6BED") { ModInstallSheet(preview, {}) { installed += it } } }
        rule.waitForIdle()
    }

    private fun toggles() = rule.onAllNodes(SemanticsMatcher("a switch") { it.config.getOrNull(SemanticsProperties.Role) == Role.Switch })

    @Test
    fun aPackageCanBeLookedThroughBeforeItIsInstalled() {
        show(ModPackage.of(mapOf("mod.js" to script, "lib/api.js" to "export const a = 1\n").mapValues { it.value.toByteArray() }))
        toggles().onFirst().performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNode(hasText("Files: 2", substring = true)).performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("api.js").assertExists()
        rule.runOnIdle { checkNotNull(ShadowDialog.getLatestDialog() as? ComponentDialog).onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        rule.onNodeWithText("api.js").assertDoesNotExist()
        rule.onNode(hasText("Install") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        assertEquals("the switch stays where it was put", listOf(emptySet<ModPermission>()), installed)
    }

    @Test
    fun aSingleScriptHasNothingMoreToShow() {
        show(ModPackage.ofScript(script))
        rule.onNodeWithText("Files").assertDoesNotExist()
        rule.onNodeWithText("Pack").assertExists()
    }
}
