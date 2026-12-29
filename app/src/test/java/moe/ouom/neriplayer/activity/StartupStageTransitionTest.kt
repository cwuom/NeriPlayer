package moe.ouom.neriplayer.activity

import android.app.Application
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.R as AppR
import moe.ouom.neriplayer.core.startup.StartupStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp-mdpi")
class StartupStageTransitionTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val placeholder by lazy {
        composeRule.onNodeWithText(
            ApplicationProvider.getApplicationContext<Application>().getString(AppR.string.onboarding_title)
        )
    }
    private val page by lazy { composeRule.onNodeWithTag("page") }

    private fun advance(millis: Long) {
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(millis)
        composeRule.waitForIdle()
    }

    private fun showGate(stage: StartupStage) {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            MaterialTheme {
                StartupStageContentGate(stage = stage, previousStage = StartupStage.Loading) {
                    Box(Modifier.fillMaxSize().testTag("page"))
                }
            }
        }
    }

    @Test
    fun `the first onboarding page fades in over its placeholder`() {
        showGate(StartupStage.Onboarding)

        advance(STARTUP_STAGE_CONTENT_DELAY_MILLIS - 40L)
        placeholder.assertExists()
        page.assertDoesNotExist()

        // 占位页还在淡出，引导页已经开始淡入
        advance(100L)
        placeholder.assertExists()
        page.assertExists()

        advance(500L)
        placeholder.assertDoesNotExist()
        page.assertExists()
    }

    @Test
    fun `the home page is there from the first frame`() {
        showGate(StartupStage.Main)

        placeholder.assertDoesNotExist()
        page.assertExists()
    }

    @Test
    fun `the next stage slides up while the old one is still leaving`() {
        var stage by mutableStateOf(StartupStage.Loading)
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            AnimatedContent(
                targetState = stage,
                transitionSpec = { startupStageTransform(playedEntrance = { false }) },
                contentKey = ::startupStageContentKey
            ) { current -> Box(Modifier.fillMaxSize().testTag(current.name)) }
        }
        val next = composeRule.onNodeWithTag(StartupStage.Main.name)
        val old = composeRule.onNodeWithTag(StartupStage.Loading.name)

        stage = StartupStage.Main
        advance(100L)
        old.assertExists()
        val entering = next.fetchSemanticsNode().positionInRoot.y
        assertTrue("新页面没有从下面滑进来: $entering", entering > 10f)

        advance(1_000L)
        old.assertDoesNotExist()
        assertEquals(0f, next.fetchSemanticsNode().positionInRoot.y, 0.5f)
    }
}
