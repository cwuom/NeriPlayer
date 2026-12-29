package moe.ouom.neriplayer.ui.component.lyrics

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.core.app.ActivityOptionsCompat
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import kotlinx.coroutines.CompletableDeferred
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.crash.ExceptionHandler
import moe.ouom.neriplayer.core.download.host.media.AndroidLocalMediaCovers
import moe.ouom.neriplayer.core.download.host.media.AndroidLocalMediaDownloads
import moe.ouom.neriplayer.data.local.media.source.CrashLogCleanup
import moe.ouom.neriplayer.data.local.media.source.LocalMediaHostAccess
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.lyrics.WordTiming
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricCardStyle
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LyricShareSheetComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val lyrics = listOf(
        LyricEntry(text = "First line", startTimeMs = 0L, endTimeMs = 1_000L),
        LyricEntry(text = "Second line", startTimeMs = 1_000L, endTimeMs = 2_000L),
        LyricEntry(text = " ", startTimeMs = 2_000L, endTimeMs = 3_000L),
        LyricEntry(text = "Third line", startTimeMs = 3_000L, endTimeMs = 4_000L),
        LyricEntry(text = "Fourth line", startTimeMs = 4_000L, endTimeMs = 5_000L)
    )
    private var dismissCount = 0
    private val messages = mutableListOf<String>()

    @Before
    fun setUp() {
        LocalMediaHostAccess.bind(
            downloads = AndroidLocalMediaDownloads,
            covers = AndroidLocalMediaCovers,
            crashLogs = CrashLogCleanup(ExceptionHandler::clearCrashLogs)
        )
    }

    @After
    fun tearDown() {
        File(context.cacheDir, "lyric_share_cards").deleteRecursively()
        File(context.cacheDir, "lyric_lrc_export").deleteRecursively()
    }

    private fun song(
        coverUrl: String? = null,
        mediaUri: String? = null,
        localFilePath: String? = null
    ) = SongItem(
        id = 42L,
        name = "Share Song",
        artist = "Share Artist",
        album = "Album",
        albumId = 0L,
        durationMs = 5_000L,
        coverUrl = coverUrl,
        mediaUri = mediaUri,
        localFilePath = localFilePath
    )

    private fun clickAction(labelRes: Int) {
        composeRule.onNodeWithContentDescription(context.getString(labelRes)).performClick()
    }

    private fun awaitDismissOrMessage(expectedDismissCount: Int = 1) {
        composeRule.waitUntil(timeoutMillis = 20_000L) {
            ShadowLooper.idleMainLooper()
            dismissCount == expectedDismissCount || messages.isNotEmpty()
        }
    }

    private fun setSheet(
        sheetLyrics: List<LyricEntry> = lyrics,
        initialLine: LyricEntry = lyrics[3],
        song: SongItem = song()
    ) {
        composeRule.setContent {
            LyricShareSheet(
                song = song,
                lyrics = sheetLyrics,
                initialLine = initialLine,
                queue = listOf(song),
                cardStyle = LyricCardStyle(),
                onCardStyleChange = {},
                onDismiss = { dismissCount++ },
                onShowMessage = { messages += it }
            )
        }
        composeRule.waitForIdle()
    }

    @Test
    fun `export uses full original timeline instead of selected or converted sharing text`() {
        var launchedCode: Int? = null
        var suggestedName: String? = null
        val registry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                check(contract is ActivityResultContracts.CreateDocument)
                launchedCode = requestCode
                suggestedName = input as String
            }
        }
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = registry
        }
        val source = listOf(
            LyricEntry("风", 1500, 2000, listOf(WordTiming(1500, 2000, 1))),
            LyricEntry("云", 2500, 3000, listOf(WordTiming(2500, 3000, 1)))
        )
        val shown = source.map { it.copy(text = if (it.text == "风") "風" else "雲", words = null) }
        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                LyricShareSheet(
                    song = song(), lyrics = shown, initialLine = shown.first(), queue = emptyList(),
                    cardStyle = LyricCardStyle(), onCardStyleChange = {}, onDismiss = {},
                    exportLyrics = source, lyricOffsetMs = 500, onShowMessage = { messages += it }
                )
            }
        }
        val export = composeRule.onNodeWithContentDescription(context.getString(CoreCommonR.string.lyric_export_lrc))
        export.assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { launchedCode != null }
        composeRule.runOnIdle {
            assertTrue(suggestedName!!.endsWith(".lrc"))
            val code = requireNotNull(launchedCode)
            launchedCode = null
            registry.dispatchResult(code, null as Uri?)
        }
        export.assertIsEnabled().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { launchedCode != null }
        val output = File.createTempFile("synthetic-lyrics", ".lrc", context.cacheDir)
        try {
            composeRule.runOnIdle { registry.dispatchResult(requireNotNull(launchedCode), Uri.fromFile(output)) }
            composeRule.waitUntil(timeoutMillis = 10_000) { messages.isNotEmpty() }
            assertEquals(listOf(context.getString(CoreCommonR.string.lyric_export_success)), messages)
            assertEquals("[nerishift:500]\n[00:01.00]<00:01.00>风<00:01.50>\n[00:02.00]<00:02.00>云<00:02.50>", output.readText())
        } finally {
            output.delete()
        }
    }

    @Test
    fun `hoisted export completes after activity recreation closes the conditional sheet`() {
        var launchedCode: Int? = null
        val registry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                check(contract is ActivityResultContracts.CreateDocument)
                launchedCode = requestCode
            }
        }
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = registry
        }
        val source = listOf(
            LyricEntry("风", 1500, 2000, listOf(WordTiming(1500, 2000, 1))),
            LyricEntry("云", 2500, 3000, listOf(WordTiming(2500, 3000, 1)))
        )
        val restorationTester = StateRestorationTester(composeRule)
        var openSheet: (() -> Unit)? = null
        restorationTester.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                // Plain remember mirrors NowPlayingScreen / LyricsScreen resetting the sheet to closed on recreation.
                var sheetOpen by androidx.compose.runtime.remember { mutableStateOf(false) }
                openSheet = { sheetOpen = true }
                val exporter = rememberLyricLrcExporter { messages += it }
                if (sheetOpen) {
                    LyricShareSheet(
                        song = song(), lyrics = source, initialLine = source.first(), queue = emptyList(),
                        cardStyle = LyricCardStyle(), onCardStyleChange = {}, onDismiss = { sheetOpen = false },
                        exportLyrics = source, lyricOffsetMs = 500, onShowMessage = { messages += it },
                        lrcExporter = exporter
                    )
                }
            }
        }
        composeRule.runOnIdle { requireNotNull(openSheet).invoke() }
        composeRule.onNodeWithContentDescription(context.getString(CoreCommonR.string.lyric_export_lrc))
            .assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { launchedCode != null }
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(context.getString(CoreCommonR.string.lyric_export_lrc))
            .assertDoesNotExist()
        val output = File.createTempFile("restored-lyrics", ".lrc", context.cacheDir)
        try {
            composeRule.runOnIdle { registry.dispatchResult(requireNotNull(launchedCode), Uri.fromFile(output)) }
            composeRule.waitUntil(timeoutMillis = 10_000) { messages.isNotEmpty() }
            assertEquals(listOf(context.getString(CoreCommonR.string.lyric_export_success)), messages)
            assertEquals("[nerishift:500]\n[00:01.00]<00:01.00>风<00:01.50>\n[00:02.00]<00:02.00>云<00:02.50>", output.readText())
        } finally {
            output.delete()
        }
    }

    @Test
    fun `failed export reports error without dismissing the sheet and allows retry`() {
        var launchedCode: Int? = null
        val registry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                check(contract is ActivityResultContracts.CreateDocument)
                launchedCode = requestCode
            }
        }
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = registry
        }
        val source = listOf(LyricEntry("风", 1500, 2000, listOf(WordTiming(1500, 2000, 1))))
        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                LyricShareSheet(
                    song = song(), lyrics = source, initialLine = source.first(), queue = emptyList(),
                    cardStyle = LyricCardStyle(), onCardStyleChange = {}, onDismiss = { dismissCount++ },
                    exportLyrics = source, onShowMessage = { messages += it }
                )
            }
        }
        val export = composeRule.onNodeWithContentDescription(context.getString(CoreCommonR.string.lyric_export_lrc))
        export.performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { launchedCode != null }
        // Directory URI fails openOutputStream with IOException.
        composeRule.runOnIdle { registry.dispatchResult(requireNotNull(launchedCode), Uri.fromFile(context.cacheDir)) }
        // The open sheet covers the page's own messages, so this one has to appear above it.
        val failed = context.getString(CoreCommonR.string.lyric_export_failed)
        composeRule.waitUntil(timeoutMillis = 10_000) {
            ShadowLooper.idleMainLooper()
            ShadowToast.showedToast(failed)
        }
        assertEquals(emptyList<String>(), messages)
        assertEquals(0, dismissCount)
        export.assertIsEnabled()
    }

    @Test
    fun `recreation during an in-flight write still unlocks export and delivers the result`() {
        var launchedCode: Int? = null
        val registry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                check(contract is ActivityResultContracts.CreateDocument)
                launchedCode = requestCode
            }
        }
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = registry
        }
        val writeGate = CompletableDeferred<LyricLrcSaveOutcome>()
        var writtenContent: String? = null
        val coordinator = LyricLrcExportWriteCoordinator(
            writer = { _, _, payload ->
                writtenContent = payload.text
                writeGate.await()
            }
        )
        val source = listOf(LyricEntry("风", 1500, 2000, listOf(WordTiming(1500, 2000, 1))))
        val restorationTester = StateRestorationTester(composeRule)
        var openSheet: (() -> Unit)? = null
        restorationTester.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                var sheetOpen by androidx.compose.runtime.remember { mutableStateOf(false) }
                openSheet = { sheetOpen = true }
                val exporter = rememberLyricLrcExporter({ messages += it }, coordinator)
                if (sheetOpen) {
                    LyricShareSheet(
                        song = song(), lyrics = source, initialLine = source.first(), queue = emptyList(),
                        cardStyle = LyricCardStyle(), onCardStyleChange = {}, onDismiss = { sheetOpen = false },
                        exportLyrics = source, lyricOffsetMs = 500, onShowMessage = { messages += it },
                        lrcExporter = exporter
                    )
                }
            }
        }
        composeRule.runOnIdle { requireNotNull(openSheet).invoke() }
        composeRule.onNodeWithContentDescription(context.getString(CoreCommonR.string.lyric_export_lrc))
            .assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { launchedCode != null }
        composeRule.runOnIdle { registry.dispatchResult(requireNotNull(launchedCode), Uri.parse("content://test/lrc")) }
        composeRule.waitUntil(timeoutMillis = 5_000) { writtenContent != null }

        // Recreate host while the slow write is still in progress.
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.runOnIdle { requireNotNull(openSheet).invoke() }
        val export = composeRule.onNodeWithContentDescription(context.getString(CoreCommonR.string.lyric_export_lrc))
        export.assertIsDisplayed().assertIsNotEnabled()

        writeGate.complete(LyricLrcSaveOutcome.Saved)
        composeRule.waitUntil(timeoutMillis = 10_000) { messages.isNotEmpty() }
        assertEquals(listOf(context.getString(CoreCommonR.string.lyric_export_success)), messages)
        assertEquals("[nerishift:500]\n[00:01.00]<00:01.00>风<00:01.50>", writtenContent)
        export.assertIsEnabled()
    }

    @Test
    fun `closing and reopening the share sheet during a write does not dismiss the new sheet`() {
        var launchedCode: Int? = null
        val registry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                check(contract is ActivityResultContracts.CreateDocument)
                launchedCode = requestCode
            }
        }
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = registry
        }
        val writeGate = CompletableDeferred<LyricLrcSaveOutcome>()
        val coordinator = LyricLrcExportWriteCoordinator(writer = { _, _, _ -> writeGate.await() })
        val source = listOf(LyricEntry("风", 1500, 2000, listOf(WordTiming(1500, 2000, 1))))
        var setSheetOpen: ((Boolean) -> Unit)? = null
        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                var sheetOpen by androidx.compose.runtime.remember { mutableStateOf(true) }
                setSheetOpen = { sheetOpen = it }
                val exporter = rememberLyricLrcExporter({ messages += it }, coordinator)
                if (sheetOpen) {
                    LyricShareSheet(
                        song = song(), lyrics = source, initialLine = source.first(), queue = emptyList(),
                        cardStyle = LyricCardStyle(), onCardStyleChange = {}, onDismiss = {
                            dismissCount++
                            sheetOpen = false
                        },
                        exportLyrics = source, onShowMessage = { messages += it }, lrcExporter = exporter
                    )
                }
            }
        }
        val export = composeRule.onNodeWithContentDescription(context.getString(CoreCommonR.string.lyric_export_lrc))
        export.performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { launchedCode != null }
        composeRule.runOnIdle { registry.dispatchResult(requireNotNull(launchedCode), Uri.parse("content://test/lrc")) }
        // Close the original share sheet and open a new session on the same song while writing.
        composeRule.runOnIdle { requireNotNull(setSheetOpen).invoke(false) }
        composeRule.waitForIdle()
        composeRule.runOnIdle { requireNotNull(setSheetOpen).invoke(true) }
        export.assertIsDisplayed().assertIsNotEnabled()

        writeGate.complete(LyricLrcSaveOutcome.Saved)
        composeRule.waitUntil(timeoutMillis = 10_000) { messages.isNotEmpty() }
        assertEquals(listOf(context.getString(CoreCommonR.string.lyric_export_success)), messages)
        assertEquals(0, dismissCount)
        export.assertIsDisplayed().assertIsEnabled()
    }

    @Test
    fun `process death restoration reads large staged payload from cache and cleans up temp file`() {
        var launchedCode: Int? = null
        val registry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?
            ) {
                check(contract is ActivityResultContracts.CreateDocument)
                launchedCode = requestCode
            }
        }
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = registry
        }
        // Build a large word-timed track (>600k chars -> >1.2 MB UTF-16) that would overflow a saved Bundle.
        val source = List(6_000) { i ->
            val t = i * 1_000L
            LyricEntry(
                text = "风雨同行漫漫长夜",
                startTimeMs = t,
                endTimeMs = t + 800L,
                words = List(8) { w -> WordTiming(t + w * 100L, t + (w + 1) * 100L, 1) }
            )
        }
        var activeCoordinator by mutableStateOf(LyricLrcExportWriteCoordinator())
        val restorationTester = StateRestorationTester(composeRule)
        var openSheet: (() -> Unit)? = null
        restorationTester.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                var sheetOpen by androidx.compose.runtime.remember { mutableStateOf(false) }
                openSheet = { sheetOpen = true }
                val exporter = rememberLyricLrcExporter({ messages += it }, activeCoordinator)
                if (sheetOpen) {
                    LyricShareSheet(
                        song = song(), lyrics = source, initialLine = source.first(), queue = emptyList(),
                        cardStyle = LyricCardStyle(), onCardStyleChange = {}, onDismiss = { sheetOpen = false },
                        exportLyrics = source, onShowMessage = { messages += it }, lrcExporter = exporter
                    )
                }
            }
        }
        composeRule.runOnIdle { requireNotNull(openSheet).invoke() }
        composeRule.onNodeWithContentDescription(context.getString(CoreCommonR.string.lyric_export_lrc))
            .assertIsDisplayed().performClick()
        // Wait only for the picker launch; cache staging must already be complete by then.
        composeRule.waitUntil(timeoutMillis = 10_000) { launchedCode != null }
        val stagedDir = File(context.cacheDir, "lyric_lrc_export")
        assertTrue(stagedDir.listFiles()?.any { it.name.endsWith(".lrc") } == true)
        // Replace coordinator with a fresh instance immediately to simulate process death.
        composeRule.runOnIdle { activeCoordinator = LyricLrcExportWriteCoordinator() }
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        val output = File.createTempFile("large-restored-lyrics", ".lrc", context.cacheDir)
        try {
            composeRule.runOnIdle { registry.dispatchResult(requireNotNull(launchedCode), Uri.fromFile(output)) }
            composeRule.waitUntil(timeoutMillis = 10_000) { messages.isNotEmpty() }
            assertEquals(listOf(context.getString(CoreCommonR.string.lyric_export_success)), messages)
            val saved = output.readText()
            assertTrue("expected >600k chars, got ${saved.length}", saved.length > 600_000)
            assertTrue(saved.startsWith("[00:00.00]<00:00.00>风<00:00.10>"))
            composeRule.waitUntil(timeoutMillis = 5_000) { stagedDir.listFiles().orEmpty().isEmpty() }
        } finally {
            output.delete()
        }
    }

    @Test
    fun `plain lyrics do not expose a misleading word timed export`() {
        setSheet()
        composeRule.onNodeWithContentDescription(context.getString(CoreCommonR.string.lyric_export_lrc)).assertDoesNotExist()
    }

    private fun selectedTitle(count: Int) =
        context.getString(CoreCommonR.string.lyric_share_selected_lines, count)

    private fun lastChooserTarget(): Intent {
        val chooser = shadowOf(context).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        @Suppress("DEPRECATION")
        return chooser.getParcelableExtra(Intent.EXTRA_INTENT)!!
    }

    private fun assertActionIconsKeepTheirSize() {
        for (labelRes in listOf(
            CoreCommonR.string.lyric_share_copy_lyrics,
            CoreCommonR.string.lyric_share_song
        )) {
            composeRule.onNodeWithContentDescription(
                context.getString(labelRes),
                useUnmergedTree = true
            ).assertIsDisplayed()
                .assertWidthIsEqualTo(24.dp)
                .assertHeightIsEqualTo(24.dp)
        }
        composeRule.onNodeWithText(context.getString(CoreCommonR.string.lyric_card_make)).assertIsDisplayed()
    }

    private fun shareCard() {
        val share = hasText(context.getString(CoreCommonR.string.action_share)) and hasClickAction() and isEnabled()
        composeRule.waitUntil(timeoutMillis = 20_000L) {
            ShadowLooper.idleMainLooper()
            composeRule.onAllNodes(share).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNode(share).performClick()
    }

    private fun assertActionsRemainUsableWithScrollableLyrics(expectedListHeight: Dp? = null) {
        val manyLyrics = List(30) { index ->
            LyricEntry(
                text = "Lyric line $index",
                startTimeMs = index * 1_000L,
                endTimeMs = (index + 1) * 1_000L
            )
        }
        setSheet(sheetLyrics = manyLyrics, initialLine = manyLyrics.first())

        expectedListHeight?.let { height ->
            composeRule.onNode(hasScrollToIndexAction()).assertHeightIsEqualTo(height)
        }
        assertActionIconsKeepTheirSize()
        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(manyLyrics.lastIndex)
        composeRule.onNodeWithText(manyLyrics.last().text).performClick()
        composeRule.onNodeWithText(selectedTitle(2)).assertIsDisplayed()
        assertActionIconsKeepTheirSize()

        clickAction(CoreCommonR.string.lyric_share_copy_lyrics)
        composeRule.waitUntil(timeoutMillis = 5_000L) { dismissCount == 1 }
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals("Lyric line 0\nLyric line 29", clipboard.primaryClip?.getItemAt(0)?.text.toString())
    }

    @Test
    @Config(qualifiers = "w360dp-h540dp-mdpi")
    fun `short portrait keeps full size action icons and scrollable lyrics`() {
        assertActionsRemainUsableWithScrollableLyrics()
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-mdpi")
    fun `short landscape keeps full size action icons and scrollable lyrics`() {
        assertActionsRemainUsableWithScrollableLyrics()
    }

    @Test
    @Config(qualifiers = "w411dp-h900dp-mdpi")
    fun `tall portrait caps the lyric list while keeping actions usable`() {
        assertActionsRemainUsableWithScrollableLyrics(expectedListHeight = 430.dp)
    }

    @Test
    @Config(qualifiers = "w411dp-h900dp-mdpi")
    fun `short lyrics keep the list sized to its content on a tall screen`() {
        val shortLyrics = lyrics.take(2)
        setSheet(sheetLyrics = shortLyrics, initialLine = shortLyrics.first())

        val listBounds = composeRule.onNode(hasScrollToIndexAction())
            .fetchSemanticsNode().boundsInRoot
        val firstLineBounds = composeRule.onNode(hasText(shortLyrics.first().text) and hasClickAction())
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val lastLineBounds = composeRule.onNode(hasText(shortLyrics.last().text) and hasClickAction())
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot

        assertEquals("the list should start at its first lyric", firstLineBounds.top, listBounds.top, 1f)
        assertEquals("the list should end at its last lyric", lastLineBounds.bottom, listBounds.bottom, 1f)
        assertActionIconsKeepTheirSize()
    }

    @Test
    fun `sheet preselects the playing line and extends the selection by tap and long press`() {
        setSheet()
        composeRule.onNodeWithText(selectedTitle(1)).assertExists()
        composeRule.onNodeWithText(
            context.getString(CoreCommonR.string.lyric_share_character_count, "Third line".length), substring = true
        ).assertExists()

        composeRule.onNodeWithText("Fourth line").performClick()
        composeRule.onNodeWithText(selectedTitle(2)).assertExists()

        composeRule.onNodeWithText("First line").performTouchInput { longClick() }
        composeRule.onNodeWithText(selectedTitle(4)).assertExists()

        composeRule.onNodeWithText("Second line").performClick()
        composeRule.onNodeWithText(selectedTitle(3)).assertExists()
    }

    @Test
    fun `copy places the selected lines on the clipboard and closes the sheet`() {
        setSheet(initialLine = LyricEntry(text = "Second line", startTimeMs = 1_200L, endTimeMs = 2_000L))
        composeRule.onNodeWithText("Third line").performClick()

        composeRule.onNodeWithContentDescription(
            context.getString(CoreCommonR.string.lyric_share_copy_lyrics)
        ).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) { dismissCount == 1 }

        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals("Second line\nThird line", clipboard.primaryClip?.getItemAt(0)?.text.toString())
    }

    private fun showTranslatedSheet() {
        composeRule.setContent {
            LyricShareSheet(
                song = song(),
                lyrics = lyrics,
                initialLine = lyrics[0],
                queue = emptyList(),
                cardStyle = LyricCardStyle(),
                onCardStyleChange = {},
                onDismiss = { dismissCount++ },
                translatedLyrics = listOf(LyricEntry(text = "第一句", startTimeMs = 0L, endTimeMs = 1_000L))
            )
        }
    }

    private fun copiedText(): String {
        clickAction(CoreCommonR.string.lyric_share_copy_lyrics)
        composeRule.waitUntil(timeoutMillis = 5_000L) { dismissCount == 1 }
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        return clipboard.primaryClip?.getItemAt(0)?.text.toString()
    }

    @Test
    fun `translations are shown and copied with their lines`() {
        showTranslatedSheet()
        composeRule.onNodeWithText("第一句", substring = true, useUnmergedTree = true).assertExists()

        assertEquals("First line\n第一句", copiedText())
    }

    @Test
    fun `translations can be left out of the list and the copied text`() {
        showTranslatedSheet()
        composeRule.onNodeWithText(context.getString(CoreCommonR.string.lyric_share_with_translation)).performClick()
        composeRule.onNodeWithText("第一句", substring = true, useUnmergedTree = true).assertDoesNotExist()

        assertEquals("First line", copiedText())
    }

    @Test
    fun `lyrics without translations offer no translation switch`() {
        setSheet()

        composeRule.onNodeWithText(context.getString(CoreCommonR.string.lyric_share_with_translation)).assertDoesNotExist()
    }

    @Test
    fun `sheet without shareable lyrics dismisses itself`() {
        val blank = LyricEntry(text = "  ", startTimeMs = 0L, endTimeMs = 1_000L)
        setSheet(sheetLyrics = listOf(blank), initialLine = blank)

        assertEquals(1, dismissCount)
    }

    @Test
    fun `share song opens a text chooser with the song title`() {
        setSheet()

        composeRule.onNodeWithContentDescription(
            context.getString(CoreCommonR.string.lyric_share_song)
        ).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) { dismissCount == 1 }

        val target = lastChooserTarget()
        assertEquals("text/plain", target.type)
        assertTrue(target.getStringExtra(Intent.EXTRA_TEXT)!!.contains("Share Song"))
    }

    @Test
    fun `share song appends the platform link when the song has one`() {
        setSheet(song = song(mediaUri = "https://music.youtube.com/watch?v=abc123XYZ_0"))

        clickAction(CoreCommonR.string.lyric_share_song)
        awaitDismissOrMessage()

        val text = lastChooserTarget().getStringExtra(Intent.EXTRA_TEXT)!!
        assertTrue(text, text.contains("https://music.youtube.com/watch?v=abc123XYZ_0"))
    }

    @Test
    fun `sharing a missing local file reports failure`() {
        setSheet(song = song(localFilePath = File(context.cacheDir, "missing.mp3").absolutePath))

        clickAction(CoreCommonR.string.lyric_share_song)
        composeRule.waitUntil(timeoutMillis = 5_000L) { dismissCount == 1 }

        assertEquals(listOf(context.getString(CoreCommonR.string.local_song_share_failed)), messages)
    }

    // FileProvider caches its roots per process while Robolectric gives each test a new data
    // directory, so every lyric card share has to happen inside this one test.
    @Test
    @Config(qualifiers = "w411dp-h900dp")
    fun `lyric cards are rendered saved and shared as pngs`() {
        val coverFile = File(context.cacheDir, "share-cover.png")
        coverFile.outputStream().use { output ->
            Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
                .apply { eraseColor(Color.rgb(200, 40, 90)) }
                .compress(Bitmap.CompressFormat.PNG, 100, output)
        }
        val longLyrics = List(12) { index ->
            LyricEntry(
                text = "A rather long lyric line number $index that needs wrapping on the card ".repeat(4),
                startTimeMs = index * 1_000L,
                endTimeMs = (index + 1) * 1_000L
            )
        }
        val remoteSong = song(
            coverUrl = coverFile.toURI().toString(),
            mediaUri = "https://music.youtube.com/watch?v=abc123XYZ_0"
        )
        val localSong = song(localFilePath = File(context.cacheDir, "local.mp3").absolutePath)
        var currentSong by mutableStateOf(remoteSong)
        composeRule.setContent {
            LyricShareSheet(
                song = currentSong,
                lyrics = longLyrics,
                initialLine = longLyrics[0],
                queue = listOf(currentSong),
                cardStyle = LyricCardStyle(),
                onCardStyleChange = {},
                onDismiss = { dismissCount++ },
                onShowMessage = { messages += it }
            )
        }
        composeRule.onNodeWithText(longLyrics[2].text).performTouchInput { longClick() }

        composeRule.onNodeWithText(context.getString(CoreCommonR.string.lyric_card_make)).performClick()
        shareCard()
        awaitDismissOrMessage(expectedDismissCount = 1)

        assertEquals(emptyList<String>(), messages)
        val remoteTarget = lastChooserTarget()
        assertEquals("image/png", remoteTarget.type)
        @Suppress("DEPRECATION")
        assertNotNull(remoteTarget.getParcelableExtra(Intent.EXTRA_STREAM))
        assertEquals(
            "Share Song - Share Artist\nhttps://music.youtube.com/watch?v=abc123XYZ_0",
            remoteTarget.getStringExtra(Intent.EXTRA_TEXT)
        )
        val firstCard = File(context.cacheDir, "lyric_share_cards").listFiles().orEmpty().single()
        assertTrue(firstCard.length() > 0L)

        currentSong = localSong
        composeRule.waitForIdle()
        shareCard()
        awaitDismissOrMessage(expectedDismissCount = 2)

        assertEquals(emptyList<String>(), messages)
        assertEquals("Share Song - Share Artist", lastChooserTarget().getStringExtra(Intent.EXTRA_TEXT))
        val cards = File(context.cacheDir, "lyric_share_cards").listFiles().orEmpty()
        assertEquals(2, cards.size)
        assertTrue(firstCard in cards)
    }
}
