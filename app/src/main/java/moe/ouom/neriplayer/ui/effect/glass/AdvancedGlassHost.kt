package moe.ouom.neriplayer.ui.effect.glass

import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.math.floor

private const val LIQUID_GLASS_REFRACTION = 0.42f
private val LIQUID_GLASS_EDGE_BAND = 14.dp
private val LIQUID_GLASS_RIM = 1.6.dp
private const val LIQUID_GLASS_RIM_HIGHLIGHT = 0.16f

internal val LocalAdvancedGlassController = staticCompositionLocalOf {
    AdvancedGlassController(
        sdkInt = 0,
        advancedBlurEnabled = false,
        enhancedAdvancedBlurEnabled = false,
        backendReady = false
    )
}

internal data class AdvancedGlassBackdrops(
    val background: AdvancedGlassBackdrop,
    val content: AdvancedGlassBackdrop,
    val regionRegistry: AdvancedGlassRegionRegistry,
    val sceneOpacity: () -> Float = { 1f }
)

private data class AdvancedGlassRenderRegionState(
    val background: List<AdvancedGlassRenderRegion>,
    val content: List<AdvancedGlassRenderRegion>,
    val hasNavigationSceneRegion: Boolean,
    val backgroundMasksHidden: Boolean,
    val contentMasksHidden: Boolean,
    val backgroundBackdropReady: Boolean,
    val contentBackdropReady: Boolean
)

internal val LocalAdvancedGlassBackdrops = staticCompositionLocalOf<AdvancedGlassBackdrops?> { null }
internal val LocalAdvancedGlassDepth = staticCompositionLocalOf { 0 }
/** 每次切换页面都会变，只能惊动玻璃表面自己 */
internal val LocalAdvancedGlassActiveNavigationOwners =
    compositionLocalOf<Set<Any>?> { null }
internal val LocalAdvancedGlassPrewarmedNavigationOwners =
    staticCompositionLocalOf<Set<Any>> { emptySet() }
internal val LocalAdvancedGlassNavigationOwner =
    staticCompositionLocalOf<Any?> { null }
internal val LocalAdvancedGlassSceneOpacity = staticCompositionLocalOf<() -> Float> { { 1f } }
internal val LocalAdvancedGlassSceneActive = staticCompositionLocalOf { true }
internal val LocalAdvancedGlassBackdropRegistrationEnabled = staticCompositionLocalOf { true }

@Composable
internal fun AdvancedGlassScene(
    active: Boolean,
    content: @Composable () -> Unit
) {
    val parentActive = LocalAdvancedGlassSceneActive.current
    CompositionLocalProvider(
        LocalAdvancedGlassSceneActive provides (parentActive && active),
        content = content
    )
}

@Composable
internal fun AdvancedGlassNavigationHandoff(
    enabled: Boolean,
    content: @Composable () -> Unit
) {
    val backdrops = LocalAdvancedGlassBackdrops.current
    val regionRegistry = backdrops?.regionRegistry
    val guardKey = remember { Any() }
    SideEffect {
        regionRegistry?.setHandoffGuard(guardKey, enabled)
        backdrops?.background?.setLocalBlurHandoffGuard(guardKey, enabled)
        backdrops?.content?.setLocalBlurHandoffGuard(guardKey, enabled)
    }
    DisposableEffect(backdrops, regionRegistry, guardKey) {
        onDispose {
            regionRegistry?.removeHandoffGuard(guardKey)
            backdrops?.background?.removeLocalBlurHandoffGuard(guardKey)
            backdrops?.content?.removeLocalBlurHandoffGuard(guardKey)
        }
    }
    content()
}

