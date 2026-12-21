package moe.ouom.neriplayer.activity

import android.app.AlertDialog
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.startup.safemode.SafeModeManager
import moe.ouom.neriplayer.data.settings.SettingsRepository
import moe.ouom.neriplayer.data.settings.dataStore
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsKeys
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsRepository
import moe.ouom.neriplayer.testutil.UiFailureDiagnostics
import moe.ouom.neriplayer.testutil.assumeComposeHostAvailable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MainActivityNavigationBarVisibilityTest {
    @Test
    fun navigationPolicySurvivesDialogFocusResumeAndRecreation() = withOnboardingActivity { scenario, hidden ->
        var dialog: AlertDialog? = null
        try {
            scenario.onActivity { activity ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    activity.window.isNavigationBarContrastEnforced = true
                }
                dialog = AlertDialog.Builder(activity).setTitle("Navigation focus fixture")
                    .setPositiveButton("Close", null).create().also(AlertDialog::show)
            }
            awaitActivity("Dialog 应暂时取得窗口焦点", scenario) { !it.hasWindowFocus() }
        } finally {
            scenario.onActivity { dialog?.dismiss() }
        }
        awaitNavigationPolicy(scenario, hidden)
        scenario.moveToState(Lifecycle.State.CREATED)
        scenario.moveToState(Lifecycle.State.RESUMED)
        awaitNavigationPolicy(scenario, hidden)
        scenario.recreate()
        awaitNavigationPolicy(scenario, hidden)
    }

    @Test
    fun navigationTransparencySurvivesThemeConfigurationDispatch() = withOnboardingActivity { scenario, hidden ->
        scenario.onActivity { activity ->
            for (nightMode in listOf(Configuration.UI_MODE_NIGHT_YES, Configuration.UI_MODE_NIGHT_NO)) {
                val nextConfiguration = Configuration(activity.resources.configuration).apply {
                    uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or nightMode
                }
                activity.window.decorView.dispatchConfigurationChanged(nextConfiguration)
                assertWindowTransparency(activity)
            }
        }
        awaitNavigationPolicy(scenario, hidden)
    }

    @Test
    fun navigationPolicyReturnsAfterKeyboardDismissal() = withOnboardingActivity { scenario, hidden ->
        var editor: EditText? = null
        try {
            scenario.onActivity { activity ->
                val content = activity.findViewById<FrameLayout>(android.R.id.content)
                editor = EditText(activity).apply {
                    hint = "Navigation keyboard fixture"
                    setSingleLine()
                    content.addView(this, FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
                    ))
                    requestFocus()
                    WindowInsetsControllerCompat(activity.window, this).show(WindowInsetsCompat.Type.ime())
                }
            }
            awaitActivity("应打开真实 IME", scenario) { activity ->
                val imeVisible = ViewCompat.getRootWindowInsets(activity.window.decorView)
                    ?.isVisible(WindowInsetsCompat.Type.ime()) == true
                imeVisible && editor?.let { it.isFocused &&
                    activity.getSystemService(InputMethodManager::class.java).isActive(it) } == true
            }
            val draft = "123456"
            InstrumentationRegistry.getInstrumentation().sendStringSync(draft)
            awaitActivity("真实 IME 打开时编辑框应能接收输入", scenario) { activity ->
                editor?.text?.toString() == draft && ViewCompat.getRootWindowInsets(activity.window.decorView)
                    ?.isVisible(WindowInsetsCompat.Type.ime()) == true
            }
            // 请求显示导航栏，IME 期间控制权可能暂不属于 Activity，关闭后仍应恢复自身策略
            scenario.onActivity { activity ->
                WindowInsetsControllerCompat(activity.window, activity.window.decorView)
                    .show(WindowInsetsCompat.Type.navigationBars())
            }
            scenario.onActivity { activity ->
                WindowInsetsControllerCompat(activity.window, activity.window.decorView)
                    .hide(WindowInsetsCompat.Type.ime())
            }
            awaitActivity("IME 应关闭且编辑草稿应保留", scenario) { activity ->
                ViewCompat.getRootWindowInsets(activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == false &&
                    editor?.text?.toString() == draft && editor.isFocused
            }
            awaitNavigationPolicy(scenario, hidden)
        } finally {
            scenario.onActivity { activity ->
                editor?.clearFocus()
                WindowInsetsControllerCompat(activity.window, activity.window.decorView)
                    .hide(WindowInsetsCompat.Type.ime())
                editor?.let { (it.parent as? ViewGroup)?.removeView(it) }
            }
        }
    }

    private fun withOnboardingActivity(action: (ActivityScenario<MainActivity>, Boolean) -> Unit) {
        assumeComposeHostAvailable()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val settings = SettingsRepository(context)
        val autoSettings = AutoSettingsRepository(context)
        val navigationKey = AutoSettingsKeys.HIDE_TABLET_NAVIGATION_BAR
        val savedNavigation = runBlocking { context.dataStore.data.first()[navigationKey] }
        val savedDisclaimer = runBlocking { settings.disclaimerAcceptedFlow.filterNotNull().first() }
        val savedOnboarding = runBlocking { settings.startupOnboardingCompletedFlow.filterNotNull().first() }
        try {
            runBlocking {
                settings.setDisclaimerAccepted(true)
                settings.setStartupOnboardingCompleted(false)
                context.dataStore.edit { it.remove(navigationKey) }
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                UiFailureDiagnostics.onFailure("navigation-bar-policy") {
                    awaitNavigationPolicy(scenario, hidden = false)
                    action(scenario, false)

                    var canHide = false
                    scenario.onActivity { activity ->
                        val configuration = activity.resources.configuration
                        canHide = configuration.smallestScreenWidthDp >= 600 &&
                            configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
                            configuration.uiMode and Configuration.UI_MODE_TYPE_MASK != Configuration.UI_MODE_TYPE_CAR &&
                            !activity.packageManager.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE) &&
                            !SafeModeManager.shouldEnterSafeMode(activity)
                    }
                    if (canHide) {
                        runBlocking { autoSettings.setHideTabletNavigationBar(true) }
                        awaitNavigationPolicy(scenario, hidden = true)
                        action(scenario, true)
                        runBlocking { autoSettings.setHideTabletNavigationBar(false) }
                        awaitNavigationPolicy(scenario, hidden = false)
                    }
                }
            }
        } finally {
            runBlocking {
                context.dataStore.edit { prefs ->
                    if (savedNavigation == null) prefs.remove(navigationKey) else prefs[navigationKey] = savedNavigation
                }
                settings.setDisclaimerAccepted(savedDisclaimer)
                settings.setStartupOnboardingCompleted(savedOnboarding)
            }
        }
    }

    private fun awaitNavigationPolicy(scenario: ActivityScenario<MainActivity>, hidden: Boolean) {
        var state = "not sampled"
        awaitActivity("导航栏应遵循真实设备方向与模式", scenario, diagnostics = { state }) { activity ->
            val insets = ViewCompat.getRootWindowInsets(activity.window.decorView)
            val focused = activity.hasWindowFocus()
            val visible = insets?.isVisible(WindowInsetsCompat.Type.navigationBars())
            val configuration = activity.resources.configuration
            state = "expectedHidden=$hidden, focused=$focused, navigationVisible=$visible, " +
                "orientation=${configuration.orientation}, smallestWidthDp=${configuration.smallestScreenWidthDp}"
            focused && visible == !hidden
        }
        scenario.onActivity { activity ->
            assertWindowTransparency(activity)
            val insets = checkNotNull(ViewCompat.getRootWindowInsets(activity.window.decorView))
            assertTrue("状态栏应保留", insets.isVisible(WindowInsetsCompat.Type.statusBars()))
            val controller = WindowInsetsControllerCompat(activity.window, activity.window.decorView)
            assertEquals(WindowInsetsControllerCompat.BEHAVIOR_DEFAULT, controller.systemBarsBehavior)
            if (hidden) {
                assertEquals("隐藏导航栏不应继续占据布局边距", Insets.NONE,
                    insets.getInsets(WindowInsetsCompat.Type.navigationBars()))
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun assertWindowTransparency(activity: MainActivity) {
        assertEquals(Color.TRANSPARENT, activity.window.statusBarColor)
        assertEquals(Color.TRANSPARENT, activity.window.navigationBarColor)
        assertEquals(Color.TRANSPARENT, activity.window.navigationBarDividerColor)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            assertTrue("导航栏不能恢复系统对比度遮罩", !activity.window.isNavigationBarContrastEnforced)
            assertTrue("状态栏不能添加系统对比度遮罩", !activity.window.isStatusBarContrastEnforced)
        }
    }

    private fun awaitActivity(
        message: String,
        scenario: ActivityScenario<MainActivity>,
        diagnostics: () -> String = { "" },
        condition: (MainActivity) -> Boolean
    ) {
        val deadline = SystemClock.uptimeMillis() + 15_000L
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        while (SystemClock.uptimeMillis() < deadline) {
            val root = automation.rootInActiveWindow
            if (root?.packageName?.toString() == "android" &&
                root.findAccessibilityNodeInfosByViewId("android:id/immersive_cling_title")
                    .any { it.isVisibleToUser && it.packageName?.toString() == "android" }) {
                root.findAccessibilityNodeInfosByViewId("android:id/ok")
                    .singleOrNull { it.isVisibleToUser && it.isEnabled && it.isClickable &&
                        it.packageName?.toString() == "android" }
                    ?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            var ready = false
            scenario.onActivity { ready = condition(it) }
            if (ready) return
            SystemClock.sleep(25L)
        }
        assertTrue("$message ${diagnostics()}", false)
    }
}
