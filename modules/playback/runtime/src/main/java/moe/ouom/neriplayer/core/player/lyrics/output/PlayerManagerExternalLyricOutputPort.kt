package moe.ouom.neriplayer.core.player.lyrics.output

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.host.settingsRepo
import moe.ouom.neriplayer.core.player.lyrics.LyricSourceDefaultOffsets
import moe.ouom.neriplayer.core.player.lyrics.align.LyricWordAlignment
import moe.ouom.neriplayer.core.player.lyrics.script.ReaderLyricScript
import moe.ouom.neriplayer.core.player.metadata.PreferredLyricSourceResult
import moe.ouom.neriplayer.core.player.metadata.peekResolvedServerLyricSource
import moe.ouom.neriplayer.core.player.service.lyrics.LiveLyricNotificationBridge
import moe.ouom.neriplayer.core.player.service.lyrics.XiaomiSuperIslandLyricBridge
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricSourcePreference
import moe.ouom.neriplayer.data.settings.XiaomiSuperIslandSettings
import moe.ouom.neriplayer.lyrics.align.AlignedLyrics

internal object PlayerManagerExternalLyricOutputPort : ExternalLyricOutputPort {
    override val ioScope: CoroutineScope
        get() = PlayerManager.ioScope
    override val mainScope: CoroutineScope
        get() = PlayerManager.mainScope
    override val isPlaying: StateFlow<Boolean>
        get() = PlayerManager.isPlayingFlow
    override val playbackControlPlaying: StateFlow<Boolean>
        get() = PlayerManager.playbackControlPlayingFlow

    override fun currentSong(): SongItem? = PlayerManager.currentSongFlow.value

    override fun playbackPositionMs(): Long = PlayerManager.playbackPositionFlow.value

    override fun requestProgressRefresh() = PlayerManager.playbackProgressTicker.requestRefresh()

    override fun playbackDurationMs(): Long = PlayerManager.playbackDurationFlow.value

    override fun playbackSpeed(): Float = PlayerManager.playbackSoundStateFlow.value.speed

    override fun enginePlaybackSpeed(): Float = PlayerManager.player.playbackParameters.speed

    override fun currentAudioDeviceType(): Int? = PlayerManager.currentAudioDeviceFlow.value?.type

    override fun isBiliCcSubtitleLyricsActive(song: SongItem): Boolean =
        PlayerManager.isBiliCcSubtitleLyricsActive(song)

    override val externalBluetoothLyricsEnabled: Boolean
        get() = PlayerManager.playerPreferences.lyricOutput.externalBluetoothLyricsEnabled
    override val externalBluetoothTranslationEnabled: Boolean
        get() = PlayerManager.playerPreferences.lyricOutput.externalBluetoothTranslationEnabled
    override val dynamicIslandLyricsEnabled: Boolean
        get() = PlayerManager.playerPreferences.lyricOutput.dynamicIslandLyricsEnabled
    override var colorOsLockscreenLyricsEnabled: Boolean
        get() = PlayerManager.playerPreferences.colorOsLockscreenLyricsEnabled
        set(value) {
            PlayerManager.playerPreferences.setColorOsLockscreenLyricsEnabled(value)
        }
    override var xiaomiSuperIslandLyricEnabled: Boolean
        get() = PlayerManager.playerPreferences.lyricOutput.xiaomiSuperIslandLyricEnabled
        set(value) {
            PlayerManager.playerPreferences.updateLyricOutput { it.copy(xiaomiSuperIslandLyricEnabled = value) }
        }
    override var liveUpdateLyricEnabled: Boolean
        get() = PlayerManager.playerPreferences.lyricOutput.liveUpdateLyricEnabled
        set(value) {
            PlayerManager.playerPreferences.updateLyricOutput { it.copy(liveUpdateLyricEnabled = value) }
        }
    override val statusBarLyricsEnabled: Boolean
        get() = PlayerManager.playerPreferences.lyricOutput.statusBarLyricsEnable
    override val floatingLyricsEnabled: Boolean
        get() = PlayerManager.playerPreferences.lyricOutput.floatingLyricsEnabled
    override val floatingLyricsShowTranslation: Boolean
        get() = PlayerManager.playerPreferences.lyricOutput.floatingLyricsShowTranslation
    override val lyriconEnabled: Boolean
        get() = PlayerManager.playerPreferences.lyricOutput.lyriconEnabled
    override val defaultLyricSource: LyricSourcePreference
        get() = PlayerManager.defaultLyricSource
    override fun disableLiveLyricSurfaces() {
        PlayerManager.playerPreferences.disableLiveLyricSurfaces()
    }

    override val lyricDefaultOffsets: LyricSourceDefaultOffsets
        get() = PlayerManager.lyricDefaultOffsets.current

    override fun colorOsLockscreenLyricsSetting(): Flow<Boolean> = settingsRepo.colorOsLockscreenLyricsEnabledFlow

    override fun liveUpdateLyricSetting(): Flow<Boolean> = settingsRepo.liveUpdateLyricEnabledFlow

    override fun xiaomiSuperIslandLyricSetting(): Flow<Boolean> = settingsRepo.xiaomiSuperIslandLyricEnabledFlow

    override fun xiaomiSuperIslandSettings(): Flow<XiaomiSuperIslandSettings> = settingsRepo.xiaomiSuperIslandSettingsFlow

    override fun createXiaomiSuperIslandBridge(): XiaomiSuperIslandLyricBridge =
        XiaomiSuperIslandLyricBridge(PlayerManager.application)

    override fun createLiveUpdateBridge(): LiveLyricNotificationBridge =
        LiveLyricNotificationBridge(PlayerManager.application)

    override suspend fun preferredLyricSourceResult(
        song: SongItem,
        preference: LyricSourcePreference
    ): PreferredLyricSourceResult? = PlayerManager.lyricsLoader.getPreferredLyricSourceResult(song, preference)

    override suspend fun lyrics(song: SongItem, skipPreferredSource: Boolean): List<LyricEntry> =
        PlayerManager.lyricsLoader.getLyrics(song, skipPreferredSource = skipPreferredSource)

    override suspend fun translatedLyrics(song: SongItem, skipPreferredSource: Boolean): List<LyricEntry> =
        PlayerManager.lyricsLoader.getTranslatedLyrics(song, skipPreferredSource)

    override fun resolvedServerLyricSource(song: SongItem): LyricSourcePreference? =
        peekResolvedServerLyricSource(song, PlayerManager.preferWordTimedLyrics)

    override suspend fun alignedLyrics(
        song: SongItem,
        lyrics: List<LyricEntry>,
        lyricOffsetMs: () -> Long
    ): AlignedLyrics? = LyricWordAlignment.alignerOrNull()?.await(song, lyrics, lyricOffsetMs)

    override fun inReaderScript(lyrics: List<LyricEntry>): List<LyricEntry> = ReaderLyricScript.convert(lyrics)
}
