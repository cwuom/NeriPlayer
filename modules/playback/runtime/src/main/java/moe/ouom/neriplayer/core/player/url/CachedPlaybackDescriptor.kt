@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package moe.ouom.neriplayer.core.player.url

import androidx.annotation.VisibleForTesting
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.Cache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.core.player.lifecycle.recordStorageCacheOwner
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.extension.ModLevelOption
import moe.ouom.neriplayer.data.model.extension.ModQualityKey
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.playback.PlaybackQualityOption
import org.json.JSONArray
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.security.MessageDigest
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.url.cache.keepForPart

internal const val CACHED_PLAYBACK_DESCRIPTOR_VERSION = 2
internal const val CACHED_PLAYBACK_DESCRIPTOR_METADATA_KEY =
    "${ContentMetadata.KEY_CUSTOM_PREFIX}neriplayer_playback_descriptor"
internal const val CACHED_PLAYBACK_CACHE_UNSAFE_METADATA_KEY =
    "${ContentMetadata.KEY_CUSTOM_PREFIX}neriplayer_playback_cache_unsafe"

private const val CACHED_PLAYBACK_CACHE_UNSAFE_VALUE = "1"

internal enum class CachedPlaybackDescriptorSynchronizationResult {
    APPLIED,
    NO_METADATA,
    SKIPPED,
    CACHE_UNUSABLE
}

internal data class CachedPlaybackDescriptor(
    val version: Int,
    val source: PlaybackAudioSource,
    val qualityKey: String?,
    val mimeType: String?,
    val codecLabel: String?,
    val bitrateKbps: Int?,
    val sampleRateHz: Int?,
    val bitDepth: Int?,
    val channelCount: Int?,
    val qualityOptionKeys: List<String>,
    val expectedContentLength: Long?,
    val representationIdentity: String?,
    val representationFingerprint: String,
    /** 只用于显示，不参与比较：换个名字的同一份音频仍然可用 */
    val sourceName: String? = null,
    /** 模组自己起的音质名字，同样只用于显示。模组卸载以后还说得出缓存的是哪一档 */
    val ownLevels: List<ModLevelOption> = emptyList()
)

internal fun cachedPlaybackDescriptorFromAudioInfo(
    audioInfo: PlaybackAudioInfo,
    expectedContentLength: Long?,
    representationIdentity: String? = null
): CachedPlaybackDescriptor {
    val descriptor = CachedPlaybackDescriptor(
        version = CACHED_PLAYBACK_DESCRIPTOR_VERSION,
        source = audioInfo.source,
        qualityKey = audioInfo.qualityKey.normalizedDescriptorValue(),
        mimeType = audioInfo.mimeType.normalizedDescriptorValue(),
        codecLabel = audioInfo.codecLabel.normalizedDescriptorValue(),
        bitrateKbps = audioInfo.bitrateKbps,
        sampleRateHz = audioInfo.sampleRateHz,
        bitDepth = audioInfo.bitDepth,
        channelCount = audioInfo.channelCount,
        qualityOptionKeys = audioInfo.qualityOptions
            .mapNotNull { it.key.normalizedDescriptorValue() }
            .distinct(),
        expectedContentLength = expectedContentLength?.takeIf { it > 0L },
        representationIdentity = representationIdentity.normalizedDescriptorValue(),
        representationFingerprint = "",
        sourceName = audioInfo.sourceName.normalizedDescriptorValue(),
        ownLevels = ownLevelsOf(audioInfo)
    )
    return descriptor.copy(representationFingerprint = descriptor.fingerprint())
}

private fun ownLevelsOf(audioInfo: PlaybackAudioInfo): List<ModLevelOption> {
    val current = audioInfo.qualityKey?.let { ModLevelOption(it, audioInfo.qualityLabel) }
    return (audioInfo.qualityOptions.map { ModLevelOption(it.key, it.label, it.detail) } + listOfNotNull(current))
        .filter { ModQualityKey.idOf(it.key) != null }.distinctBy(ModLevelOption::key)
}

