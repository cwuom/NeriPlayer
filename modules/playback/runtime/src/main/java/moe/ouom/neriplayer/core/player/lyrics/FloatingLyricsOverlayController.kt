package moe.ouom.neriplayer.core.player.lyrics

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Point
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.LinearLayout
import androidx.core.graphics.toColorInt
import androidx.core.net.toUri
import androidx.core.view.children
import androidx.core.view.isVisible
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.common.logging.logFailure
import moe.ouom.neriplayer.common.logging.logFallback
import moe.ouom.neriplayer.data.model.settings.lyrics.FLOATING_LYRICS_ALIGNMENT_LEFT
import moe.ouom.neriplayer.data.model.settings.lyrics.FLOATING_LYRICS_ALIGNMENT_RIGHT
import moe.ouom.neriplayer.data.model.settings.lyrics.FloatingLyricsPreferences
import moe.ouom.neriplayer.data.model.settings.lyrics.FloatingLyricsSideIsland
import moe.ouom.neriplayer.data.model.settings.lyrics.FLOATING_LYRICS_TRANSLATION_STYLE_SCALE
import moe.ouom.neriplayer.data.model.settings.lyrics.normalizeFloatingLyricsColorHex
import moe.ouom.neriplayer.data.model.settings.lyrics.resolveFloatingLyricsPositionX
import moe.ouom.neriplayer.data.model.settings.lyrics.resolveFloatingLyricsPositionY
import moe.ouom.neriplayer.data.model.settings.lyrics.resolveFloatingLyricsWidthDp
import moe.ouom.neriplayer.data.model.settings.lyrics.FLOATING_LYRICS_LONG_LINE_WRAP
import moe.ouom.neriplayer.data.model.settings.lyrics.FLOATING_LYRICS_PREVIEW_ALPHA_SCALE
import moe.ouom.neriplayer.core.player.lyrics.floating.FloatingLyricsContent
import moe.ouom.neriplayer.core.player.lyrics.floating.LyricClock
import moe.ouom.neriplayer.core.player.lyrics.floating.island.SideIslandLine
import moe.ouom.neriplayer.core.player.lyrics.floating.island.SideLyricsIslandWindow
import kotlin.math.roundToInt

private const val CONTENT_UPDATE_COALESCE_MS = 16L

private const val TAG = "NERI-FloatingLyrics"

internal class FloatingLyricsOverlayController {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var application: Application? = null
    private var callbacks: Application.ActivityLifecycleCallbacks? = null
    private var configurationCallbacks: ComponentCallbacks? = null
    private var windowManager: WindowManager? = null
    private var rootView: LinearLayout? = null
    private var lyricTextView: AnimatedOutlinedLyricTextView? = null
    private var translationTextView: AnimatedOutlinedLyricTextView? = null
    private var nextLyricTextView: AnimatedOutlinedLyricTextView? = null
    private var secondNextLyricTextView: AnimatedOutlinedLyricTextView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var preferences = FloatingLyricsPreferences()
    private var appliedStylePreferences: FloatingLyricsPreferences? = null
    private var displayedContent = FloatingLyricsContent()
    private var pendingContent = FloatingLyricsContent()
    private var playbackActive = false
    private var playbackPaused = true
    private var playedSongKey: String? = null
    private var longPressDragController: FloatingLyricsLongPressDragController? = null
    private var longPressDragInProgress = false
    private var positionChangeListener: ((Float, Float, Boolean) -> Unit)? = null
    private var sideIsland: SideLyricsIslandWindow? = null
    private var sideIslandCoverColor: Int? = null
    private var lyricClock = LyricClock()
    private var sideIslandChangeListener: ((FloatingLyricsSideIsland) -> Unit)? = null
    private var temporarilyHidden = false
    private var contentUpdateScheduled = false
    private val contentUpdateRunnable = Runnable {
        contentUpdateScheduled = false
        displayedContent = pendingContent
        syncOverlay()
    }
    private var layoutUpdateScheduled = false
    private val layoutUpdateRunnable = Runnable {
        layoutUpdateScheduled = false
        if (!longPressDragInProgress) {
            layoutParams?.let { params ->
                params.width = resolveOverlayWidthPx()
                applyStoredPosition(params)
            }
        }
        updateLayout()
    }
    private var startedActivityCount = 0
    private var missingPermissionLogged = false