@Composable
internal fun AdvancedGlassHost(
    controller: AdvancedGlassController,
    backgroundBackdrop: AdvancedGlassBackdrop,
    contentBackdrop: AdvancedGlassBackdrop,
    activeNavigationOwners: Set<Any>? = null,
    prewarmedNavigationOwners: Set<Any> = emptySet(),
    disableStretchOverscroll: Boolean = false,
    content: @Composable () -> Unit
) {
    val assetManager = LocalContext.current.applicationContext.assets
    val density = LocalDensity.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val parentOverscrollFactory = LocalOverscrollFactory.current
    val backdropSceneOpacity = LocalAdvancedGlassSceneOpacity.current
    val regionRegistry = remember { AdvancedGlassRegionRegistry() }
    val shaderSource = remember(assetManager) {
        AdvancedGlassShaderSource(assetManager)
    }
    val renderRegionState by remember(
        backgroundBackdrop,
        contentBackdrop,
        regionRegistry,
        activeNavigationOwners
    ) {
        derivedStateOf {
            val renderedRegions = resolveCurrentAdvancedGlassRegions(regionRegistry.regions.filter { region ->
                region.navigationOwner == null ||
                    activeNavigationOwners == null ||
                    region.navigationOwner in activeNavigationOwners
            })
            val contentRegions = renderedRegions.filter { region ->
                region.role == AdvancedGlassRole.MiniPlayer ||
                    region.role == AdvancedGlassRole.BottomNavigation
            }
            AdvancedGlassRenderRegionState(
                background = resolveStableAdvancedGlassRenderRegions(
                    backdropPositionInWindow = backgroundBackdrop.positionInWindow,
                    regions = renderedRegions,
                    backdropScaleInWindow = backgroundBackdrop.scaleInWindow,
                    backdropCoordinates = backgroundBackdrop.coordinates
                ),
                content = resolveStableAdvancedGlassRenderRegions(
                    backdropPositionInWindow = contentBackdrop.positionInWindow,
                    regions = contentRegions,
                    backdropScaleInWindow = contentBackdrop.scaleInWindow,
                    backdropCoordinates = contentBackdrop.coordinates
                ),
                hasNavigationSceneRegion = renderedRegions.any { region ->
                    !isGlobalAdvancedGlassNavigation(region.role)
                },
                backgroundMasksHidden = renderedRegions.isNotEmpty() &&
                    renderedRegions.none { it.opacity > 0f },
                contentMasksHidden = contentRegions.isNotEmpty() &&
                    contentRegions.none { it.opacity > 0f },
                backgroundBackdropReady = backgroundBackdrop.positionInWindow.isSpecified,
                contentBackdropReady = contentBackdrop.positionInWindow.isSpecified
            )
        }
    }
    var sessionHealthy by remember { mutableStateOf(true) }
    val sessionController = if (sessionHealthy) controller else controller.afterBackendFailure()
    val renderProfile = sessionController.advancedBlurQuality.renderProfile()
    val navigationHandoffActive = regionRegistry.retainsEffectDuringHandoff
    val localBlurRendererCacheKey = sessionController.advancedBlurQuality.ordinal
    val blurRadiusDp = sessionController.normalizedBlurAmountDp
    val blurRadiusPx = with(density) { blurRadiusDp.dp.toPx() }
    val lensSpec = remember(density) {
        with(density) {
            AdvancedGlassLensSpec(
                refraction = LIQUID_GLASS_REFRACTION,
                edgeBandPx = LIQUID_GLASS_EDGE_BAND.toPx(),
                rimPx = LIQUID_GLASS_RIM.toPx(),
                rimHighlight = LIQUID_GLASS_RIM_HIGHLIGHT
            )
        }
    }
    val backgroundLocalBlurPlan = remember(
        sessionController.isBaseBlurEnabled,
        blurRadiusPx,
        renderProfile,
        localBlurRendererCacheKey,
        renderRegionState.background
    ) {
        if (sessionController.isBaseBlurEnabled && renderProfile.usesRegionLocalRendering) {
            resolveAdvancedGlassLocalBlurPlan(
                regions = renderRegionState.background,
                radiusPx = blurRadiusPx,
                maximumMergedInputAreaRatio = renderProfile.maximumMergedInputAreaRatio,
                downscaleFactor = renderProfile.downscaleFactorFor(blurRadiusPx),
                rendererCacheKey = localBlurRendererCacheKey
            )
        } else {
            null
        }
    }
    val contentLocalBlurPlan = remember(
        sessionController.isBaseBlurEnabled,
        blurRadiusPx,
        renderProfile,
        localBlurRendererCacheKey,
        renderRegionState.content
    ) {
        if (sessionController.isBaseBlurEnabled && renderProfile.usesRegionLocalRendering) {
            resolveAdvancedGlassLocalBlurPlan(
                regions = renderRegionState.content,
                radiusPx = blurRadiusPx,
                maximumMergedInputAreaRatio = renderProfile.maximumMergedInputAreaRatio,
                downscaleFactor = renderProfile.downscaleFactorFor(blurRadiusPx),
                rendererCacheKey = localBlurRendererCacheKey
            )
        } else {
            null
        }
    }
    val backgroundRenderEffectSession = remember(
        sessionController.sdkInt,
        sessionController.backendReady,
        shaderSource
    ) {
        createAdvancedGlassRenderEffectSession(
            shaderSource = shaderSource,
            sdkInt = sessionController.sdkInt
        )
    }
    val contentRenderEffectSession = remember(
        sessionController.sdkInt,
        sessionController.backendReady,
        shaderSource
    ) {
        createAdvancedGlassRenderEffectSession(
            shaderSource = shaderSource,
            sdkInt = sessionController.sdkInt
        )
    }

    val backgroundEffectResult = remember(
        sessionController.isBaseBlurEnabled,
        sessionController.isLiquidGlassEnabled,
        blurRadiusPx,
        renderProfile,
        renderRegionState.background,
        backgroundRenderEffectSession
    ) {
        if (renderProfile.usesRegionLocalRendering) {
            Result.success(null)
        } else {
            buildBackdropEffect(
                controller = sessionController,
                radiusPx = blurRadiusPx,
                renderRegions = renderRegionState.background,
                renderEffectSession = backgroundRenderEffectSession,
                lens = lensSpec, cropAboveRegions = backgroundBackdrop.cropsAboveRegions
            )
        }
    }
    val contentEffectResult = remember(
        sessionController.isBaseBlurEnabled,
        sessionController.isLiquidGlassEnabled,
        blurRadiusPx,
        renderProfile,
        renderRegionState.content,
        contentRenderEffectSession
    ) {
        if (renderProfile.usesRegionLocalRendering) {
            Result.success(null)
        } else {
            buildBackdropEffect(
                controller = sessionController,
                radiusPx = blurRadiusPx,
                renderRegions = renderRegionState.content,
                renderEffectSession = contentRenderEffectSession,
                lens = lensSpec,
                cropAboveRegions = true
            )
        }
    }
    val backendFailed = backgroundEffectResult.isFailure || contentEffectResult.isFailure
    if (backendFailed && sessionHealthy) {
        SideEffect { sessionHealthy = false }
    }

    if (renderProfile.usesRegionLocalRendering) {
        ApplyLocalBlurPlan(
            backdrop = backgroundBackdrop,
            nextPlan = backgroundLocalBlurPlan,
            retainCurrentPlan = navigationHandoffActive &&
                !renderRegionState.hasNavigationSceneRegion &&
                sessionController.isBaseBlurEnabled &&
                renderRegionState.backgroundBackdropReady,
            allowOneFrameHandoff = sessionController.isBaseBlurEnabled &&
                renderRegionState.backgroundBackdropReady &&
                !renderRegionState.backgroundMasksHidden
        )
        ApplyLocalBlurPlan(
            backdrop = contentBackdrop,
            nextPlan = contentLocalBlurPlan,
            retainCurrentPlan = false,
            allowOneFrameHandoff = sessionController.isBaseBlurEnabled &&
                renderRegionState.contentBackdropReady &&
                !renderRegionState.contentMasksHidden
        )
    } else {
        ApplyBackdropEffect(
            backdrop = backgroundBackdrop,
            effectResult = backgroundEffectResult,
            retainCurrentEffect = regionRegistry.retainsEffectDuringHandoff &&
                !renderRegionState.hasNavigationSceneRegion &&
                sessionController.isBaseBlurEnabled &&
                backgroundEffectResult.isSuccess &&
                renderRegionState.backgroundBackdropReady,
            allowOneFrameHandoff = sessionController.isBaseBlurEnabled &&
                backgroundEffectResult.isSuccess &&
                renderRegionState.backgroundBackdropReady &&
                !renderRegionState.backgroundMasksHidden
        )
        ApplyBackdropEffect(
            backdrop = contentBackdrop,
            effectResult = contentEffectResult,
            retainCurrentEffect = false,
            allowOneFrameHandoff = sessionController.isBaseBlurEnabled &&
                contentEffectResult.isSuccess &&
                renderRegionState.contentBackdropReady &&
                !renderRegionState.contentMasksHidden
        )
    }
    DisposableEffect(lifecycleOwner, backgroundBackdrop, contentBackdrop) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE,
                Lifecycle.Event.ON_STOP,
                Lifecycle.Event.ON_DESTROY -> {
                    backgroundBackdrop.invalidateLocalBlurRenderer()
                    contentBackdrop.invalidateLocalBlurRenderer()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            backgroundBackdrop.filter = null
            contentBackdrop.filter = null
            backgroundBackdrop.localBlurPlan = null
            contentBackdrop.localBlurPlan = null
            backgroundBackdrop.invalidateLocalBlurRenderer()
            contentBackdrop.invalidateLocalBlurRenderer()
        }
    }

    CompositionLocalProvider(
        LocalAdvancedGlassController provides sessionController,
        LocalAdvancedGlassBackdrops provides AdvancedGlassBackdrops(
            background = backgroundBackdrop,
            content = contentBackdrop,
            regionRegistry = regionRegistry,
            sceneOpacity = backdropSceneOpacity
        ),
        LocalAdvancedGlassDepth provides 0,
        LocalAdvancedGlassActiveNavigationOwners provides activeNavigationOwners,
        LocalAdvancedGlassPrewarmedNavigationOwners provides prewarmedNavigationOwners,
        LocalOverscrollFactory provides if (
            sessionController.isEnabled && disableStretchOverscroll
        ) {
            AdvancedGlassOverscrollFactory
        } else {
            parentOverscrollFactory
        },
        content = content
    )
}

