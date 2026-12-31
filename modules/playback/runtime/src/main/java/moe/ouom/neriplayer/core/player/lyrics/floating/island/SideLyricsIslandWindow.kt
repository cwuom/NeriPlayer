package moe.ouom.neriplayer.core.player.lyrics.floating.island

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.PathInterpolator
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFallback
import moe.ouom.neriplayer.core.player.lyrics.floating.LyricClock
import moe.ouom.neriplayer.data.model.settings.lyrics.FloatingLyricsSideIsland
import java.util.function.Consumer
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

private const val TAG = "SideLyricsIsland"
private const val TRANSITION_MS = 320L
private const val FADE_IN_MS = 200L
private const val MAX_HEIGHT_FRACTION = 0.6f
private const val VERTICAL_SAFE_MARGIN_DP = 8f
private const val LEGACY_BAR_INSET_DP = 28f
private const val COLLAPSE_DISTANCE_DP = 12f
private const val EXPAND_DISTANCE_DP = 14f
private const val FLING_VELOCITY_DP = 320f
private const val HANDLE_MAX_PULL_DP = 28f
private const val HANDLE_PULL_RATIO = 0.6f

internal class SideLyricsIslandWindow(
    private val context: Context,
    private val windowManager: WindowManager,
    private val onStateChanged: (FloatingLyricsSideIsland) -> Unit
) {
    private var density = context.resources.displayMetrics.density
    private var view: SideLyricsIslandView? = null
    private var params: WindowManager.LayoutParams? = null
    private var touchListener: SideLyricsIslandTouchListener? = null
    private var animator: ValueAnimator? = null
    private var state = FloatingLyricsSideIsland()
    private var line = SideIslandLine()
    private var clock = LyricClock()
    private var coverColor: Int? = null
    private var colors = sideIslandColors(null, SideIslandMaterial.Solid)
    private var colorAnimator: ValueAnimator? = null
    private var dragging = false
    private var added = false
    private var appliedGravity = Gravity.NO_GRAVITY
    private val folded: Boolean get() = state.collapsed || line.text.isEmpty()
    private var blurListener: Consumer<Boolean>? = null

    val isAttached: Boolean
        get() = view != null

    fun show(nextLine: SideIslandLine, nextState: FloatingLyricsSideIsland): Boolean {
        if (view == null) {
            line = nextLine
            return attach(nextState)
        }
        if (nextLine == line && nextState == state) return true
        line = nextLine
        if (dragging) return true
        state = nextState
        applyEdge()
        settle(animate = true)
        return true
    }

    fun hide() {
        val current = view ?: return
        stopWatchingBlur()
        animator?.cancel()
        animator = null
        colorAnimator?.cancel()
        colorAnimator = null
        dragging = false
        added = false
        view = null
        params = null
        touchListener = null
        runCatching { windowManager.removeView(current) }.logFallback(TAG) { "remove side lyrics island failed" }
    }

    fun setPausedHidden(hidden: Boolean) {
        val island = view ?: return
        val layoutParams = params ?: return
        val visibility = if (hidden) View.INVISIBLE else View.VISIBLE
        if (island.visibility != visibility) island.visibility = visibility
        val flags = if (hidden) {
            layoutParams.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        } else {
            layoutParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        }
        if (layoutParams.flags != flags) {
            layoutParams.flags = flags
            if (added) {
                runCatching { windowManager.updateViewLayout(island, layoutParams) }
                    .logFallback(TAG) { "toggle side lyrics island pause visibility failed" }
            }
        }
    }

    fun setClock(next: LyricClock) {
        clock = next
        view?.clock = next
    }

    fun setCoverColor(color: Int?) {
        coverColor = color
        updateColors(animate = true)
    }

    private fun updateColors(animate: Boolean) {
        val next = sideIslandColors(coverColor, resolveMaterial())
        if (next == colors) return
        colors = next
        val island = view ?: return
        colorAnimator?.cancel()
        val start = island.colors
        if (!animate) {
            island.colors = next
            return
        }
        colorAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = TRANSITION_MS
            addUpdateListener { island.colors = blendSideIslandColors(start, next, it.animatedValue as Float) }
            start()
        }
    }

    fun onConfigurationChanged() {
        density = context.resources.displayMetrics.density
        val island = view ?: return
        touchListener?.cancel()
        island.refreshMetrics()
        settle(animate = false)
        updateColors(animate = true)
    }

    /** 省电模式等情况下系统会关掉模糊，没有模糊的半透明会和背景混在一起，这时退回实底 */
    private fun resolveMaterial(): SideIslandMaterial {
        val blurred = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            view?.canBlur == true && windowManager.isCrossWindowBlurEnabled
        if (!blurred) return SideIslandMaterial.Solid
        val nightMode = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return if (nightMode == Configuration.UI_MODE_NIGHT_YES) {
            SideIslandMaterial.DarkGlass
        } else {
            SideIslandMaterial.LightGlass
        }
    }

    private fun watchBlur() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || blurListener != null) return
        val listener = Consumer<Boolean> { updateColors(animate = true) }
        blurListener = listener
        windowManager.addCrossWindowBlurEnabledListener(context.mainExecutor, listener)
    }

    private fun stopWatchingBlur() {
        val listener = blurListener ?: return
        blurListener = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            windowManager.removeCrossWindowBlurEnabledListener(listener)
        }
    }

    private fun attach(nextState: FloatingLyricsSideIsland): Boolean {
        state = nextState
        val island = SideLyricsIslandView(context, onBlurReady = { updateColors(animate = false) })
        val layoutParams = buildLayoutParams()
        view = island
        params = layoutParams
        island.colors = colors
        island.clock = clock
        applyEdge()
        settle(animate = false)
        val listener = SideLyricsIslandTouchListener(
            touchSlopPx = ViewConfiguration.get(context).scaledTouchSlop.toFloat(),
            callbacks = IslandDrag()
        )
        touchListener = listener
        island.setOnTouchListener(listener)
        island.setOnClickListener { if (state.collapsed) changeState(state.copy(collapsed = false)) }
        island.alpha = 0f
        added = runCatching { windowManager.addView(island, layoutParams) }
            .logFallback(TAG) { "side lyrics island could not be added" }
            .isSuccess
        if (!added) {
            view = null
            params = null
            touchListener = null
            return false
        }
        watchBlur()
        island.animate().alpha(1f).setDuration(FADE_IN_MS).start()
        NPLogger.d(TAG, "side lyrics island shown: right=${state.onRightEdge}, collapsed=${state.collapsed}")
        return true
    }

    private fun buildLayoutParams(): WindowManager.LayoutParams = WindowManager.LayoutParams(
        1,
        1,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT
    ).apply {
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            fitInsetsTypes = 0
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) setCanPlayMoveAnimation(false)
    }

    private fun changeState(next: FloatingLyricsSideIsland) {
        if (next != state) {
            state = next
            onStateChanged(next)
        }
        applyEdge()
        settle(animate = true)
    }

    @SuppressLint("RtlHardcoded")
    private fun applyEdge() {
        view?.onRightEdge = state.onRightEdge
        params?.gravity = Gravity.TOP or if (state.onRightEdge) Gravity.RIGHT else Gravity.LEFT
    }

    private fun settle(animate: Boolean) {
        val island = view ?: return
        val area = resolveArea()
        if (line.text.isNotEmpty()) island.setLine(line, (area.bottom - area.top) * MAX_HEIGHT_FRACTION)
        val target = targetFrame(island, area)
        animator?.cancel()
        animator = null
        val start = island.frame
        if (!animate || (start == target && island.textProgress >= 1f) || start.looksLikeSameHandle(target)) {
            island.textProgress = 1f
            applyFrame(target, windowWidth(island, target), windowHeight(island, target))
            return
        }
        val startTextProgress = island.textProgress
        val width = max(windowWidth(island, start), windowWidth(island, target))
        val height = max(windowHeight(island, start), windowHeight(island, target))
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = TRANSITION_MS
            interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
            addUpdateListener { animation ->
                val fraction = animation.animatedValue as Float
                island.textProgress = lerp(startTextProgress, 1f, fraction)
                applyFrame(start.towards(target, fraction), width, height)
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false

                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (cancelled) return
                    animator = null
                    applyFrame(target, windowWidth(island, target), windowHeight(island, target))
                }
            })
            start()
        }
    }

    /** 折叠时只剩一条细线，换歌词什么都看不出来，不用跑一遍过渡 */
    private fun SideIslandFrame.looksLikeSameHandle(target: SideIslandFrame): Boolean =
        expansion <= 0f && target.expansion <= 0f && top == target.top && edgeOffset == target.edgeOffset

    private fun targetFrame(island: SideLyricsIslandView, area: SideIslandArea): SideIslandFrame {
        val frame = SideIslandFrame(
            expansion = if (folded) 0f else 1f,
            width = island.islandWidth(),
            height = island.islandHeight(),
            edgeOffset = area.edgeInset(state.onRightEdge).toFloat(),
            top = 0f
        )
        val top = sideIslandTop(state.positionY, area, island.handleWindowHeight, windowHeight(island, frame))
        return frame.copy(top = top.toFloat())
    }

    private fun applyFrame(frame: SideIslandFrame, width: Int, height: Int) {
        val island = view ?: return
        val layoutParams = params ?: return
        island.frame = frame
        val x = frame.edgeOffset.roundToInt()
        val y = frame.top.roundToInt()
        val moved = layoutParams.x != x || layoutParams.y != y || layoutParams.gravity != appliedGravity
        val resized = layoutParams.width != width || layoutParams.height != height
        appliedGravity = layoutParams.gravity
        layoutParams.x = x
        layoutParams.y = y
        layoutParams.width = width
        layoutParams.height = height
        if ((moved || resized) && added) {
            runCatching { windowManager.updateViewLayout(island, layoutParams) }
                .logFallback(TAG) { "move side lyrics island failed" }
        }
    }

    private fun windowWidth(island: SideLyricsIslandView, frame: SideIslandFrame): Int =
        if (frame.expansion <= 0f) {
            island.handleWindowWidth
        } else {
            max(island.handleWindowWidth, ceil(frame.width + island.marginPx + island.shadowRoomPx).toInt())
        }

    private fun windowHeight(island: SideLyricsIslandView, frame: SideIslandFrame): Int =
        if (frame.expansion <= 0f) {
            island.handleWindowHeight
        } else {
            ceil(frame.height + 2 * island.shadowRoomPx).toInt()
        }

    private fun resolveArea(): SideIslandArea {
        val margin = (VERTICAL_SAFE_MARGIN_DP * density).roundToInt()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            val metrics = context.resources.displayMetrics
            val barInset = (LEGACY_BAR_INSET_DP * density).roundToInt()
            return SideIslandArea(metrics.widthPixels, barInset + margin, metrics.heightPixels - margin)
        }
        val metrics = windowManager.currentWindowMetrics
        val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
        )
        return SideIslandArea(
            screenWidth = metrics.bounds.width(),
            top = insets.top + margin,
            bottom = metrics.bounds.height() - insets.bottom - margin,
            leftInset = insets.left,
            rightInset = insets.right
        )
    }

    private inner class IslandDrag : SideLyricsIslandTouchListener.Callbacks {
        private var area = SideIslandArea(0, 0, 0)
        private var startFrame = SideIslandFrame(0f, 0f, 0f, 0f, 0f)
        private var pullsHandle = false

        override fun onDragStart() {
            val island = view ?: return
            animator?.cancel()
            animator = null
            dragging = true
            pullsHandle = folded
            area = resolveArea()
            island.textProgress = 1f
            val current = island.frame
            startFrame = targetFrame(island, area).copy(edgeOffset = current.edgeOffset, top = current.top)
        }

        override fun onDrag(deltaX: Float, deltaY: Float) {
            val island = view ?: return
            val inward = if (state.onRightEdge) -deltaX else deltaX
            val offset = if (pullsHandle) {
                startFrame.edgeOffset + (inward * HANDLE_PULL_RATIO).coerceIn(0f, HANDLE_MAX_PULL_DP * density)
            } else {
                startFrame.edgeOffset + inward
            }
            val height = windowHeight(island, startFrame)
            val top = clampSideIslandTop((startFrame.top + deltaY).roundToInt(), area, height)
            applyFrame(
                startFrame.copy(edgeOffset = offset, top = top.toFloat()),
                windowWidth(island, startFrame),
                height
            )
        }

        override fun onDragEnd(velocityX: Float) {
            val island = view ?: return
            dragging = false
            val frame = island.frame
            val positionY = if (abs(frame.top - startFrame.top) < 1f) {
                state.positionY
            } else {
                sideIslandPositionY(frame.top.roundToInt(), area, island.handleWindowHeight)
            }
            if (pullsHandle) {
                val pulled = frame.edgeOffset - startFrame.edgeOffset
                val expand = pulled >= EXPAND_DISTANCE_DP * density * HANDLE_PULL_RATIO
                changeState(state.copy(positionY = positionY, collapsed = state.collapsed && !expand))
                return
            }
            releaseIsland(island, frame, positionY, velocityX)
        }

        private fun releaseIsland(
            island: SideLyricsIslandView,
            frame: SideIslandFrame,
            positionY: Float,
            velocityX: Float
        ) {
            val opposite = mirroredSideIslandOffset(frame.edgeOffset, area.screenWidth, frame.width, island.marginPx)
            val release = resolveSideIslandRelease(
                onRightEdge = state.onRightEdge,
                edgeOffset = frame.edgeOffset - area.edgeInset(state.onRightEdge),
                oppositeOffset = opposite - area.edgeInset(!state.onRightEdge),
                outwardVelocity = if (state.onRightEdge) velocityX else -velocityX,
                collapseDistance = COLLAPSE_DISTANCE_DP * density,
                flingVelocity = FLING_VELOCITY_DP * density
            )
            if (release.onRightEdge != state.onRightEdge) island.frame = frame.copy(edgeOffset = opposite)
            changeState(
                state.copy(onRightEdge = release.onRightEdge, positionY = positionY, collapsed = release.collapsed)
            )
        }

        override fun onDragCancel() {
            dragging = false
            settle(animate = true)
        }
    }
}

private fun SideIslandFrame.towards(target: SideIslandFrame, fraction: Float) = SideIslandFrame(
    expansion = lerp(expansion, target.expansion, fraction),
    width = lerp(width, target.width, fraction),
    height = lerp(height, target.height, fraction),
    edgeOffset = lerp(edgeOffset, target.edgeOffset, fraction),
    top = lerp(top, target.top, fraction)
)