private fun String?.normalizedDescriptorValue(): String? = this
    ?.trim()
    ?.takeIf { it.isNotBlank() }

private fun CachedPlaybackDescriptor.fingerprint(): String {
    val canonical = listOf(
        source.name,
        qualityKey.orEmpty(),
        mimeType.orEmpty(),
        codecLabel.orEmpty(),
        bitrateKbps?.toString().orEmpty(),
        sampleRateHz?.toString().orEmpty(),
        bitDepth?.toString().orEmpty(),
        channelCount?.toString().orEmpty(),
        qualityOptionKeys.joinToString(separator = ","),
        expectedContentLength?.toString().orEmpty(),
        representationIdentity.orEmpty()
    ).joinToString(separator = "|")
    return MessageDigest.getInstance("SHA-256")
        .digest(canonical.toByteArray(Charsets.UTF_8))
        .joinToString(separator = "") { byte -> "%02x".format(byte) }
}

internal fun CachedPlaybackDescriptor.matches(
    audioInfo: PlaybackAudioInfo,
    expectedContentLength: Long?,
    representationIdentity: String? = null
): Boolean {
    val expected = cachedPlaybackDescriptorFromAudioInfo(
        audioInfo = audioInfo,
        expectedContentLength = expectedContentLength,
        representationIdentity = representationIdentity
    )
    return version == CACHED_PLAYBACK_DESCRIPTOR_VERSION &&
        representationFingerprint == fingerprint() &&
        source == expected.source &&
        qualityKey == expected.qualityKey &&
        mimeType == expected.mimeType &&
        codecLabel == expected.codecLabel &&
        bitrateKbps == expected.bitrateKbps &&
        sampleRateHz == expected.sampleRateHz &&
        bitDepth == expected.bitDepth &&
        channelCount == expected.channelCount &&
        this.representationIdentity == expected.representationIdentity &&
        (
            this.expectedContentLength == null ||
                expected.expectedContentLength == null ||
                expected.expectedContentLength == this.expectedContentLength
            )
}

internal fun CachedPlaybackDescriptor.matchesCachedContentLength(
    cachedContentLength: Long
): Boolean {
    return expectedContentLength == null || expectedContentLength == cachedContentLength
}

internal fun CachedPlaybackDescriptorSynchronizationResult.allowsCustomCacheKey(): Boolean {
    return this == CachedPlaybackDescriptorSynchronizationResult.APPLIED ||
        this == CachedPlaybackDescriptorSynchronizationResult.NO_METADATA
}

internal fun CachedPlaybackDescriptor.toPlaybackAudioInfo(
    getLocalizedString: (Int) -> String
): PlaybackAudioInfo? {
    if (version != CACHED_PLAYBACK_DESCRIPTOR_VERSION) return null
    if (representationFingerprint != fingerprint()) return null
    val names = ownLevels.associateBy(ModLevelOption::key)
    fun labelOf(key: String) = names[key]?.title ?: qualityLabelForCachedSource(source, key, getLocalizedString)
    val options = qualityOptionKeys.map { key -> PlaybackQualityOption(key, labelOf(key), names[key]?.detail) }
    return PlaybackAudioInfo(
        source = source,
        qualityKey = qualityKey,
        qualityLabel = qualityKey?.let(::labelOf),
        qualityOptions = options,
        codecLabel = if (source == PlaybackAudioSource.SUBSONIC &&
            mimeType in setOf("audio/mp4", "audio/m4a", "audio/x-m4a")) "M4A" else codecLabel,
        mimeType = mimeType,
        bitrateKbps = bitrateKbps,
        sampleRateHz = sampleRateHz,
        bitDepth = bitDepth,
        channelCount = channelCount,
        sourceName = sourceName
    )
}

