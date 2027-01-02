@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.lyrics.align

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import moe.ouom.neriplayer.core.player.PlayerManager
import moe.ouom.neriplayer.core.player.assets.BackgroundDownload
import moe.ouom.neriplayer.core.player.assets.ModelDownload
import moe.ouom.neriplayer.core.player.assets.ModelDownloadWorker
import moe.ouom.neriplayer.core.player.host.PlayerDependencies
import moe.ouom.neriplayer.core.player.insight.PlayerManagerPlayingMediaPort
import moe.ouom.neriplayer.core.player.insight.PlayingAudio
import moe.ouom.neriplayer.core.player.insight.PlayingAudioLookup
import moe.ouom.neriplayer.core.player.insight.TrackAudio
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeAssetStore
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeDownloader
import moe.ouom.neriplayer.core.player.karaoke.device.adviseKaraoke
import moe.ouom.neriplayer.core.player.karaoke.device.readKaraokeDeviceProfile
import moe.ouom.neriplayer.core.player.lyrics.align.assets.LyricAlignAssets
import moe.ouom.neriplayer.core.player.lyrics.align.assets.LyricAlignInstaller
import moe.ouom.neriplayer.core.player.lyrics.align.assets.lyricAlignTier
import moe.ouom.neriplayer.core.player.lyrics.align.engine.OnDeviceLyricAlignEngine
import moe.ouom.neriplayer.core.player.media.PlaybackMediaItemFactory
import moe.ouom.neriplayer.core.player.prefetch.isOnUnmeteredNetwork
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.data.settings.update.gitHubProxyPreferenceFlow
import java.io.File

private const val FILES_DIRECTORY = "lyric-align"
private const val RUNTIME_DIRECTORY = "karaoke"
private const val RESULTS_DIRECTORY = "lyric-alignments"
private const val RECALIBRATED_FILE = "lyric-recalibrated"
private const val KEPT_FILE = "lyric-kept"
private const val FETCHED_DIRECTORY = "lyric-align-audio"
private const val LIBRARY_DIRECTORY = "lyric-align-library-audio"

/**
 * 界面和外部歌词使用逐字对齐的入口
 *
 * 第一次访问时才建立。应用还没初始化完（例如只渲染单个组件的测试）时都返回 null
 */
object LyricWordAlignment {
    private val parts by lazy(LazyThreadSafetyMode.SYNCHRONIZED, ::create)

    fun controllerOrNull(): LyricAlignController? = partsOrNull()?.controller

    fun alignerOrNull(): LyricAligner? = partsOrNull()?.aligner

    /** 给歌单里没在播放的歌听出逐字时间 */
    fun libraryOrNull(): LibraryLyricAligner? = partsOrNull()?.library

    internal fun preparerOrNull(): LyricPreparer? = partsOrNull()?.preparer

    /** 给没在播放的歌取一份最低音质；放在自己的目录里，和正在播放的歌各取各的 */
    internal fun libraryFetcherOrNull(): LowestQualityFetcher? = partsOrNull()?.libraryFetcher

    private fun partsOrNull(): Parts? = if (PlayerDependencies.isInitialized()) parts else null

    private class Parts(
        val controller: LyricAlignController,
        val aligner: LyricAligner,
        val library: LibraryLyricAligner,
        val preparer: LyricPreparer,
        val libraryFetcher: LowestQualityFetcher
    )

