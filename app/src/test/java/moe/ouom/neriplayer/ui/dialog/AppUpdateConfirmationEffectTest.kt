package moe.ouom.neriplayer.ui.dialog

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.res.Configuration
import android.util.AndroidRuntimeException
import android.view.ContextThemeWrapper
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.core.update.AppUpdateConfirmation
import moe.ouom.neriplayer.ui.AppBigScreenState
import moe.ouom.neriplayer.ui.car.drive.CarDriveMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

@RunWith(AndroidJUnit4::class)
class AppUpdateConfirmationEffectTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val activity: ComponentActivity get() = composeRule.activity
    private val consumed = mutableListOf<Intent>()
    private var unavailable = 0

    // 与一加密度修正和应用语言覆盖相同：外层不是 Activity，底层是 createConfigurationContext 的 ContextImpl
    private fun configurationContext(): Context =
        ContextThemeWrapper(activity.createConfigurationContext(Configuration()), 0)

    private fun confirmIntent() = Intent(CONFIRM_INSTALL_ACTION)

    private fun consumeSession(intent: Intent): AppUpdateConfirmation {
        consumed += intent
        return AppUpdateConfirmation.Session
    }

    private fun setEffect(
        confirmation: Intent?,
        context: Context,
        hostActivity: Activity?,
        isResumed: Boolean = true
    ) {
        composeRule.setContent {
            CompositionLocalProvider(LocalContext provides context, LocalActivity provides hostActivity) {
                AppUpdateConfirmationEffect(
                    confirmation = confirmation,
                    isResumed = isResumed,
                    onConsumed = ::consumeSession,
                    onApkResult = { error("unexpected APK result") },
                    onUnavailable = { unavailable++ }
                )
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun `configuration context alone cannot start the confirmation`() {
        // 线上崩溃的前提：直接从这种 Context 启动会抛 AndroidRuntimeException
        assertThrows(AndroidRuntimeException::class.java) {
            configurationContext().startActivity(confirmIntent())
        }
    }

    @Test
    fun `confirmation launches from the host activity when LocalContext is a configuration context`() {
        val intent = confirmIntent()

        setEffect(intent, configurationContext(), hostActivity = activity)

        val started = shadowOf(activity).nextStartedActivity
        assertSame(intent, started)
        assertEquals(0, started.flags and Intent.FLAG_ACTIVITY_NEW_TASK)
        assertEquals(listOf(intent), consumed)
        assertEquals(0, unavailable)
    }

    @Test
    fun `without a host activity the confirmation starts in a new task`() {
        val context = configurationContext()
        val intent = confirmIntent()

        setEffect(intent, context, hostActivity = null)

        val started = shadowOf(activity.application).nextStartedActivity
        assertEquals(CONFIRM_INSTALL_ACTION, started.action)
        assertTrue(started.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertEquals(0, intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK)
        assertEquals(0, unavailable)
    }

    @Test
    fun `confirmation that no activity can show is reported instead of crashing`() {
        val context = object : ContextWrapper(configurationContext()) {
            override fun startActivity(intent: Intent) = throw ActivityNotFoundException("no installer")
        }

        setEffect(confirmIntent(), context, hostActivity = null)

        assertEquals(1, consumed.size)
        assertEquals(1, unavailable)
    }

    @Test
    fun `a saved driving choice defers offers and a pending install until resumed outside driving`() {
        val drive = CarDriveMode(chosen = true) {}
        val intent = confirmIntent()
        var pending by mutableStateOf<Intent?>(intent)
        var resumed by mutableStateOf(true)
        var offerVisible = false
        composeRule.setContent {
            CompositionLocalProvider(LocalPromptsHeldBack provides AppBigScreenState(drive).holdsPrompts) {
                offerVisible = appUpdatePresentationAllowed(resumed)
                AppUpdateConfirmationEffect(
                    confirmation = pending,
                    isResumed = resumed,
                    onConsumed = {
                        pending = null
                        consumeSession(it)
                    },
                    onApkResult = { error("unexpected APK result") },
                    onUnavailable = { unavailable++ }
                )
            }
        }
        composeRule.runOnIdle {
            assertTrue(!offerVisible && consumed.isEmpty())
            assertNull(shadowOf(activity).nextStartedActivity)
            resumed = false
            drive.leave()
        }
        composeRule.runOnIdle {
            assertTrue(!offerVisible && consumed.isEmpty())
            resumed = true
        }
        composeRule.runOnIdle {
            assertTrue(offerVisible)
            assertSame(intent, shadowOf(activity).nextStartedActivity)
            drive.enter()
        }
        val downloaded = confirmIntent()
        composeRule.runOnIdle { pending = downloaded }
        composeRule.runOnIdle {
            assertNull(shadowOf(activity).nextStartedActivity)
            assertEquals(listOf(intent), consumed)
            drive.leave()
        }
        composeRule.runOnIdle {
            assertSame(downloaded, shadowOf(activity).nextStartedActivity)
            drive.enter()
        }
        composeRule.runOnIdle { drive.leave() }
        composeRule.runOnIdle {
            assertNull(shadowOf(activity).nextStartedActivity)
            assertEquals(listOf(intent, downloaded), consumed)
            assertEquals(0, unavailable)
        }
    }

    @Test
    fun `confirmation waits until the host is resumed`() {
        var resumed by mutableStateOf(false)
        val intent = confirmIntent()
        composeRule.setContent {
            CompositionLocalProvider(LocalActivity provides activity) {
                AppUpdateConfirmationEffect(
                    confirmation = intent,
                    isResumed = resumed,
                    onConsumed = ::consumeSession,
                    onApkResult = { error("unexpected APK result") },
                    onUnavailable = { unavailable++ }
                )
            }
        }
        composeRule.waitForIdle()
        assertTrue(consumed.isEmpty())
        assertNull(shadowOf(activity).nextStartedActivity)

        composeRule.runOnIdle { resumed = true }
        composeRule.waitForIdle()

        assertSame(intent, shadowOf(activity).nextStartedActivity)
        assertEquals(listOf(intent), consumed)
    }

    @Test
    fun `APK retry reports cancellation and does not reopen a consumed request`() {
        val intent = Intent(Intent.ACTION_VIEW)
        var resumed by mutableStateOf(true)
        val results = mutableListOf<Boolean>()
        composeRule.setContent {
            AppUpdateConfirmationEffect(
                confirmation = intent,
                isResumed = resumed,
                onConsumed = {
                    if (it in consumed) null else {
                        consumed += it
                        AppUpdateConfirmation.Apk
                    }
                },
                onApkResult = { results += it },
                onUnavailable = { unavailable++ }
            )
        }
        composeRule.waitForIdle()
        val host = shadowOf(activity)
        assertSame(intent, host.nextStartedActivityForResult.intent)
        composeRule.runOnIdle {
            resumed = false
            host.receiveResult(intent, Activity.RESULT_CANCELED, null)
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle { resumed = true }
        composeRule.waitForIdle()
        assertEquals(listOf(false), results)
        assertNull(host.nextStartedActivityForResult)
        assertEquals(0, unavailable)
    }

    @Test
    fun `no pending confirmation starts nothing`() {
        setEffect(null, configurationContext(), hostActivity = activity)

        assertNull(shadowOf(activity).nextStartedActivity)
        assertTrue(consumed.isEmpty())
        assertEquals(0, unavailable)
    }

    private companion object {
        // PackageInstaller 待确认回调里的系统 Intent action
        const val CONFIRM_INSTALL_ACTION = "android.content.pm.action.CONFIRM_INSTALL"
    }
}
