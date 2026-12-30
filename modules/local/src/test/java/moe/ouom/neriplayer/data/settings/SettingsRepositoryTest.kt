package moe.ouom.neriplayer.data.settings

import moe.ouom.neriplayer.data.model.settings.playback.NowPlayingStyle
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackToolbarItem
import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.settings.appearance.AdvancedBlurQuality
import moe.ouom.neriplayer.data.model.settings.lyrics.BluetoothMetadataMode
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricFontScaleTarget
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricFontScales
import moe.ouom.neriplayer.data.model.settings.playback.NowPlayingControlPlacement
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackControlLayoutPreferences
import moe.ouom.neriplayer.data.model.settings.playback.PlaybackControlSize
import moe.ouom.neriplayer.data.settings.generated.AutoSettingsRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import java.io.File

class SettingsRepositoryTest {
    @Test
    fun displayDefaultsAndFlowsUseTheSameDevicePolicy() {
        listOf(599, 600).forEach { width ->
            val expectedPlacement = if (width >= 600) {
                NowPlayingControlPlacement.BOTTOM_WITH_PROGRESS
            } else {
                NowPlayingControlPlacement.LOWER
            }
            val expectedScales = if (width >= 600) {
                LyricFontScales(1.25f, 1.15f, 1.25f, 1.15f)
            } else {
                LyricFontScales(1.0f, 1.0f, 1.0f, 1.0f)
            }

            withEmptyDisplaySettings(width) { context ->
                val repository = SettingsRepository(context)
                assertEquals(expectedPlacement, repository.defaultPlaybackControlLayoutPreferences.nowPlayingPlacement)
                assertEquals(expectedScales, repository.defaultLyricFontScales)
                assertEquals(
                    repository.defaultPlaybackControlLayoutPreferences,
                    repository.playbackControlLayoutPreferencesFlow.first()
                )
                assertEquals(repository.defaultLyricFontScales, repository.lyricFontScalesFlow.first())
            }
        }
    }

    @Test
    fun unfoldingAndFoldingInPlaceRefreshesDeviceDefaultsButKeepsSavedChoices() {
        withEmptyDisplaySettings(411) { context ->
            val repository = SettingsRepository(context)
            val placements = Channel<NowPlayingControlPlacement>(Channel.UNLIMITED)
            val scales = Channel<LyricFontScales>(Channel.UNLIMITED)
            coroutineScope {
                val collectors = listOf(
                    launch { repository.playbackControlLayoutPreferencesFlow.collect { placements.send(it.nowPlayingPlacement) } },
                    launch { repository.lyricFontScalesFlow.collect { scales.send(it) } }
                )
                assertEquals(NowPlayingControlPlacement.LOWER, placements.receive())
                assertEquals(LyricFontScales(1.0f, 1.0f, 1.0f, 1.0f), scales.receive())

                context.changeSmallestScreenWidth(674, registrations = 2)
                assertEquals(NowPlayingControlPlacement.BOTTOM_WITH_PROGRESS, placements.receive())
                assertEquals(LyricFontScales(1.25f, 1.15f, 1.25f, 1.15f), scales.receive())

                repository.setLyricFontScale(LyricFontScaleTarget.COVER_LYRIC, 0.8f)
                assertEquals(LyricFontScales(0.8f, 1.15f, 1.25f, 1.15f), scales.receive())

                context.changeSmallestScreenWidth(411, registrations = 2)
                assertEquals(NowPlayingControlPlacement.LOWER, placements.receive())
                assertEquals(LyricFontScales(0.8f, 1.0f, 1.0f, 1.0f), scales.receive())
                collectors.forEach { it.cancelAndJoin() }
            }
            val callbacks = ArgumentCaptor.forClass(ComponentCallbacks::class.java)
            verify(context, times(2)).unregisterComponentCallbacks(callbacks.capture())
        }
    }

    private fun Context.changeSmallestScreenWidth(smallestScreenWidthDp: Int, registrations: Int) {
        resources.configuration.smallestScreenWidthDp = smallestScreenWidthDp
        val callbacks = ArgumentCaptor.forClass(ComponentCallbacks::class.java)
        verify(this, times(registrations)).registerComponentCallbacks(callbacks.capture())
        callbacks.allValues.forEach { it.onConfigurationChanged(resources.configuration) }
    }

