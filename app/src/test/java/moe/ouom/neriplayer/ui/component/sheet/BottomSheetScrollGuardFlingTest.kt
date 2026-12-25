package moe.ouom.neriplayer.ui.component.sheet

import androidx.activity.ComponentActivity
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 防误拖只该拦住手指拖出来的位移；惯性滑到头就要停，否则列表会一直算在滚动 */
@OptIn(ExperimentalMaterial3Api::class)
@RunWith(AndroidJUnit4::class)
class BottomSheetScrollGuardFlingTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val scroll = ScrollState(0)
    private var draggedIntoSheet = 0f
    private var flungIntoSheet = 0f

    @Test
    fun `fling ends when the list reaches either end`() {
        showList()

        flingTo({ scroll.maxValue }) { swipeUp(durationMillis = 60) }
        flingTo({ 0 }) { swipeDown(durationMillis = 60) }
    }

    @Test
    fun `motion past the end still stays out of the sheet`() {
        showList()

        composeRule.onNodeWithTag(List).performTouchInput { swipeDown(durationMillis = 60) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(List).performTouchInput { swipeUp(durationMillis = 60) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(List).performTouchInput { swipeUp(durationMillis = 60) }
        composeRule.waitForIdle()

        assertEquals(0f, draggedIntoSheet, 0f)
        assertEquals(0f, flungIntoSheet, 0f)
    }

    @Test
    fun `a real sheet does not move while the list flings past its ends`() {
        lateinit var sheet: SheetState
        composeRule.setContent {
            sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ModalBottomSheet(onDismissRequest = {}, sheetState = sheet) { GuardedList() }
        }
        composeRule.waitForIdle()
        val resting = sheet.requireOffset()

        listOf<TouchInjectionScope.() -> Unit>(
            { swipeUp(durationMillis = 60) }, { swipeDown(durationMillis = 60) }, { swipeDown(durationMillis = 60) }
        ).forEach { swipe ->
            composeRule.mainClock.autoAdvance = false
            composeRule.onNodeWithTag(List).performTouchInput(swipe)
            repeat(SettleFrames) {
                composeRule.mainClock.advanceTimeByFrame()
                assertEquals("列表滑过头时弹窗不能跟着动", resting, sheet.requireOffset(), 0f)
            }
            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()
        }
        assertTrue(sheet.isVisible)
    }

    private fun flingTo(end: () -> Int, swipe: TouchInjectionScope.() -> Unit) {
        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag(List).performTouchInput(swipe)
        var frames = 0
        while (scroll.value != end()) {
            assertTrue("列表没有滑到头", scroll.isScrollInProgress && frames++ < 120)
            composeRule.mainClock.advanceTimeByFrame()
        }
        repeat(2) { composeRule.mainClock.advanceTimeByFrame() }
        assertFalse("到头以后还在空转，会吃掉下一次点击", scroll.isScrollInProgress)
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
    }

    private fun showList() {
        val sheet = object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput) draggedIntoSheet += abs(available.y)
                return Offset.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                flungIntoSheet += abs(available.y)
                return Velocity.Zero
            }
        }
        composeRule.setContent {
            Box(Modifier.nestedScroll(sheet)) { GuardedList() }
        }
        composeRule.waitForIdle()
    }

    @Composable
    private fun GuardedList() {
        Column(Modifier.height(400.dp).testTag(List).bottomSheetScrollGuard().verticalScroll(scroll)) {
            Spacer(Modifier.fillMaxWidth().height(1200.dp))
        }
    }

    private companion object {
        const val List = "list"
        const val SettleFrames = 90
    }
}