    fun initialize(app: Application) {
        if (application === app) {
            return
        }
        release()
        application = app
        windowManager = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val lifecycleCallbacks = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                startedActivityCount += 1
                syncOverlay()
            }

            override fun onActivityStopped(activity: Activity) {
                startedActivityCount = (startedActivityCount - 1).coerceAtLeast(0)
                syncOverlay()
            }

            @Deprecated("kept for ActivityLifecycleCallbacks compatibility")
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = syncOverlay()
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        }
        callbacks = lifecycleCallbacks
        app.registerActivityLifecycleCallbacks(lifecycleCallbacks)
        val appConfigurationCallbacks = object : ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: Configuration) {
                runOnMain {
                    rootView?.requestLayout()
                    scheduleLayoutUpdate()
                    sideIsland?.onConfigurationChanged()
                }
            }

            @Deprecated("kept for ComponentCallbacks compatibility")
            override fun onLowMemory() = Unit
        }
        configurationCallbacks = appConfigurationCallbacks
        app.registerComponentCallbacks(appConfigurationCallbacks)
        syncOverlay()
    }

    fun setPositionChangeListener(listener: ((Float, Float, Boolean) -> Unit)?) {
        runOnMain {
            positionChangeListener = listener
        }
    }

    fun setSideIslandChangeListener(listener: ((FloatingLyricsSideIsland) -> Unit)?) {
        runOnMain {
            sideIslandChangeListener = listener
        }
    }

    fun setSideIslandCoverColor(color: Int?) {
        runOnMain {
            sideIslandCoverColor = color
            sideIsland?.setCoverColor(color)
        }
    }

    fun updateLyricClock(positionMs: Long, isPlaying: Boolean, speed: Float) {
        runOnMain {
            lyricClock = lyricClock.next(positionMs, isPlaying, speed, SystemClock.elapsedRealtime())
            sideIsland?.setClock(lyricClock)
        }
    }

    fun seekLyricClock(positionMs: Long) {
        runOnMain {
            lyricClock = lyricClock.seekTo(positionMs, SystemClock.elapsedRealtime())
            sideIsland?.setClock(lyricClock)
        }
    }

    /** 设置页全屏调整位置时先收起，免得正在播放的歌词和示例歌词叠在一起 */
    fun setTemporarilyHidden(hidden: Boolean) {
        runOnMain {
            if (temporarilyHidden == hidden) return@runOnMain
            temporarilyHidden = hidden
            syncOverlay()
        }
    }

    fun updatePreferences(nextPreferences: FloatingLyricsPreferences) {
        runOnMain {
            preferences = nextPreferences.normalized()
            if (!shouldShowOverlay()) {
                removeOverlay()
                return@runOnMain
            }
            if (showSideIsland()) return@runOnMain
            if (displayedContent.lyric.isNullOrBlank()) {
                removeTextOverlay()
                return@runOnMain
            }
            if (isPausedHidden() && rootView == null) return@runOnMain
            val needsInitialText = rootView == null
            ensureOverlay()
            updateOverlayStyle()
            if (needsInitialText) {
                updateOverlayText()
            } else {
                updatePreviewRows()
            }
            scheduleLayoutUpdate()
            applyTextOverlayPauseVisibility()
        }
    }

    fun updateContent(line: String?, translation: String?) {
        updateContent(FloatingLyricsContent(lyric = line, translation = translation))
    }

    internal fun updateContent(content: FloatingLyricsContent) {
        runOnMain {
            if (pendingContent == content) return@runOnMain
            if (content.songKey != pendingContent.songKey) {
                playedSongKey = content.songKey.takeIf { playbackActive }
            } else if (pendingContent.silenceMs != null && content.silenceMs != null &&
                pendingContent.islandLine == content.islandLine
            ) {
                // 间隔倒计时不需要每次都刷新悬浮窗
                return@runOnMain
            }
            pendingContent = content
            scheduleContentUpdate()
        }
    }

    fun updatePlaybackState(isPlaying: Boolean, paused: Boolean = !isPlaying) {
        runOnMain {
            if (playbackActive == isPlaying && playbackPaused == paused) {
                return@runOnMain
            }
            val activeChanged = playbackActive != isPlaying
            playbackActive = isPlaying
            playbackPaused = paused
            if (isPlaying) playedSongKey = pendingContent.songKey
            if (preferences.sideIsland.enabled || preferences.hideOnPause) syncOverlay()
            if (!activeChanged) return@runOnMain
            lyricTextView?.setPlaybackActive(isPlaying)
            translationTextView?.setPlaybackActive(isPlaying)
            nextLyricTextView?.let { it.setPlaybackActive(isPlaying && it.isVisible) }
            secondNextLyricTextView?.let { it.setPlaybackActive(isPlaying && it.isVisible) }
        }
    }

    fun release() {
        runOnMain {
            removeOverlay()
            callbacks?.let { callback ->
                application?.unregisterActivityLifecycleCallbacks(callback)
            }
            configurationCallbacks?.let { callback ->
                application?.unregisterComponentCallbacks(callback)
            }
            callbacks = null
            configurationCallbacks = null
            application = null
            windowManager = null
            mainHandler.removeCallbacks(contentUpdateRunnable)
            mainHandler.removeCallbacks(layoutUpdateRunnable)
            contentUpdateScheduled = false
            layoutUpdateScheduled = false
            startedActivityCount = 0
            playbackActive = false
            playbackPaused = true
            playedSongKey = null
            lyricClock = LyricClock()
            positionChangeListener = null
            sideIslandChangeListener = null
            sideIsland = null
            temporarilyHidden = false
            displayedContent = FloatingLyricsContent()
            pendingContent = FloatingLyricsContent()
        }
    }

    fun hasOverlayPermission(context: Context): Boolean {
        return Settings.canDrawOverlays(context)
    }

    /** 精简系统可能连应用详情页都没有，两个入口都打不开时返回 false，不能让设置页崩溃 */
    fun openOverlayPermissionSettings(context: Context): Boolean {
        val packageUri = "package:${context.packageName}".toUri()
        val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, packageUri)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val fallbackIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(intent) }
            .recoverCatching { context.startActivity(fallbackIntent) }
            .logFailure(TAG) { "open overlay permission settings failed" }
            .isSuccess
    }

    private fun syncOverlay() {
        runOnMain {
            if (!shouldShowOverlay()) {
                removeOverlay()
                return@runOnMain
            }
            if (showSideIsland()) return@runOnMain
            if (displayedContent.lyric.isNullOrBlank()) {
                removeTextOverlay()
                return@runOnMain
            }
            if (isPausedHidden() && rootView == null) return@runOnMain
            ensureOverlay()
            updateOverlayStyle()
            updateOverlayText()
            scheduleLayoutUpdate()
            applyTextOverlayPauseVisibility()
        }
    }

    private fun showSideIsland(): Boolean {
        val app = application
        val manager = windowManager
        if (!preferences.sideIsland.enabled || app == null || manager == null) {
            sideIsland?.hide()
            return false
        }
        val hidden = isPausedHidden()
        val island = sideIsland
        if (hidden && (island == null || !island.isAttached)) {
            removeTextOverlay()
            return true
        }
        val window = island ?: SideLyricsIslandWindow(app, manager, ::persistSideIsland).also {
            it.setCoverColor(sideIslandCoverColor)
            it.setClock(lyricClock)
            sideIsland = it
        }
        val shown = window.show(SideIslandLine.from(displayedContent), preferences.sideIsland)
        if (shown) {
            window.setPausedHidden(hidden)
            removeTextOverlay()
        }
        return shown
    }

    private fun persistSideIsland(state: FloatingLyricsSideIsland) {
        preferences = preferences.copy(sideIsland = state)
        sideIslandChangeListener?.invoke(state)
    }

    private fun shouldShowOverlay(): Boolean {
        val app = application ?: return false
        if (temporarilyHidden || !preferences.enabled || !hasContentToShow()) {
            return false
        }
        if (!hasOverlayPermission(app)) {
            // 每行歌词都会走到这里，缺权限只在刚变成缺失时记一次
            if (!missingPermissionLogged) NPLogger.w(TAG, "floating lyrics enabled but overlay permission is missing")
            missingPermissionLogged = true
            return false
        }
        missingPermissionLogged = false
        return !isHiddenWhileAppIsVisible() ||
            (isPausedHidden() && (rootView != null || sideIsland?.isAttached == true))
    }

    /** 小岛在没有歌词时收成细线，但打开应用后还没播放过就不该冒出来 */
    private fun hasContentToShow(): Boolean {
        if (!displayedContent.lyric.isNullOrBlank()) return true
        return preferences.sideIsland.enabled && playedSongKey != null && playedSongKey == displayedContent.songKey
    }

    private fun isHiddenWhileAppIsVisible(): Boolean =
        preferences.hideInApp && startedActivityCount > 0

    private fun isPausedHidden(): Boolean = preferences.hideOnPause && playbackPaused

    private fun applyTextOverlayPauseVisibility() {
        val root = rootView ?: return
        val params = layoutParams ?: return
        val hidden = isPausedHidden()
        val visibility = if (hidden) View.INVISIBLE else View.VISIBLE
        if (root.visibility != visibility) root.visibility = visibility
        val flags = resolveWindowFlags() or if (hidden) WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else 0
        if (params.flags != flags) {
            params.flags = flags
            updateLayout()
        }
    }

    private fun ensureOverlay() {
        if (rootView != null) {
            return
        }
        val app = application ?: return
        val manager = windowManager ?: return
        val title = AnimatedOutlinedLyricTextView(app)
        val translation = AnimatedOutlinedLyricTextView(app)
        val next = AnimatedOutlinedLyricTextView(app).apply { isVisible = false }
        val secondNext = AnimatedOutlinedLyricTextView(app).apply { isVisible = false }
        val root = LinearLayout(app).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(0, 0, 0, 0)
            addView(title, matchWidthLayoutParams())
            addView(translation, matchWidthLayoutParams())
            addView(next, matchWidthLayoutParams())
            addView(secondNext, matchWidthLayoutParams())
            addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) {
                    scheduleLayoutUpdate()
                }
            }
        }
        root.alpha = 1f
        title.alpha = 1f
        translation.alpha = 1f
        lyricTextView = title
        translationTextView = translation
        nextLyricTextView = next
        secondNextLyricTextView = secondNext
        title.setPlaybackActive(playbackActive)
        translation.setPlaybackActive(playbackActive)
        // applyStoredPosition 要量 rootView 的尺寸，必须先赋值；否则窗口会先出现在左上角再跳到保存的位置
        rootView = root
        val params = buildLayoutParams().also(::applyStoredPosition)
        val added = runCatching { manager.addView(root, params) }
            .onFailure { NPLogger.w(TAG, "floating lyrics overlay could not be added", it) }
            .isSuccess
        if (!added) {
            // 权限被收回或系统拒绝窗口时保持未显示状态，下次同步再试
            rootView = null
            lyricTextView = null
            translationTextView = null
            nextLyricTextView = null
            secondNextLyricTextView = null
            return
        }
        layoutParams = params
        NPLogger.d(TAG, "floating lyrics overlay shown: x=${params.x}, y=${params.y}, width=${params.width}")
    }

    private fun buildLayoutParams(): WindowManager.LayoutParams {
        return WindowManager.LayoutParams(
            resolveOverlayWidthPx(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            resolveWindowFlags(),
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.START or Gravity.TOP
            alpha = 1f
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    private fun updateOverlayText() {
        val text = resolveFloatingLyricsOverlayText(
            preferences, displayedContent.lyric?.trim(), displayedContent.translation?.trim()
        )
        lyricTextView?.setLyricText(
            nextText = text.lyric,
            revealDurationMs = text.revealDurationMs,
            revealAnimationEnabled = text.revealAnimationEnabled
        )
        translationTextView?.apply {
            visibility = if (text.showTranslation) View.VISIBLE else View.GONE
            setLyricText(
                nextText = text.translation,
                revealDurationMs = text.revealDurationMs,
                revealAnimationEnabled = text.revealAnimationEnabled
            )
        }
        updatePreviewRows()
    }

    private fun updatePreviewRows() {
        updatePreviewText(nextLyricTextView, displayedContent.nextLyric, preferences.sentenceCount >= 2)
        updatePreviewText(secondNextLyricTextView, displayedContent.secondNextLyric, preferences.sentenceCount >= 3)
        updateOverlayMinimumHeight()
    }

    private fun updatePreviewText(view: AnimatedOutlinedLyricTextView?, line: String?, enabled: Boolean) {
        view ?: return
        val visible = enabled && !line.isNullOrBlank()
        view.isVisible = visible
        view.setPlaybackActive(playbackActive && visible)
        view.setLyricText(if (visible) line.orEmpty() else "", revealAnimationEnabled = false)
    }

    private fun scheduleContentUpdate() {
        if (contentUpdateScheduled) {
            return
        }
        contentUpdateScheduled = true
        mainHandler.postDelayed(contentUpdateRunnable, CONTENT_UPDATE_COALESCE_MS)
    }

    private fun updateOverlayStyle() {
        val root = rootView ?: return
        if (appliedStylePreferences == preferences) {
            return
        }
        val textColor = "#${normalizeFloatingLyricsColorHex(preferences.textColorHex)}".toColorInt()
        val outlineColor = (
            "#${normalizeFloatingLyricsColorHex(preferences.outlineColorHex)}"
        ).toColorInt()
        val alignmentFactor = when (preferences.alignment) {
            FLOATING_LYRICS_ALIGNMENT_LEFT -> 0f
            FLOATING_LYRICS_ALIGNMENT_RIGHT -> 1f
            else -> 0.5f
        }
        root.background = null
        root.alpha = 1f
        layoutParams?.alpha = 1f
        layoutParams?.apply {
            width = resolveOverlayWidthPx()
            flags = resolveWindowFlags()
        }
        configureLongPressDrag(root)
        lyricTextView?.apply {
            setWrapLongLines(preferences.longLineMode == FLOATING_LYRICS_LONG_LINE_WRAP)
            setRevealAnimationEnabled(preferences.revealAnimationEnabled)
            setAlignmentFactor(alignmentFactor)
            setLyricStyle(
                textColor = withAlpha(textColor, preferences.lyricAlpha),
                effectColor = withAlpha(
                    outlineColor,
                    resolveFloatingLyricsEffectAlpha(preferences.lyricAlpha)
                ),
                textSizePx = sp(preferences.fontSizeSp),
                effectWidthPx = dp(preferences.outlineWidthDp),
                renderStyle = preferences.renderStyle,
                bold = true
            )
        }
        translationTextView?.apply {
            setWrapLongLines(preferences.longLineMode == FLOATING_LYRICS_LONG_LINE_WRAP)
            setRevealAnimationEnabled(preferences.revealAnimationEnabled)
            setAlignmentFactor(alignmentFactor)
            setLyricStyle(
                textColor = withAlpha(textColor, preferences.translationAlpha),
                effectColor = withAlpha(
                    outlineColor,
                    resolveFloatingLyricsEffectAlpha(preferences.translationAlpha)
                ),
                textSizePx = sp(
                    (preferences.fontSizeSp * FLOATING_LYRICS_TRANSLATION_STYLE_SCALE)
                        .coerceAtLeast(7f)
                ),
                effectWidthPx = dp(preferences.translationOutlineWidthDp),
                renderStyle = preferences.renderStyle,
                bold = false
            )
        }
        configurePreviewStyle(nextLyricTextView, textColor, outlineColor, alignmentFactor)
        configurePreviewStyle(secondNextLyricTextView, textColor, outlineColor, alignmentFactor)
        updateOverlayLineSpacing()
        updateOverlayMinimumHeight()
        scheduleLayoutUpdate()
        appliedStylePreferences = preferences
    }

    private fun updateOverlayLineSpacing() {
        val root = rootView ?: return
        root.children.forEachIndexed { index, child ->
            val view = child as AnimatedOutlinedLyricTextView
            view.setLineSpacingScale(preferences.lineSpacingScale)
            val params = view.layoutParams as LinearLayout.LayoutParams
            val topMargin = if (index == 0) 0 else view.lineSpacingAdjustmentPx.roundToInt()
            if (params.topMargin != topMargin) {
                params.topMargin = topMargin
                view.layoutParams = params
            }
        }
    }

    private fun updateOverlayMinimumHeight() {
        val root = rootView ?: return
        root.minimumHeight = root.children.filter { it.isVisible }.sumOf { child ->
            val view = child as AnimatedOutlinedLyricTextView
            view.preferredMeasuredHeightPx() + (view.layoutParams as LinearLayout.LayoutParams).topMargin
        }
    }

    private fun configurePreviewStyle(
        view: AnimatedOutlinedLyricTextView?, textColor: Int, outlineColor: Int, alignmentFactor: Float
    ) {
        view ?: return
        val alpha = preferences.lyricAlpha * FLOATING_LYRICS_PREVIEW_ALPHA_SCALE
        view.setWrapLongLines(preferences.longLineMode == FLOATING_LYRICS_LONG_LINE_WRAP)
        view.setAlignmentFactor(alignmentFactor)
        view.setLyricStyle(
            textColor = withAlpha(textColor, alpha),
            effectColor = withAlpha(outlineColor, resolveFloatingLyricsEffectAlpha(alpha)),
            textSizePx = sp(preferences.fontSizeSp),
            effectWidthPx = dp(preferences.outlineWidthDp),
            renderStyle = preferences.renderStyle,
            bold = false
        )
    }

    private fun resolveOverlayWidthPx(): Int {
        val screen = resolveScreenSize()
        val requested = resolveFloatingLyricsWidthDp(preferences, isFloatingLyricsLandscape(screen.x, screen.y))
        return dp(requested).roundToInt().coerceIn(1, screen.x)
    }

    private fun scheduleLayoutUpdate() {
        val view = rootView ?: return
        if (layoutUpdateScheduled) {
            return
        }
        layoutUpdateScheduled = true
        view.postOnAnimation(layoutUpdateRunnable)
    }

    private fun applyStoredPosition(params: WindowManager.LayoutParams) {
        val view = rootView ?: return
        val screen = resolveScreenSize()
        val viewWidth = resolveViewWidth(view)
        val viewHeight = resolveViewHeight(view)
        val verticalRange = resolveVerticalDragRange(screen, viewHeight)
        val isLandscape = isFloatingLyricsLandscape(screen.x, screen.y)
        params.x = (
            (screen.x - viewWidth).coerceAtLeast(0) *
                resolveFloatingLyricsPositionX(preferences, isLandscape)
            ).roundToInt()
        params.y = (
            verticalRange.first +
                (verticalRange.size * resolveFloatingLyricsPositionY(preferences, isLandscape))
            ).roundToInt()
        clampParamsToScreen(params)
    }

    private fun clampParamsToScreen(params: WindowManager.LayoutParams) {
        val view = rootView ?: return
        val screen = resolveScreenSize()
        val viewWidth = resolveViewWidth(view)
        val viewHeight = resolveViewHeight(view)
        val verticalRange = resolveVerticalDragRange(screen, viewHeight)
        params.x = params.x.coerceIn(0, (screen.x - viewWidth).coerceAtLeast(0))
        params.y = params.y.coerceIn(verticalRange.first, verticalRange.last)
    }

    private fun updateLayout() {
        val manager = windowManager ?: return
        val view = rootView ?: return
        val params = layoutParams ?: return
        runCatching { manager.updateViewLayout(view, params) }
    }

    private fun resolveWindowFlags(): Int {
        val baseFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        return if (preferences.longPressDragEnabled || !preferences.clickThroughEnabled) {
            baseFlags
        } else {
            baseFlags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
    }

    private fun configureLongPressDrag(root: View) {
        if (!preferences.longPressDragEnabled) {
            longPressDragController?.cancel()
            longPressDragController = null
            longPressDragInProgress = false
            root.isLongClickable = false
            root.setOnTouchListener(null)
            return
        }
        if (longPressDragController != null) {
            return
        }
        root.isLongClickable = true
        longPressDragController = FloatingLyricsLongPressDragController(
            view = root,
            longPressTimeoutMs = ViewConfiguration.getLongPressTimeout().toLong(),
            touchSlopPx = ViewConfiguration.get(root.context).scaledTouchSlop.toFloat(),
            initialPositionProvider = {
                val params = layoutParams
                Point(params?.x ?: 0, params?.y ?: 0)
            },
            onDragStarted = {
                longPressDragInProgress = true
            },
            onDragPositionChanged = ::applyDraggedPosition,
            onDragEnded = ::persistDraggedPosition
        ).also(root::setOnTouchListener)
    }

    private fun applyDraggedPosition(x: Int, y: Int) {
        val params = layoutParams ?: return
        params.x = x
        params.y = y
        clampParamsToScreen(params)
        updateLayout()
    }

    private fun persistDraggedPosition(x: Int, y: Int) {
        applyDraggedPosition(x, y)
        longPressDragInProgress = false
        val params = layoutParams ?: return
        val view = rootView ?: return
        val screen = resolveScreenSize()
        val viewWidth = resolveViewWidth(view)
        val viewHeight = resolveViewHeight(view)
        val verticalRange = resolveVerticalDragRange(screen, viewHeight)
        val position = resolveFloatingLyricsDragPosition(
            xPx = params.x,
            yPx = params.y,
            horizontalRangePx = (screen.x - viewWidth).coerceAtLeast(0),
            verticalRange = verticalRange
        )
        val isLandscape = isFloatingLyricsLandscape(screen.x, screen.y)
        preferences = if (isLandscape) {
            preferences.copy(
                landscapePositionX = position.x,
                landscapePositionY = position.y
            )
        } else {
            preferences.copy(positionX = position.x, positionY = position.y)
        }
        positionChangeListener?.invoke(position.x, position.y, isLandscape)
    }

    private fun removeOverlay() {
        sideIsland?.hide()
        removeTextOverlay()
    }

    private fun removeTextOverlay() {
        val manager = windowManager
        val view = rootView
        if (manager != null && view != null) {
            runCatching { manager.removeView(view) }.logFallback(TAG) { "remove floating lyrics overlay failed" }
            NPLogger.d(
                TAG,
                "floating lyrics overlay removed: enabled=${preferences.enabled}, temporarilyHidden=$temporarilyHidden, " +
                    "hiddenInApp=${isHiddenWhileAppIsVisible()}, hasLyric=${!displayedContent.lyric.isNullOrBlank()}"
            )
        }
        rootView = null
        longPressDragController?.cancel()
        longPressDragController = null
        longPressDragInProgress = false
        lyricTextView = null
        translationTextView = null
        nextLyricTextView = null
        secondNextLyricTextView = null
        layoutParams = null
        appliedStylePreferences = null
        mainHandler.removeCallbacks(layoutUpdateRunnable)
        layoutUpdateScheduled = false
    }

    private fun resolveScreenSize(): Point {
        val manager = windowManager ?: return Point(1, 1)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = manager.currentWindowMetrics.bounds
            Point(bounds.width().coerceAtLeast(1), bounds.height().coerceAtLeast(1))
        } else {
            @Suppress("DEPRECATION")
            Point().also { manager.defaultDisplay.getRealSize(it) }
        }
    }

    private fun resolveVerticalDragRange(screen: Point, viewHeight: Int): IntRange {
        val minY = -resolveStatusBarInsetTop()
        val maxY = (screen.y - viewHeight).coerceAtLeast(minY + 1)
        return minY..maxY
    }

    private val IntRange.size: Int
        get() = (last - first).coerceAtLeast(1)

    private fun resolveViewWidth(view: View): Int {
        return view.width.takeIf { it > 0 }
            ?: layoutParams?.width?.takeIf { it > 0 }
            ?: dp(preferences.maxWidthDp).roundToInt()
    }

    private fun resolveViewHeight(view: View): Int {
        val currentHeight = view.height.coerceAtLeast(view.minimumHeight)
        return currentHeight.takeIf { it > 0 } ?: dp(48)
    }

    private fun resolveStatusBarInsetTop(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val manager = windowManager ?: return 0
            manager.currentWindowMetrics.windowInsets
                .getInsetsIgnoringVisibility(WindowInsets.Type.statusBars())
                .top
        } else {
            @Suppress("DEPRECATION")
            rootView?.rootWindowInsets?.systemWindowInsetTop ?: 0
        }
    }

    private fun matchWidthLayoutParams(): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    private fun withAlpha(color: Int, alpha: Float): Int {
        return resolveFloatingLyricsColorWithAlpha(color, alpha)
    }

    private fun dp(value: Int): Int {
        val density = application?.resources?.displayMetrics?.density ?: 1f
        return (value * density).roundToInt()
    }

    private fun dp(value: Float): Float {
        val density = application?.resources?.displayMetrics?.density ?: 1f
        return value * density
    }

    private fun sp(value: Float): Float {
        val metrics = application?.resources?.displayMetrics
            ?: return value
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, metrics)
    }

    private fun runOnMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action()
        } else {
            mainHandler.post(action)
        }
    }

}