    private fun create(): Parts {
        val context = PlayerDependencies.applicationContext
        val repositories = PlayerDependencies.repositories
        val setting = AutoSettingsSchema.lyricSource.wordAlignmentEnabled
        val always = AutoSettingsSchema.lyricSource.wordAlignmentAlwaysCalibrate
        val profile = readKaraokeDeviceProfile(context)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val background = BackgroundDownload(
            ModelDownload.WORD_ALIGNMENT, ModelDownloadWorker.work(context), context::isOnUnmeteredNetwork
        )
        val controller = LyricAlignController(
            scope = scope,
            ioDispatcher = Dispatchers.IO,
            installer = LyricAlignInstaller(
                files = KaraokeAssetStore(File(context.noBackupFilesDir, FILES_DIRECTORY)),
                runtimes = KaraokeAssetStore(File(context.noBackupFilesDir, RUNTIME_DIRECTORY)),
                downloader = KaraokeDownloader(
                    repositories.sharedOkHttpClient, repositories.settingsRepo.gitHubProxyPreferenceFlow.map { it.proxies }
                ) { background.permitted },
                abi = profile.abi,
                tier = profile.lyricAlignTier()
            ),
            background = background,
            storedEnabled = repositories.settingsRepo.settingFlow(setting),
            saveEnabled = { repositories.settingsRepo.setSetting(setting, it) },
            storedAlwaysCalibrate = repositories.settingsRepo.settingFlow(always),
            saveAlwaysCalibrate = { repositories.settingsRepo.setSetting(always, it) }
        ).also { it.start() }
        val store = LyricAlignmentStore(
            keptAlignments(File(context.noBackupFilesDir, RESULTS_DIRECTORY), File(context.cacheDir, RESULTS_DIRECTORY))
        )
        val aligner = LyricAligner(
            port = PlayerLyricAlignPort(
                controller = controller,
                fetcher = playingFetcher(context, FETCHED_DIRECTORY)
            ),
            // 和人声分离用同样的线程数，两边同时开着时不用重建推理线程池
            engine = OnDeviceLyricAlignEngine(context, adviseKaraoke(profile).balanced.threads),
            store = store,
            choices = LyricChoices(
                recalibrated = MarkedLyrics(File(context.noBackupFilesDir, RECALIBRATED_FILE)),
                kept = MarkedLyrics(File(context.noBackupFilesDir, KEPT_FILE))
            ),
            scope = scope,
            dispatcher = Dispatchers.IO.limitedParallelism(1, "lyric-align"),
            onTimesChanged = ::reloadExternalLyrics
        ).also(LyricAligner::followAvailability)
        val libraryFetcher = lowestQualityFetcher(context, LIBRARY_DIRECTORY) { song, _ -> PlayerManager.songUrlResolver.lowestQualityUrls(song) }
        val library = LibraryLyricAligner(
            aligner = aligner,
            assets = controller.installedAssets,
            canDownload = context::isOnUnmeteredNetwork,
            audio = { song ->
                PlayerDependencies.downloads.getLocalPlaybackUri(context, song)?.let { FetchedAudio(TrackAudio.Local(it)) }
                    ?: libraryFetcher.fetch(song)
            },
            lyricOffsetMs = { song -> PlayerManager.lyricDefaultOffsets.current.effectiveFor(song, null, isBiliCcSubtitleLyrics = false) }
        )
        val preparer = LyricPreparer(aligner, store, controller.installedAssets, controller.alwaysCalibrate)
        return Parts(controller, aligner, library, preparer, libraryFetcher)
    }
}

/** 给正在放的那份录音另取最低音质；[directory] 只能给一个用处，里面的文件不互相覆盖 */
internal fun playingFetcher(context: Context, directory: String): LowestQualityFetcher =
    lowestQualityFetcher(context, directory) { song, key -> PlayerManager.songUrlResolver.lowestQualityUrls(song, key) }

private fun lowestQualityFetcher(
    context: Context, directory: String, resolve: suspend (song: SongItem, playingKey: String) -> List<String>
) = LowestQualityFetcher(
    directory = File(context.cacheDir, directory),
    calls = PlayerDependencies.repositories.sharedOkHttpClient,
    unmetered = context::isOnUnmeteredNetwork,
    resolve = resolve,
    sources = { PlayerManager.conditionalHttpFactory?.forMediaPrefetch(it) }
)

/** 蓝牙、悬浮歌词和词幕各自存着一份歌词 */
internal fun reloadExternalLyrics() {
    val song = PlayerManager.currentSongFlow.value ?: return
    PlayerManager.externalLyricOutput.syncLyriconSong(song)
    PlayerManager.externalLyricOutput.syncLyrics(song)
}

private class PlayerLyricAlignPort(
    controller: LyricAlignController,
    private val fetcher: LowestQualityFetcher
) : LyricAlignPort {
    private val audio = PlayingAudioLookup(PlayerManagerPlayingMediaPort)

    override val assets: Flow<LyricAlignAssets?> = controller.assets

    override val installedAssets: Flow<LyricAlignAssets?> = controller.installedAssets

    override val alwaysCalibrate: Flow<Boolean> = controller.alwaysCalibrate

    override val media: Flow<Any?> get() = PlayerManager.currentMediaUrlFlow

    override suspend fun playingAudio(song: SongItem): PlayingAudio? = audio.find(song)

    override fun recordingOf(song: SongItem, playing: PlayingAudio): String? =
        PlaybackMediaItemFactory.ownRecording(song)?.takeIf(playing.identity::startsWith)?.let(::recordingIdentity)

    override suspend fun fetchAudio(song: SongItem, playing: PlayingAudio): FetchedAudio? =
        fetcher.fetch(song, playingKey = playing.identity)
}