private fun qualityLabelForCachedSource(
    source: PlaybackAudioSource,
    key: String,
    getLocalizedString: (Int) -> String
): String {
    return when (source) {
        PlaybackAudioSource.NETEASE, PlaybackAudioSource.MOD -> qualityLabelForNetease(key, getLocalizedString)
        PlaybackAudioSource.BILIBILI -> qualityLabelForBili(key, getLocalizedString)
        PlaybackAudioSource.YOUTUBE_MUSIC -> qualityLabelForYouTube(key, getLocalizedString)
        PlaybackAudioSource.SUBSONIC -> getLocalizedString(moe.ouom.neriplayer.common.R.string.server_quality_original)
        PlaybackAudioSource.LOCAL -> key
    }
}

internal fun encodeCachedPlaybackDescriptor(
    descriptor: CachedPlaybackDescriptor
): String {
    return JSONObject().apply {
        put("version", descriptor.version)
        put("source", descriptor.source.name)
        putNullable("qualityKey", descriptor.qualityKey)
        putNullable("mimeType", descriptor.mimeType)
        putNullable("codecLabel", descriptor.codecLabel)
        putNullable("bitrateKbps", descriptor.bitrateKbps)
        putNullable("sampleRateHz", descriptor.sampleRateHz)
        putNullable("bitDepth", descriptor.bitDepth)
        putNullable("channelCount", descriptor.channelCount)
        put("qualityOptionKeys", JSONArray(descriptor.qualityOptionKeys))
        putNullable("expectedContentLength", descriptor.expectedContentLength)
        putNullable("representationIdentity", descriptor.representationIdentity)
        putNullable("sourceName", descriptor.sourceName)
        put("representationFingerprint", descriptor.representationFingerprint)
        if (descriptor.ownLevels.isNotEmpty()) put(OWN_LEVELS, encodeOwnLevels(descriptor.ownLevels))
    }.toString()
}

private fun encodeOwnLevels(levels: List<ModLevelOption>) = JSONArray().apply {
    for (level in levels) put(JSONObject().put("key", level.key).putNullable("title", level.title).putNullable("detail", level.detail))
}

private fun JSONObject.ownLevels(): List<ModLevelOption> {
    val levels = optJSONArray(OWN_LEVELS) ?: return emptyList()
    return (0 until levels.length()).mapNotNull(levels::optJSONObject)
        .map { ModLevelOption(it.optString("key"), it.optNullableString("title"), it.optNullableString("detail")) }
}

private const val OWN_LEVELS = "ownLevels"

internal fun decodeCachedPlaybackDescriptor(raw: String?): CachedPlaybackDescriptor? {
    if (raw.isNullOrBlank()) return null
    return runCatching {
        val json = JSONObject(raw)
        val source = PlaybackAudioSource.valueOf(json.getString("source"))
        val qualityOptionKeys = buildList {
            val options = json.optJSONArray("qualityOptionKeys") ?: return@buildList
            for (index in 0 until options.length()) {
                options.optString(index).normalizedDescriptorValue()?.let(::add)
            }
        }
        CachedPlaybackDescriptor(
            version = json.optInt("version", 0),
            source = source,
            qualityKey = json.optNullableString("qualityKey"),
            mimeType = json.optNullableString("mimeType"),
            codecLabel = json.optNullableString("codecLabel"),
            bitrateKbps = json.optNullableInt("bitrateKbps"),
            sampleRateHz = json.optNullableInt("sampleRateHz"),
            bitDepth = json.optNullableInt("bitDepth"),
            channelCount = json.optNullableInt("channelCount"),
            qualityOptionKeys = qualityOptionKeys,
            expectedContentLength = json.optNullableLong("expectedContentLength"),
            representationIdentity = json.optNullableString("representationIdentity"),
            representationFingerprint = json.optString("representationFingerprint"),
            sourceName = json.optNullableString("sourceName"),
            ownLevels = json.ownLevels()
        )
    }.getOrNull()
}

private fun JSONObject.putNullable(key: String, value: Any?): JSONObject = put(key, value ?: JSONObject.NULL)

private fun JSONObject.optNullableString(key: String): String? {
    if (!has(key) || isNull(key)) return null
    return optString(key).normalizedDescriptorValue()
}

