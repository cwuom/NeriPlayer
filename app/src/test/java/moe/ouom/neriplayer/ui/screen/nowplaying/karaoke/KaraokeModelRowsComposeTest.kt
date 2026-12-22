package moe.ouom.neriplayer.ui.screen.nowplaying.karaoke

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeModelInfo
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeModelTier
import moe.ouom.neriplayer.data.model.playback.karaoke.KaraokeUiState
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
            model("large", KaraokeModelTier.ULTRA, megabytes = 200).copy(downloadsNpu = true)
        )
        composeRule.setContent {
            Column {
                KaraokeSetupContent(
                    state = KaraokeUiState(models = models),
                    actions = KaraokeModelActions({}, {}, {}, {}, {}),
                    onSelectCompute = {},
                    onRetryNpu = {}
                )
            }
        }

        composeRule.onNodeWithText(context.getString(CoreCommonR.string.karaoke_model_cpu_build, "25.0 MB")).assertExists()
        composeRule.onNodeWithText(context.getString(CoreCommonR.string.karaoke_model_npu_build, "200.0 MB")).assertExists()
    }

    private fun model(id: String, tier: KaraokeModelTier, megabytes: Long) = KaraokeModelInfo(
        id = id,
        tier = tier,
        sizeBytes = megabytes * 1024L * 1024L,
        installed = false,
        gigaMacsPerSecond = 1f
    )
}
