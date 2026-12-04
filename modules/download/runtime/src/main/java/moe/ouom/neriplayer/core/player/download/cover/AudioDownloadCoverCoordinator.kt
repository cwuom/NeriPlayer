package moe.ouom.neriplayer.core.player.download.cover
import android.content.Context
import java.io.IOException
import java.io.InputStream
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import moe.ouom.neriplayer.common.io.readBytesLimited
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.storage.metadata.MAX_SOURCE_COVER_BYTES
import moe.ouom.neriplayer.core.download.storage.metadata.ManagedDownloadCoverAssetStore
import moe.ouom.neriplayer.core.download.storage.naming.ManagedDownloadStorageNaming
import moe.ouom.neriplayer.core.download.storage.reference.ManagedDownloadReferenceLookup
import moe.ouom.neriplayer.core.player.download.DownloadedSidecarReferences
import moe.ouom.neriplayer.core.player.download.transfer.AudioDownloadTransferPolicy
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.server.isServerSong
import moe.ouom.neriplayer.platform.subsonic.api.SubsonicException
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import moe.ouom.neriplayer.core.download.StoredEntry

internal data class AudioCachedCoverReference(
    val reference: String,
    val created: Boolean
)

internal data class CoverDownloadFlightKey(
    val songKey: String,
    val fileName: String,
    val candidates: List<String>
)

/**
 * 封面下载和 single flight 协调器
 *
 * 封面属于可选增强，不应占用核心音频提交的状态机；所有请求仍通过 facade 提供的
 * tracked call 和取消检查，旧代次不能写入新任务
 */
