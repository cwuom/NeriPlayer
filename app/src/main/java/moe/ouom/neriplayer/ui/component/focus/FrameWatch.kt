package moe.ouom.neriplayer.ui.component.focus

import android.view.View
import android.view.ViewTreeObserver

/** 画面每次更新前叫一声 [onFrame]。视图可能连着内容一起换到另一个窗口，监听也跟着换过去 */
internal class FrameWatch(private val view: View, private val onFrame: () -> Unit) :
    View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener {
    fun start() {
        view.addOnAttachStateChangeListener(this)
        if (view.isAttachedToWindow) onViewAttachedToWindow(view)
    }

    fun stop() {
        view.removeOnAttachStateChangeListener(this)
        onViewDetachedFromWindow(view)
    }

    /** 正好在挂上窗口的途中开始监听时会来两次，先去掉再加才不会重复 */
    override fun onViewAttachedToWindow(v: View) = v.viewTreeObserver.run {
        removeOnPreDrawListener(this@FrameWatch)
        addOnPreDrawListener(this@FrameWatch)
    }

    override fun onViewDetachedFromWindow(v: View) = v.viewTreeObserver.removeOnPreDrawListener(this)

    override fun onPreDraw(): Boolean {
        onFrame()
        return true
    }
}
