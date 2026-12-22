package moe.ouom.neriplayer.activity.auth

import android.view.View
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding

/** 登录网页要留在键盘和导航栏上方；WebView 不理会自身内边距，只能用外边距让出底部 */
internal fun installWebLoginInsets(root: View, appBar: View, webView: View) {
    ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
        val covered = WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.ime()
        appBar.updatePadding(top = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top)
        webView.updateLayoutParams<ViewGroup.MarginLayoutParams> {
            bottomMargin = insets.getInsets(covered).bottom
        }
        insets
    }
}
