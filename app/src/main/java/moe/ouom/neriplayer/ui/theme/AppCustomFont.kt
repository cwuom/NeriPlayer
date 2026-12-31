package moe.ouom.neriplayer.ui.theme

import android.content.Context
import android.graphics.Typeface
import androidx.annotation.VisibleForTesting
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.settings.font.AppFontInspectResult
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

@Immutable
internal data class AppCustomFontState(
    val fontFamily: FontFamily? = null,
    val typeface: Typeface? = null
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

    fun load(context: Context, path: String?): AppCustomFontState {
        if (path.isNullOrBlank()) return AppCustomFontState()
        val file = AppFontStorage.resolveManagedFontFile(context, path) ?: run {
            NPLogger.w(TAG, "Custom font file is missing or outside managed storage; using system font")
            return AppCustomFontState()
        }
        val key = buildCacheKey(file)
        cached?.takeIf { it.key == key }?.let { return it.state }
        val inspection = when (val result = AppFontInspector.inspectFontFile(file)) {
            is AppFontInspectResult.Valid -> result.inspection
            else -> {
                NPLogger.w(TAG, "Custom font header validation failed; using system font")
                return AppCustomFontState()
            }
        }
        val typeface = runCatching { Typeface.Builder(file).build() }.getOrElse { error ->
            NPLogger.fallback(TAG, "System failed to load custom font file; using system font", error)
            null
        }
        if (typeface == null) {
            NPLogger.w(TAG, "System returned null typeface for custom font file; using system font")
            return AppCustomFontState()
        }
        val state = AppCustomFontState(
            fontFamily = buildComposeFontFamily(file, inspection.isVariableFont),
            typeface = typeface
        )
        cached = CachedAppFont(rawPath = path, key = key, state = state)
        return state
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

    private fun buildComposeFontFamily(file: File, isVariableFont: Boolean): FontFamily {
        if (!isVariableFont) {
            return FontFamily(Font(file = file, weight = FontWeight.Normal))
        }
        return FontFamily(
            VariableFontWeights.map { weight ->
                Font(
                    file = file,
                    weight = weight,
                    variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight))
                )
            }
        )
    }
}

@Composable
internal fun rememberAppCustomFontState(fontPath: String?): AppCustomFontState {
    val context = LocalContext.current
    val initial = AppFontLoader.peekCached(fontPath) ?: AppCustomFontState()
    val fontState by produceState(initialValue = initial, key1 = fontPath) {
        val hit = AppFontLoader.peekCached(fontPath)
        if (hit != null) {
            value = hit
        } else {
            value = withContext(Dispatchers.IO) {
                AppFontLoader.load(context.applicationContext, fontPath)
            }
        }
    }
    SideEffect {
        AppFontLoader.updateActiveTypeface(fontState.typeface)
    }
    return fontState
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
