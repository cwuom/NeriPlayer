package moe.ouom.neriplayer.core.player.lyrics.floating.island

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import kotlin.math.hypot

private const val VELOCITY_UNITS_MS = 1000

/** 窗口会跟着手指移动，位移和速度都按屏幕坐标算 */
internal class SideLyricsIslandTouchListener(
    private val touchSlopPx: Float,
    private val callbacks: Callbacks
) : View.OnTouchListener {
    interface Callbacks {
        fun onDragStart()
        fun onDrag(deltaX: Float, deltaY: Float)
        fun onDragEnd(velocityX: Float)
        fun onDragCancel()
    }

    private var velocityTracker: VelocityTracker? = null
    private var downX = 0f
    private var downY = 0f
    private var dragging = false

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouch(view: View, event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> begin(event)
            MotionEvent.ACTION_MOVE -> move(event)
            MotionEvent.ACTION_UP -> release(view, event)
            MotionEvent.ACTION_CANCEL -> cancel()
        }
        return true
    }

    fun cancel() {
        val wasDragging = dragging
        reset()
        if (wasDragging) callbacks.onDragCancel()
    }

    private fun begin(event: MotionEvent) {
        reset()
        downX = event.rawX
        downY = event.rawY
        velocityTracker = VelocityTracker.obtain()
        track(event)
    }

    private fun move(event: MotionEvent) {
        track(event)
        val deltaX = event.rawX - downX
        val deltaY = event.rawY - downY
        if (!dragging) {
            if (hypot(deltaX, deltaY) <= touchSlopPx) return
            dragging = true
            callbacks.onDragStart()
        }
        callbacks.onDrag(deltaX, deltaY)
    }

    private fun release(view: View, event: MotionEvent) {
        track(event)
        val wasDragging = dragging
        val velocityX = velocityTracker?.run {
            computeCurrentVelocity(VELOCITY_UNITS_MS)
            xVelocity
        } ?: 0f
        reset()
        if (wasDragging) callbacks.onDragEnd(velocityX) else view.performClick()
    }

    private fun track(event: MotionEvent) {
        val screenEvent = MotionEvent.obtain(event)
        screenEvent.setLocation(event.rawX, event.rawY)
        velocityTracker?.addMovement(screenEvent)
        screenEvent.recycle()
    }

    private fun reset() {
        dragging = false
        velocityTracker?.recycle()
        velocityTracker = null
    }
}
