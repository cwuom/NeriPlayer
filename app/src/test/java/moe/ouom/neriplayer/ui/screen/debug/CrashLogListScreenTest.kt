package moe.ouom.neriplayer.ui.screen.debug

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayOutputStream
import java.io.File
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.util.crash.SystemRecordFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import moe.ouom.neriplayer.R as AppR

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class CrashLogListScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val records = SystemRecordFiles.directory(context)
    private val destination = Uri.parse("content://documents/record")
    private val suggestedNames = mutableListOf<Any?>()
    private val opened = mutableListOf<String>()

    @Before
    fun createRecords() {
        records.mkdirs()
        File(records, "anr_trace_1.perfetto-trace").writeText("trace")
        File(records, "memory_snapshot_1.perfetto-java-heap-dump").writeText("heap")
        crashLogDirectory(context).mkdirs()
        File(crashLogDirectory(context), "crash.txt").writeText("boom")
    }

    @Test
    fun `system records are exported instead of opened as text`() {
        val exported = ByteArrayOutputStream()
        shadowOf(context.contentResolver).registerOutputStream(destination, exported)
        showScreen()

        composeRule.onNodeWithText("crash.txt").performClick()
        composeRule.onNodeWithText("anr_trace_1.perfetto-trace").performClick()

        waitForText(string(AppR.string.log_exported))
        assertEquals("trace", exported.toString())
        assertEquals(listOf<Any?>("anr_trace_1.perfetto-trace"), suggestedNames)
        assertEquals(listOf(File(crashLogDirectory(context), "crash.txt").path), opened)
    }

    @Test
    fun `a memory snapshot is only exported after the warning about sign-in data`() {
        val exported = ByteArrayOutputStream()
        shadowOf(context.contentResolver).registerOutputStream(destination, exported)
        showScreen()

        composeRule.onNodeWithText("memory_snapshot_1.perfetto-java-heap-dump").performClick()
        composeRule.onNodeWithText(string(AppR.string.memory_snapshot_export_message)).assertExists()
        composeRule.onNodeWithText(string(CoreCommonR.string.action_cancel)).performClick()
        assertEquals(emptyList<Any?>(), suggestedNames)

        composeRule.onNodeWithText("memory_snapshot_1.perfetto-java-heap-dump").performClick()
        composeRule.onNodeWithText(string(AppR.string.log_export)).performClick()
        waitForText(string(AppR.string.log_exported))
        assertEquals("heap", exported.toString())
    }

    @Test
    fun `clearing removes crash logs and system records together`() {
        showScreen()
        composeRule.onNodeWithContentDescription(string(AppR.string.log_clear)).performClick()
        composeRule.onNodeWithText(string(CoreCommonR.string.common_clear_all)).performClick()
        waitForText(string(AppR.string.crash_log_no_file))
        assertEquals(emptyList<File>(), SystemRecordFiles.list(records))
        assertFalse(File(crashLogDirectory(context), "crash.txt").exists())
    }

    private fun showScreen() {
        val registry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                suggestedNames += input
                dispatchResult(requestCode, destination)
            }
        }
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = registry
        }
        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                MaterialTheme { CrashLogListScreen(onBack = {}, onLogFileClick = { opened += it }) }
            }
        }
        waitForText("crash.txt")
    }

    private fun waitForText(text: String) = composeRule.waitUntil(5_000) { composeRule.onNodeWithText(text).isDisplayed() }

    private fun string(id: Int) = context.getString(id)
}
