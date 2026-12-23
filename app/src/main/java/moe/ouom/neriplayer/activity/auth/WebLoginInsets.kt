package moe.ouom.neriplayer.activity.auth

import android.view.View
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.children
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import com.google.android.material.appbar.AppBarLayout

/** 登录网页要留在键盘和导航栏上方；WebView 不理会自身内边距，只能用外边距让出底部 */
internal fun installWebLoginInsets(root: View, appBar: AppBarLayout, webView: View) {
    // 标题栏默认可以随内容滚走，网页会因此多出一个标题栏的高度，而 WebView 不会带着它滚，底部就被切掉
    appBar.children.forEach { bar -> bar.updateLayoutParams<AppBarLayout.LayoutParams> { scrollFlags = 0 } }
    ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
        val covered = WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.ime()
        // 横屏时三键导航栏和挖孔在左右两侧
        val sides = insets.getInsets(WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.displayCutout())
        appBar.updatePadding(
            left = sides.left,
            top = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top,
            right = sides.right
        )
        webView.updateLayoutParams<ViewGroup.MarginLayoutParams> {
            leftMargin = sides.left
            rightMargin = sides.right
            bottomMargin = insets.getInsets(covered).bottom
        }
        insets
    }
}
