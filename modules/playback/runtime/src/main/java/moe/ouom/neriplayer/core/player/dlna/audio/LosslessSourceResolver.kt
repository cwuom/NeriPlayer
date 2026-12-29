package moe.ouom.neriplayer.core.player.dlna.audio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.StatFs
import android.os.storage.StorageManager
import androidx.core.graphics.scale
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.common.io.readBytesLimited
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.dlna.protocol.DlnaProtocolInfo
import moe.ouom.neriplayer.core.player.dlna.protocol.FlacHeaderInspector
import moe.ouom.neriplayer.core.player.dlna.protocol.FlacVorbisCommentWriter
import moe.ouom.neriplayer.core.player.dlna.protocol.Mp3Id3TagWriter
import moe.ouom.neriplayer.core.player.dlna.protocol.Mp4MetadataWriter
import moe.ouom.neriplayer.core.player.dlna.protocol.WavId3TagBuilder
import moe.ouom.neriplayer.core.player.dlna.server.DlnaMediaServer
import moe.ouom.neriplayer.core.player.media.PlaybackMediaItemFactory
import moe.ouom.neriplayer.data.local.media.LocalMediaSupport
import moe.ouom.neriplayer.data.local.media.localMediaUri
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.playback.SongUrlResult
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaAudioQualityReport
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaDevice
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaDeviceOptions
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaPlaybackSnapshot
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaStreamMode
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.platform.bilibili.api.stream.isBiliStreamHost
import moe.ouom.neriplayer.platform.bilibili.api.stream.isBiliStreamUrl
import moe.ouom.neriplayer.platform.youtube.api.transport.extractYouTubeMusicVideoId
import moe.ouom.neriplayer.platform.youtube.api.transport.youtubeMusicThumbnailUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale

/**
 * Resolves, caches locally, verifies lossless audio integrity (hash + header),
 * optionally decodes to raw PCM + WAV/ID3v2.3, and produces an immutable
 * [PreparedCastMedia] bound to a single playback generation.
 */
