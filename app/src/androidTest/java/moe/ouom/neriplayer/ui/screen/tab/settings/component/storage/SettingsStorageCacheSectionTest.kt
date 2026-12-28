package moe.ouom.neriplayer.ui.screen.tab.settings.component.storage

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.storage.PlayerCacheClearEstimate
import moe.ouom.neriplayer.data.model.storage.StorageCacheClearOptions
import moe.ouom.neriplayer.data.model.storage.StorageUsageSummary
import moe.ouom.neriplayer.testutil.assumeComposeHostAvailable
import moe.ouom.neriplayer.testutil.closeKeyboardAndSettle
import moe.ouom.neriplayer.testutil.performNativeBack
import moe.ouom.neriplayer.ui.screen.tab.settings.storage.SettingsStorageControls
import moe.ouom.neriplayer.ui.screen.tab.settings.storage.SettingsStorageDetailsController
import moe.ouom.neriplayer.ui.screen.tab.settings.storage.rememberCleanupOptions
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsStorageCacheSectionTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun assumeDeviceUnlocked() {
        assumeComposeHostAvailable()
    }

    @Test
    fun localImportSelectionSurvivesReopeningAndSavedStateRestoration() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val restoration = StateRestorationTester(composeRule)
        val estimateLoads = AtomicInteger()
        var cleared: StorageCacheClearOptions? = null
        restoration.setContent {
            val options = rememberCleanupOptions()
            val scope = rememberCoroutineScope()
            val controls = remember {
                SettingsStorageControls(
                    usage = scannedUsage(),
                    scope = scope,
                    clearCache = { cleared = it },
                    estimateCacheClear = {
                        estimateLoads.incrementAndGet()
                        PlayerCacheClearEstimate(0L, 0L)
                    },
                    onOpenDetails = {},
                    options = options
                ).apply {
                    cleanupVisible = true
                    cleanupOptions = cleanupOptions.copy(audioCache = false, imageCache = false)
                }
            }
            MaterialTheme {
                StorageCleanupSettings(controls)
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000L) { estimateLoads.get() > 0 }
        composeRule.onNodeWithText(context.getString(CoreCommonR.string.action_confirm_clear)).assertIsNotEnabled()
        composeRule.onNodeWithText(context.getString(CoreCommonR.string.storage_type_local_import_cache))
            .performScrollTo().performClick()
        composeRule.onNodeWithText(context.getString(CoreCommonR.string.action_cancel)).performClick()
        composeRule.onNode(hasText(context.getString(CoreCommonR.string.action_clear)) and hasClickAction()).performClick()
        composeRule.onNodeWithText(context.getString(CoreCommonR.string.storage_type_local_import_cache))
            .performScrollTo().assertIsOn()

        val loadsBeforeRestore = estimateLoads.get()
        restoration.emulateSavedInstanceStateRestore()
        composeRule.waitUntil(timeoutMillis = 5_000L) { estimateLoads.get() > loadsBeforeRestore }

        composeRule.onNodeWithText(context.getString(CoreCommonR.string.storage_type_local_import_cache))
            .performScrollTo().assertIsOn()
        composeRule.onNodeWithText(context.getString(CoreCommonR.string.action_confirm_clear))
            .assertIsEnabled().performClick()
        composeRule.runOnIdle {
            assertEquals(
                StorageCacheClearOptions(audioCache = false, imageCache = false, localImportCache = true),
                cleared
            )
        }
    }

    @Test
    fun saveableFileNameEditorComposesAndRestoresTemplateInCard() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val savedTemplate = "%id% - %audioId% - %subAudioId%"
        var currentTemplate by mutableStateOf<String?>(savedTemplate)
        var saveCallbackCount by mutableStateOf(0)

        composeRule.setContent {
            MaterialTheme {
                DownloadFileNameSetting(
                    savedTemplate = currentTemplate,
                    onTemplateChange = {
                        currentTemplate = it
                        saveCallbackCount++
                    }
                )
            }
        }

        composeRule.onNodeWithText(savedTemplate).assertExists()
        composeRule.onNodeWithText(
            context.getString(
                CoreCommonR.string.settings_download_file_name_format_preview,
                "123456 - 456789 - 789012"
            )
        ).assertExists()
        composeRule.onNodeWithText(context.getString(CoreCommonR.string.settings_download_file_name_format)).performClick()
        val editor = composeRule.onNode(hasSetTextAction())
        editor.performTextInput(" temporary")
        composeRule.closeKeyboardAndSettle(editor)
        editor.performNativeBack()
        editor.assertDoesNotExist()

        composeRule.onNodeWithText(savedTemplate).assertExists()
        composeRule.runOnIdle {
            assertEquals(savedTemplate, currentTemplate)
            assertEquals(0, saveCallbackCount)
        }
    }

    private fun scannedUsage() = SettingsStorageDetailsController(
        mutableStateOf(StorageUsageSummary.Empty), mutableStateOf(false), mutableIntStateOf(0)
    ) { StorageUsageSummary.Empty }.apply {
        requestRefresh()
        runBlocking { scanRequested() }
    }
}
