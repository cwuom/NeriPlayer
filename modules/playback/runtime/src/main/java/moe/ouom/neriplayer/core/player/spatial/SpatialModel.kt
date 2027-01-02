package moe.ouom.neriplayer.core.player.spatial

import android.os.SystemClock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeAssetStore
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeDownloader
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeInstallException
import moe.ouom.neriplayer.core.player.karaoke.assets.KaraokeRemoteFile
import moe.ouom.neriplayer.core.player.karaoke.assets.sha256Of
import java.io.IOException

/** 认乐器的模型现在怎样 */
enum class SpatialModelState { MISSING, DOWNLOADING, READY, FAILED }

internal const val SPATIAL_RELEASE_BASE_URL = "https://github.com/cwuom/NeriPlayer/releases/download/spatial-audio-v1/"

/** 换模型时，连同 [SPATIAL_REVISION] 一起改 */
internal val SPATIAL_MODEL = KaraokeRemoteFile(
    name = "nsa-stems-v1.bin",
    sizeBytes = 931_022L,
    sha256 = "b491e33f4d6898b463d2b1a1d17ead54b7bb2a71259a7ed5d8494297875751fc"
)

/** 认乐器的模型不随安装包提供，第一次用到时从发布页下载 */
internal class SpatialModel(
    private val files: KaraokeAssetStore,
    private val downloader: (permitted: () -> Boolean) -> KaraokeDownloader,
    private val dispatcher: CoroutineDispatcher,
    private val file: KaraokeRemoteFile = SPATIAL_MODEL,
    private val baseUrl: String = SPATIAL_RELEASE_BASE_URL,
    private val now: () -> Long = SystemClock::elapsedRealtime
) {
    private val turn = Mutex()
    private val mutableState = MutableStateFlow(SpatialModelState.MISSING)
    val state: StateFlow<SpatialModelState> = mutableState.asStateFlow()

    /** 一批歌一首接一首地来要，没下成的要过一阵才再试 */
    @Volatile
    private var nextTryAt = Long.MIN_VALUE

    /** 没有下载时先下载；[permitted] 变假就不下或者停下。没下成返回空，可以再来 */
    suspend fun load(permitted: () -> Boolean = { true }): ByteArray? = turn.withLock {
        withContext(dispatcher) { stored() ?: if (now() >= nextTryAt && permitted() && download(permitted)) stored() else null }
    }

    /** 用户要求马上再试 */
    suspend fun retry() {
        nextTryAt = Long.MIN_VALUE
        load()
    }

    private fun stored(): ByteArray? {
        if (!files.isInstalled(file)) return null
        val installed = files.modelFile(file)
        return try {
            installed.takeIf { sha256Of(it) == file.sha256 }?.readBytes().also {
                // 存着的坏了，删掉重新下载
                if (it == null) files.deleteModel(file) else mutableState.value = SpatialModelState.READY
            }
        } catch (error: IOException) {
            NPLogger.w(TAG, "stored model is unreadable", error)
            null
        }
    }

    private suspend fun download(permitted: () -> Boolean): Boolean {
        mutableState.value = SpatialModelState.DOWNLOADING
        var outcome = SpatialModelState.MISSING
        try {
            val part = files.partFile(file)
            downloader(permitted).download(baseUrl + file.name, file, part) {}
            files.installModel(part, file)
            outcome = SpatialModelState.READY
        } catch (error: KaraokeInstallException) {
            outcome = failed(error)
        } catch (error: IOException) {
            outcome = failed(error)
        } finally {
            mutableState.value = outcome
        }
        return outcome == SpatialModelState.READY
    }

    private fun failed(error: Exception): SpatialModelState {
        NPLogger.w(TAG, "model could not be downloaded", error)
        nextTryAt = now() + PAUSE_MS
        return SpatialModelState.FAILED
    }

    internal companion object {
        private const val TAG = "SpatialAudio"

        /** 没下成以后隔多久才自动再试 */
        const val PAUSE_MS = 5 * 60_000L
    }
}
