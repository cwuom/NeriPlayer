package moe.ouom.neriplayer.ui.feedback

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.rules.ExternalResource

/** 让提示条在测试里显示出来。要包在 createComposeRule 外面，它打开的界面才算在前台 */
class AppFeedbackRule : ExternalResource() {
    override fun before() {
        AppFeedback.initialize(ApplicationProvider.getApplicationContext<Application>())
        // AppFeedback 按时间去重，而 Robolectric 每个用例都会重置时钟
        AppFeedback.clearToastDedupForTest()
    }
}