    @Test
    fun bluetoothMetadataDefaultsToSongAndLyricsAndPreservesSavedModes() {
        val filesDir = File.createTempFile("neriplayer-settings-bluetooth", "").apply {
            delete()
            mkdirs()
            deleteOnExit()
        }
        val context = mock(Context::class.java)
        `when`(context.filesDir).thenReturn(filesDir)
        `when`(context.applicationContext).thenReturn(context)
        val repository = SettingsRepository(context)
        val generatedRepository = AutoSettingsRepository(context)

        runBlocking {
            assertEquals(BluetoothMetadataMode.SongAndLyrics, repository.bluetoothMetadataModeFlow.first())
            assertEquals("song_and_lyrics", generatedRepository.bluetoothMetadataModeFlow.first())
            repository.setSetting(AutoSettingsSchema.lyrics.bluetoothMetadataMode, "unknown")
            assertEquals(BluetoothMetadataMode.SongAndLyrics, repository.bluetoothMetadataModeFlow.first())

            for (mode in BluetoothMetadataMode.entries) {
                repository.setBluetoothMetadataMode(mode)
                assertEquals(mode, repository.bluetoothMetadataModeFlow.first())
                assertEquals(mode.storageValue, generatedRepository.bluetoothMetadataModeFlow.first())
            }
        }
    }

    @Test
    fun playerStyleStartsAsTheCoverAndIgnoresUnknownNames() {
        withEmptyDisplaySettings(smallestScreenWidthDp = 400) { context ->
            val repository = SettingsRepository(context)
            assertEquals(NowPlayingStyle.COVER, repository.nowPlayingStyleFlow.first())
            repository.setNowPlayingStyle(NowPlayingStyle.VINYL)
            assertEquals(NowPlayingStyle.VINYL, SettingsRepository(context).nowPlayingStyleFlow.first())
            val storage = AutoSettingsRepository(context)
            assertEquals("vinyl", storage.nowPlayingStyleFlow.first())
            storage.setNowPlayingStyle("cassette")
            assertEquals(NowPlayingStyle.COVER, repository.nowPlayingStyleFlow.first())
        }
    }

    @Test
    fun toolbarDefaultsAndSavedOrderSurviveReloadAndInvalidIds() {
        withEmptyDisplaySettings(smallestScreenWidthDp = 400) { context ->
            val repository = SettingsRepository(context)
            val defaults = listOf("queue", "karaoke", "volume", "lyrics", "add")
            assertEquals(defaults, repository.nowPlayingToolbarItemsFlow.first().map { it.id })
            val custom = listOf(
                PlaybackToolbarItem.SPEED, PlaybackToolbarItem.SHARE,
                PlaybackToolbarItem.AUDIO_EFFECTS, PlaybackToolbarItem.QUEUE
            )
            repository.setNowPlayingToolbarItems(custom)
            assertEquals(custom, SettingsRepository(context).nowPlayingToolbarItemsFlow.first())
            val storage = AutoSettingsRepository(context)
            assertEquals("speed,share,audio_effects,queue", storage.nowPlayingToolbarItemsFlow.first())
            storage.setNowPlayingToolbarItems("speed,unknown,share,audio_effects,speed,queue")
            assertEquals(custom, repository.nowPlayingToolbarItemsFlow.first())
            storage.setNowPlayingToolbarItems("unknown,share,share,queue,karaoke,volume,lyrics,add,listen_together")
            assertEquals(listOf("share") + defaults, repository.nowPlayingToolbarItemsFlow.first().map { it.id })
            storage.setNowPlayingToolbarItems("unknown")
            assertEquals(defaults, repository.nowPlayingToolbarItemsFlow.first().map { it.id })
        }
    }

    @Test
    fun savedOldToolbarDefaultsFollowTheNewOnesWhileTheSameOrderChosenByHandStays() {
        withEmptyDisplaySettings(smallestScreenWidthDp = 400) { context ->
            val storage = AutoSettingsRepository(context)
            val repository = SettingsRepository(context)
            storage.setNowPlayingToolbarItems("queue,timer,volume,karaoke,add")
            assertEquals(PlaybackToolbarItem.defaults, repository.nowPlayingToolbarItemsFlow.first())

            val sameAsOldDefaults = listOf(
                PlaybackToolbarItem.QUEUE, PlaybackToolbarItem.TIMER, PlaybackToolbarItem.OUTPUT,
                PlaybackToolbarItem.KARAOKE, PlaybackToolbarItem.ADD
            )
            repository.setNowPlayingToolbarItems(sameAsOldDefaults)
            assertEquals(sameAsOldDefaults, SettingsRepository(context).nowPlayingToolbarItemsFlow.first())

            repository.setNowPlayingToolbarItems(PlaybackToolbarItem.defaults)
            assertEquals("", storage.nowPlayingToolbarItemsFlow.first())
        }
    }

