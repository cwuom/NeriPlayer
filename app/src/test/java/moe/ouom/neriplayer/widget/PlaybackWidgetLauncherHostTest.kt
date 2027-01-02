package moe.ouom.neriplayer.widget

import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.Parcel
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.Chronometer
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.RemoteViews
import android.widget.TextView
import androidx.annotation.LayoutRes
import androidx.annotation.XmlRes
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.R
import moe.ouom.neriplayer.core.player.presentation.widget.PlaybackWidgetState
import moe.ouom.neriplayer.core.player.presentation.widget.buildPlaybackWidgetState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowTextView
import org.robolectric.shadows.ShadowView
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import org.xmlpull.v1.XmlPullParser
import java.util.concurrent.Executor
import kotlin.math.roundToInt

private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"

/** 用系统自己的 AppWidgetHostView 充当桌面。桌面有自己的包名、资源和主题，和真机一样要跨应用读取布局。 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [31, 32, 35])
class PlaybackWidgetLauncherHostTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    private class Widget(
        val provider: Class<out NeriPlayerBaseWidgetProvider>,
        @param:XmlRes val info: Int,
        @param:LayoutRes val layout: Int,
        val transparent: Boolean,
    )

    private val widgets = listOf(
        Widget(NeriPlayerPlaybackWidgetProvider::class.java, R.xml.widget_playback_4x2_info,
            R.layout.widget_playback_4x2, false),
        Widget(NeriPlayerCompactWidgetProvider::class.java, R.xml.widget_playback_2x2_info,
            R.layout.widget_playback_2x2, false),
        Widget(NeriPlayerStripWidgetProvider::class.java, R.xml.widget_playback_4x1_info,
            R.layout.widget_playback_4x1, false),
        Widget(NeriPlayerTransparentPlaybackWidgetProvider::class.java, R.xml.widget_playback_transparent_4x2_info,
            R.layout.widget_playback_4x2, true),
        Widget(NeriPlayerTransparentCompactWidgetProvider::class.java, R.xml.widget_playback_transparent_2x2_info,
            R.layout.widget_playback_2x2, true),
        Widget(NeriPlayerTransparentStripWidgetProvider::class.java, R.xml.widget_playback_transparent_4x1_info,
            R.layout.widget_playback_4x1, true),
    )

    @Before
    fun installApp() {
        // 真机上一定有安装目录，系统靠它判断桌面缓存的安装包是不是旧的
        ReflectionHelpers.setField(context.applicationInfo, "scanSourceDir", context.applicationInfo.sourceDir)
    }

    @After
    fun resetHost() {
        PlaybackWidgetHostCompat.replaceHonorHostForTest(null)
        forgetWidgetIds()
    }

    @Test
    fun `every widget loads in a launcher from its first frame on`() {
        for (honor in listOf(true, false)) for (async in listOf(true, false)) {
            PlaybackWidgetHostCompat.replaceHonorHostForTest(honor)
            widgets.forEach { widget ->
                val name = "honor=$honor async=$async ${widget.provider.simpleName}"
                val host = host(widget, async)
                host.show(null)
                assertNull("$name before the first update", errorText(host))
                host.show(update(widget))
                assertNull("$name after the first update", errorText(host))
                assertNotNull(name, host.findViewById<ViewGroup>(R.id.widget_root))
            }
        }
    }

    @Test
    @Config(sdk = [31], shadows = [BrokenProgressBar::class, BrokenChronometer::class])
    fun `honor on Android 12 loads the player even when progress bars and timers cannot be created`() {
        val full = widgets.filter { it.layout == R.layout.widget_playback_4x2 }

        PlaybackWidgetHostCompat.replaceHonorHostForTest(false)
        full.forEach { widget ->
            val host = host(widget, async = false)
            host.show(update(widget))
            assertNotNull("The simulated fault must break the regular layout", errorText(host))
        }

        PlaybackWidgetHostCompat.replaceHonorHostForTest(true)
        full.forEach { widget ->
            val host = host(widget, async = false)
            host.show(null)
            assertNull("first frame of ${widget.provider.simpleName}", errorText(host))
            for (size in listOf(PlaybackWidgetSize(320, 160), PlaybackWidgetSize(320, 200))) {
                host.show(update(widget, state(75_000), size))
                assertNull("${widget.provider.simpleName} $size", errorText(host))
                assertEquals("1:15", host.findViewById<TextView>(R.id.widget_elapsed).text.toString())
            }
        }
    }

    @Test
    fun `only honor on Android 12 and older gets the basic layouts`() {
        val android12 = Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2
        for (honor in listOf(true, false)) {
            PlaybackWidgetHostCompat.replaceHonorHostForTest(honor)
            assertEquals(honor && android12, PlaybackWidgetHostCompat.usesBasicViews)
            val basic = honor && android12
            assertEquals(if (basic) R.layout.widget_playback_4x2_basic else R.layout.widget_playback_4x2,
                update(widgets.first(), size = PlaybackWidgetSize(320, 160)).layoutId)
            assertEquals(
                if (basic) R.layout.widget_playback_4x2_expanded_basic else R.layout.widget_playback_4x2_expanded,
                update(widgets.first(), size = PlaybackWidgetSize(320, 200)).layoutId)
        }
    }

    @Test
    @Config(sdk = [31])
    fun `basic layouts put everything where the regular ones do`() {
        listOf(
            Triple(R.layout.widget_playback_4x2, R.layout.widget_playback_4x2_basic, PlaybackWidgetSize(320, 160)),
            Triple(R.layout.widget_playback_4x2_expanded, R.layout.widget_playback_4x2_expanded_basic,
                PlaybackWidgetSize(320, 200)),
        ).forEach { (regular, basic, size) ->
            assertEquals(positions(regular, size), positions(basic, size))
        }
    }

    @Test
    @Config(sdk = [31])
    fun `basic player moves its progress with partial updates`() {
        PlaybackWidgetHostCompat.replaceHonorHostForTest(true)
        val host = host(widgets.first(), async = false)
        host.show(update(widgets.first(), state(0)))
        assertEquals(0f, filledShare(host), 0.02f)

        val progress = PlaybackWidgetUpdater.buildPlaybackWidgetProgressRemoteViews(
            context, R.layout.widget_playback_4x2_basic, state(90_000))
        host.show(parcelled(progress))

        assertNull(errorText(host))
        assertEquals("1:30", host.findViewById<TextView>(R.id.widget_elapsed).text.toString())
        assertEquals("Song", host.findViewById<TextView>(R.id.widget_title).text.toString())
        assertEquals("1:30 / 3:00", host.findViewById<View>(R.id.widget_progress).contentDescription.toString())
        assertEquals(0.5f, filledShare(host), 0.02f)
    }

    @Test
    @Config(sdk = [31])
    fun `a new basic player never starts with the progress of an older one`() {
        PlaybackWidgetHostCompat.replaceHonorHostForTest(true)
        val size = PlaybackWidgetSize(320, 160)
        fun load(views: RemoteViews): View =
            parcelled(views).apply(context, FrameLayout(context)).also { place(it, size) }

        // 桌面进程会缓存图片，后放的小部件从先放的那份复制
        assertEquals(0.5f, filledShare(load(update(widgets.first(), state(90_000)))), 0.02f)
        val placeholder = RemoteViews(context.packageName, R.layout.widget_playback_4x2_basic)
        assertEquals(0f, filledShare(load(placeholder)), 0.02f)
        assertEquals(0f, filledShare(load(update(widgets.first(), state(0)))), 0.02f)
    }

    @Test
    @Config(sdk = [31])
    fun `transparent basic player draws a white progress bar`() {
        PlaybackWidgetHostCompat.replaceHonorHostForTest(true)
        val widget = widgets.first { it.transparent && it.layout == R.layout.widget_playback_4x2 }
        val host = host(widget, async = false)
        host.show(update(widget, state(90_000)))
        assertEquals(0.5f, filledShare(host, Color.WHITE), 0.02f)
    }

    @Test
    @Config(sdk = [31])
    fun `layouts avoid resources that only the system can provide`() {
        val initial = widgets.map { initialLayout(it) }
        val sent = widgets.map { it.layout } + listOf(R.layout.widget_playback_4x2_expanded,
            R.layout.widget_playback_4x2_basic, R.layout.widget_playback_4x2_expanded_basic)
        val basicOnly = initial + listOf(R.layout.widget_playback_4x1, R.layout.widget_playback_2x2,
            R.layout.widget_playback_4x2_expanded_basic)
        (initial + sent).distinct().forEach { layout ->
            val references = references(layout)
            assertEquals("${name(layout)} depends on system sizes", emptyList<String>(), references.systemSizes)
            if (layout in basicOnly) {
                assertEquals("${name(layout)} depends on the launcher theme", emptyList<String>(), references.themed)
                assertEquals("${name(layout)} uses more than basic views", emptySet<String>(), references.tags -
                    setOf("FrameLayout", "LinearLayout", "RelativeLayout", "ImageView", "TextView"))
            }
        }
    }

    @Test
    fun `missing system radius falls back to the old card corner`() {
        val broken = object : ContextWrapper(context) {
            @Suppress("DEPRECATION")
            private val resources = object : Resources(baseContext.assets, baseContext.resources.displayMetrics,
                baseContext.resources.configuration) {
                override fun getDimension(id: Int): Float = throw NotFoundException("type #0x1 is not valid")
            }

            override fun getResources(): Resources = resources
        }
        assertEquals(PLAYBACK_WIDGET_FALLBACK_RADIUS_DP, playbackWidgetCornerRadiusDp(broken))
        assertTrue(playbackWidgetCornerRadiusDp(context) > 0f)
    }

    @Test
    @Config(sdk = [31])
    fun `basic updates send only pictures the launcher can always decode`() {
        val heavy = setOf(R.drawable.ic_neriplayer_round, R.drawable.widget_playback_clip)
        for (honor in listOf(true, false)) for (bitmaps in listOf(true, false)) {
            PlaybackWidgetHostCompat.replaceHonorHostForTest(honor)
            val sent = widgets.flatMap { widget ->
                val views = PlaybackWidgetUpdater.buildRemoteViewsForSizes(context, widget.layout,
                    PlaybackWidgetState.idle(context), buildPlaybackWidgetVisuals(null),
                    listOf(PlaybackWidgetSize(320, 160)), includeBitmapPayload = bitmaps,
                    transparent = widget.transparent)
                val root = parcelled(views).apply(context, FrameLayout(context))
                listOf(R.id.widget_album_art, R.id.widget_theme_background).mapNotNull { id ->
                    root.findViewById<ImageView>(id).drawable?.let { shadowOf(it).createdFromResId }
                }
            }.toSet()
            assertEquals("honor=$honor bitmaps=$bitmaps", if (honor) emptySet<Int>() else heavy, sent intersect heavy)
        }
    }

    @Test
    fun `progress updates use the layout that is already on the home screen`() {
        for (honor in listOf(true, false)) for (height in listOf(110, 160, 200, 260)) {
            PlaybackWidgetHostCompat.replaceHonorHostForTest(honor)
            val manager = mock(AppWidgetManager::class.java)
            `when`(manager.getAppWidgetIds(any(ComponentName::class.java))).thenReturn(intArrayOf(7))
            `when`(manager.getAppWidgetOptions(anyInt())).thenReturn(Bundle().apply {
                listOf(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH)
                    .forEach { putInt(it, 320) }
                listOf(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)
                    .forEach { putInt(it, height) }
            })
            val home = object : ContextWrapper(context) {
                override fun getSystemService(name: String): Any? =
                    if (name == APPWIDGET_SERVICE) manager else super.getSystemService(name)
            }
            forgetWidgetIds()
            PlaybackWidgetUpdater.updateFromPlaybackService(home, state(0), null)
            PlaybackWidgetUpdater.updatePlaybackProgressFromPlaybackService(home, state(75_000))

            val full = ArgumentCaptor.forClass(RemoteViews::class.java)
            verify(manager, times(widgets.size)).updateAppWidget(any(IntArray::class.java), full.capture())
            val partial = ArgumentCaptor.forClass(RemoteViews::class.java)
            verify(manager, times(2)).partiallyUpdateAppWidget(anyInt(), partial.capture())
            val players = full.allValues.map { it.layoutId }.filterNot {
                it == R.layout.widget_playback_4x1 || it == R.layout.widget_playback_2x2
            }
            assertEquals("honor=$honor height=$height", players, partial.allValues.map { it.layoutId })
        }
    }

    @Test
    fun `self-check loads every widget the way a launcher does`() {
        val manager = AppWidgetManager.getInstance(context)
        for (honor in listOf(true, false)) {
            PlaybackWidgetHostCompat.replaceHonorHostForTest(honor)
            widgets.forEach { widget ->
                val id = shadowOf(manager).createWidget(widget.provider, widget.layout)
                assertTrue("honor=$honor ${widget.provider.simpleName}",
                    PlaybackWidgetSelfCheck.check(context, id, widget.layout, widget.transparent))
            }
        }
    }

    @Test
    @Config(sdk = [31], shadows = [BrokenProgressBar::class])
    fun `self-check reports what cannot be loaded and never throws`() {
        val size = PlaybackWidgetSize(320, 160)
        fun loads(layout: Int) = PlaybackWidgetSelfCheck.loads(context, "layout", size) {
            RemoteViews(context.packageName, layout)
        }
        assertFalse(loads(R.layout.widget_playback_4x2))
        assertTrue(loads(R.layout.widget_playback_4x2_basic))
        assertFalse(loads(Int.MAX_VALUE))

        val withoutWidgetService = object : ContextWrapper(context) {
            override fun getSystemService(name: String): Any? =
                if (name == APPWIDGET_SERVICE) error("system server is gone") else super.getSystemService(name)
        }
        assertFalse(PlaybackWidgetSelfCheck.check(withoutWidgetService, 7, R.layout.widget_playback_4x2, false))
    }

    @Test
    fun `a slot smaller than reported keeps the layout of the current orientation`() {
        PlaybackWidgetHostCompat.replaceHonorHostForTest(false)
        widgets.filter { it.layout != R.layout.widget_playback_4x1 }.forEach { widget ->
            val square = widget.layout == R.layout.widget_playback_2x2
            val upright = if (square) PlaybackWidgetSize(156, 194) else PlaybackWidgetSize(332, 194)
            val sideways = PlaybackWidgetSize(if (square) 360 else 620, 77)
            val own = if (square) R.id.widget_album_scrim else R.id.widget_progress
            for (order in listOf(listOf(upright, sideways), listOf(sideways, upright))) {
                val views = parcelled(PlaybackWidgetUpdater.buildRemoteViewsForSizes(context, widget.layout,
                    state(0), buildPlaybackWidgetVisuals(cover()), order, transparent = widget.transparent))
                // 桌面还没量过格子时，系统会先用面积最小的那套
                val firstFrame = views.apply(context, FrameLayout(context))
                assertNotNull("${widget.provider.simpleName} before the slot is measured", firstFrame.findViewById(own))
                for (height in listOf(194, 180, 164, 150)) {
                    val host = host(widget, async = false)
                    host.show(views, upright.copy(heightDp = height))
                    assertNotNull("${widget.provider.simpleName} in ${upright.widthDp}x$height", host.findViewById(own))
                }
                for (height in listOf(77, 66)) {
                    val host = host(widget, async = false)
                    host.show(views, sideways.copy(heightDp = height))
                    assertNull("${widget.provider.simpleName} in ${sideways.widthDp}x$height", host.findViewById(own))
                }
            }
        }
    }

    @Test
    fun `every reported size is shown by the layout that was built for it`() {
        PlaybackWidgetHostCompat.replaceHonorHostForTest(false)
        val folding = listOf(PlaybackWidgetSize(156, 164), PlaybackWidgetSize(310, 77),
            PlaybackWidgetSize(176, 186), PlaybackWidgetSize(240, 120))
        val views = PlaybackWidgetUpdater.buildRemoteViewsForSizes(context, R.layout.widget_playback_4x2, state(0),
            buildPlaybackWidgetVisuals(null), folding)
        folding.forEach { size ->
            val host = host(widgets.first(), async = false)
            host.show(parcelled(views), size)
            val alone = parcelled(PlaybackWidgetUpdater.buildRemoteViews(context,
                R.layout.widget_playback_4x2, state(0), buildPlaybackWidgetVisuals(null), size))
                .apply(context, FrameLayout(context)).also { place(it, size) }
            listOf(R.id.widget_main_content, R.id.widget_album_shell, R.id.widget_title).forEach { id ->
                val shown = host.findViewById<View>(id)
                val expected = alone.findViewById<View>(id)
                assertEquals("$size ${name(id)}", expected.width to expected.height, shown.width to shown.height)
            }
        }
    }

    @Test
    fun `extra sizes never send the same pictures twice`() {
        PlaybackWidgetHostCompat.replaceHonorHostForTest(false)
        val sizes = listOf(PlaybackWidgetSize(156, 194), PlaybackWidgetSize(360, 180))
        val visuals = buildPlaybackWidgetVisuals(cover())
        fun pictureBytes(shown: List<PlaybackWidgetSize>): Int = ReflectionHelpers.callInstanceMethod(
            PlaybackWidgetUpdater.buildRemoteViewsForSizes(context, R.layout.widget_playback_2x2, state(0), visuals,
                shown), "estimateMemoryUsage")
        val separate = sizes.sumOf { pictureBytes(listOf(it)) }
        assertTrue(separate > 0)
        assertEquals(separate, pictureBytes(sizes))
    }

    @Test
    fun `card corners stay round and inside a slot that is smaller than reported`() {
        val slots = mapOf(
            R.layout.widget_playback_4x1 to (PlaybackWidgetSize(360, 97) to PlaybackWidgetSize(300, 77)),
            R.layout.widget_playback_4x2 to (PlaybackWidgetSize(360, 200) to PlaybackWidgetSize(300, 160)),
        )
        widgets.filter { !it.transparent && it.layout in slots }.forEach { widget ->
            val (reported, real) = slots.getValue(widget.layout)
            PlaybackWidgetHostCompat.replaceHonorHostForTest(false)
            val root = parcelled(PlaybackWidgetUpdater.buildRemoteViews(context, widget.layout, state(0),
                buildPlaybackWidgetVisuals(cover()), reported)).apply(context, FrameLayout(context))
            place(root, real)
            val background = root.findViewById<View>(R.id.widget_theme_background)
            assertEquals(Rect(0, 0, root.width, root.height),
                Rect(background.left, background.top, background.right, background.bottom))
            val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            background.draw(Canvas(bitmap))
            val along = (0 until bitmap.width / 2).first { Color.alpha(bitmap.getPixel(it, 0)) > 127 }
            val down = (0 until bitmap.height / 2).first { Color.alpha(bitmap.getPixel(0, it)) > 127 }
            assertTrue(widget.provider.simpleName, along > 0)
            assertEquals(widget.provider.simpleName, along, down)
        }
    }

    @Test
    fun `the square cover is cut to the real slot instead of being squeezed`() {
        for (honor in listOf(true, false)) {
            PlaybackWidgetHostCompat.replaceHonorHostForTest(honor)
            val views = PlaybackWidgetUpdater.buildRemoteViews(context, R.layout.widget_playback_2x2, state(0),
                buildPlaybackWidgetVisuals(cover()), PlaybackWidgetSize(156, 194))
            val root = parcelled(views).apply(context, FrameLayout(context))
            place(root, PlaybackWidgetSize(156, 164))
            // 背景的尺寸要到绘制时才定下来
            root.draw(Canvas(Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)))
            val shell = root.findViewById<View>(R.id.widget_album_shell)
            val outline = Outline().also { shell.outlineProvider.getOutline(shell, it) }
            val bounds = Rect().also { assertTrue(outline.getRect(it)) }
            assertTrue("honor=$honor", shell.clipToOutline)
            assertEquals(Rect(0, 0, dp(156), dp(164)), bounds)
            val radius = if (honor) PLAYBACK_WIDGET_FALLBACK_RADIUS_DP else playbackWidgetCornerRadiusDp(context)
            assertEquals(radius * context.resources.displayMetrics.density, outline.radius, 1f)
            // fitXY 直接改图片的边界、不留下缩放矩阵，只有两者合起来才是画出来的大小
            val art = root.findViewById<ImageView>(R.id.widget_album_art)
            val drawn = RectF(art.drawable.bounds).also { art.imageMatrix.mapRect(it) }
            val picture = art.drawable.intrinsicWidth.toFloat() / art.drawable.intrinsicHeight
            assertEquals("honor=$honor", picture, drawn.width() / drawn.height(), 0.005f)
            assertTrue("honor=$honor $drawn", drawn.width() >= dp(156) - 1 && drawn.height() >= dp(164) - 1)
        }
    }

    private fun forgetWidgetIds() = widgets.forEach { PlaybackWidgetUpdater.invalidateInstalledWidgetIds(it.provider) }

    private fun state(positionMs: Long) = buildPlaybackWidgetState(
        title = "Song", subtitle = "Artist", status = "Playing", positionMs = positionMs, durationMs = 180_000,
        hasSong = true, isPlaying = true, isFavorite = false, canToggleFavorite = true,
        isFloatingLyricsEnabled = false, artworkReady = false,
    )

    private fun update(
        widget: Widget,
        state: PlaybackWidgetState = PlaybackWidgetState.idle(context),
        size: PlaybackWidgetSize = PlaybackWidgetSize(320, 160),
    ): RemoteViews = parcelled(PlaybackWidgetUpdater.buildRemoteViewsForSizes(context, widget.layout, state,
        buildPlaybackWidgetVisuals(null), listOf(size), transparent = widget.transparent))

    private fun cover(): Bitmap =
        Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(150, 30, 40)) }

    private fun parcelled(views: RemoteViews): RemoteViews {
        val parcel = Parcel.obtain()
        return try {
            views.writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            RemoteViews.CREATOR.createFromParcel(parcel)
        } finally {
            parcel.recycle()
        }
    }

    @LayoutRes
    private fun initialLayout(widget: Widget): Int = context.resources.getXml(widget.info).use { parser ->
        while (parser.next() != XmlPullParser.START_TAG) Unit
        parser.getAttributeResourceValue(ANDROID_NS, "initialLayout", 0)
    }

    private fun host(widget: Widget, async: Boolean): AppWidgetHostView {
        val id = shadowOf(AppWidgetManager.getInstance(context)).createWidget(widget.provider, initialLayout(widget))
        val info = AppWidgetProviderInfo().apply {
            provider = ComponentName(context, widget.provider)
            initialLayout = initialLayout(widget)
        }
        ReflectionHelpers.setField(info, "providerInfo", ActivityInfo().apply {
            applicationInfo = context.applicationInfo
            packageName = context.packageName
            name = widget.provider.name
        })
        return AppWidgetHostView(LauncherContext(context)).also { host ->
            Shadow.directlyOn<Any, AppWidgetHostView>(host, AppWidgetHostView::class.java, "setAppWidget",
                ClassParameter.from(Int::class.javaPrimitiveType, id),
                ClassParameter.from(AppWidgetProviderInfo::class.java, info))
            host.setExecutor(if (async) Executor(Runnable::run) else null)
            host.setPadding(0, 0, 0, 0)
        }
    }

    /** Robolectric 的替身会跳过系统自己的加载和报错流程，这里直接调用系统实现，再量一遍、排一遍。 */
    private fun AppWidgetHostView.show(
        views: RemoteViews?,
        size: PlaybackWidgetSize = PlaybackWidgetSize(320, 160),
    ) {
        Shadow.directlyOn<Any, AppWidgetHostView>(this, AppWidgetHostView::class.java, "updateAppWidget",
            ClassParameter.from(RemoteViews::class.java, views))
        shadowOf(Looper.getMainLooper()).idle()
        place(this, size)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun place(view: View, size: PlaybackWidgetSize) {
        view.measure(View.MeasureSpec.makeMeasureSpec(dp(size.widthDp), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(dp(size.heightDp), View.MeasureSpec.EXACTLY))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).roundToInt()

    /** 系统的报错界面就是一个占满格子的文字，对应真机上的“无法添加小部件”。 */
    private fun errorText(host: AppWidgetHostView): String? {
        assertEquals(1, host.childCount)
        return (host.getChildAt(0) as? TextView)?.text?.toString()
    }

    private fun positions(@LayoutRes layout: Int, size: PlaybackWidgetSize): Map<String, String> {
        val root = RemoteViews(context.packageName, layout).apply(context, FrameLayout(context)) as ViewGroup
        place(root, size)
        val positions = sortedMapOf<String, String>()
        fun visit(view: View, left: Int, top: Int) {
            if (view.id != View.NO_ID) {
                positions[name(view.id)] = "$left,$top ${view.width}x${view.height} ${view.visibility}"
            }
            (view as? ViewGroup)?.let { group ->
                for (index in 0 until group.childCount) group.getChildAt(index).let { visit(it, left + it.left, top + it.top) }
            }
        }
        visit(root, 0, 0)
        return positions
    }

    private fun filledShare(
        widget: View,
        filled: Int = context.getColor(R.color.widget_text_primary),
    ): Float {
        val bar = widget.findViewById<ImageView>(R.id.widget_progress)
        val bitmap = Bitmap.createBitmap(bar.width, bar.height, Bitmap.Config.ARGB_8888)
        bar.draw(Canvas(bitmap))
        val row = bitmap.height / 2
        return (0 until bitmap.width).count { bitmap.getPixel(it, row) == filled } /
            bitmap.width.toFloat()
    }

    private fun name(id: Int): String = context.resources.getResourceEntryName(id)

    private class References {
        val tags = mutableSetOf<String>()
        val themed = mutableListOf<String>()
        val systemSizes = mutableListOf<String>()
    }

    /** 顺着布局引用的 drawable 一路查下去，找出只能由系统或桌面主题提供的尺寸和属性。 */
    private fun references(@LayoutRes layout: Int): References = References().also { found ->
        val seen = mutableSetOf<Int>()
        fun visit(id: Int, isLayout: Boolean) {
            if (!seen.add(id)) return
            context.resources.getXml(id).use { parser ->
                while (true) {
                    val event = parser.next()
                    if (event == XmlPullParser.END_DOCUMENT) break
                    if (event != XmlPullParser.START_TAG) continue
                    if (isLayout) found.tags += parser.name
                    for (index in 0 until parser.attributeCount) {
                        val attribute = "${name(id)}: ${parser.getAttributeName(index)}"
                        if (parser.getAttributeValue(index).startsWith("?")) found.themed += attribute
                        val target = parser.getAttributeResourceValue(index, 0)
                        if (target == 0 || parser.getAttributeName(index) == "id") continue
                        when (context.resources.getResourceTypeName(target)) {
                            "dimen" -> if (resolvesToSystem(target)) found.systemSizes += attribute
                            "drawable" -> if (isAppXml(target)) visit(target, isLayout = false)
                        }
                    }
                }
            }
        }
        visit(layout, isLayout = true)
    }

    private fun resolvesToSystem(id: Int): Boolean {
        val value = TypedValue()
        context.resources.getValue(id, value, false)
        return id ushr 24 == 0x01 || value.type == TypedValue.TYPE_REFERENCE && value.data ushr 24 == 0x01
    }

    private fun isAppXml(id: Int): Boolean {
        val value = TypedValue()
        context.resources.getValue(id, value, true)
        return id ushr 24 == 0x7f && value.string?.endsWith(".xml") == true
    }

    /** 包名、资源和主题都不是播放器的。 */
    private class LauncherContext(base: Context) : ContextWrapper(base) {
        private val launcherTheme: Resources.Theme = Resources.getSystem().newTheme().apply {
            applyStyle(android.R.style.Theme_DeviceDefault_Light, true)
        }

        override fun getPackageName(): String = "com.example.launcher"
        override fun getResources(): Resources = Resources.getSystem()
        override fun getTheme(): Resources.Theme = launcherTheme
        override fun getApplicationContext(): Context = this

        // 系统隐藏接口，桌面进程里的 RemoteViews 靠它拿到播放器的资源
        @Suppress("unused")
        fun createApplicationContext(application: ApplicationInfo, flags: Int): Context =
            baseContext.createPackageContext(application.packageName, flags)
    }

    /** 模拟厂商系统创建不出进度条。 */
    @Implements(ProgressBar::class)
    class BrokenProgressBar : ShadowView() {
        @Implementation
        @Suppress("unused", "UNUSED_PARAMETER", "FunctionName", "TestFunctionName")
        public override fun __constructor__(context: Context?, attributes: AttributeSet?, style: Int, styleRes: Int) {
            throw UnsupportedOperationException("Can't convert value at index 1 to dimension: type=0x1")
        }
    }

    /** 模拟厂商系统创建不出计时文字。 */
    @Implements(Chronometer::class)
    class BrokenChronometer : ShadowTextView() {
        @Implementation
        @Suppress("unused", "UNUSED_PARAMETER", "FunctionName", "TestFunctionName")
        public override fun __constructor__(context: Context?, attributes: AttributeSet?, style: Int, styleRes: Int) {
            throw UnsupportedOperationException("Chronometer is unavailable")
        }
    }
}