@Composable
private fun ApplyBackdropEffect(
    backdrop: AdvancedGlassBackdrop,
    effectResult: Result<AdvancedGlassBackdropFilter?>,
    retainCurrentEffect: Boolean,
    allowOneFrameHandoff: Boolean
) {
    if (backdrop.localBlurPlan != null) {
        SideEffect {
            backdrop.localBlurPlan = null
            backdrop.invalidateLocalBlurRenderer()
        }
    }
    val nextEffect = effectResult.getOrNull()
    if (retainCurrentEffect && backdrop.renderEffect != null) {
        return
    }
    if (nextEffect === backdrop.filter) {
        return
    }
    val shouldHoldPrevious = allowOneFrameHandoff &&
        nextEffect == null &&
        backdrop.renderEffect != null
    if (shouldHoldPrevious) {
        LaunchedEffect(backdrop, effectResult) {
            withFrameNanos { }
            backdrop.filter = null
        }
    } else {
        SideEffect {
            backdrop.filter = nextEffect
        }
    }
}

@Composable
private fun ApplyLocalBlurPlan(
    backdrop: AdvancedGlassBackdrop,
    nextPlan: AdvancedGlassLocalBlurPlan?,
    retainCurrentPlan: Boolean,
    allowOneFrameHandoff: Boolean
) {
    if (backdrop.renderEffect != null) {
        SideEffect { backdrop.filter = null }
    }
    val currentPlan = backdrop.localBlurPlan
    if (
        shouldRetainCurrentLocalBlurPlan(
            currentPlan = currentPlan,
            handoffActive = retainCurrentPlan
        )
    ) {
        if (!backdrop.freezeLocalBlurFrame) {
            SideEffect { backdrop.freezeLocalBlurFrame = true }
        }
        return
    }
    if (nextPlan == currentPlan) {
        if (backdrop.freezeLocalBlurFrame) {
            SideEffect { backdrop.freezeLocalBlurFrame = false }
        }
        return
    }
    if (
        shouldFreezeLocalBlurFrame(
            currentPlan = currentPlan,
            nextPlan = nextPlan,
            retainCurrentPlan = retainCurrentPlan,
            allowOneFrameHandoff = allowOneFrameHandoff
        )
    ) {
        if (!backdrop.freezeLocalBlurFrame) {
            SideEffect { backdrop.freezeLocalBlurFrame = true }
        }
        LaunchedEffect(backdrop, currentPlan, nextPlan, retainCurrentPlan, allowOneFrameHandoff) {
            withFrameNanos { }
            if (!backdrop.hasLocalBlurHandoffGuard && backdrop.localBlurPlan == currentPlan) {
                backdrop.localBlurPlan = null
                backdrop.invalidateLocalBlurRenderer()
            }
        }
    } else {
        SideEffect {
            backdrop.localBlurPlan = nextPlan
            backdrop.freezeLocalBlurFrame = false
            if (nextPlan == null) {
                backdrop.invalidateLocalBlurRenderer()
            }
        }
    }
}

