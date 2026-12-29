package moe.ouom.neriplayer.core.player.lyrics

import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.lan.LanSharedPresentationStore
import moe.ouom.neriplayer.core.player.lan.track.isLanTemporaryServerSong
import moe.ouom.neriplayer.core.player.metadata.BiliSubtitleLyricsOptions
import moe.ouom.neriplayer.core.player.metadata.PlayerLyricsProvider
import moe.ouom.neriplayer.core.player.metadata.PreferredLyricSourceResult
import moe.ouom.neriplayer.core.player.metadata.changedByMods
import moe.ouom.neriplayer.core.player.metadata.originalChangedByMods
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModAudioProvider
import moe.ouom.neriplayer.data.model.extension.ModLyricKind
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.settings.lyrics.LyricSourcePreference
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.preferences.PlayerPreferencesOwner
import moe.ouom.neriplayer.core.player.metadata.PlayerLyricsCaches
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import moe.ouom.neriplayer.platform.bilibili.api.client.BiliClient
import moe.ouom.neriplayer.core.player.media.PlaybackMediaItemFactory
import moe.ouom.neriplayer.platform.youtube.api.client.YouTubeMusicClient
import moe.ouom.neriplayer.platform.lyrics.repository.LrcLibLyricsRepository
import moe.ouom.neriplayer.platform.lyrics.repository.AmllLyricsRepository
import moe.ouom.neriplayer.platform.lyrics.repository.EditableLyricsMatcher

private fun lanPresentationForLyrics(song: SongItem, useLanPresentation: Boolean) =
    if (useLanPresentation) LanSharedPresentationStore.forSong(song) else null