    @Test
    fun legacyListenTogetherMigratesToPlaybackDeviceWithoutChangingTheOrderOfOtherItems() {
        withEmptyDisplaySettings(smallestScreenWidthDp = 400) { context ->
            val storage = AutoSettingsRepository(context)
            val repository = SettingsRepository(context)
            val examples = listOf(
                "listen_together" to listOf("volume"),
                "queue, listen_together ,share" to listOf("queue", "volume", "share"),
                "listen_together,queue,timer,volume,karaoke,add,share" to
                    listOf("queue", "timer", "volume", "karaoke", "add", "share"),
                "volume,queue,listen_together,share,volume" to listOf("volume", "queue", "share"),
                "queue,listen_together,listen_together,add" to listOf("queue", "volume", "add")
            )
            for ((legacy, expected) in examples) {
                storage.setNowPlayingToolbarItems(legacy)
                val migrated = repository.nowPlayingToolbarItemsFlow.first()
                assertEquals(legacy, expected, migrated.map { it.id })
                repository.setNowPlayingToolbarItems(migrated)
                assertEquals(expected.joinToString(","), storage.nowPlayingToolbarItemsFlow.first())
            }
        }
    }

    @Test
    fun tabletDisplayDefaultsDoNotReplacePersistedChoices() {
        val preferences = PlaybackControlLayoutPreferences(
            nowPlayingPlacement = NowPlayingControlPlacement.LOWER,
            nowPlayingSize = PlaybackControlSize.SMALL,
            lyricsSize = PlaybackControlSize.LARGE
        )

        withEmptyDisplaySettings(smallestScreenWidthDp = 800) { context ->
            val repository = SettingsRepository(context)
            repository.setPlaybackControlLayoutPreferences(preferences)
            repository.setLyricFontScale(LyricFontScaleTarget.COVER_LYRIC, 1.0f)

            val reloaded = SettingsRepository(context)
            assertEquals(preferences, reloaded.playbackControlLayoutPreferencesFlow.first())
            assertEquals(
                LyricFontScales(1.0f, 1.15f, 1.25f, 1.15f),
                reloaded.lyricFontScalesFlow.first()
            )
        }
    }

    @Test
    fun tabletDisplayDefaultsPreserveTheLegacyUniformScale() {
        withEmptyDisplaySettings(smallestScreenWidthDp = 600) { context ->
            val repository = SettingsRepository(context)
            repository.setLyricFontScale(1.0f)
            assertEquals(LyricFontScales(1.0f, 1.0f, 1.0f, 1.0f), repository.lyricFontScalesFlow.first())
            repository.setLyricFontScale(LyricFontScaleTarget.COVER_TRANSLATION, 0.8f)
            assertEquals(LyricFontScales(1.0f, 0.8f, 1.0f, 1.0f), repository.lyricFontScalesFlow.first())
        }
    }

    @Test
    fun lyricLineSpacingDefaultsAndPersistsIndependentlyOfFontSize() {
        withEmptyDisplaySettings(smallestScreenWidthDp = 600) { context ->
            val repository = SettingsRepository(context)
            val fontScales = repository.lyricFontScalesFlow.first()
            assertEquals(1f, repository.lyricLineSpacingScaleFlow.first(), 0f)

            repository.setLyricLineSpacingScale(1.5f)
            assertEquals(1.5f, SettingsRepository(context).lyricLineSpacingScaleFlow.first(), 0f)
            val floatingPreferences = repository.floatingLyricsPreferencesFlow.first()
            assertEquals(1.5f, floatingPreferences.lineSpacingScale, 0f)
            repository.setFloatingLyricsPreferences(floatingPreferences.copy(lineSpacingScale = 1f))
            assertEquals(1.5f, repository.floatingLyricsPreferencesFlow.first().lineSpacingScale, 0f)
            assertEquals(fontScales, repository.lyricFontScalesFlow.first())

            repository.setLyricLineSpacingScale(0.1f)
            assertEquals(0.5f, repository.lyricLineSpacingScaleFlow.first(), 0f)
            repository.setLyricLineSpacingScale(3f)
            assertEquals(2f, repository.lyricLineSpacingScaleFlow.first(), 0f)
            repository.setLyricLineSpacingScale(Float.NaN)
            assertEquals(1f, repository.lyricLineSpacingScaleFlow.first(), 0f)
        }
    }

