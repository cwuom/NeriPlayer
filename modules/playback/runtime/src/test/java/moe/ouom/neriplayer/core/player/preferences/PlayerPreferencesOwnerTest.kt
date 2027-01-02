package moe.ouom.neriplayer.core.player.preferences

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricSourcePreference
import moe.ouom.neriplayer.data.model.settings.usb.UsbExclusivePreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerPreferencesOwnerTest {
    private val owner = PlayerPreferencesOwner()

    @Test
    fun `defaults match the values the player starts with before settings load`() {
        assertEquals(
            PlaybackQualityPreferences(
                mobileDataFollowDefaultAudioQuality = true,
                mobileDataNeteaseAudioQuality = "standard",
                mobileDataYouTubeAudioQuality = "low",
                mobileDataBiliAudioQuality = "low",
                neteaseAutoSourceSwitchEnabled = false,
                neteaseLocalSourceFallbackEnabled = false
            ),
            owner.quality
        )
        assertEquals(
            LyricSourcePreferences(
                amllLyricsEnabled = false,
                preferWordTimedLyrics = true,
                defaultLyricSource = LyricSourcePreference.Automatic,
                biliCcSubtitleLyricsEnabled = true,
                biliCcSubtitleLanguage = "",
                biliCcSubtitleAiOnlyEnabled = true
            ),
            owner.lyricSource
        )
        assertEquals(
            LyricOutputPreferences(
                lyriconEnabled = false,
                statusBarLyricsEnable = false,
                externalBluetoothLyricsEnabled = false,
                externalBluetoothTranslationEnabled = false,
                dynamicIslandLyricsEnabled = false,
                xiaomiSuperIslandLyricEnabled = false,
                liveUpdateLyricEnabled = false,
                floatingLyricsEnabled = false,
                floatingLyricsShowTranslation = true
            ),
            owner.lyricOutput
        )
        assertEquals(
            PlaybackBehaviorPreferences(
                biliSkipSegmentPromptEnabled = false,
                keepLastPlaybackProgressEnabled = true,
                rememberLongFormPlaybackProgressEnabled = true,
                keepPlaybackModeStateEnabled = true
            ),
            owner.behavior
        )
        assertEquals(
            AudioOutputPreferences(
                stopOnBluetoothDisconnectEnabled = true,
                usbExclusivePlaybackEnabled = false,
                usbExclusivePreferences = UsbExclusivePreferences(),
                usbExclusiveFloatingKeepAliveEnabled = false,
                allowMixedPlaybackEnabled = false,
                compatiblePlaybackEnabled = false,
                spatialAudioEnabled = false
            ),
            owner.output
        )
        assertFalse(owner.colorOsLockscreenLyricsEnabled)
        assertEquals(0L, owner.lyricsPreferenceRevisionFlow.value)
    }

    @Test
    fun `every update returns the snapshot it replaced and publishes the new one`() {
        val quality = owner.quality
        assertSame(quality, owner.updateQuality { it.copy(mobileDataBiliAudioQuality = "high") })
        assertEquals("high", owner.quality.mobileDataBiliAudioQuality)

        val lyricSource = owner.lyricSource
        assertSame(lyricSource, owner.updateLyricSource { it.copy(biliCcSubtitleLanguage = "ja") })
        assertEquals("ja", owner.lyricSource.biliCcSubtitleLanguage)

        val lyricOutput = owner.lyricOutput
        assertSame(lyricOutput, owner.updateLyricOutput { it.copy(lyriconEnabled = true) })
        assertTrue(owner.lyricOutput.lyriconEnabled)

        val behavior = owner.behavior
        assertSame(behavior, owner.updateBehavior { it.copy(keepPlaybackModeStateEnabled = false) })
        assertFalse(owner.behavior.keepPlaybackModeStateEnabled)

        val output = owner.output
        assertSame(output, owner.updateOutput { it.copy(usbExclusivePlaybackEnabled = true) })
        assertTrue(owner.output.usbExclusivePlaybackEnabled)
    }

    @Test
    fun `an unchanged write still reports the previous value so collectors can skip side effects`() {
        owner.updateBehavior { it.copy(keepLastPlaybackProgressEnabled = false) }

        val previous = owner.updateBehavior { it.copy(keepLastPlaybackProgressEnabled = false) }

        assertFalse("previous=$previous", previous.keepLastPlaybackProgressEnabled)
    }

    @Test
    fun `ColorOS switch value always mirrors its flow`() {
        owner.setColorOsLockscreenLyricsEnabled(true)
        assertTrue(owner.colorOsLockscreenLyricsEnabledFlow.value)
        assertTrue(owner.colorOsLockscreenLyricsEnabled)

        owner.setColorOsLockscreenLyricsEnabled(false)
        assertFalse(owner.colorOsLockscreenLyricsEnabledFlow.value)
        assertFalse(owner.colorOsLockscreenLyricsEnabled)
    }

    @Test
    fun `disabling live lyric surfaces only closes the vendor panels`() {
        owner.setColorOsLockscreenLyricsEnabled(true)
        owner.updateLyricOutput {
            it.copy(
                lyriconEnabled = true,
                statusBarLyricsEnable = true,
                xiaomiSuperIslandLyricEnabled = true,
                liveUpdateLyricEnabled = true
            )
        }

        owner.disableLiveLyricSurfaces()

        assertFalse(owner.colorOsLockscreenLyricsEnabledFlow.value)
        val outputs = owner.lyricOutput
        assertFalse("outputs=$outputs", outputs.xiaomiSuperIslandLyricEnabled || outputs.liveUpdateLyricEnabled)
        assertTrue("outputs=$outputs", outputs.lyriconEnabled && outputs.statusBarLyricsEnable)
    }

    @Test
    fun `release resets session lyric outputs and keeps lyricon and vendor panels for their own release`() {
        owner.setColorOsLockscreenLyricsEnabled(true)
        owner.updateLyricOutput {
            LyricOutputPreferences(
                lyriconEnabled = true,
                statusBarLyricsEnable = true,
                externalBluetoothLyricsEnabled = true,
                externalBluetoothTranslationEnabled = true,
                dynamicIslandLyricsEnabled = true,
                xiaomiSuperIslandLyricEnabled = true,
                liveUpdateLyricEnabled = true,
                floatingLyricsEnabled = true,
                floatingLyricsShowTranslation = false
            )
        }

        owner.resetLyricOutputsForRelease()

        assertEquals(
            LyricOutputPreferences(
                lyriconEnabled = true,
                statusBarLyricsEnable = false,
                externalBluetoothLyricsEnabled = false,
                externalBluetoothTranslationEnabled = false,
                dynamicIslandLyricsEnabled = false,
                xiaomiSuperIslandLyricEnabled = true,
                liveUpdateLyricEnabled = true,
                floatingLyricsEnabled = false,
                floatingLyricsShowTranslation = true
            ),
            owner.lyricOutput
        )
        assertTrue(owner.colorOsLockscreenLyricsEnabled)
    }

    @Test
    fun `lyrics preference revision advances by one per source change`() {
        owner.advanceLyricsPreferenceRevision()
        owner.advanceLyricsPreferenceRevision()

        assertEquals(2L, owner.lyricsPreferenceRevisionFlow.value)
    }

    @Test
    fun `concurrent collectors writing different fields of one topic do not lose updates`() {
        val writers = 4
        val rounds = 500
        val pool = Executors.newFixedThreadPool(writers)
        val start = CountDownLatch(1)
        try {
            repeat(writers) { writer ->
                pool.execute {
                    start.await()
                    repeat(rounds) { round ->
                        val enabled = round == rounds - 1
                        owner.updateLyricOutput {
                            when (writer) {
                                0 -> it.copy(externalBluetoothLyricsEnabled = enabled)
                                1 -> it.copy(externalBluetoothTranslationEnabled = enabled)
                                2 -> it.copy(dynamicIslandLyricsEnabled = enabled)
                                else -> it.copy(floatingLyricsEnabled = enabled)
                            }
                        }
                    }
                }
            }
            start.countDown()
        } finally {
            pool.shutdown()
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS))
        }

        val outputs = owner.lyricOutput
        assertTrue(
            "outputs=$outputs",
            outputs.externalBluetoothLyricsEnabled && outputs.externalBluetoothTranslationEnabled &&
                outputs.dynamicIslandLyricsEnabled && outputs.floatingLyricsEnabled
        )
    }
}
