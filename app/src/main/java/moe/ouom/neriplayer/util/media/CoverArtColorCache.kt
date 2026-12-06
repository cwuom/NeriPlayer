package moe.ouom.neriplayer.util.media

import com.materialkolor.quantize.QuantizerCelebi
import com.materialkolor.score.Score
import moe.ouom.neriplayer.data.model.artwork.CoverArtColorSample

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.util.LruCache
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette
import coil.Coil
import coil.request.SuccessResult
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.traffic.isOfflineModeNow
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

object CoverArtColorCache {
    private const val CACHE_SIZE = 64
    private const val COVER_ART_COLOR_SAMPLE_SIZE_PX = 96
    private val cache = LruCache<String, CoverArtColorSample>(CACHE_SIZE)
    private val cacheLock = Any()
    private val inFlightLoads = mutableMapOf<String, CompletableDeferred<LoadOutcome>>()

    fun peek(coverUrl: String?): CoverArtColorSample? {
        val cacheKey = normalizeCoverArtColorCacheKey(coverUrl) ?: return null
        return synchronized(cacheLock) {
            cache.get(cacheKey)
        }
    }

    suspend fun preload(
        context: Context,
        coverUrl: String?,
        offlineMode: Boolean = context.isOfflineModeNow()
    ): CoverArtColorSample? {
        val normalized = coverUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return getOrLoad(context, normalized, offlineMode)
    }

    suspend fun getOrLoad(
        context: Context,
        coverUrl: String,
        offlineMode: Boolean = context.isOfflineModeNow()
    ): CoverArtColorSample? {
        val cacheKey = normalizeCoverArtColorCacheKey(coverUrl) ?: return null
        return loadDeduplicated(cacheKey) { loadSample(context, coverUrl, offlineMode) }
    }

    /** 同一封面只取一次色；发起方被取消时等待者重新竞选，不能把取消当成取色失败 */
    internal suspend fun loadDeduplicated(
        cacheKey: String,
        load: suspend () -> CoverArtColorSample?
    ): CoverArtColorSample? {
        while (true) {
            var pendingLoad: CompletableDeferred<LoadOutcome>? = null
            var ownsLoad = false
            synchronized(cacheLock) {
                val cached = cache.get(cacheKey)
                if (cached != null) {
                    return cached
                }
                pendingLoad = inFlightLoads[cacheKey]
                if (pendingLoad == null) {
                    val createdLoad = CompletableDeferred<LoadOutcome>()
                    pendingLoad = createdLoad
                    inFlightLoads[cacheKey] = createdLoad
                    ownsLoad = true
                }
            }
            val deferred = pendingLoad ?: return null
            if (!ownsLoad) {
                when (val outcome = deferred.await()) {
                    is LoadOutcome.Loaded -> return outcome.sample
                    LoadOutcome.OwnerCancelled -> continue
                }
            }

            val sample = try {
                load()
            } catch (cancellation: CancellationException) {
                synchronized(cacheLock) {
                    inFlightLoads.remove(cacheKey)
                }
                deferred.complete(LoadOutcome.OwnerCancelled)
                throw cancellation
            } catch (_: Throwable) {
                null
            }

            synchronized(cacheLock) {
                if (sample != null) {
                    cache.put(cacheKey, sample)
                }
                inFlightLoads.remove(cacheKey)
            }
            deferred.complete(LoadOutcome.Loaded(sample))
            return sample
        }
    }

    private sealed interface LoadOutcome {
        data class Loaded(val sample: CoverArtColorSample?) : LoadOutcome

        data object OwnerCancelled : LoadOutcome
    }

    private suspend fun loadSample(
        context: Context,
        coverUrl: String,
        offlineMode: Boolean
    ): CoverArtColorSample? {
        val loader = Coil.imageLoader(context)
        val request = offlineCachedImageRequest(
            context = context,
            data = normalizeCoverArtRequestUrl(coverUrl),
            sizePx = COVER_ART_COLOR_SAMPLE_SIZE_PX,
            allowHardware = false,
            offlineMode = offlineMode
        ).let { request ->
            coverArtColorDiskCacheKey(coverUrl)?.let { request.newBuilder().diskCacheKey(it).build() } ?: request
        }
        val result = withContext(Dispatchers.IO) { loader.execute(request) }
        val bitmap = ((result as? SuccessResult)?.drawable as? BitmapDrawable)?.bitmap ?: return null
        return withContext(Dispatchers.Default) { extract(bitmap) }
    }

