package moe.ouom.neriplayer.ui.theme

import android.content.Context
import android.graphics.Typeface
import androidx.annotation.VisibleForTesting
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.AndroidFont
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontLoadingStrategy
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.settings.font.AppFontInspectResult
import moe.ouom.neriplayer.data.settings.font.AppFontInspection
import moe.ouom.neriplayer.data.settings.font.AppFontInspector
import moe.ouom.neriplayer.data.settings.font.AppFontStorage
import java.io.File

private const val TAG = "AppCustomFont"
private val VariableFontWeights = listOf(
    FontWeight.Normal,
    FontWeight.Medium,
    FontWeight.SemiBold,
    FontWeight.Bold
)

/** [loading] 为 true 时字体文件还没读完，界面暂时用的是系统字体 */
@Immutable
internal data class AppCustomFontState(
    val fontFamily: FontFamily? = null,
    val normalTypeface: Typeface? = null,
    val mediumTypeface: Typeface? = normalTypeface,
    val loading: Boolean = false
)

internal val LocalAppCustomFont = staticCompositionLocalOf { AppCustomFontState() }

private data class AppFontCacheKey(
    val canonicalPath: String,
    val lastModified: Long,
    val length: Long
)

private data class CachedAppFont(
    val rawPath: String,
    val key: AppFontCacheKey,
    val state: AppCustomFontState
)

/**
 * 将后台 IO 线程已经解析完成的 [Typeface] 直接交给 Compose，
 * 避免 Compose 在主线程首次测量文本时再次打开并同步解析大体积字体文件，
 * 同时保留 Compose 对静态字体的粗斜体合成与系统缺字回退能力。
 */
private object PreloadedTypefaceLoader : AndroidFont.TypefaceLoader {
    override fun loadBlocking(context: Context, font: AndroidFont): Typeface? =
        (font as? PreloadedAppFont)?.typeface

    override suspend fun awaitLoad(context: Context, font: AndroidFont): Typeface? =
        (font as? PreloadedAppFont)?.typeface
}

private class PreloadedAppFont(
    val typeface: Typeface,
    override val weight: FontWeight,
    override val style: FontStyle = FontStyle.Normal,
    private val cacheKey: String
) : AndroidFont(FontLoadingStrategy.Blocking, PreloadedTypefaceLoader, FontVariation.Settings()) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PreloadedAppFont) return false
        return cacheKey == other.cacheKey && weight == other.weight && style == other.style
    }

    override fun hashCode(): Int {
        var result = cacheKey.hashCode()
        result = 31 * result + weight.hashCode()
        result = 31 * result + style.hashCode()
        return result
    }
}

internal object AppFontLoader {
    @Volatile
    private var cached: CachedAppFont? = null

    @Volatile
    private var activeTypeface: Typeface? = null

    fun currentTypefaceOrNull(): Typeface? = activeTypeface

    fun updateActiveTypeface(typeface: Typeface?) {
        activeTypeface = typeface
    }

    fun peekCached(path: String?): AppCustomFontState? {
        if (path.isNullOrBlank()) return AppCustomFontState()
        return cached?.takeIf { it.rawPath == path }?.state
    }

    /**
     * 在导入流程刚完成 `Typeface.Builder` 校验后于后台线程直接预热缓存，
     * 避免切换到新字体时重复解析同一份大体积字体文件。
     */
    fun primeCache(
        path: String,
        file: File,
        inspection: AppFontInspection,
        baseTypeface: Typeface
    ): AppCustomFontState {
        val key = buildCacheKey(file)
        val state = buildFontState(file, inspection, baseTypeface, key)
        cached = CachedAppFont(rawPath = path, key = key, state = state)
        return state
    }

    fun load(context: Context, path: String?): AppCustomFontState {
        if (path.isNullOrBlank()) {
            cached = null
            return AppCustomFontState()
        }
        val file = AppFontStorage.resolveManagedFontFile(context, path) ?: run {
            cached = null
            NPLogger.w(TAG, "Custom font file is missing or outside managed storage; using system font")
            return AppCustomFontState()
        }
        val key = buildCacheKey(file)
        cached?.takeIf { it.key == key }?.let {
            if (it.rawPath != path) {
                cached = it.copy(rawPath = path)
            }
            return it.state
        }
        val inspection = when (val result = AppFontInspector.inspectFontFile(file)) {
            is AppFontInspectResult.Valid -> result.inspection
            else -> {
                cached = null
                NPLogger.w(TAG, "Custom font header validation failed; using system font")
                return AppCustomFontState()
            }
        }
        val typeface = runCatching { Typeface.Builder(file).build() }.getOrElse { error ->
            NPLogger.fallback(TAG, "System failed to load custom font file; using system font", error)
            null
        }
        if (typeface == null) {
            cached = null
            NPLogger.w(TAG, "System returned null typeface for custom font file; using system font")
            return AppCustomFontState()
        }
        val state = buildFontState(file, inspection, typeface, key)
        cached = CachedAppFont(rawPath = path, key = key, state = state)
        return state
    }