internal class AudioDownloadCoverCoordinator(
    private val maxAttempts: Int,
    private val retryDelayMs: Long,
    private val maxResponseBytes: Long,
    private val ensureNotCancelled: (
        songKey: String,
        stage: String,
        batchSessionId: Long?,
        attemptId: Long?,
        requireActiveAttempt: Boolean,
        operationId: String?
    ) -> Unit,
    private val executeTrackedCall: (
        request: Request,
        songKey: String,
        operationId: String?,
        requireActiveAttempt: Boolean,
        block: (Response) -> String?
    ) -> String?,
    private val commitCover: (
        context: Context,
        bytes: ByteArray,
        fileName: String,
        mimeType: String?,
        songKey: String,
        batchSessionId: Long?,
        attemptId: Long?,
        requireActiveAttempt: Boolean,
        operationId: String?
    ) -> String?,
    private val rememberPartial: (
        songKey: String,
        operationId: String?,
        references: DownloadedSidecarReferences
    ) -> Unit
) {
    private val tag = "NERI-Downloader"

    private val singleFlight =
        CoverDownloadSingleFlight<CoverDownloadFlightKey, AudioCachedCoverReference?>()

    suspend fun cacheCover(
        context: Context,
        song: SongItem,
        songKey: String,
        baseName: String,
        storedAudio: StoredEntry,
        batchSessionId: Long? = null,
        attemptId: Long? = null,
        requireActiveAttempt: Boolean = true,
        allowIndexedLookup: Boolean = true,
        operationId: String? = null
    ): AudioCachedCoverReference? {
        val coverFileName = buildCoverSidecarFileName(baseName, songKey)
        val candidates = AudioDownloadTransferPolicy.buildCoverDownloadCandidateUrls(song).toList()
        val cachedCover = singleFlight.run(
            CoverDownloadFlightKey(
                songKey = songKey,
                fileName = coverFileName,
                candidates = candidates
            )
        ) {
            cacheCoverInFlight(
                context = context,
                song = song,
                songKey = songKey,
                storedAudio = storedAudio,
                coverFileName = coverFileName,
                candidates = candidates,
                batchSessionId = batchSessionId,
                attemptId = attemptId,
                requireActiveAttempt = requireActiveAttempt,
                allowIndexedLookup = allowIndexedLookup,
                operationId = operationId
            )
        }
        if (cachedCover != null) {
            rememberPartial(
                songKey,
                operationId,
                DownloadedSidecarReferences(
                    coverReference = cachedCover.reference,
                    createdCover = cachedCover.created
                )
            )
            ensureNotCancelled(
                songKey,
                "cover_reused",
                batchSessionId,
                attemptId,
                requireActiveAttempt,
                operationId
            )
        }
        return cachedCover
    }

    private suspend fun cacheCoverInFlight(
        context: Context,
        song: SongItem,
        songKey: String,
        storedAudio: StoredEntry,
        coverFileName: String,
        candidates: List<String>,
        batchSessionId: Long?,
        attemptId: Long?,
        requireActiveAttempt: Boolean,
        allowIndexedLookup: Boolean,
        operationId: String?
    ): AudioCachedCoverReference? {
        val indexedCover = ManagedDownloadStorage.peekCoverReference(storedAudio)
            ?: if (allowIndexedLookup && ManagedDownloadStorage.ensureSnapshotCacheReady(context)) {
                ManagedDownloadStorage.peekCoverReference(storedAudio)
            } else {
                null
            }
        val indexedEvidence = indexedCover?.let {
            ManagedDownloadReferenceLookup.inspect(context, it)
        }
        if (
            indexedEvidence is ManagedDownloadReferenceLookup.Result.PermissionLost ||
            indexedEvidence is ManagedDownloadReferenceLookup.Result.ProviderFailure ||
            indexedEvidence == ManagedDownloadReferenceLookup.Result.OutOfScope
        ) {
            NPLogger.w(
                tag,
                "封面索引引用暂不可确认，跳过本次补齐: " +
                    "song=${song.name}, reference=$indexedCover, evidence=$indexedEvidence"
            )
            return null
        }
        val existingCover = indexedCover?.takeIf {
            indexedEvidence is ManagedDownloadReferenceLookup.Result.Present
        }
        if (!existingCover.isNullOrBlank()) {
            return AudioCachedCoverReference(existingCover, created = false)
        }

        return try {
            candidates.forEachIndexed { index, coverUrl ->
                repeat(maxAttempts) { retryIndex ->
                    ensureNotCancelled(
                        songKey,
                        "cover_request",
                        batchSessionId,
                        attemptId,
                        requireActiveAttempt,
                        operationId
                    )
                    val reference = runCatching {
                        downloadCoverCandidate(
                            context = context,
                            songKey = songKey,
                            coverUrl = coverUrl,
                            coverFileName = coverFileName,
                            batchSessionId = batchSessionId,
                            attemptId = attemptId,
                            requireActiveAttempt = requireActiveAttempt,
                            operationId = operationId
                        )
                    }.getOrElse { error ->
                        if (error is java.util.concurrent.CancellationException) {
                            throw error
                        }
                        if (song.isServerSong()) {
                            SubsonicException.find(error)?.let { throw it }
                        }
                        NPLogger.w(
                            tag,
                            "封面下载重试失败: song=${song.name}, candidate=${index + 1}/" +
                                "${candidates.size}, attempt=${retryIndex + 1}/$maxAttempts, " +
                                "${error.javaClass.simpleName}: ${error.message}",
                            error
                        )
                        null
                    }
                    if (!reference.isNullOrBlank()) {
                        NPLogger.d(tag, "封面写入完成: song=${song.name}, reference=$reference")
                        return@cacheCoverInFlight AudioCachedCoverReference(
                            reference = reference,
                            created = true
                        )
                    }
                    if (retryIndex + 1 < maxAttempts) {
                        delay((retryDelayMs * (retryIndex + 1)).milliseconds)
                    }
                }
                NPLogger.w(
                    tag,
                    "封面候选下载失败，准备尝试下一个来源: " +
                        "song=${song.name}, candidate=${index + 1}/${candidates.size}"
                )
            }
            null
        } catch (cancellation: java.util.concurrent.CancellationException) {
            NPLogger.d(tag, "封面整理阶段收到取消: ${song.name}")
            throw cancellation
        } catch (error: Exception) {
            if (song.isServerSong()) {
                SubsonicException.find(error)?.let { throw it }
            }
            NPLogger.w(
                tag,
                "封面后台下载失败: ${song.name} - " +
                    "${error.javaClass.simpleName}: ${error.message}",
                error
            )
            null
        }
    }

    private fun downloadCoverCandidate(
        context: Context,
        songKey: String,
        coverUrl: String,
        coverFileName: String,
        batchSessionId: Long?,
        attemptId: Long?,
        requireActiveAttempt: Boolean,
        operationId: String?
    ): String? {
        val request = Request.Builder().url(coverUrl).build()
        return executeTrackedCall(
            request,
            songKey,
            operationId,
            requireActiveAttempt
        ) { response ->
            if (!response.isSuccessful) {
                throw IOException("封面请求失败: HTTP ${response.code}")
            }
            val body: ResponseBody = response.body
            val contentType = body.contentType()?.toString().orEmpty()
            if (contentType.isNotBlank() && !contentType.startsWith("image/", true)) {
                throw IOException("封面响应不是图片: $contentType")
            }
            val declaredLength = body.contentLength()
            val bytes = body.byteStream().use { input ->
                readCoverResponseBytes(input, declaredLength, maxResponseBytes)
            }
            ensureNotCancelled(
                songKey,
                "cover_downloaded",
                batchSessionId,
                attemptId,
                requireActiveAttempt,
                operationId
            )
            val copiedBytes = bytes.size.toLong()
            if (copiedBytes <= 0L) {
                throw IOException("封面写入为空")
            }
            if (!AudioDownloadTransferPolicy.isTransferSizeComplete(declaredLength, copiedBytes)) {
                throw IOException("封面写入不完整: $copiedBytes/$declaredLength")
            }
            val image = prepareDownloadedCoverImage(bytes, maxResponseBytes)
            val encoding = ManagedDownloadCoverAssetStore.resolveCoverEncoding(
                sourceDisplayName = coverFileName,
                detectedMimeType = image.mimeType,
                fallbackExtension = "jpg",
                fallbackMimeType = image.mimeType
            )
            ensureNotCancelled(
                songKey,
                "cover_commit",
                batchSessionId,
                attemptId,
                requireActiveAttempt,
                operationId
            )
            commitCover(
                context,
                image.bytes,
                ManagedDownloadCoverAssetStore.replaceCoverFileExtension(coverFileName, encoding.extension),
                encoding.mimeType,
                songKey,
                batchSessionId,
                attemptId,
                requireActiveAttempt,
                operationId
            )
        }
    }

    companion object {
        internal fun buildCoverSidecarFileName(baseName: String, songKey: String): String {
            val suffix = ManagedDownloadStorageNaming.coverStableKeySuffix(songKey)
            return "$baseName-$suffix.jpg"
        }

        internal fun readCoverResponseBytes(
            input: InputStream,
            declaredLength: Long,
            maxResponseBytes: Long
        ): ByteArray {
            if (declaredLength > maxResponseBytes) {
                throw IOException(
                    "封面响应过大: declared=$declaredLength, limit=$maxResponseBytes"
                )
            }
            return try {
                input.readBytesLimited(maxResponseBytes)
            } catch (error: IllegalArgumentException) {
                throw IOException("封面响应超过大小限制: $maxResponseBytes", error)
            }
        }
    }
}

internal const val MAX_COVER_RESPONSE_BYTES = MAX_SOURCE_COVER_BYTES

internal const val COVER_DOWNLOAD_MAX_ATTEMPTS = 3

internal const val COVER_DOWNLOAD_RETRY_DELAY_MS = 250L

internal fun readCoverResponseBytes(
    input: InputStream,
    declaredLength: Long
): ByteArray = AudioDownloadCoverCoordinator.readCoverResponseBytes(
    input = input,
    declaredLength = declaredLength,
    maxResponseBytes = MAX_COVER_RESPONSE_BYTES
)
