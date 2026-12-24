package moe.ouom.neriplayer.core.mod

import android.content.Context
import android.media.AudioManager
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager
import moe.ouom.neriplayer.mod.broker.ModDevice
import moe.ouom.neriplayer.mod.broker.ModVolume
import moe.ouom.neriplayer.mod.haptic.ModHaptics
import moe.ouom.neriplayer.mod.haptic.ModVibration

/** 模组让手机震动、响一声、调音量的入口。调的是媒体音量，和音量键、播放页的音量条是同一个 */
internal class AppModDevice(context: Context, scope: CoroutineScope) : ModDevice {
    private val haptics = ModHapticPlayer(context, scope)
    private val sounds = ModSoundPlayer()
    private val audio by lazy { context.getSystemService(AudioManager::class.java) }

    override fun vibrate(vibration: ModVibration): Boolean = haptics.play(vibration)

    override fun haptics(): ModHaptics = haptics.support()

    override fun sound(sound: ByteArray, volume: Float): Boolean {
        if (audio.getStreamVolume(AudioManager.STREAM_SYSTEM) == 0) return false
        sounds.play(sound, volume)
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
}