private fun JSONObject.optNullableInt(key: String): Int? {
    if (!has(key) || isNull(key)) return null
    return optInt(key).takeIf { it > 0 }
}

private fun JSONObject.optNullableLong(key: String): Long? {
    if (!has(key) || isNull(key)) return null
    return optLong(key).takeIf { it > 0L }
}

internal fun Cache.readCachedPlaybackDescriptor(cacheKey: String): CachedPlaybackDescriptor? {
    return decodeCachedPlaybackDescriptor(
        getContentMetadata(cacheKey).get(
            CACHED_PLAYBACK_DESCRIPTOR_METADATA_KEY,
            null as String?
        )
    )
}

internal fun Cache.writeCachedPlaybackDescriptor(
    cacheKey: String,
    descriptor: CachedPlaybackDescriptor
) {
    applyContentMetadataMutations(
        cacheKey,
        ContentMetadataMutations()
            .set(
                CACHED_PLAYBACK_DESCRIPTOR_METADATA_KEY,
                encodeCachedPlaybackDescriptor(descriptor)
            )
            .remove(CACHED_PLAYBACK_CACHE_UNSAFE_METADATA_KEY)
    )
}

private fun Cache.isCachedPlaybackResourceUnsafe(cacheKey: String): Boolean {
    if (cacheKey.isBlank()) return false
    return runCatching {
        getContentMetadata(cacheKey).get(
            CACHED_PLAYBACK_CACHE_UNSAFE_METADATA_KEY,
            null as String?
        ) == CACHED_PLAYBACK_CACHE_UNSAFE_VALUE
    }.getOrDefault(false)
}

private fun Cache.markCachedPlaybackResourceUnsafe(cacheKey: String) {
    runCatching {
        applyContentMetadataMutations(
            cacheKey,
            ContentMetadataMutations().set(
                CACHED_PLAYBACK_CACHE_UNSAFE_METADATA_KEY,
                CACHED_PLAYBACK_CACHE_UNSAFE_VALUE
            )
        )
    }.onFailure { error ->
        NPLogger.w(
            "NERI-PlayerManager",
            "标记异常播放缓存失败: key=$cacheKey",
            error
        )
    }
}

private fun Cache.clearCachedPlaybackResourceUnsafe(cacheKey: String): Boolean {
    if (cacheKey.isBlank()) return true
    return runCatching {
        if (!getContentMetadata(cacheKey).contains(CACHED_PLAYBACK_CACHE_UNSAFE_METADATA_KEY)) {
            return@runCatching true
        }
        applyContentMetadataMutations(
            cacheKey,
            ContentMetadataMutations().remove(CACHED_PLAYBACK_CACHE_UNSAFE_METADATA_KEY)
        )
        true
    }.getOrElse { error ->
        NPLogger.w(
            "NERI-PlayerManager",
            "清除异常播放缓存标记失败: key=$cacheKey",
            error
        )
        false
    }
}

