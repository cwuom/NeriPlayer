package moe.ouom.neriplayer.ui.component.playlist.selection

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.os.PowerManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import coil.Coil
import coil.ImageLoader
import coil.decode.DataSource
import coil.request.SuccessResult
import java.io.File
import java.time.Duration
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.settings.appearance.UiStyle
import moe.ouom.neriplayer.navigation.Destinations
import moe.ouom.neriplayer.ui.navigation.AppBottomBarPresentation
import moe.ouom.neriplayer.ui.navigation.AppMiniPlayerPresentation
import moe.ouom.neriplayer.ui.navigation.AppNavigationScaffold
import moe.ouom.neriplayer.ui.screen.playlist.detail.*
import moe.ouom.neriplayer.ui.screen.playlist.rememberPlaylistSearchInputState
import moe.ouom.neriplayer.ui.theme.NeriTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowPowerManager

@Implements(PowerManager::class)
class QuietPowerManager : ShadowPowerManager() {
    @Implementation fun addThermalStatusListener(listener: PowerManager.OnThermalStatusChangedListener) = Unit
    @Implementation fun addThermalStatusListener(executor: java.util.concurrent.Executor, listener: PowerManager.OnThermalStatusChangedListener) = Unit
    @Implementation fun removeThermalStatusListener(listener: PowerManager.OnThermalStatusChangedListener) = Unit
}

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [36], shadows = [QuietPowerManager::class])
class TmpTrayPicturesTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val names = listOf("清晨的第一班电车", "没有寄出的信", "海盐与晚风", "霓虹落在雨里", "Paper Lanterns", "月台尽头", "慢一点的夏天", "Glasshouse", "云层之上", "旧唱片")
    private val artists = listOf("林夏", "周予", "南方岛屿", "Mira Vale", "The Paper Kites Club", "阿洛", "林夏", "Echo Park", "周予", "南方岛屿")
    private val songs = names.mapIndexed { i, n -> SongItem(i + 1L, n, artists[i], "Album", 1L, 200_000L, "https://demo/$i") }
    private var picked by mutableStateOf(emptyList<Int>())
    private var selecting by mutableStateOf(true)
    private var bare = false
    private var parts = false
    private var tools = SelectionTools(onAddToPlaylist = {}, onDownload = {}, removal = SelectionRemoval {})
    private val online = SelectionTools(onAddToPlaylist = {}, onDownload = {})

    @Test @Config(qualifiers = "zh-rCN-w411dp-h891dp-xhdpi") fun cleanLight() = stills("clean-light", UiStyle.Clean, false)
    @Test @Config(qualifiers = "zh-rCN-w411dp-h891dp-xhdpi") fun cleanDark() = stills("clean-dark", UiStyle.Clean, true)
    @Test @Config(qualifiers = "zh-rCN-w411dp-h891dp-xhdpi") fun materialLight() = stills("material-light", UiStyle.Material, false)
    @Test @Config(qualifiers = "zh-rCN-w411dp-h891dp-xhdpi") fun materialDark() = stills("material-dark", UiStyle.Material, true)
    @Test @Config(qualifiers = "de-w360dp-h720dp-xhdpi") fun german() = stills("de-360", UiStyle.Clean, false)
    @Test @Config(qualifiers = "ru-w320dp-h640dp-xhdpi") fun russian() = stills("ru-320", UiStyle.Clean, false)
    @Test @Config(qualifiers = "en-w411dp-h891dp-xhdpi") fun english() = stills("en-411", UiStyle.Clean, false)
    @Test @Config(qualifiers = "zh-rCN-w1100dp-h720dp-xhdpi") fun wide() { bare = true; stills("wide", UiStyle.Clean, false) }

    @Test @Config(qualifiers = "zh-rCN-w411dp-h891dp-xhdpi") fun online() { tools = online; stills("online", UiStyle.Clean, false) }
    @Test @Config(qualifiers = "zh-rCN-w891dp-h411dp-land-xhdpi") fun landscape() { bare = true; stills("landscape", UiStyle.Clean, false) }
    @Test @Config(qualifiers = "de-w740dp-h360dp-land-xhdpi") fun landscapeGerman() { bare = true; stills("landscape-de", UiStyle.Clean, false) }
    @Test @Config(qualifiers = "zh-rCN-w411dp-h891dp-xhdpi") fun partsLight() { parts = true; stills("parts-light", UiStyle.Clean, false) }
    @Test @Config(qualifiers = "zh-rCN-w411dp-h891dp-xhdpi") fun partsDark() { parts = true; stills("parts-dark", UiStyle.Clean, true) }
    @Test @Config(qualifiers = "zh-rCN-w411dp-h891dp-xhdpi") fun partsMaterial() { parts = true; stills("parts-material", UiStyle.Material, false) }

    @Test @Config(qualifiers = "zh-rCN-w411dp-h891dp-xhdpi")
    fun film() {
        show(UiStyle.Clean, false); settle()
        rule.mainClock.autoAdvance = false
        var frame = 0
        fun roll(ms: Int) = repeat(ms / 16) { rule.mainClock.advanceTimeBy(16); save("film/%04d".format(frame++)) }
        roll(320)
        for (next in listOf(listOf(1), listOf(1, 2), listOf(1, 2, 4), listOf(1, 2, 4, 5), listOf(1, 2, 4))) {
            rule.runOnUiThread { picked = next }; roll(720)
        }
        rule.runOnUiThread { selecting = false; picked = emptyList() }; roll(720)
    }

    private fun stills(name: String, style: UiStyle, dark: Boolean) {
        show(style, dark)
        for ((label, choice) in listOf("0" to emptyList(), "1" to listOf(1), "3" to listOf(1, 2, 4))) {
            rule.runOnIdle { picked = choice }
            settle(); save("$name-$label")
        }
    }

    private fun settle() = repeat(24) {
        rule.waitForIdle(); Thread.sleep(25); ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS)
        rule.runOnIdle { draw() }
    }

    private fun draw(): Bitmap {
        val view = rule.activity.window.decorView
        return Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
    }

    private fun save(name: String) = rule.runOnUiThread {
        File("build/outputs/tray/$name.png").apply { parentFile!!.mkdirs() }.outputStream().use { draw().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun show(style: UiStyle, dark: Boolean) {
        val resources = rule.activity.resources
        Coil.setImageLoader(ImageLoader.Builder(rule.activity).components {
            add { chain ->
                val index = chain.request.data.toString().substringAfterLast('/').toIntOrNull() ?: 0
                SuccessResult(BitmapDrawable(resources, cover(index)), chain.request, DataSource.MEMORY_CACHE)
            }
        }.build())
        rule.setContent {
            NeriTheme(followSystemDark = false, forceDark = dark, dynamicColor = true, seedColorHex = "885522", uiStyle = style, animateColors = false) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                    if (parts) Parts() else if (bare) Page() else AppNavigationScaffold(
                        bottomBar = AppBottomBarPresentation(
                            items = listOf(Destinations.Home to Icons.Outlined.Home, Destinations.Explore to Icons.Outlined.Search,
                                Destinations.Library to Icons.Outlined.LibraryMusic, Destinations.Settings to Icons.Outlined.Settings),
                            currentDestination = { null }, showNowPlaying = { false }, offlineMode = false,
                            alwaysUseNewTabStyle = false, backgroundImageUri = null
                        ),
                        miniPlayer = { AppMiniPlayerPresentation(songs[0], songs[0].coverUrl, songs[0].coverUrl, "a", "a", false) },
                        baseBlurRequested = false, snackbarHostState = remember { SnackbarHostState() },
                        onMainTabSelected = {}, onExpandNowPlaying = {}
                    ) { Page() }
                }
            }
        }
    }

    @androidx.compose.runtime.Composable
    private fun Page() {
        val input = rememberPlaylistSearchInputState("", {})
        val focus = remember { FocusRequester() }
        PlaylistModernDetailFrame(
            header = PlaylistModernDetailHeader("album", "header", "雨天散步", "https://demo/7", "10 首 · 33 分钟", false, false),
            search = PlaylistModernDetailSearch(false, {}, "", {}, input, focus, false, false, {}, false, {}),
            listState = rememberLazyListState(), snackbarHostState = remember { SnackbarHostState() },
            onBack = {}, selectionCount = if (selecting) picked.size else null,
            selectedSongs = { picked.map(songs::get) }, onExitSelection = {}, selectionTools = tools, onLocatePlaying = {},
            playbackActions = {}, content = {
            items(songs.size, key = { "song-$it" }) { i ->
                PlaylistModernSongRow(songs[i], i, songs[i].coverUrl, false, selecting, i in picked, i == 0, i == 0, false, 0,
                    onClick = {}, onLongClick = {}, onToggleSelection = {}) {}
            }
        })
    }

    @OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
    @androidx.compose.runtime.Composable
    private fun Parts() = Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.32f)), androidx.compose.ui.Alignment.BottomCenter) {
        androidx.compose.material3.Surface(
            shape = androidx.compose.material3.BottomSheetDefaults.ExpandedShape, color = androidx.compose.material3.BottomSheetDefaults.ContainerColor
        ) {
            moe.ouom.neriplayer.ui.screen.playlist.BiliVideoPartsSelection(selecting, { picked.map(songs::get) }, {}, online) {
                moe.ouom.neriplayer.ui.screen.playlist.BiliVideoPartsTitle("雨天散步 现场录音合集")
                androidx.compose.material3.HorizontalDivider()
                moe.ouom.neriplayer.ui.screen.playlist.BiliVideoPartsList(
                    pages = songs.take(6).mapIndexed { i, song ->
                        moe.ouom.neriplayer.data.model.bilibili.video.VideoPage(cid = i + 1L, page = i, part = song.name, durationSec = 200 + i, width = 0, height = 0)
                    },
                    selectedParts = picked.toSet(), onTogglePart = {}, onLongPressPart = {}, onPlayPart = {}
                )
            }
        }
    }

    private fun cover(index: Int): Bitmap = Bitmap.createBitmap(240, 240, Bitmap.Config.ARGB_8888).also { bitmap ->
        val canvas = Canvas(bitmap); val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val hues = listOf(18f, 205f, 160f, 285f, 42f, 225f, 110f, 330f, 190f, 5f); val hue = hues[index % 10]
        paint.shader = LinearGradient(0f, 0f, 160f, 240f, android.graphics.Color.HSVToColor(floatArrayOf(hue, .42f, .93f)),
            android.graphics.Color.HSVToColor(floatArrayOf((hue + 28) % 360, .62f, .58f)), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, 240f, 240f, paint); paint.shader = null
        paint.color = android.graphics.Color.argb(200, 255, 248, 236)
        when (index % 4) {
            0 -> canvas.drawCircle(158f, 92f, 42f, paint)
            1 -> { canvas.drawRect(0f, 164f, 240f, 172f, paint); canvas.drawCircle(80f, 164f, 34f, paint) }
            2 -> repeat(4) { canvas.drawRoundRect(44f + it * 42, 190f - it * 32, 66f + it * 42, 206f, 10f, 10f, paint) }
            else -> { paint.style = Paint.Style.STROKE; paint.strokeWidth = 9f; repeat(3) { canvas.drawCircle(120f, 120f, 26f + it * 26, paint) } }
        }
    }
}
