package moe.ouom.neriplayer.activity.auth

import android.app.Application
import android.content.Context
import android.view.ContextThemeWrapper
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.appbar.MaterialToolbar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class WebLoginInsetsTest {
    private val context = ContextThemeWrapper(
        ApplicationProvider.getApplicationContext<Context>(),
        com.google.android.material.R.style.Theme_Material3_Light_NoActionBar
    )

    @Test
    fun `the page ends above the keyboard instead of running off the bottom of the window`() {
        val root = CoordinatorLayout(context)
        val appBar = AppBarLayout(context).apply { addView(MaterialToolbar(context).apply { title = "Login" }) }
        val page = View(context)
        root.addView(page, CoordinatorLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply {
            behavior = AppBarLayout.ScrollingViewBehavior()
        })
        root.addView(appBar, CoordinatorLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        installWebLoginInsets(root, appBar, page)

        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 24, 0, 0))
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, 300))
            .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 48, 0))
            .build()
        ViewCompat.dispatchApplyWindowInsets(root, insets)
        repeat(2) {
            root.measure(
                MeasureSpec.makeMeasureSpec(400, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(800, MeasureSpec.EXACTLY)
            )
            root.layout(0, 0, 400, 800)
        }

        assertTrue(appBar.height > 24)
        assertEquals(appBar.bottom, page.top)
        assertEquals(500, page.bottom)
        // 横屏的三键导航栏在右侧，网页和标题栏上的按钮都不能压在它下面
        assertEquals(352, page.right)
        assertEquals(48, appBar.paddingRight)
    }
}