    fun invalidateCache() {
        cached = null
    }

    @VisibleForTesting
    fun clearCache() {
        cached = null
        activeTypeface = null
    }

    private fun buildCacheKey(file: File): AppFontCacheKey = AppFontCacheKey(
        canonicalPath = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath),
        lastModified = file.lastModified(),
        length = file.length()
    )

    private fun buildFontState(
        file: File,
        inspection: AppFontInspection,
        baseTypeface: Typeface,
        key: AppFontCacheKey
    ): AppCustomFontState {
        val cacheToken = "${key.canonicalPath}:${key.lastModified}:${key.length}"
        if (!inspection.hasWeightAxis) {
            val normal = runCatching { Typeface.create(baseTypeface, FontWeight.Normal.weight, false) }
                .getOrDefault(baseTypeface)
            val medium = runCatching { Typeface.create(baseTypeface, FontWeight.Medium.weight, false) }
                .getOrDefault(baseTypeface)
            return AppCustomFontState(
                fontFamily = FontFamily(
                    PreloadedAppFont(
                        typeface = baseTypeface,
                        weight = FontWeight.Normal,
                        cacheKey = cacheToken
                    )
                ),
                normalTypeface = normal,
                mediumTypeface = medium
            )
        }
        val weightedTypefaces = VariableFontWeights.associateWith { weight ->
            buildWeightedTypeface(file, weight, baseTypeface)
        }
        val fonts = VariableFontWeights.map { weight ->
            PreloadedAppFont(
                typeface = weightedTypefaces.getValue(weight),
                weight = weight,
                cacheKey = "$cacheToken:w${weight.weight}"
            )
        }
        return AppCustomFontState(
            fontFamily = FontFamily(fonts),
            normalTypeface = weightedTypefaces[FontWeight.Normal] ?: baseTypeface,
            mediumTypeface = weightedTypefaces[FontWeight.Medium] ?: baseTypeface
        )
    }

    private fun buildWeightedTypeface(
        file: File,
        weight: FontWeight,
        fallback: Typeface
    ): Typeface = runCatching {
        Typeface.Builder(file)
            .setFontVariationSettings("'wght' ${weight.weight}")
            .build()
    }.getOrNull() ?: fallback
}

@Composable
internal fun rememberAppCustomFontState(fontPath: String?): AppCustomFontState {
    val context = LocalContext.current
    val initial = AppFontLoader.peekCached(fontPath) ?: AppCustomFontState(loading = true)
    val fontState by produceState(initialValue = initial, key1 = fontPath) {
        if (fontPath.isNullOrBlank()) {
            AppFontLoader.invalidateCache()
            value = AppCustomFontState()
        } else {
            value = withContext(Dispatchers.IO) {
                AppFontLoader.load(context.applicationContext, fontPath)
            }
        }
    }
    SideEffect {
        AppFontLoader.updateActiveTypeface(fontState.normalTypeface)
    }
    return fontState
}

/** 自己写死字号、不从主题取样式的文字也要跟着应用字体走；没有自定义字体时原样返回 */
@Composable
@ReadOnlyComposable
internal fun TextStyle.inAppFont(): TextStyle {
    val fontFamily = LocalAppCustomFont.current.fontFamily ?: return this
    return copy(fontFamily = fontFamily)
}

internal fun Typography.withFontFamily(fontFamily: FontFamily?): Typography {
    if (fontFamily == null) return this
    return copy(
        displayLarge = displayLarge.copy(fontFamily = fontFamily),
        displayMedium = displayMedium.copy(fontFamily = fontFamily),
        displaySmall = displaySmall.copy(fontFamily = fontFamily),
        headlineLarge = headlineLarge.copy(fontFamily = fontFamily),
        headlineMedium = headlineMedium.copy(fontFamily = fontFamily),
        headlineSmall = headlineSmall.copy(fontFamily = fontFamily),
        titleLarge = titleLarge.copy(fontFamily = fontFamily),
        titleMedium = titleMedium.copy(fontFamily = fontFamily),
        titleSmall = titleSmall.copy(fontFamily = fontFamily),
        bodyLarge = bodyLarge.copy(fontFamily = fontFamily),
        bodyMedium = bodyMedium.copy(fontFamily = fontFamily),
        bodySmall = bodySmall.copy(fontFamily = fontFamily),
        labelLarge = labelLarge.copy(fontFamily = fontFamily),
        labelMedium = labelMedium.copy(fontFamily = fontFamily),
        labelSmall = labelSmall.copy(fontFamily = fontFamily)
    )
}