internal class PlaybackCacheDescriptors(
    private val engine: PlayerEngineHandles
) {
    private val safetyTracker = PlaybackCacheSafetyTracker()

    @VisibleForTesting
    fun clearPlaybackCacheSafetyForTesting() {
        safetyTracker.clearForTesting()
    }

    fun markPlaybackCacheKeyUnsafe(
        mediaCache: Cache,
        cacheKey: String
    ) {
        if (engine.cache !== mediaCache || cacheKey.isBlank()) return
        safetyTracker.markUnsafe(mediaCache, cacheKey)
        mediaCache.markCachedPlaybackResourceUnsafe(cacheKey)
    }

    fun clearPlaybackCacheKeyUnsafe(
        mediaCache: Cache,
        cacheKey: String
    ): Boolean {
        if (cacheKey.isBlank()) return true
        if (engine.cache !== mediaCache) return false
        return if (mediaCache.clearCachedPlaybackResourceUnsafe(cacheKey)) {
            if (engine.cache !== mediaCache) return false
            safetyTracker.clearUnsafe(mediaCache, cacheKey)
            true
        } else {
            if (engine.cache === mediaCache) {
                safetyTracker.markUnsafe(mediaCache, cacheKey)
            }
            false
        }
    }

    fun isPlaybackCacheKeyUnsafe(cacheKey: String): Boolean {
        return safetyTracker.isUnsafe(engine.cache, cacheKey)
    }

    private fun loadPersistedPlaybackCacheKeySafety(
        mediaCache: Cache,
        cacheKey: String
    ): Boolean {
        if (engine.cache !== mediaCache) return false
        if (!mediaCache.isCachedPlaybackResourceUnsafe(cacheKey)) return false
        if (engine.cache !== mediaCache) return false
        safetyTracker.markUnsafe(mediaCache, cacheKey)
        return true
    }

    suspend fun loadPlaybackCacheKeySafety(cacheKey: String): Boolean {
        return withContext(Dispatchers.IO) {
            val mediaCache = engine.awaitPlaybackMediaCache() ?: return@withContext false
            safetyTracker.isUnsafe(mediaCache, cacheKey) ||
                loadPersistedPlaybackCacheKeySafety(mediaCache, cacheKey)
        }
    }

    fun safeCustomPlaybackCacheKey(cacheKey: String): String? {
        return cacheKey.takeIf {
            it.isNotBlank() &&
                !safetyTracker.isUnsafe(engine.cache, it)
        }
    }

    suspend fun synchronizeCachedPlaybackDescriptor(
        cacheKey: String,
        audioInfo: PlaybackAudioInfo?,
        expectedContentLength: Long?,
        representationIdentity: String?,
        ownerSong: SongItem? = null,
        shouldApplyMutation: () -> Boolean = { true }
    ): CachedPlaybackDescriptorSynchronizationResult = withContext(Dispatchers.IO) {
        if (cacheKey.isBlank()) {
            return@withContext CachedPlaybackDescriptorSynchronizationResult.NO_METADATA
        }
        val mediaCache = engine.awaitPlaybackMediaCache()
            ?: return@withContext CachedPlaybackDescriptorSynchronizationResult.NO_METADATA
        if (engine.cache !== mediaCache) {
            return@withContext CachedPlaybackDescriptorSynchronizationResult.SKIPPED
        }
        loadPersistedPlaybackCacheKeySafety(mediaCache, cacheKey)
        val remoteAudioInfo = audioInfo
            ?.takeUnless { it.source == PlaybackAudioSource.LOCAL }
            ?: return@withContext CachedPlaybackDescriptorSynchronizationResult.NO_METADATA
        val descriptor = cachedPlaybackDescriptorFromAudioInfo(
            audioInfo = remoteAudioInfo,
            expectedContentLength = expectedContentLength,
            representationIdentity = representationIdentity
        )
        val expectedLength = expectedContentLength?.takeIf { it > 0L }

        runCatching<CachedPlaybackDescriptorSynchronizationResult> {
            fun canMutate(): Boolean = engine.cache === mediaCache && shouldApplyMutation()

            if (!canMutate()) {
                return@runCatching CachedPlaybackDescriptorSynchronizationResult.SKIPPED
            }

            val cachedSpans = mediaCache.getCachedSpans(cacheKey)
            if (engine.cache !== mediaCache) {
                return@runCatching CachedPlaybackDescriptorSynchronizationResult.SKIPPED
            }
            val hasCachedData = cachedSpans.isNotEmpty()
            val cachedContentLength = if (hasCachedData) {
                ContentMetadata.getContentLength(mediaCache.getContentMetadata(cacheKey))
            } else {
                0L
            }
            val existingDescriptor = if (hasCachedData) {
                mediaCache.readCachedPlaybackDescriptor(cacheKey)
            } else {
                null
            }
            if (engine.cache !== mediaCache) {
                return@runCatching CachedPlaybackDescriptorSynchronizationResult.SKIPPED
            }
            val shouldReplaceForLength = expectedLength != null &&
                hasCachedData &&
                shouldReplaceCachedPreviewResource(cachedContentLength, expectedLength)
            val shouldReplaceForDescriptor = hasCachedData &&
                existingDescriptor?.matches(
                    audioInfo = remoteAudioInfo,
                    expectedContentLength = expectedContentLength,
                    representationIdentity = representationIdentity
                ) != true
            val shouldReplaceUnsafeResource = hasCachedData &&
                safetyTracker.isUnsafe(mediaCache, cacheKey)

            if (
                shouldReplaceForLength ||
                    shouldReplaceForDescriptor ||
                    shouldReplaceUnsafeResource
            ) {
                if (!canMutate()) {
                    return@runCatching CachedPlaybackDescriptorSynchronizationResult.SKIPPED
                }
                mediaCache.removeResource(cacheKey)
                if (engine.cache !== mediaCache) {
                    return@runCatching CachedPlaybackDescriptorSynchronizationResult.SKIPPED
                }
                if (mediaCache.getCachedSpans(cacheKey).isNotEmpty()) {
                    markPlaybackCacheKeyUnsafe(mediaCache, cacheKey)
                    NPLogger.w(
                        "NERI-PlayerManager",
                        "缓存资源未完全移除，保留旧描述符: key=$cacheKey"
                    )
                    return@runCatching CachedPlaybackDescriptorSynchronizationResult.CACHE_UNUSABLE
                }
                NPLogger.w(
                    "NERI-PlayerManager",
                    "缓存表示不匹配，移除旧资源: key=$cacheKey, " +
                        "source=${remoteAudioInfo.source}, lengthMismatch=$shouldReplaceForLength"
                )
            }

            if (!canMutate()) {
                return@runCatching CachedPlaybackDescriptorSynchronizationResult.SKIPPED
            }
            mediaCache.writeCachedPlaybackDescriptor(cacheKey, descriptor)
            if (ownerSong != null && canMutate()) {
                mediaCache.recordStorageCacheOwner(cacheKey, ownerSong)
                mediaCache.keepForPart(cacheKey, ownerSong)
            }
            if (engine.cache !== mediaCache) {
                return@runCatching CachedPlaybackDescriptorSynchronizationResult.SKIPPED
            }
            safetyTracker.clearUnsafe(mediaCache, cacheKey)
            CachedPlaybackDescriptorSynchronizationResult.APPLIED
        }.getOrElse { error ->
            if (engine.cache === mediaCache) {
                markPlaybackCacheKeyUnsafe(mediaCache, cacheKey)
            }
            NPLogger.w(
                "NERI-PlayerManager",
                "同步播放缓存描述符失败: key=$cacheKey",
                error
            )
            if (engine.cache === mediaCache) {
                CachedPlaybackDescriptorSynchronizationResult.CACHE_UNUSABLE
            } else {
                CachedPlaybackDescriptorSynchronizationResult.SKIPPED
            }
        }
    }
}

private class PlaybackCacheSafetyTracker {
    private val lock = Any()
    private var cacheOwner: WeakReference<Cache>? = null
    private val unsafeKeys = mutableSetOf<String>()

    fun markUnsafe(cache: Cache, cacheKey: String) {
        synchronized(lock) {
            resetFor(cache)
            unsafeKeys += cacheKey
        }
    }

    fun clearUnsafe(cache: Cache, cacheKey: String) {
        synchronized(lock) {
            resetFor(cache)
            unsafeKeys -= cacheKey
        }
    }

    fun isUnsafe(cache: Cache?, cacheKey: String): Boolean {
        if (cache == null || cacheKey.isBlank()) return false
        return synchronized(lock) {
            resetFor(cache)
            cacheKey in unsafeKeys
        }
    }

    @VisibleForTesting
    fun clearForTesting() {
        synchronized(lock) {
            cacheOwner = null
            unsafeKeys.clear()
        }
    }

    private fun resetFor(cache: Cache) {
        if (cacheOwner?.get() !== cache) {
            cacheOwner = WeakReference(cache)
            unsafeKeys.clear()
        }
    }
}
