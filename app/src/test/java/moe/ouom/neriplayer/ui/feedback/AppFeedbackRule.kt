package moe.ouom.neriplayer.ui.feedback

import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.rules.ExternalResource
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast

/** 让提示条在测试里显示出来。要包在 createComposeRule 外面，它打开的界面才算在前台 */
class AppFeedbackRule : ExternalResource() {
    override fun before() {
        AppFeedback.initialize(ApplicationProvider.getApplicationContext<Application>())
        // AppFeedback 按时间去重，而 Robolectric 每个用例都会重置时钟
        AppFeedback.clearToastDedupForTest()
    }
}

/** 应用在前台时气泡提示有自己的样式，文字在它里面的 TextView 上 */
@Suppress("DEPRECATION")
fun latestToast(): String? {
    ShadowLooper.idleMainLooper()
    return ShadowToast.getLatestToast()?.view?.let(::textIn)
}

private fun textIn(view: View): String? = when (view) {
    is TextView -> view.text.toString()
    is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { textIn(view.getChildAt(it)) }
    else -> null
}