    private fun extract(bitmap: Bitmap): CoverArtColorSample {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val baseColor = scoreCoverSeedArgb(pixels) ?: paletteFallbackArgb(bitmap)
        val r = (baseColor shr 16) and 0xFF
        val g = (baseColor shr 8) and 0xFF
        val b = baseColor and 0xFF
        return CoverArtColorSample(
            seedHex = String.format("%02X%02X%02X", r, g, b),
            baseColorArgb = baseColor
        )
    }
}

/**
 * 按系统壁纸取色同款算法挑选主色：先量化，再按色相面积占比和饱和度打分
 *
 * Palette 的 Vibrant 只看饱和度，封面上一小块高饱和的点缀（比如红色吉他）
 * 会压过大面积的主体色，而且缩略图尺寸稍有不同结果就会来回跳。
 * 这里占比不足 1% 的颜色直接被过滤；黑白灰封面没有可信色相时返回 null
 */
internal fun scoreCoverSeedArgb(pixels: IntArray): Int? {
    if (pixels.isEmpty()) return null
    val quantized = QuantizerCelebi.quantize(pixels, COVER_SEED_MAX_COLORS)
    return Score.score(quantized, desired = 1, fallbackColorArgb = null, filter = true).firstOrNull()
}

/** 黑白灰封面沿用原来的取色顺序，保持既有观感 */
private fun paletteFallbackArgb(bitmap: Bitmap): Int {
    val palette = Palette.from(bitmap)
        .clearFilters()
        .generate()
    return palette.getVibrantColor(
        palette.getMutedColor(
            palette.getDominantColor(0xFF808080.toInt())
        )
    )
}

private const val COVER_SEED_MAX_COLORS = 128

internal fun normalizeCoverArtColorCacheKey(coverUrl: String?): String? {
    val normalized = coverUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val parsed = normalized.toHttpUrlOrNull() ?: return normalized
    if (!parsed.isNeteaseCoverHost()) return normalized
    return "netease-cover:${parsed.encodedPath}"
}

/** 取色改走 https 时仍按原 URL 落盘，才能复用其他界面按原 URL 下载过的同一张封面 */
internal fun coverArtColorDiskCacheKey(coverUrl: String): String? {
    val original = coverUrl.trim()
    return original.takeIf { normalizeCoverArtRequestUrl(it) != it }
}

private fun normalizeCoverArtRequestUrl(coverUrl: String): String {
    val normalized = coverUrl.trim()
    val parsed = normalized.toHttpUrlOrNull() ?: return normalized
    if (!parsed.isNeteaseCoverHost() || parsed.scheme == "https") return normalized
    return parsed.newBuilder().scheme("https").build().toString()
}

private fun okhttp3.HttpUrl.isNeteaseCoverHost(): Boolean {
    return host == "music.126.net" || host.endsWith(".music.126.net")
}

fun adjustedAccentColorArgb(baseColorArgb: Int, isDark: Boolean): Int {
    val r = (baseColorArgb shr 16) and 0xFF
    val g = (baseColorArgb shr 8) and 0xFF
    val b = baseColorArgb and 0xFF
    val hsl = FloatArray(3)
    ColorUtils.RGBToHSL(r, g, b, hsl)

    val targetS = if (isDark) {
        (hsl[1] * 0.38f).coerceAtMost(0.30f)
    } else {
        (hsl[1] * 0.32f).coerceAtMost(0.24f)
    }

    val targetL = if (isDark) {
        hsl[2].coerceIn(0.18f, 0.26f)
    } else {
        0.90f
    }

    val outInt = ColorUtils.HSLToColor(floatArrayOf(hsl[0], targetS, targetL))
    val neutralInt = if (isDark) 0xFF121212.toInt() else 0xFFFFFFFF.toInt()
    return ColorUtils.blendARGB(
        outInt,
        neutralInt,
        if (isDark) 0.22f else 0.28f
    )
}