class LosslessSourceResolver(
    private val context: Context,
    private val okHttpClient: OkHttpClient,
    private val biliCookieHeaderProvider: () -> String,
    private val getLocalizedString: (Int, Array<out Any>) -> String = { resId, args ->
        if (args.isEmpty()) context.getString(resId) else context.getString(resId, *args)
    }
) {
    companion object {
        private val stagingOwnershipLock = Any()
        private val stagingOwners = HashMap<String, Int>()
        private const val STAGING_DIR_NAME = "dlna_staging"
        private const val MAX_STAGING_BYTES = 512L * 1024L * 1024L
        // RIFF 的 32 位长度字段上限是 4 GiB，再留一半余量；同时给系统留出 256 MiB 可用空间
        internal const val MAX_WAV_FALLBACK_PCM_BYTES = 2L * 1024L * 1024L * 1024L
        internal const val STAGING_FREE_SPACE_RESERVE_BYTES = 256L * 1024L * 1024L

        internal fun wavFallbackPcmBudgetBytes(usableSpaceBytes: Long): Long =
            minOf(MAX_WAV_FALLBACK_PCM_BYTES, (usableSpaceBytes - STAGING_FREE_SPACE_RESERVE_BYTES).coerceAtLeast(0L))
        private const val MAX_COVER_DIMENSION = 1024
        private const val MAX_COVER_SOURCE_BYTES = 8L * 1024L * 1024L
        private const val BILI_USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

        internal fun buildStableRemoteStagingKey(
            songKey: String,
            url: String,
            audioInfo: PlaybackAudioInfo?,
            isPreviewClip: Boolean = false,
            representationIdentity: String? = null,
            cacheKeyOverride: String? = null,
            expectedContentLength: Long? = null
        ): String {
            val urlWithoutQuery = url.substringBefore('?')
            val extHint = fileExtensionForMime(
                audioInfo?.mimeType.orEmpty(),
                File(urlWithoutQuery)
            )
            val previewToken = if (isPreviewClip) "preview" else "full"
            val repToken = representationIdentity?.trim().orEmpty()
            val overrideToken = cacheKeyOverride?.trim().orEmpty()
            val lenToken = expectedContentLength?.takeIf { it > 0L }?.toString().orEmpty()
            val specToken = "${audioInfo?.source?.name.orEmpty()}:${audioInfo?.codecLabel.orEmpty()}:" +
                "${audioInfo?.bitrateKbps ?: 0}:${audioInfo?.sampleRateHz ?: 0}:" +
                "${audioInfo?.bitDepth ?: 0}:${audioInfo?.channelCount ?: 0}"
            val unannotatedPathFallback = if (
                audioInfo == null && repToken.isEmpty() && overrideToken.isEmpty() && lenToken.isEmpty()
            ) {
                extractUrlResourcePath(urlWithoutQuery)
            } else {
                ""
            }
            val raw = if (songKey.isNotBlank()) {
                "$songKey|$previewToken|${audioInfo?.qualityKey.orEmpty()}|${audioInfo?.mimeType.orEmpty()}|" +
                    "$repToken|$overrideToken|$lenToken|$specToken|$unannotatedPathFallback|$extHint"
            } else {
                "$urlWithoutQuery|$previewToken|$repToken|$overrideToken|$lenToken"
            }
            return sha256Hex(raw.toByteArray()).take(24)
        }

        private fun extractUrlResourcePath(urlWithoutQuery: String): String {
            val schemeEnd = urlWithoutQuery.indexOf("://")
            if (schemeEnd < 0) return urlWithoutQuery
            val pathStart = urlWithoutQuery.indexOf('/', schemeEnd + 3)
            return if (pathStart >= 0) urlWithoutQuery.substring(pathStart) else ""
        }

        internal fun evictStagingDirectory(
            dir: File,
            maxBytes: Long = MAX_STAGING_BYTES,
            pinnedPaths: Set<String> = emptySet()
        ) {
            synchronized(stagingOwnershipLock) {
                val files = dir.listFiles()?.filter { it.isFile }.orEmpty()
                var total = files.sumOf { it.length() }
                if (total <= maxBytes) return
                val targetBytes = (maxBytes * 3L) / 4L
                for (file in files.sortedBy { it.lastModified() }) {
                    if (total <= targetBytes) break
                    if (file.absolutePath in pinnedPaths || file.absolutePath in stagingOwners ||
                        isInFlightTempFileName(file.name)
                    ) continue
                    val len = file.length()
                    if (file.delete()) total -= len
                }
            }
        }

        private fun isInFlightTempFileName(name: String): Boolean {
            return name.endsWith(".tmp") || name.endsWith("_tmp")
        }

        private fun sha256Hex(bytes: ByteArray): String {
            return MessageDigest.getInstance("SHA-256")
                .digest(bytes)
                .joinToString("") { "%02x".format(it) }
        }

        private fun fileExtensionForMime(mimeType: String, file: File): String {
            return when (mimeType.lowercase(Locale.US)) {
                "audio/x-flac", "audio/flac" -> "flac"
                "audio/wav", "audio/x-wav" -> "wav"
                "audio/alac", "audio/mp4", "audio/m4a" -> "m4a"
                "audio/aac" -> "aac"
                "audio/mpeg", "audio/mp3" -> "mp3"
                "audio/ogg" -> "ogg"
                "audio/webm" -> "webm"
                else -> file.extension.ifBlank { "bin" }
            }
        }
    }

    sealed class ResolutionOutcome {
        data class Ready(
            val snapshot: DlnaPlaybackSnapshot,
            val streamContent: DlnaMediaServer.StreamContent,
            val streamExtension: String,
            val coverBytes: ByteArray?,
            val qualityReport: DlnaAudioQualityReport,
            private val preparation: Closeable? = null
        ) : ResolutionOutcome(), Closeable {
            override fun close() { preparation?.close() }
        }

        data class Blocked(
            val reason: String,
            val qualityReport: DlnaAudioQualityReport
        ) : ResolutionOutcome()

        data class Failed(val reason: String) : ResolutionOutcome()
    }

    private val stagingDir: File
        get() = File(context.cacheDir, STAGING_DIR_NAME).apply { mkdirs() }

    private class StagingPreparation : Closeable {
        val id: String = java.util.UUID.randomUUID().toString()
        private val paths = HashSet<String>()
        private var closed = false
        @Volatile
        var ready: ResolutionOutcome.Ready? = null

        fun retain(file: File) = synchronized(stagingOwnershipLock) {
            check(!closed) { "DLNA preparation is already closed" }
            val path = file.absolutePath
            if (paths.add(path)) stagingOwners[path] = (stagingOwners[path] ?: 0) + 1
        }

        fun retainExisting(file: File): File? {
            retain(file)
            return file.takeIf { it.isFile && it.length() > 0L }
        }

        override fun close() = synchronized(stagingOwnershipLock) {
            if (closed) return@synchronized
            closed = true
            paths.forEach { path ->
                val owners = checkNotNull(stagingOwners[path])
                if (owners == 1) stagingOwners.remove(path) else stagingOwners[path] = owners - 1
            }
            paths.clear()
            ready = null
        }
    }

    suspend fun prepareForCast(
        song: SongItem,
        generationId: Long,
        urlResult: SongUrlResult.Success,
        requestedLosslessQuality: Boolean,
        device: DlnaDevice,
        options: DlnaDeviceOptions,
        isCancelled: () -> Boolean,
        // 预取下一首时与当前曲目同 generation，需要独立标签避免单曲循环时暂存文件同名被删
        stagingTag: String = generationId.toString()
    ): ResolutionOutcome {
        val preparation = StagingPreparation()
        return try {
            val outcome = prepareCastSnapshot(
                song, generationId, urlResult, requestedLosslessQuality, device, options,
                isCancelled, "${stagingTag}_${preparation.id}", preparation
            )
            currentCoroutineContext().ensureActive()
            if (outcome !is ResolutionOutcome.Ready) preparation.close()
            preparation.ready = null
            outcome
        } catch (error: Throwable) {
            // withContext 可能在结果交接时取消，此时调用方拿不到 Ready，须在这里释放所有权
            runCatching { preparation.ready?.streamContent?.ephemeralFileToDeleteOnUnregister?.delete() }
            preparation.close()
            throw error
        }
    }

    private suspend fun prepareCastSnapshot(
        song: SongItem,
        generationId: Long,
        urlResult: SongUrlResult.Success,
        requestedLosslessQuality: Boolean,
        device: DlnaDevice,
        options: DlnaDeviceOptions,
        isCancelled: () -> Boolean,
        stagingTag: String,
        preparation: StagingPreparation
    ): ResolutionOutcome = withContext(Dispatchers.IO) {
        if (isCancelled()) return@withContext ResolutionOutcome.Failed("Cancelled")

        val sourceFile = materializeSourceFile(song, urlResult, isCancelled, preparation)
            ?: return@withContext ResolutionOutcome.Failed(
                getLocalizedString(CoreCommonR.string.dlna_err_materialize_failed, emptyArray())
            )

        if (isCancelled()) return@withContext ResolutionOutcome.Failed("Cancelled")

        // 暂存文件可能在解析途中被淘汰或截断，IO 失败按普通失败处理而不是抛出
        val inspectedAndHash = try {
            FlacHeaderInspector.inspectFile(sourceFile) to computeSha256(sourceFile)
        } catch (error: IOException) {
            NPLogger.w("NERI-DlnaCast", "inspect cast source failed: id=${song.id}, bytes=${sourceFile.length()}", error)
            return@withContext ResolutionOutcome.Failed(getLocalizedString(CoreCommonR.string.dlna_err_materialize_failed, emptyArray()))
        }
        val inspected = inspectedAndHash.first
        val sha256 = inspectedAndHash.second
        val decision = LosslessSourcePolicy.evaluate(
            inspected = inspected,
            audioInfo = urlResult.audioInfo,
            isPreviewClip = urlResult.isPreviewClip,
            requestedLosslessQuality = requestedLosslessQuality,
            device = device,
            options = options
        )

        val songKey = song.stableKey()
        val sourceType = urlResult.audioInfo?.source ?: PlaybackAudioSource.LOCAL

        when (decision) {
            is LosslessSourcePolicy.DeliveryDecision.Blocked -> {
                val localizedReason = when (decision.kind) {
                    LosslessSourcePolicy.BlockReasonKind.PREVIEW_CLIP ->
                        getLocalizedString(
                            CoreCommonR.string.dlna_strict_blocked_preview_detail,
                            arrayOf(decision.sourceSummary)
                        )
                    LosslessSourcePolicy.BlockReasonKind.LOSSY_SOURCE ->
                        getLocalizedString(
                            CoreCommonR.string.dlna_strict_blocked_lossy_detail,
                            arrayOf(decision.sourceSummary)
                        )
                    LosslessSourcePolicy.BlockReasonKind.WAV_UNSUPPORTED ->
                        getLocalizedString(CoreCommonR.string.dlna_blocked_wav_unsupported, emptyArray())
                    LosslessSourcePolicy.BlockReasonKind.FLAC_UNSUPPORTED_WAV_DISABLED ->
                        getLocalizedString(CoreCommonR.string.dlna_blocked_flac_unsupported, emptyArray())
                    LosslessSourcePolicy.BlockReasonKind.ALAC_REQUIRES_WAV_FALLBACK ->
                        getLocalizedString(CoreCommonR.string.dlna_blocked_alac_requires_wav, emptyArray())
                    LosslessSourcePolicy.BlockReasonKind.HTTP_TRANSPORT_UNSUPPORTED ->
                        getLocalizedString(CoreCommonR.string.dlna_blocked_http_transport_unsupported, emptyArray())
                }
                val report = DlnaAudioQualityReport(
                    songKey = songKey,
                    source = sourceType,
                    resolvedFormat = decision.resolvedFormat,
                    mimeType = decision.mimeType,
                    sampleRateHz = decision.sampleRateHz,
                    bitDepth = decision.bitDepth,
                    channelCount = inspected.channelCount,
                    bitrateKbps = urlResult.audioInfo?.bitrateKbps,
                    deliveryMode = DlnaStreamMode.ORIGINAL_FLAC,
                    degraded = true,
                    degradationReason = localizedReason,
                    strictLosslessBlocked = true,
                    blockReason = localizedReason,
                    sourceSha256 = sha256,
                    totalBytes = sourceFile.length()
                )
                ResolutionOutcome.Blocked(localizedReason, report)
            }

            is LosslessSourcePolicy.DeliveryDecision.Deliver -> {
                val localizedDegradation = when (decision.degradationKind) {
                    LosslessSourcePolicy.DegradationKind.LOSSY_SOURCE ->
                        getLocalizedString(
                            CoreCommonR.string.dlna_degraded_lossy_detail,
                            arrayOf(decision.sourceSummary)
                        )
                    LosslessSourcePolicy.DegradationKind.DOWNGRADED_TIER ->
                        getLocalizedString(
                            CoreCommonR.string.dlna_degraded_downgraded_detail,
                            arrayOf(decision.sourceSummary)
                        )
                    null -> null
                }
                val coverBytes = loadNormalizedCoverBytes(song, sourceFile)
                val durationMs = song.durationMs.takeIf { it > 0L } ?: (urlResult.durationMs ?: 0L)
                val normalizedMeta = DlnaTrackMetadataNormalizer.normalize(
                    song = song,
                    source = sourceType,
                    biliFallbackAlbum = getLocalizedString(CoreCommonR.string.dlna_album_fallback_bilibili, emptyArray()),
                    neteaseFallbackAlbum = getLocalizedString(CoreCommonR.string.dlna_album_fallback_netease, emptyArray()),
                    youtubeFallbackAlbum = getLocalizedString(CoreCommonR.string.dlna_album_fallback_youtube, emptyArray()),
                    localFallbackAlbum = getLocalizedString(CoreCommonR.string.dlna_album_fallback_local, emptyArray())
                )
                val embedContainerTags = options.wavEmbedId3Enabled || device.isLikelyShanlingEm7

                when (decision.mode) {
                    DlnaStreamMode.ORIGINAL_FLAC,
                    DlnaStreamMode.ADAPTIVE_DIRECT -> {
                        val protocolInfo = DlnaProtocolInfo.protocolInfoFor(
                            mode = decision.mode,
                            sinkProtocolInfo = device.sinkProtocolInfo,
                            mimeOverride = decision.mimeType
                        )
                        val contentType = DlnaProtocolInfo.contentTypeFor(
                            mode = decision.mode,
                            mimeOverride = decision.mimeType,
                            sinkProtocolInfo = device.sinkProtocolInfo
                        )
                        val contentFeatures = DlnaProtocolInfo.contentFeaturesFromProtocolInfo(protocolInfo)
                        val ext = fileExtensionForMime(contentType, sourceFile)
                        val servedFile = if (embedContainerTags) {
                            prepareTaggedStreamFile(
                                sourceFile = sourceFile,
                                inspected = inspected,
                                sha256 = sha256,
                                stagingTag = stagingTag,
                                metadata = normalizedMeta,
                                isCancelled = isCancelled,
                                preparation = preparation
                            )
                        } else {
                            sourceFile
                        }
                        if (isCancelled()) {
                            if (servedFile != sourceFile) runCatching { servedFile.delete() }
                            return@withContext ResolutionOutcome.Failed("Cancelled")
                        }
                        val streamContent = DlnaMediaServer.StreamContent.FileContent(
                            file = servedFile,
                            contentType = contentType,
                            contentFeatures = contentFeatures,
                            ephemeralFileToDeleteOnUnregister = servedFile.takeIf { it != sourceFile }
                        )
                        val snapshot = DlnaPlaybackSnapshot(
                            generationId = generationId,
                            songKey = songKey,
                            title = normalizedMeta.title,
                            artist = normalizedMeta.artist,
                            album = normalizedMeta.album,
                            durationMs = durationMs,
                            streamPath = "", // filled when registered on server
                            coverPath = null,
                            contentType = contentType,
                            protocolInfo = protocolInfo,
                            totalBytes = servedFile.length(),
                            sampleRateHz = decision.sampleRateHz,
                            bitDepth = decision.bitDepth,
                            channelCount = decision.channelCount,
                            streamMode = decision.mode
                        )
                        val report = DlnaAudioQualityReport(
                            songKey = songKey,
                            source = sourceType,
                            resolvedFormat = decision.resolvedFormat,
                            mimeType = contentType,
                            sampleRateHz = decision.sampleRateHz.takeIf { it > 0 },
                            bitDepth = decision.bitDepth.takeIf { it > 0 },
                            channelCount = decision.channelCount.takeIf { it > 0 },
                            bitrateKbps = urlResult.audioInfo?.bitrateKbps,
                            deliveryMode = decision.mode,
                            degraded = decision.degraded,
                            degradationReason = localizedDegradation,
                            strictLosslessBlocked = false,
                            sourceSha256 = sha256,
                            totalBytes = servedFile.length(),
                            headerPrefixBytes = 0
                        )
                        ResolutionOutcome.Ready(snapshot, streamContent, ext, coverBytes, report, preparation)
                            .also { preparation.ready = it }
                    }

                    DlnaStreamMode.LOSSLESS_WAV,
                    DlnaStreamMode.LOSSLESS_WAV_ID3 -> {
                        val wavContentType = DlnaProtocolInfo.contentTypeFor(
                            mode = decision.mode,
                            sinkProtocolInfo = device.sinkProtocolInfo
                        )
                        val wavProtocolInfo = DlnaProtocolInfo.protocolInfoFor(
                            mode = decision.mode,
                            sinkProtocolInfo = device.sinkProtocolInfo
                        )
                        val wavContentFeatures = DlnaProtocolInfo.contentFeaturesFromProtocolInfo(wavProtocolInfo)

                        // When source is already a verified lossless WAV and no ID3 tag embedding is needed,
                        // serve the original WAV container byte-for-byte so extensible fmt/channelMask & chunks stay intact.
                        if (inspected.format == FlacHeaderInspector.ContainerFormat.WAV &&
                            decision.mode == DlnaStreamMode.LOSSLESS_WAV
                        ) {
                            val totalLen = sourceFile.length()
                            val sr = inspected.sampleRateHz ?: decision.sampleRateHz
                            val bd = inspected.bitDepth ?: decision.bitDepth
                            val ch = inspected.channelCount ?: decision.channelCount
                            val streamContent = DlnaMediaServer.StreamContent.FileContent(
                                file = sourceFile,
                                contentType = wavContentType,
                                contentFeatures = wavContentFeatures
                            )
                            val snapshot = DlnaPlaybackSnapshot(
                                generationId = generationId,
                                songKey = songKey,
                                title = normalizedMeta.title,
                                artist = normalizedMeta.artist,
                                album = normalizedMeta.album,
                                durationMs = durationMs,
                                streamPath = "",
                                coverPath = null,
                                contentType = wavContentType,
                                protocolInfo = wavProtocolInfo,
                                totalBytes = totalLen,
                                sampleRateHz = sr,
                                bitDepth = bd,
                                channelCount = ch,
                                streamMode = DlnaStreamMode.LOSSLESS_WAV
                            )
                            val report = DlnaAudioQualityReport(
                                songKey = songKey,
                                source = sourceType,
                                resolvedFormat = "WAV",
                                mimeType = wavContentType,
                                sampleRateHz = sr.takeIf { it > 0 },
                                bitDepth = bd.takeIf { it > 0 },
                                channelCount = ch.takeIf { it > 0 },
                                bitrateKbps = if (sr > 0 && bd > 0 && ch > 0) {
                                    ((sr.toLong() * bd * ch) / 1000L).toInt()
                                } else {
                                    urlResult.audioInfo?.bitrateKbps
                                },
                                deliveryMode = DlnaStreamMode.LOSSLESS_WAV,
                                degraded = decision.degraded,
                                degradationReason = localizedDegradation,
                                strictLosslessBlocked = false,
                                sourceSha256 = sha256,
                                totalBytes = totalLen,
                                headerPrefixBytes = 0
                            )
                            return@withContext ResolutionOutcome.Ready(snapshot, streamContent, "wav", coverBytes, report, preparation)
                                .also { preparation.ready = it }
                        }

                        evictStagingIfNeeded(setOf(sourceFile.absolutePath))
                        val hintBitDepth = (inspected.bitDepth ?: urlResult.audioInfo?.bitDepth)?.takeIf { it > 0 }
                        val pcmBudget = wavFallbackPcmBudgetBytes(allocatableStagingBytes())
                        val estimatedPcm = LosslessWavDecoder.estimatePcmBytes(durationMs, inspected.sampleRateHz, inspected.channelCount, hintBitDepth)
                        if (estimatedPcm != null && estimatedPcm > pcmBudget) {
                            return@withContext ResolutionOutcome.Failed(wavTooLargeMessage())
                        }
                        val pcmCacheFile = File(stagingDir, "${sha256.take(24)}_$stagingTag.pcm")
                        preparation.retain(pcmCacheFile)
                        try {
                            val decoded = LosslessWavDecoder.decodeToPcmFile(
                                sourceFile = sourceFile,
                                inspected = inspected,
                                pcmOutputFile = pcmCacheFile,
                                hintBitDepth = hintBitDepth,
                                isCancelled = isCancelled,
                                maxPcmBytes = pcmBudget
                            )
                            if (isCancelled()) {
                                if (decoded.pcmFile != sourceFile) runCatching { decoded.pcmFile.delete() }
                                return@withContext ResolutionOutcome.Failed("Cancelled")
                            }
                            val id3Chunk = if (decision.mode == DlnaStreamMode.LOSSLESS_WAV_ID3) {
                                WavId3TagBuilder.buildId3Chunk(
                                    title = normalizedMeta.title,
                                    artist = normalizedMeta.artist,
                                    album = normalizedMeta.album
                                )
                            } else {
                                ByteArray(0)
                            }
                            val effectiveWavMode = if (id3Chunk.isNotEmpty() && decision.mode == DlnaStreamMode.LOSSLESS_WAV_ID3) {
                                DlnaStreamMode.LOSSLESS_WAV_ID3
                            } else {
                                DlnaStreamMode.LOSSLESS_WAV
                            }
                            // If ID3 chunk ended up empty on a WAV source, serve original WAV directly
                            if (inspected.format == FlacHeaderInspector.ContainerFormat.WAV && id3Chunk.isEmpty()) {
                                val totalLen = sourceFile.length()
                                val streamContent = DlnaMediaServer.StreamContent.FileContent(
                                    file = sourceFile,
                                    contentType = wavContentType,
                                    contentFeatures = wavContentFeatures
                                )
                                val snapshot = DlnaPlaybackSnapshot(
                                    generationId = generationId,
                                    songKey = songKey,
                                    title = normalizedMeta.title,
                                    artist = normalizedMeta.artist,
                                    album = normalizedMeta.album,
                                    durationMs = durationMs,
                                    streamPath = "",
                                    coverPath = null,
                                    contentType = wavContentType,
                                    protocolInfo = wavProtocolInfo,
                                    totalBytes = totalLen,
                                    sampleRateHz = decoded.sampleRateHz,
                                    bitDepth = decoded.bitsPerSample,
                                    channelCount = decoded.channelCount,
                                    streamMode = DlnaStreamMode.LOSSLESS_WAV
                                )
                                val report = DlnaAudioQualityReport(
                                    songKey = songKey,
                                    source = sourceType,
                                    resolvedFormat = "WAV",
                                    mimeType = wavContentType,
                                    sampleRateHz = decoded.sampleRateHz,
                                    bitDepth = decoded.bitsPerSample,
                                    channelCount = decoded.channelCount,
                                    bitrateKbps = ((decoded.sampleRateHz.toLong() * decoded.bitsPerSample * decoded.channelCount) / 1000L).toInt(),
                                    deliveryMode = DlnaStreamMode.LOSSLESS_WAV,
                                    degraded = decision.degraded,
                                    degradationReason = localizedDegradation,
                                    strictLosslessBlocked = false,
                                    sourceSha256 = sha256,
                                    totalBytes = totalLen,
                                    headerPrefixBytes = 0
                                )
                                return@withContext ResolutionOutcome.Ready(snapshot, streamContent, "wav", coverBytes, report, preparation)
                                    .also { preparation.ready = it }
                            }
                            val layout = WavId3TagBuilder.buildWavLayout(
                                sampleRateHz = decoded.sampleRateHz,
                                bitsPerSample = decoded.bitsPerSample,
                                channels = decoded.channelCount,
                                pcmDataBytes = decoded.pcmDataBytes,
                                id3Chunk = id3Chunk,
                                channelMask = decoded.channelMask,
                                validBitsPerSample = decoded.validBitsPerSample,
                                useExtensibleHeader = decoded.isExtensibleWave
                            )
                            val effectiveContentType = DlnaProtocolInfo.contentTypeFor(
                                mode = effectiveWavMode,
                                sinkProtocolInfo = device.sinkProtocolInfo
                            )
                            val protocolInfo = DlnaProtocolInfo.protocolInfoFor(
                                mode = effectiveWavMode,
                                sinkProtocolInfo = device.sinkProtocolInfo
                            )
                            val contentFeatures = DlnaProtocolInfo.contentFeaturesFromProtocolInfo(protocolInfo)
                            val streamContent = DlnaMediaServer.StreamContent.HybridWavContent(
                                headerPrefix = layout.headerBytes,
                                pcmFile = decoded.pcmFile,
                                pcmDataOffsetInFile = decoded.pcmDataOffsetInFile,
                                pcmDataLength = decoded.pcmDataBytes,
                                contentType = effectiveContentType,
                                contentFeatures = contentFeatures,
                                ephemeralFileToDeleteOnUnregister = decoded.pcmFile.takeIf { it != sourceFile }
                            )
                            val snapshot = DlnaPlaybackSnapshot(
                                generationId = generationId,
                                songKey = songKey,
                                title = normalizedMeta.title,
                                artist = normalizedMeta.artist,
                                album = normalizedMeta.album,
                                durationMs = durationMs,
                                streamPath = "",
                                coverPath = null,
                                contentType = effectiveContentType,
                                protocolInfo = protocolInfo,
                                totalBytes = layout.totalBytes,
                                sampleRateHz = decoded.sampleRateHz,
                                bitDepth = decoded.bitsPerSample,
                                channelCount = decoded.channelCount,
                                streamMode = effectiveWavMode
                            )
                            val report = DlnaAudioQualityReport(
                                songKey = songKey,
                                source = sourceType,
                                resolvedFormat = if (effectiveWavMode == DlnaStreamMode.LOSSLESS_WAV_ID3) {
                                    "${decision.resolvedFormat} -> WAV+ID3"
                                } else {
                                    "${decision.resolvedFormat} -> WAV"
                                },
                                mimeType = effectiveContentType,
                                sampleRateHz = decoded.sampleRateHz,
                                bitDepth = decoded.bitsPerSample,
                                channelCount = decoded.channelCount,
                                bitrateKbps = ((decoded.sampleRateHz.toLong() * decoded.bitsPerSample * decoded.channelCount) / 1000L).toInt(),
                                deliveryMode = effectiveWavMode,
                                degraded = decision.degraded,
                                degradationReason = localizedDegradation,
                                strictLosslessBlocked = false,
                                sourceSha256 = sha256,
                                totalBytes = layout.totalBytes,
                                headerPrefixBytes = layout.headerBytes.size
                            )
                            ResolutionOutcome.Ready(snapshot, streamContent, "wav", coverBytes, report, preparation)
                                .also { preparation.ready = it }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            if (pcmCacheFile != sourceFile) runCatching { pcmCacheFile.delete() }
                            throw e
                        } catch (_: LosslessWavDecoder.PcmSizeLimitExceededException) {
                            if (pcmCacheFile != sourceFile) runCatching { pcmCacheFile.delete() }
                            ResolutionOutcome.Failed(wavTooLargeMessage())
                        } catch (t: Throwable) {
                            if (pcmCacheFile != sourceFile) runCatching { pcmCacheFile.delete() }
                            NPLogger.w("NERI-DlnaCast", "decode cast source to PCM failed: id=${song.id}, mode=${decision.mode}", t)
                            ResolutionOutcome.Failed(t.message ?: getLocalizedString(CoreCommonR.string.dlna_err_materialize_failed, emptyArray()))
                        }
                    }
                }
            }
        }
    }

    private fun materializeSourceFile(
        song: SongItem,
        urlResult: SongUrlResult.Success,
        isCancelled: () -> Boolean,
        preparation: StagingPreparation
    ): File? {
        val url = urlResult.url.trim()
        if (url.isEmpty()) return null

        // Direct local file path or file:// URI
        if (url.startsWith("/") || (!url.contains("://") && File(url).isFile)) {
            return preparation.retainExisting(File(url))
        }
        val uri = runCatching { url.toUri() }.getOrNull()
        if (uri?.scheme.equals("file", ignoreCase = true)) {
            return uri?.path?.let(::File)?.let(preparation::retainExisting)
        }
        if (uri?.scheme.equals("content", ignoreCase = true)) {
            return copyContentUriToStaging(uri!!, song.stableKey(), isCancelled, preparation)
        }
        if (url.startsWith("http://", ignoreCase = true) ||
            url.startsWith("https://", ignoreCase = true)
        ) {
            if (url.startsWith("http://offline.cache/", ignoreCase = true)) {
                return null
            }
            val urls = urlResult.playbackUrls()
            for (candidateUrl in urls) {
                if (isCancelled()) return null
                val downloaded = downloadRemoteToStaging(
                    url = candidateUrl,
                    // 同一视频的几首歌算同一首，没写明分 P 时放的不一定是同一段
                    songKey = listOfNotNull(song.stableKey(), PlaybackMediaItemFactory.biliPartTag(song)).joinToString("|"),
                    isBilibiliSong = song.channelId.equals("bilibili", ignoreCase = true) ||
                        song.album.startsWith("Bilibili", ignoreCase = true),
                    audioInfo = urlResult.audioInfo,
                    isPreviewClip = urlResult.isPreviewClip,
                    representationIdentity = urlResult.representationIdentity,
                    cacheKeyOverride = urlResult.cacheKeyOverride,
                    expectedContentLength = urlResult.expectedContentLength,
                    isCancelled = isCancelled,
                    preparation = preparation
                )
                if (downloaded != null) return downloaded
            }
        }
        // Fallback: try song.localMediaUri if present
        val localUri = song.localMediaUri()
        if (localUri != null) {
            if (localUri.scheme.equals("file", ignoreCase = true)) {
                localUri.path?.let(::File)?.let(preparation::retainExisting)?.let { return it }
            }
            if (localUri.scheme.equals("content", ignoreCase = true)) {
                return copyContentUriToStaging(localUri, song.stableKey(), isCancelled, preparation)
            }
        }
        return null
    }

    private val tempAttemptCounter = java.util.concurrent.atomic.AtomicLong(0L)
    @Volatile
    var pinnedPathsProvider: () -> Set<String> = { emptySet() }

    private fun copyContentUriToStaging(
        uri: Uri,
        songKey: String,
        isCancelled: () -> Boolean,
        preparation: StagingPreparation
    ): File? {
        val keyHash = sha256Hex(songKey.toByteArray()).take(24)
        evictStagingIfNeeded()
        val tmp = File(stagingDir, "local_${keyHash}_${java.util.UUID.randomUUID()}.tmp")
        val digest = MessageDigest.getInstance("SHA-256")
        return try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(tmp).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (!isCancelled()) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        out.write(buf, 0, read)
                        digest.update(buf, 0, read)
                    }
                }
            } ?: return null
            if (isCancelled() || tmp.length() <= 0L) return null
            // URI 可以原地更新，按内容保留不可变快照，避免覆盖仍在投送或并发准备的旧版本
            val contentHash = digest.digest().joinToString("") { "%02x".format(it) }
            val target = File(stagingDir, "local_${keyHash}_$contentHash.audio")
            preparation.retain(target)
            if (target.isFile && target.length() == tmp.length()) {
                target.setLastModified(System.currentTimeMillis())
                return target
            }
            if (!tmp.renameTo(target)) return null
            target
        } catch (error: Throwable) {
            NPLogger.w("NERI-DlnaCast", "copy local audio for casting failed: ${moe.ouom.neriplayer.common.logging.playbackLogReference(uri.toString())}", error); null
        } finally {
            tmp.delete()
        }
    }

    private fun downloadRemoteToStaging(
        url: String,
        songKey: String,
        isBilibiliSong: Boolean,
        audioInfo: PlaybackAudioInfo?,
        isPreviewClip: Boolean,
        representationIdentity: String?,
        cacheKeyOverride: String?,
        expectedContentLength: Long?,
        isCancelled: () -> Boolean,
        preparation: StagingPreparation
    ): File? {
        val cacheId = buildStableRemoteStagingKey(
            songKey = songKey,
            url = url,
            audioInfo = audioInfo,
            isPreviewClip = isPreviewClip,
            representationIdentity = representationIdentity,
            cacheKeyOverride = cacheKeyOverride,
            expectedContentLength = expectedContentLength
        )
        val expectedLen = expectedContentLength?.takeIf { it > 0L }
        val target = File(stagingDir, "remote_$cacheId.audio")
        preparation.retain(target)
        if (target.isFile && target.length() > 0L && (expectedLen == null || target.length() == expectedLen)) {
            target.setLastModified(System.currentTimeMillis())
            return target
        }
        evictStagingIfNeeded(setOf(target.absolutePath))
        val attemptId = tempAttemptCounter.incrementAndGet()
        val tmp = File(stagingDir, "remote_${cacheId}_$attemptId.tmp")
        var committed = false
        return try {
            val builder = Request.Builder().url(url).get()
            val uri = runCatching { url.toUri() }.getOrNull()
            val host = uri?.host?.lowercase(Locale.US).orEmpty()
            val isBiliUrl = isBiliStreamHost(host) || isBiliStreamUrl(url)
            if (isBiliUrl || isBilibiliSong) {
                builder.header("Referer", "https://www.bilibili.com")
                builder.header("User-Agent", BILI_USER_AGENT)
                if (isBiliUrl && url.startsWith("https://", ignoreCase = true)) {
                    val cookies = biliCookieHeaderProvider()
                    if (cookies.isNotBlank()) {
                        builder.header("Cookie", cookies)
                    }
                }
            }
            val call = okHttpClient.newCall(builder.build())
            call.execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body
                body.byteStream().use { input ->
                    FileOutputStream(tmp).use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (!isCancelled()) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            out.write(buf, 0, read)
                        }
                    }
                }
            }
            if (isCancelled() || tmp.length() <= 0L) return null
            if (expectedLen != null && tmp.length() != expectedLen) return null
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) return null
            committed = true
            target
        } catch (error: Throwable) {
            NPLogger.w("NERI-DlnaCast", "download cast source failed: ${moe.ouom.neriplayer.common.logging.playbackLogReference(url)}", error); null
        } finally {
            if (!committed) tmp.delete()
        }
    }

    private fun loadNormalizedCoverBytes(song: SongItem, sourceFile: File): ByteArray? {
        val candidates = buildList {
            song.customCoverUrl?.trim()?.takeIf { it.isNotBlank() }?.let(::add)
            song.coverUrl?.trim()?.takeIf { it.isNotBlank() }?.let(::add)
            song.originalCoverUrl?.trim()?.takeIf { it.isNotBlank() }?.let(::add)
            extractYouTubeMusicVideoId(song.mediaUri)?.takeIf { it.isNotBlank() }?.let { videoId ->
                add(youtubeMusicThumbnailUrl(videoId))
            }
            song.localMediaUri()?.let { localUri ->
                runCatching {
                    LocalMediaSupport.inspectQuick(context, localUri, includeAudioTrackInfo = false)
                }.getOrNull()?.coverUri?.takeIf { it.isNotBlank() }?.let(::add)
            }
        }.distinct()

        for (candidate in candidates) {
            val bytes = readCoverBytes(candidate) ?: continue
            val normalized = normalizeCoverToJpegOrPng(bytes)
            if (normalized != null) return normalized
        }

        // Embedded artwork fallback directly from the materialized audio file (local FLAC/MP3/M4A)
        val embedded = extractEmbeddedCoverFromFile(sourceFile) ?: return null
        return normalizeCoverToJpegOrPng(embedded)
    }

    private fun extractEmbeddedCoverFromFile(file: File): ByteArray? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever.embeddedPicture?.takeIf { it.isNotEmpty() }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun readCoverBytes(rawReference: String): ByteArray? {
        val reference = if (rawReference.startsWith("//")) "https:$rawReference" else rawReference
        return runCatching {
            when {
                reference.startsWith("/") || (!reference.contains("://") && File(reference).isFile) ->
                    readCoverFile(File(reference))
                reference.startsWith("file://", ignoreCase = true) ->
                    reference.toUri().path?.let(::File)?.let(::readCoverFile)
                reference.startsWith("content://", ignoreCase = true) ->
                    context.contentResolver.openInputStream(reference.toUri())?.use {
                        it.readBytesLimited(MAX_COVER_SOURCE_BYTES)
                    }
                reference.startsWith("http://", ignoreCase = true) ||
                    reference.startsWith("https://", ignoreCase = true) -> {
                    val reqBuilder = Request.Builder().url(reference).get()
                    val host = runCatching { reference.toUri().host?.lowercase(Locale.US) }.getOrNull().orEmpty()
                    if (host.endsWith("hdslb.com") || host.endsWith("biliimg.com")) {
                        reqBuilder.header("Referer", "https://www.bilibili.com")
                        reqBuilder.header("User-Agent", BILI_USER_AGENT)
                    }
                    okHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
                        if (resp.isSuccessful && resp.body.contentLength() <= MAX_COVER_SOURCE_BYTES) {
                            resp.body.byteStream().use { it.readBytesLimited(MAX_COVER_SOURCE_BYTES) }
                        } else null
                    }
                }
                else -> null
            }
        }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    private fun readCoverFile(file: File): ByteArray? =
        file.takeIf { it.isFile && it.length() <= MAX_COVER_SOURCE_BYTES }
            ?.inputStream()?.use { it.readBytesLimited(MAX_COVER_SOURCE_BYTES) }

    private fun normalizeCoverToJpegOrPng(raw: ByteArray): ByteArray? {
        if (raw.size > MAX_COVER_SOURCE_BYTES) return null
        // Already JPEG or PNG within reasonable size -> keep original bytes
        val isPng = raw.size >= 8 && raw[0] == 0x89.toByte() && raw[1] == 0x50.toByte()
        val isJpeg = raw.size >= 3 && raw[0] == 0xFF.toByte() && raw[1] == 0xD8.toByte()
        if ((isPng || isJpeg) && raw.size <= 2 * 1024 * 1024) {
            return raw
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sampleSize = 1
        while ((bounds.outWidth / sampleSize) > MAX_COVER_DIMENSION * 2 ||
            (bounds.outHeight / sampleSize) > MAX_COVER_DIMENSION * 2
        ) {
            sampleSize *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val bitmap = BitmapFactory.decodeByteArray(raw, 0, raw.size, decodeOpts) ?: return null
        val scaled = if (bitmap.width > MAX_COVER_DIMENSION || bitmap.height > MAX_COVER_DIMENSION) {
            val scale = minOf(
                MAX_COVER_DIMENSION.toFloat() / bitmap.width,
                MAX_COVER_DIMENSION.toFloat() / bitmap.height
            )
            val w = (bitmap.width * scale).toInt().coerceAtLeast(1)
            val h = (bitmap.height * scale).toInt().coerceAtLeast(1)
            bitmap.scale(w, h, filter = true).also {
                if (it !== bitmap) bitmap.recycle()
            }
        } else {
            bitmap
        }
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 90, out)
        scaled.recycle()
        return out.toByteArray()
    }

    private fun evictStagingIfNeeded(extraPinned: Set<String> = emptySet()) {
        synchronized(stagingOwnershipLock) {
            val pinned = pinnedPathsProvider() + extraPinned
            evictStagingDirectory(stagingDir, MAX_STAGING_BYTES, pinned)
        }
    }

    fun clearStaging() {
        stagingDir.listFiles()?.forEach { it.delete() }
    }

    private fun prepareTaggedStreamFile(
        sourceFile: File,
        inspected: FlacHeaderInspector.InspectedAudio,
        sha256: String,
        stagingTag: String,
        metadata: DlnaTrackMetadataNormalizer.NormalizedMetadata,
        isCancelled: () -> Boolean,
        preparation: StagingPreparation
    ): File {
        if (isCancelled()) return sourceFile
        evictStagingIfNeeded(setOf(sourceFile.absolutePath))
        val tagSig = sha256Hex("${metadata.title}|${metadata.artist}|${metadata.album}".toByteArray()).take(10)
        return when (inspected.format) {
            FlacHeaderInspector.ContainerFormat.FLAC -> {
                val tagged = File(stagingDir, "tagged_${sha256.take(16)}_${tagSig}_$stagingTag.flac")
                preparation.retain(tagged)
                if (FlacVorbisCommentWriter.writeTags(sourceFile, tagged, metadata.title, metadata.artist, metadata.album)) {
                    tagged
                } else {
                    sourceFile
                }
            }
            FlacHeaderInspector.ContainerFormat.MP3 -> {
                val tagged = File(stagingDir, "tagged_${sha256.take(16)}_${tagSig}_$stagingTag.mp3")
                preparation.retain(tagged)
                if (Mp3Id3TagWriter.writeTags(sourceFile, tagged, metadata.title, metadata.artist, metadata.album)) {
                    tagged
                } else {
                    sourceFile
                }
            }
            FlacHeaderInspector.ContainerFormat.AAC_OR_MP4,
            FlacHeaderInspector.ContainerFormat.ALAC_MP4 -> {
                val defragmented = if (Mp4MetadataWriter.hasMoofBox(sourceFile)) {
                    val m4a = File(stagingDir, "defrag_${sha256.take(16)}_$stagingTag.m4a")
                    preparation.retain(m4a)
                    Mp4Defragmenter.defragmentIfNeeded(sourceFile, m4a, isCancelled)
                } else {
                    sourceFile
                }
                val tagged = File(stagingDir, "tagged_${sha256.take(16)}_${tagSig}_$stagingTag.m4a")
                preparation.retain(tagged)
                val wrote = Mp4MetadataWriter.writeTags(
                    sourceFile = defragmented,
                    targetFile = tagged,
                    title = metadata.title,
                    artist = metadata.artist,
                    album = metadata.album
                )
                if (defragmented != sourceFile && wrote) {
                    defragmented.delete()
                }
                if (wrote) tagged else defragmented
            }
            else -> sourceFile
        }
    }

    // getAllocatableBytes 会把系统可回收的缓存算进去，比 usableSpace 更接近实际能写入的量
    private fun allocatableStagingBytes(): Long = runCatching {
        val storage = context.getSystemService(StorageManager::class.java)
        storage.getAllocatableBytes(storage.getUuidForPath(stagingDir))
    }.getOrElse { runCatching { StatFs(stagingDir.path).availableBytes }.getOrDefault(0L) }

    private fun wavTooLargeMessage(): String =
        getLocalizedString(CoreCommonR.string.dlna_err_wav_fallback_too_large, emptyArray())

    private fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        FileInputStream(file).use { input ->
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