    @Test
    fun aPresetThatKeepsTheDeviceDefaultBlurDoesNotCountAsTheUsersChoice() {
        withEmptyDisplaySettings(smallestScreenWidthDp = 400) { context ->
            val repository = SettingsRepository(context)
            val deviceDefault = repository.advancedBlurQualityFlow.first()

            repository.setPresetAdvancedBlurQuality(deviceDefault)
            assertFalse("the quality must stay automatic", repository.advancedBlurQualityChosenFlow.first())

            // 在引导页里来回点预设，最后停在设备默认上
            repository.setPresetAdvancedBlurQuality(AdvancedBlurQuality.High)
            assertTrue(repository.advancedBlurQualityChosenFlow.first())
            assertEquals(AdvancedBlurQuality.High, repository.advancedBlurQualityFlow.first())
            repository.setPresetAdvancedBlurQuality(deviceDefault)
            assertFalse("looking at another preset is not a choice", repository.advancedBlurQualityChosenFlow.first())
            assertEquals(deviceDefault, repository.advancedBlurQualityFlow.first())
        }
    }

    @Test
    fun aBlurQualityPickedInSettingsCountsAsTheUsersChoiceEvenWhenItIsTheDeviceDefault() {
        withEmptyDisplaySettings(smallestScreenWidthDp = 400) { context ->
            val repository = SettingsRepository(context)
            val deviceDefault = repository.advancedBlurQualityFlow.first()

            repository.setAdvancedBlurQuality(deviceDefault)
            assertTrue(repository.advancedBlurQualityChosenFlow.first())

            // 之后在引导页改了别的开关，画质跟着原样写一遍
            repository.setPresetAdvancedBlurQuality(deviceDefault)
            assertTrue("the choice must survive", repository.advancedBlurQualityChosenFlow.first())
            assertEquals(deviceDefault, repository.advancedBlurQualityFlow.first())
        }
    }

    @Test
    fun playbackFadeSettingsDefaultToEnabledWhenUnset() {
        val filesDir = File.createTempFile("neriplayer-settings-fade", "").apply {
            delete()
            mkdirs()
            deleteOnExit()
        }
        val context = mock(Context::class.java)
        `when`(context.filesDir).thenReturn(filesDir)
        `when`(context.applicationContext).thenReturn(context)
        val repository = SettingsRepository(context)

        runBlocking {
            assertTrue(repository.playbackFadeInFlow.first())
            assertTrue(repository.playbackCrossfadeNextFlow.first())
        }
    }

    @Test
    fun enablingDynamicIslandLyricsTurnsOnBluetoothLyricsAndTranslation() {
        val filesDir = File.createTempFile("neriplayer-settings", "").apply {
            delete()
            mkdirs()
            deleteOnExit()
        }
        val context = mock(Context::class.java)
        `when`(context.filesDir).thenReturn(filesDir)
        `when`(context.applicationContext).thenReturn(context)
        val repository = SettingsRepository(context)

        runBlocking {
            repository.setExternalBluetoothLyricsEnabled(false)
            repository.setExternalBluetoothTranslationEnabled(false)
            repository.setDynamicIslandLyricsEnabled(true)

            assertTrue(repository.externalBluetoothLyricsEnabledFlow.first())
            assertTrue(repository.externalBluetoothTranslationEnabledFlow.first())
            assertTrue(repository.dynamicIslandLyricsEnabledFlow.first())
        }
    }

    private fun withEmptyDisplaySettings(
        smallestScreenWidthDp: Int,
        assertions: suspend (Context) -> Unit
    ) = runBlocking {
        val context = displaySettingsContext(smallestScreenWidthDp)
        // 顶层 DataStore 委托会跨 mock Context 共享实例，测试前清空并在结束时恢复完整偏好
        val saved = context.dataStore.data.first()
        try {
            context.dataStore.updateData { emptyPreferences() }
            assertions(context)
        } finally {
            context.dataStore.updateData { saved }
        }
    }

    private fun displaySettingsContext(smallestScreenWidthDp: Int): Context {
        val filesDir = File.createTempFile("neriplayer-display-settings", "").apply {
            delete()
            mkdirs()
            deleteOnExit()
        }
        val configuration = mock(Configuration::class.java).apply {
            this.smallestScreenWidthDp = smallestScreenWidthDp
        }
        val resources = mock(Resources::class.java)
        `when`(resources.configuration).thenReturn(configuration)
        val context = mock(Context::class.java)
        `when`(context.filesDir).thenReturn(filesDir)
        `when`(context.applicationContext).thenReturn(context)
        `when`(context.resources).thenReturn(resources)
        return context
    }
}
