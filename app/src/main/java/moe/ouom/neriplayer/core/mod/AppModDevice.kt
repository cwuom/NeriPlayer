package moe.ouom.neriplayer.core.mod

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import java.io.IOException
import moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager
import moe.ouom.neriplayer.mod.broker.ModDevice
import moe.ouom.neriplayer.mod.broker.ModVibration
import moe.ouom.neriplayer.mod.broker.ModVolume
import moe.ouom.neriplayer.ui.haptic.HapticFeedbackEffect
import moe.ouom.neriplayer.ui.haptic.createVibrationEffect
import moe.ouom.neriplayer.ui.haptic.hapticFeedbackEnabled

/** 模组让手机震动、调音量的入口。调的是媒体音量，和音量键、播放页的音量条是同一个 */
internal class AppModDevice(private val context: Context) : ModDevice {
    private val audio by lazy { context.getSystemService(AudioManager::class.java) }

    /** 按触摸反馈来震，用户在系统里关掉了触摸震动时由系统拦下 */
    override fun vibrate(vibration: ModVibration): Boolean {
        val vibrator = context.getSystemService(Vibrator::class.java)?.takeIf { hapticFeedbackEnabled && it.hasVibrator() } ?: return false
        val effect = when (vibration) {
            is ModVibration.Preset -> createVibrationEffect(vibrator, effects.getValue(vibration))
            is ModVibration.Pattern -> VibrationEffect.createWaveform(longArrayOf(0L) + vibration.millis, NO_REPEAT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            vibrator.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH))
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).build())
        }
        return true
    }

    override fun volume(): ModVolume {
        requireLocal()
        return ModVolume(audio.getStreamVolume(AudioManager.STREAM_MUSIC), audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC))
    }

    override fun setVolume(level: Int) {
        requireLocal()
        val lowest = audio.getStreamMinVolume(AudioManager.STREAM_MUSIC)
        try {
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, level.coerceAtLeast(lowest), 0)
        } catch (error: SecurityException) {
            throw IOException("the system does not allow changing the volume now", error)
        }
    }

    /** 投屏时手机自己的音量不起作用，与其悄悄改一个听不到的数，不如说清楚 */
    private fun requireLocal() {
        if (DlnaCastManager.isCastingActive()) throw IOException("the music is playing on another device, its volume cannot be changed from a mod")
    }

    private companion object {
        const val NO_REPEAT = -1
        val effects = mapOf(
            ModVibration.Preset.Tick to HapticFeedbackEffect.Tick, ModVibration.Preset.Click to HapticFeedbackEffect.Click,
            ModVibration.Preset.Confirm to HapticFeedbackEffect.Confirm, ModVibration.Preset.Heavy to HapticFeedbackEffect.Heavy
        )
    }
}
