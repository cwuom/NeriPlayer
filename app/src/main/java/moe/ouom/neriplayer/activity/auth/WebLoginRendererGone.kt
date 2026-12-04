package moe.ouom.neriplayer.activity.auth

import android.app.Activity
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import android.widget.Toast
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.logging.NPLogger

/**
 * 渲染进程退出后这个 WebView 已经无法恢复，只能拆掉并关闭登录页
 * 不回传结果，调用方按取消处理，已保存的登录态保持不变
 */
internal fun Activity.closeLoginAfterRendererGone(
    webView: WebView,
    detail: RenderProcessGoneDetail,
    tag: String
) {
    NPLogger.w(tag, "Login WebView renderer gone didCrash=${detail.didCrash()}, closing login page")
    (webView.parent as? ViewGroup)?.removeView(webView)
    webView.destroy()
    if (isFinishing) return
    Toast.makeText(this, getString(CoreCommonR.string.web_login_renderer_gone), Toast.LENGTH_LONG).show()
    finish()
}
