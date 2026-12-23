package moe.ouom.neriplayer.ui.screen.safemode

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlinx.serialization.json.Json
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.crash.ExceptionHandler
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.ui.util.ClipboardCopyResult
import moe.ouom.neriplayer.util.crash.CrashReportStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import moe.ouom.neriplayer.R as AppR

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h2000dp")
class SafeModeScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val events = mutableListOf<String>()

    @Test
    fun `config recovery export offers login state and encryption before choosing a file`() {
        composeRule.setContent {
            MaterialTheme {
                SafeModeExportCard(busy = false, onShowMessage = { _, _ -> })
            }
        }

        button(AppR.string.safe_mode_export_config).performClick()

        composeRule.onNodeWithText(string(AppR.string.settings_config_export_options_title)).assertExists()
        composeRule.onNodeWithText(string(AppR.string.settings_config_include_login_state)).assertExists()
        composeRule.onNodeWithText(string(AppR.string.settings_config_encrypt_file)).assertExists()
        button(CoreCommonR.string.action_cancel).performClick()
        composeRule.onNodeWithText(string(AppR.string.settings_config_export_options_title)).assertDoesNotExist()
    }

    @Test
    fun `playlists cannot be exported while the database is unreadable but settings still can`() {
        composeRule.setContent {
            MaterialTheme {
                SafeModeExportCard(busy = false, playlistsReadable = false, onShowMessage = { _, _ -> })
            }
        }

        button(AppR.string.safe_mode_export_playlists).assertIsNotEnabled()
        button(AppR.string.safe_mode_export_config).assertIsEnabled()
    }

    @Test
    fun `screen without a pending crash opens and cancels both reset confirmations`() {
        composeRule.setContent {
            MaterialTheme {
                SafeModeScreen(onRestoreNormal = { events += "restore" })
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText(string(AppR.string.safe_mode_log_empty))
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(string(AppR.string.safe_mode_title)).assertExists()
        composeRule.onNodeWithText(string(AppR.string.safe_mode_data_export_title)).assertExists()

        button(AppR.string.safe_mode_reset_login).performClick()
        composeRule.onNodeWithText(string(AppR.string.safe_mode_reset_login_confirm_message)).assertExists()
        button(CoreCommonR.string.action_cancel).performClick()
        composeRule.onNodeWithText(string(AppR.string.safe_mode_reset_login_confirm_message)).assertDoesNotExist()

        button(AppR.string.safe_mode_reset_settings).performClick()
        composeRule.onNodeWithText(string(AppR.string.safe_mode_reset_settings_confirm_message)).assertExists()
        button(CoreCommonR.string.action_cancel).performClick()
        composeRule.onNodeWithText(string(AppR.string.safe_mode_reset_settings_confirm_message)).assertDoesNotExist()

        button(AppR.string.safe_mode_restore_normal).performClick()
        assertEquals(listOf("restore"), events)
    }

    @Test
    fun `mods in use during the crash are named and can be turned off alone`() {
        val mods = File(context.filesDir, "mods").apply { mkdirs() }
        val seen = InstalledMod(ModManifest("a.b", ModKind.Neri, "Snow"), "", enabled = true)
        val index = File(mods, "index.json")
        index.writeText(Json.encodeToString(listOf(seen, seen.copy(manifest = seen.manifest.copy(id = "c.d", name = "Rain")))))
        val report = File(checkNotNull(ExceptionHandler.resolveCrashDirectory(context)), "crash.log").apply { writeText("trace") }
        File(mods, "suspects.json").writeText("""{"report":"${report.name}","mods":{"a.b":""},"at":0}""")
        CrashReportStore.markPendingCrash(context, report, CrashReportStore.CrashOrigin.Jvm)
        try {
            composeRule.setContent { MaterialTheme { SafeModeScreen(onRestoreNormal = {}) } }
            val named = context.getString(CoreCommonR.string.mod_crash_suspects, "Snow")
            composeRule.waitUntil(timeoutMillis = 5_000) { composeRule.onAllNodesWithText(named).fetchSemanticsNodes().isNotEmpty() }
            button(CoreCommonR.string.mod_crash_disable_suspects).performClick()
            composeRule.waitUntil(timeoutMillis = 5_000) { composeRule.onAllNodesWithText(named).fetchSemanticsNodes().isEmpty() }
            composeRule.onNodeWithText(context.getString(CoreCommonR.string.mod_disable_all_done, 1)).assertExists()
            val enabled = Json.decodeFromString<List<InstalledMod>>(index.readText()).associate { it.id to it.enabled }
            assertEquals(mapOf("a.b" to false, "c.d" to true), enabled)
        } finally {
            mods.deleteRecursively()
            CrashReportStore.clearPendingCrashReport(context)
        }
    }

    @Test
    fun `crash preview shows the report file truncation notice and unreadable fallback`() {
        val file = File(context.cacheDir, "crash-2026.txt")
        var report by mutableStateOf<CrashReportStore.PendingCrashReport?>(
            CrashReportStore.PendingCrashReport(
                origin = CrashReportStore.CrashOrigin.Jvm,
                file = file,
                previewContent = "java.lang.IllegalStateException: boom",
                previewTruncated = false
            )
        )
        composeRule.setContent {
            MaterialTheme {
                CrashLogPreviewCard(
                    report = report,
                    onCopy = { events += "copy" },
                    onExport = { events += "export" }
                )
            }
        }

        composeRule.onNodeWithText(context.getString(AppR.string.safe_mode_log_file, file.name)).assertExists()
        composeRule.onNodeWithText("java.lang.IllegalStateException: boom").assertExists()
        composeRule.onNodeWithText(string(AppR.string.startup_crash_report_truncated)).assertDoesNotExist()
        button(AppR.string.safe_mode_copy_log).performClick()
        button(AppR.string.safe_mode_export_log).performClick()

        report = report?.copy(previewContent = " ", previewTruncated = true)
        composeRule.onNodeWithText(string(AppR.string.startup_crash_report_truncated)).assertExists()
        composeRule.onNodeWithText(string(AppR.string.log_cannot_read)).assertExists()

        report = null
        composeRule.onNodeWithText(string(AppR.string.safe_mode_log_empty)).assertExists()
        composeRule.onNodeWithText(string(AppR.string.safe_mode_copy_log)).assertDoesNotExist()
        assertEquals(listOf("copy", "export"), events)
    }

    @Test
    fun `recovery actions are disabled while another safe mode action is busy`() {
        var busy by mutableStateOf(false)
        composeRule.setContent {
            MaterialTheme {
                RecoveryActionCard(
                    busy = busy,
                    onResetLogin = { events += "login" },
                    onResetSettings = { events += "settings" },
                    onRestoreNormal = { events += "restore" }
                )
            }
        }

        button(AppR.string.safe_mode_reset_login).performClick()
        button(AppR.string.safe_mode_reset_settings).performClick()
        button(AppR.string.safe_mode_restore_normal).assertIsEnabled().performClick()

        busy = true
        button(AppR.string.safe_mode_reset_login).assertIsNotEnabled()
        button(AppR.string.safe_mode_reset_settings).assertIsNotEnabled()
        button(AppR.string.safe_mode_restore_normal).assertIsNotEnabled()
        assertEquals(listOf("login", "settings", "restore"), events)
    }

    @Test
    fun `crash log copy skips blank content and a missing clipboard`() {
        val clipboard = context.getSystemService(ClipboardManager::class.java)

        assertNull(copyLogToClipboard(clipboard, "  "))
        assertNull(copyLogToClipboard(null, "trace"))
        assertEquals(ClipboardCopyResult.Copied(wasTruncated = false), copyLogToClipboard(clipboard, "trace"))
        assertEquals("trace", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
    }

    private fun button(id: Int) = composeRule.onNode(hasText(string(id)) and hasClickAction())

    private fun string(id: Int): String = context.getString(id)
}
