package moe.ouom.neriplayer.core.mod

import android.app.Application
import android.os.VibrationEffect
import android.os.VibrationEffect.Composition
import android.os.Vibrator
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.mod.haptic.HapticFeel
import moe.ouom.neriplayer.mod.haptic.HapticPoint
import moe.ouom.neriplayer.mod.haptic.HapticReader
import moe.ouom.neriplayer.mod.haptic.HapticTouch
import moe.ouom.neriplayer.mod.haptic.ModVibration
import moe.ouom.neriplayer.ui.haptic.syncHapticFeedbackSetting
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [28, 31, 35, 36])
class ModHapticPlayerTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val vibrator = shadowOf(context.getSystemService(Vibrator::class.java))
    private val allPrimitives = (Composition.PRIMITIVE_CLICK..Composition.PRIMITIVE_LOW_TICK).toList()

    @Before
    fun setUp() {
        vibrator.setHasVibrator(true)
        vibrator.setHasAmplitudeControl(true)
    }

    @After
    fun tearDown() = syncHapticFeedbackSetting(true)

    private fun TestScope.player() = ModHapticPlayer(context, this)
    private fun TestScope.tunedPlayer(answer: Int) = ModHapticPlayer(context, this) { _, _ -> answer }
    private fun named(name: String) = HapticReader.read(JsonPrimitive(name))

    @Test
    fun itVibratesOnlyWhenTheUserLikesIt() = runTest {
        val player = player()
        assertTrue(player.play(ModVibration.Pattern(listOf(60L, 80L, 60L))))
        assertEquals(listOf(0L, 60L, 80L, 60L), vibrator.pattern.toList())
        syncHapticFeedbackSetting(false)
        assertFalse(player.play(named("click")))
        assertFalse(player.support().on)
        syncHapticFeedbackSetting(true)
        vibrator.setHasVibrator(false)
        assertFalse(player().play(named("click")))
        assertFalse(player().support().on)
    }

    @Test
    fun everyNameWorksOnEveryPhone() = runTest {
        for (strong in listOf(true, false)) {
            vibrator.setHasAmplitudeControl(strong)
            HapticReader.names.forEach { assertTrue(it, player().play(named(it))) }
            assertTrue(player().play(ModVibration.Curve(listOf(HapticPoint(1f, 0.2f, 200L), HapticPoint(0.5f, 1f, 10L)))))
            advanceUntilIdle()
            assertEquals(strong, player().support().strength)
        }
    }

    /** 调不了强弱的马达只有开和关，全是 0 的曲线不能变成全程用力震 */
    @Test
    fun aSilentCurveStaysSilentOnEveryMotor() {
        val on = VibrationEffect.DEFAULT_AMPLITUDE
        assertEquals(listOf(0, 0), ModHapticPlayer.levels(listOf(0f, 0f), adjustable = false).toList())
        assertEquals("on where it is strong", listOf(0, 0, on, on), ModHapticPlayer.levels(listOf(0f, 0.1f, 0.5f, 1f), adjustable = false).toList())
        assertEquals("a gentle one is still felt", listOf(on, on), ModHapticPlayer.levels(listOf(0.1f, 0.1f), adjustable = false).toList())
        assertEquals(listOf(0, 128, 255), ModHapticPlayer.levels(listOf(0f, 0.5f, 1f), adjustable = true).toList())
    }

    /** 能拼接的马达一次拿到整段，间隔由它自己掌握 */
    @Test
    @Config(sdk = [35])
    fun aMotorThatJoinsFeelsGetsTheWholeSequence() = runTest {
        vibrator.setSupportedPrimitives(allPrimitives)
        val player = player()
        player.play(named("charge"))
        val parts = vibrator.primitiveSegmentsInPrimitiveEffects.toString()
        assertEquals("one swell and one strike in $parts", 2, vibrator.primitiveSegmentsInPrimitiveEffects.size)
        assertEquals("every feel is real", HapticFeel.entries.toSet(), player.support().tuned)
        vibrator.setSupportedPrimitives(listOf(Composition.PRIMITIVE_CLICK))
        assertTrue(HapticFeel.Swell !in player.support().tuned)
    }

    /** 不能拼接的手机上，一段触感是厂家调过的几下连起来的。轻的那一下换成更轻的种类 */
    @Test
    @Config(sdk = [29])
    fun otherPhonesPlayOneAfterAnother() = runTest {
        val player = tunedPlayer(Vibrator.VIBRATION_EFFECT_SUPPORT_YES)
        player.play(ModVibration.Touches(listOf(HapticTouch(HapticFeel.Click, 0.5f), HapticTouch(HapticFeel.Heavy, 1f, 80L))))
        testScheduler.runCurrent()
        assertEquals(VibrationEffect.EFFECT_TICK, vibrator.effectId)
        advanceUntilIdle()
        assertEquals(VibrationEffect.EFFECT_HEAVY_CLICK, vibrator.effectId)
        assertTrue("the second one comes later", testScheduler.currentTime >= 90L)
    }

    @Test
    @Config(sdk = [35])
    fun aRareFeelNeedsAClearYes() = runTest {
        val common = setOf(HapticFeel.Tick, HapticFeel.Soft, HapticFeel.Click, HapticFeel.Heavy)
        assertEquals(common + HapticFeel.Thud, tunedPlayer(Vibrator.VIBRATION_EFFECT_SUPPORT_YES).support().tuned)
        assertEquals(common, tunedPlayer(Vibrator.VIBRATION_EFFECT_SUPPORT_UNKNOWN).support().tuned)
        assertEquals(emptySet<HapticFeel>(), tunedPlayer(Vibrator.VIBRATION_EFFECT_SUPPORT_NO).support().tuned)
    }

    @Test
    @Config(sdk = [29])
    fun aNewOneTakesOverAndSwitchingItOffStopsTheRest() = runTest {
        val player = tunedPlayer(Vibrator.VIBRATION_EFFECT_SUPPORT_YES)
        player.play(named("knock"))
        testScheduler.runCurrent()
        player.play(named("tick"))
        advanceUntilIdle()
        assertEquals("the knocking stopped", VibrationEffect.EFFECT_TICK, vibrator.effectId)
        player.play(ModVibration.Touches(listOf(HapticTouch(HapticFeel.Tick), HapticTouch(HapticFeel.Heavy, 1f, 200L))))
        testScheduler.runCurrent()
        syncHapticFeedbackSetting(false)
        advanceUntilIdle()
        assertEquals(VibrationEffect.EFFECT_TICK, vibrator.effectId)
    }

    /** 震了多少是照模组写的算的，实际震的不能更久 */
    @Test
    fun aCurveNeverLastsLongerThanWritten() {
        fun ended(vararg points: HapticPoint) = ModHapticPlayer.endingInSilence(points.toList(), shortest = 20L)
        val loud = HapticPoint(1f, 0.5f, 100L)
        assertEquals("the way back to silence comes out of the last point", listOf(loud, HapticPoint(0.4f, 0.2f, 60L), HapticPoint(0f, 0.2f, 20L)), ended(loud, HapticPoint(0.4f, 0.2f, 80L)))
        assertEquals("it is silent already", listOf(loud, HapticPoint(0f, 0.2f, 30L)), ended(loud, HapticPoint(0f, 0.2f, 30L)))
        assertNull("no room for the end", ended(HapticPoint(1f, 0.5f, 30L)))
        assertNull("shorter than the motor can do", ended(HapticPoint(1f, 0.5f, 10L), loud))
    }
}