internal class LyricsLoader(
    private val engine: PlayerEngineHandles,
    private val playerPreferences: PlayerPreferencesOwner,
    private val lyricsCaches: PlayerLyricsCaches,
    private val neteaseClient: () -> NeteaseClient,
    private val biliClient: () -> BiliClient,
    private val youtubeMusicClient: () -> YouTubeMusicClient,
    private val lrcLibClient: () -> LrcLibLyricsRepository,
    private val amllTtmlClient: () -> AmllLyricsRepository,
    private val editableLyricsMatcher: () -> EditableLyricsMatcher,
    private val modAudio: () -> ModAudioProvider? = { null }
) {
    suspend fun getNeteaseLyrics(songId: Long): List<LyricEntry> {
        return PlayerLyricsProvider.getNeteaseLyrics(songId, neteaseClient(), lyricsCaches.netease)
    }

    suspend fun getNeteaseTranslatedLyrics(songId: Long): List<LyricEntry> {
        return PlayerLyricsProvider.getNeteaseTranslatedLyrics(
            songId,
            neteaseClient(),
            lyricsCaches.netease
        )
    }

    suspend fun getNeteaseRomanizedLyrics(songId: Long): List<LyricEntry> {
        return PlayerLyricsProvider.getNeteaseRomanizedLyrics(
            songId,
            neteaseClient(),
            lyricsCaches.netease
        )
    }

    suspend fun getPreferredNeteaseLyricContent(songId: Long): String {
        return PlayerLyricsProvider.getPreferredNeteaseLyricContent(
            songId,
            neteaseClient(),
            lyricsCaches.netease
        )
    }

    suspend fun getPreferredNeteaseRomanizedLyricContent(songId: Long): String {
        return PlayerLyricsProvider.getPreferredNeteaseRomanizedLyricContent(
            songId,
            neteaseClient(),
            lyricsCaches.netease
        )
    }

    suspend fun getTranslatedLyrics(
        song: SongItem,
        skipPreferredSource: Boolean = false,
        useLanPresentation: Boolean = true,
    ): List<LyricEntry> {
        lanPresentationForLyrics(song, useLanPresentation)?.let { shared ->
            return shared.translations.map { moe.ouom.neriplayer.core.player.lan.restoreLanLyricLine(it) }
        }
        if (isLanTemporaryServerSong(song)) return emptyList()
        return PlayerLyricsProvider.getTranslatedLyrics(
            song = song,
            application = engine.application,
            neteaseClient = neteaseClient(),
            neteaseLyricsCache = lyricsCaches.netease,
            editableLyricsMatcher = editableLyricsMatcher(),
            preferWordTimedLyrics = playerPreferences.lyricSource.preferWordTimedLyrics,
            defaultLyricSource = if (skipPreferredSource) {
                LyricSourcePreference.Automatic
            } else {
                playerPreferences.lyricSource.defaultLyricSource
            },
            ytMusicLyricsCache = lyricsCaches.youTubeMusic,
            biliSourceTag = PlaybackMediaItemFactory.BILI_SOURCE_TAG,
            biliClient = biliClient(),
            biliSubtitleOptions = BiliSubtitleLyricsOptions(
                enabled = playerPreferences.lyricSource.biliCcSubtitleLyricsEnabled,
                preferredLanguage = playerPreferences.lyricSource.biliCcSubtitleLanguage,
                aiSubtitleAllowed = playerPreferences.lyricSource.biliCcSubtitleAiOnlyEnabled
            )
        ).changedByMods(modAudio(), song, ModLyricKind.Translation)
    }

    /** 音译只有文字时跟着 [original] 取时间；已经读过原文的调用方直接传进来，免得再查一遍 */
    suspend fun getRomanizedLyrics(
        song: SongItem,
        useLanPresentation: Boolean = true,
        original: (suspend () -> List<LyricEntry>)? = null
    ): List<LyricEntry> {
        lanPresentationForLyrics(song, useLanPresentation)?.let { shared ->
            return shared.romanized.map { moe.ouom.neriplayer.core.player.lan.restoreLanLyricLine(it) }
        }
        if (isLanTemporaryServerSong(song)) return emptyList()
        return PlayerLyricsProvider.getRomanizedLyrics(
            song = song,
            application = engine.application,
            neteaseClient = neteaseClient(),
            neteaseLyricsCache = lyricsCaches.netease,
            editableLyricsMatcher = editableLyricsMatcher(),
            preferWordTimedLyrics = playerPreferences.lyricSource.preferWordTimedLyrics,
            defaultLyricSource = playerPreferences.lyricSource.defaultLyricSource,
            amllLyricsEnabled = playerPreferences.lyricSource.amllLyricsEnabled,
            original = original ?: { getLyrics(song, useLanPresentation = useLanPresentation) }
        ).changedByMods(modAudio(), song, ModLyricKind.Romanization)
    }

    suspend fun getLyrics(
        song: SongItem,
        skipPreferredSource: Boolean = false,
        useLanPresentation: Boolean = true,
    ): List<LyricEntry> {
        lanPresentationForLyrics(song, useLanPresentation)?.let { shared ->
            return shared.lyrics.map { moe.ouom.neriplayer.core.player.lan.restoreLanLyricLine(it) }
        }
        if (isLanTemporaryServerSong(song)) return emptyList()
        val startedAtMs = System.currentTimeMillis()
        val cacheGeneration = PlayerLyricsProvider.currentLyricsCacheGeneration()
        return PlayerLyricsProvider.getLyrics(
            song = song,
            application = engine.application,
            neteaseClient = neteaseClient(),
            neteaseLyricsCache = lyricsCaches.netease,
            youtubeMusicClient = youtubeMusicClient(),
            lrcLibClient = lrcLibClient(),
            editableLyricsMatcher = editableLyricsMatcher(),
            amllTtmlClient = amllTtmlClient(),
            amllLyricsEnabled = playerPreferences.lyricSource.amllLyricsEnabled,
            preferWordTimedLyrics = playerPreferences.lyricSource.preferWordTimedLyrics,
            defaultLyricSource = if (skipPreferredSource) {
                LyricSourcePreference.Automatic
            } else {
                playerPreferences.lyricSource.defaultLyricSource
            },
            ytMusicLyricsCache = lyricsCaches.youTubeMusic,
            biliSourceTag = PlaybackMediaItemFactory.BILI_SOURCE_TAG,
            biliClient = biliClient(),
            biliSubtitleOptions = BiliSubtitleLyricsOptions(
                enabled = playerPreferences.lyricSource.biliCcSubtitleLyricsEnabled,
                preferredLanguage = playerPreferences.lyricSource.biliCcSubtitleLanguage,
                aiSubtitleAllowed = playerPreferences.lyricSource.biliCcSubtitleAiOnlyEnabled
            )
        ).originalChangedByMods(modAudio(), song, cacheGeneration).also { lines ->
            NPLogger.d(
                "NERI-PlayerManager",
                "lyrics loaded: id=${song.id}, song=${song.name}, lines=${lines.size}, " +
                    "defaultSource=${playerPreferences.lyricSource.defaultLyricSource}, skipPreferred=$skipPreferredSource, " +
                    "elapsedMs=${System.currentTimeMillis() - startedAtMs}"
            )
        }
    }

    suspend fun getPreferredLyricSourceResult(
        song: SongItem,
        preference: LyricSourcePreference
    ): PreferredLyricSourceResult? {
        if (isLanTemporaryServerSong(song)) return null
        return PlayerLyricsProvider.tryGetPreferredLyricSourceResult(
            song = song,
            preference = preference,
            preferWordTimed = playerPreferences.lyricSource.preferWordTimedLyrics,
            editableLyricsMatcher = editableLyricsMatcher(),
            neteaseClient = neteaseClient(),
            neteaseLyricsCache = lyricsCaches.netease,
        )
    }
}
