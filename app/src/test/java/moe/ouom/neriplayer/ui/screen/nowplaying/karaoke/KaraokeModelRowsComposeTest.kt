package moe.ouom.neriplayer.ui.screen.nowplaying.karaoke

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeAccelerator
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeModelInfo
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeModelTier
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeUiState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KaraokeModelRowsComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()

    @Test
    fun `each model says which version this phone would download`() {
        val models = listOf(
            model("small", KaraokeModelTier.STANDARD, megabytes = 25),
            model("large", KaraokeModelTier.ULTRA, megabytes = 200).copy(downloadsFor = KaraokeAccelerator.NPU)
        )
        composeRule.setContent {
            Column {
                KaraokeSetupContent(
                    state = KaraokeUiState(models = models),
                    actions = KaraokeModelActions({}, {}, {}, {}, {}),
                    onSelectCompute = {},
                    onRetryAccelerator = {}
                )
            }
        }

        composeRule.onNodeWithText(context.getString(CoreCommonR.string.karaoke_model_cpu_build, "25.0 MB")).assertExists()
        composeRule.onNodeWithText(context.getString(CoreCommonR.string.karaoke_model_npu_build, "200.0 MB")).assertExists()
    }

    @Test
    fun `files this phone cannot use right now can still be deleted`() {
        val deleted = ArrayList<String>()
        composeRule.setContent {
            Column {
                KaraokeSetupContent(
                    state = KaraokeUiState(models = listOf(model("large", KaraokeModelTier.ULTRA, megabytes = 200).copy(installed = true))),
                    actions = KaraokeModelActions({}, {}, {}, {}, { deleted += it }),
                    onSelectCompute = {},
                    onRetryAccelerator = {}
                )
            }
        }

        composeRule.onNodeWithContentDescription(context.getString(CoreCommonR.string.karaoke_model_delete)).performClick()
        composeRule.runOnIdle { assertEquals(listOf("large"), deleted) }
    }

    private fun model(id: String, tier: KaraokeModelTier, megabytes: Long) = KaraokeModelInfo(
        id = id,
        tier = tier,
        sizeBytes = megabytes * 1024L * 1024L,
        installed = false,
        gigaMacsPerSecond = 1f
    )
}