internal fun shouldRetainCurrentLocalBlurPlan(
    currentPlan: AdvancedGlassLocalBlurPlan?,
    handoffActive: Boolean
): Boolean = handoffActive && currentPlan != null

internal fun shouldFreezeLocalBlurFrame(
    currentPlan: AdvancedGlassLocalBlurPlan?,
    nextPlan: AdvancedGlassLocalBlurPlan?,
    retainCurrentPlan: Boolean,
    allowOneFrameHandoff: Boolean
): Boolean = currentPlan != null &&
    nextPlan == null &&
    (retainCurrentPlan || allowOneFrameHandoff)

private fun buildBackdropEffect(
    controller: AdvancedGlassController,
    radiusPx: Float,
    renderRegions: List<AdvancedGlassRenderRegion>,
    renderEffectSession: AdvancedGlassRenderEffectSession,
    lens: AdvancedGlassLensSpec,
    cropAboveRegions: Boolean = false
): Result<AdvancedGlassBackdropFilter?> {
    if (!controller.isBaseBlurEnabled ||
        renderRegions.isEmpty()
    ) {
        return Result.success(null)
    }
    return runCatching {
        val activeLens = if (controller.isLiquidGlassEnabled) lens else AdvancedGlassLensSpec.None
        val topPx = if (cropAboveRegions) glassContentFilterTop(renderRegions, radiusPx, activeLens) else 0
        val localRegions = if (topPx == 0) renderRegions else renderRegions.map {
            it.copy(top = it.top - topPx, bottom = it.bottom - topPx)
        }
        renderEffectSession.update(
            radiusPx = radiusPx,
            regions = localRegions,
            lens = activeLens
        )?.let { AdvancedGlassBackdropFilter(it, topPx) }
    }
}

internal fun glassContentFilterTop(
    regions: List<AdvancedGlassRenderRegion>,
    radiusPx: Float,
    lens: AdvancedGlassLensSpec
): Int {
    // 保留高斯模糊采样边界、透镜折射位移和圆角的抗锯齿像素。
    val samplingMargin = 3f * radiusPx + lens.refraction * lens.edgeBandPx + 1f
    return floor(regions.minOf { it.top } - samplingMargin).toInt().coerceAtLeast(0)
}
