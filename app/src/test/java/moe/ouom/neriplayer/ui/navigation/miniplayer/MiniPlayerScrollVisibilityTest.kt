package moe.ouom.neriplayer.ui.navigation.miniplayer

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniPlayerScrollVisibilityTest {

    @Test
    fun resolveDeltaUsesVerticalConsumedAndIgnoresHorizontalOrTinyMotion() {
        assertEquals(
            -12f,
            resolveMiniPlayerScrollDelta(
                consumedX = 4f,
                consumedY = -12f,
                availableX = 0f,
                availableY = 0f,
                collapsed = false,
                userInput = true
            ),
            0.001f
        )
        assertEquals(
            0f,
            resolveMiniPlayerScrollDelta(
                consumedX = 20f,
                consumedY = -12f,
                availableX = 0f,
                availableY = 0f,
                collapsed = false,
                userInput = true
            ),
            0.001f
        )
        assertEquals(
            0f,
            resolveMiniPlayerScrollDelta(
                consumedX = 0f,
                consumedY = -0.2f,
                availableX = 0f,
                availableY = 0f,
                collapsed = false,
                userInput = true
            ),
            0.001f
        )
    }

    @Test
    fun resolveDeltaNeverCollapsesFromOverscrollButAllowsUserPullDownToRecover() {
        // 未收起时，不可滚动页面（consumed=0, available<0）不能误触发收起
        assertEquals(
            0f,
            resolveMiniPlayerScrollDelta(
                consumedX = 0f,
                consumedY = 0f,
                availableX = 0f,
                availableY = -40f,
                collapsed = false,
                userInput = true
            ),
            0.001f
        )
        // 已收起时，顶部或短页用户主动下拉（availableY>0, userInput）可恢复弹出
        assertEquals(
            20f,
            resolveMiniPlayerScrollDelta(
                consumedX = 0f,
                consumedY = 0f,
                availableX = 5f,
                availableY = 20f,
                collapsed = true,
                userInput = true
            ),
            0.001f
        )
        // 非用户输入（SideEffect）或横向主导不触发恢复
        assertEquals(
            0f,
            resolveMiniPlayerScrollDelta(
                consumedX = 0f,
                consumedY = 0f,
                availableX = 0f,
                availableY = 20f,
                collapsed = true,
                userInput = false
            ),
            0.001f
        )
        assertEquals(
            0f,
            resolveMiniPlayerScrollDelta(
                consumedX = 0f,
                consumedY = 0f,
                availableX = 25f,
                availableY = 20f,
                collapsed = true,
                userInput = true
            ),
            0.001f
        )
    }

    @Test
    fun stepCollapseRequiresThresholdAndResetsOnDirectionReversal() {
        val belowCollapse = stepMiniPlayerScrollCollapse(
            collapsed = false,
            accumulatedDeltaPx = 0f,
            deltaY = -20f,
            collapseThresholdPx = 28f,
            expandThresholdPx = 16f
        )
        assertFalse(belowCollapse.collapsed)
        assertEquals(-20f, belowCollapse.accumulatedDeltaPx, 0.001f)

        // 向上反转立即清空向下累计
        val reversed = stepMiniPlayerScrollCollapse(
            collapsed = belowCollapse.collapsed,
            accumulatedDeltaPx = belowCollapse.accumulatedDeltaPx,
            deltaY = 5f,
            collapseThresholdPx = 28f,
            expandThresholdPx = 16f
        )
        assertFalse(reversed.collapsed)
        assertEquals(0f, reversed.accumulatedDeltaPx, 0.001f)

        // 再次累计达到收起阈值才收起
        val collapsed = stepMiniPlayerScrollCollapse(
            collapsed = false,
            accumulatedDeltaPx = -15f,
            deltaY = -13f,
            collapseThresholdPx = 28f,
            expandThresholdPx = 16f
        )
        assertTrue(collapsed.collapsed)
        assertEquals(0f, collapsed.accumulatedDeltaPx, 0.001f)
    }

    @Test
    fun stepExpandUsesLowerThresholdAndIgnoresContinuedDownwardScroll() {
        val stillCollapsed = stepMiniPlayerScrollCollapse(
            collapsed = true,
            accumulatedDeltaPx = 10f,
            deltaY = -8f,
            collapseThresholdPx = 28f,
            expandThresholdPx = 16f
        )
        assertTrue(stillCollapsed.collapsed)
        assertEquals(0f, stillCollapsed.accumulatedDeltaPx, 0.001f)

        val partialUp = stepMiniPlayerScrollCollapse(
            collapsed = true,
            accumulatedDeltaPx = 0f,
            deltaY = 10f,
            collapseThresholdPx = 28f,
            expandThresholdPx = 16f
        )
        assertTrue(partialUp.collapsed)
        assertEquals(10f, partialUp.accumulatedDeltaPx, 0.001f)

        val expanded = stepMiniPlayerScrollCollapse(
            collapsed = partialUp.collapsed,
            accumulatedDeltaPx = partialUp.accumulatedDeltaPx,
            deltaY = 6f,
            collapseThresholdPx = 28f,
            expandThresholdPx = 16f
        )
        assertFalse(expanded.collapsed)
        assertEquals(0f, expanded.accumulatedDeltaPx, 0.001f)
    }

    @Test
    fun stepIgnoresTinyDeltaAndClampsNonPositiveThresholds() {
        val ignored = stepMiniPlayerScrollCollapse(
            collapsed = false,
            accumulatedDeltaPx = -10f,
            deltaY = -0.1f,
            collapseThresholdPx = 28f,
            expandThresholdPx = 16f
        )
        assertFalse(ignored.collapsed)
        assertEquals(-10f, ignored.accumulatedDeltaPx, 0.001f)

        val safeThreshold = stepMiniPlayerScrollCollapse(
            collapsed = false,
            accumulatedDeltaPx = 0f,
            deltaY = -1f,
            collapseThresholdPx = 0f,
            expandThresholdPx = 0f
        )
        assertTrue(safeThreshold.collapsed)
    }

    @Test
    fun stateHolderCollapsesExpandsResetsOnFlingAndDeactivation() = runTest {
        var active = true
        val state = MiniPlayerScrollVisibilityState(
            collapseThresholdPx = { 30f },
            expandThresholdPx = { 15f },
            isActive = { active }
        )

        // 未达阈值后 fling 结束，累计值清零，下次小滑动不会叠加触发
        state.nestedScrollConnection.onPostScroll(
            consumed = Offset(0f, -20f),
            available = Offset.Zero,
            source = NestedScrollSource.UserInput
        )
        assertFalse(state.collapsed)
        state.nestedScrollConnection.onPostFling(Velocity.Zero, Velocity.Zero)
        state.nestedScrollConnection.onPostScroll(
            consumed = Offset(0f, -15f),
            available = Offset.Zero,
            source = NestedScrollSource.UserInput
        )
        assertFalse(state.collapsed)

        // 连续下滑达到阈值收起
        state.nestedScrollConnection.onPostScroll(
            consumed = Offset(0f, -20f),
            available = Offset.Zero,
            source = NestedScrollSource.UserInput
        )
        assertTrue(state.collapsed)

        // 向上滑动达到阈值恢复
        state.nestedScrollConnection.onPostScroll(
            consumed = Offset(0f, 16f),
            available = Offset.Zero,
            source = NestedScrollSource.UserInput
        )
        assertFalse(state.collapsed)

        // 再次收起后停用开关，下一次事件或 reveal 均立即恢复
        state.nestedScrollConnection.onPostScroll(
            consumed = Offset(0f, -35f),
            available = Offset.Zero,
            source = NestedScrollSource.UserInput
        )
        assertTrue(state.collapsed)
        active = false
        state.nestedScrollConnection.onPostScroll(
            consumed = Offset(0f, -35f),
            available = Offset.Zero,
            source = NestedScrollSource.UserInput
        )
        assertFalse(state.collapsed)

        active = true
        state.nestedScrollConnection.onPostScroll(
            consumed = Offset(0f, -35f),
            available = Offset.Zero,
            source = NestedScrollSource.UserInput
        )
        assertTrue(state.collapsed)
        state.reveal()
        assertFalse(state.collapsed)
    }

    @Test
    fun revealIgnoresLingeringSideEffectFlingUntilNextUserFling() = runTest {
        val state = MiniPlayerScrollVisibilityState(
            collapseThresholdPx = { 30f },
            expandThresholdPx = { 15f },
            isActive = { true }
        )

        state.nestedScrollConnection.onPostScroll(
            consumed = Offset(0f, -40f),
            available = Offset.Zero,
            source = NestedScrollSource.UserInput
        )
        assertTrue(state.collapsed)

        // 切页或恢复后，旧页面残余的惯性 SideEffect 滚动不得重新把卡片收起
        state.reveal()
        assertFalse(state.collapsed)
        state.nestedScrollConnection.onPostScroll(
            consumed = Offset(0f, -60f),
            available = Offset.Zero,
            source = NestedScrollSource.SideEffect
        )
        assertFalse(state.collapsed)

        // 手指还按在新页面上时，旧页面的惯性仍可能没停，也不能算进来
        state.nestedScrollConnection.onPostScroll(
            consumed = Offset(0f, -15f),
            available = Offset.Zero,
            source = NestedScrollSource.UserInput
        )
        state.nestedScrollConnection.onPostScroll(
            consumed = Offset(0f, -60f),
            available = Offset.Zero,
            source = NestedScrollSource.SideEffect
        )
        assertFalse(state.collapsed)
        state.nestedScrollConnection.onPostFling(Velocity.Zero, Velocity.Zero)

        // 用户在新页面松手后，自己的惯性恢复正常响应，累计量不受旧页面影响
        state.nestedScrollConnection.onPreFling(Velocity(0f, -900f))
        state.nestedScrollConnection.onPostScroll(
            consumed = Offset(0f, -20f),
            available = Offset.Zero,
            source = NestedScrollSource.SideEffect
        )
        assertTrue(state.collapsed)
    }

    @Test
    fun suppressNextPostScrollIgnoresOutgoingSceneScrollEvent() {
        val state = MiniPlayerScrollVisibilityState(
            collapseThresholdPx = { 30f },
            expandThresholdPx = { 15f },
            isActive = { true }
        )

        state.suppressNextPostScroll()
        state.nestedScrollConnection.onPostScroll(
            consumed = Offset(0f, -60f),
            available = Offset.Zero,
            source = NestedScrollSource.SideEffect
        )
        assertFalse(state.collapsed)

        // 屏蔽仅作用于当次回调，后续活跃场景滚动正常生效
        state.nestedScrollConnection.onPostScroll(
            consumed = Offset(0f, -40f),
            available = Offset.Zero,
            source = NestedScrollSource.UserInput
        )
        assertTrue(state.collapsed)
    }

    @Test
    fun scrollingToAPositionByItselfDoesNotCollapse() {
        val state = MiniPlayerScrollVisibilityState(
            collapseThresholdPx = { 30f },
            expandThresholdPx = { 15f },
            isActive = { true }
        )
        val scrollDown = {
            state.nestedScrollConnection.onPostScroll(
                consumed = Offset(0f, -60f),
                available = Offset.Zero,
                source = NestedScrollSource.UserInput
            )
        }

        state.hold(true)
        scrollDown()
        assertFalse(state.collapsed)

        state.hold(false)
        scrollDown()
        assertTrue(state.collapsed)
    }
}
