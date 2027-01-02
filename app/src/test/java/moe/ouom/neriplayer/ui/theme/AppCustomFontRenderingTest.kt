package moe.ouom.neriplayer.ui.theme

import android.app.Application
import android.graphics.Paint
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.ui.bigscreen.component.BigLine
import moe.ouom.neriplayer.ui.bigscreen.component.BigText
import moe.ouom.neriplayer.ui.car.drive.CarDriveTitle
import moe.ouom.neriplayer.ui.component.lyrics.SyncedLyricsView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 两个测试字体是自己生成的方块字，量一量字宽就知道画面上用的是哪个字体：
 * wide 每个字正好 1em 宽；weights 是可变字体，默认最细（wght 100，0.3em），每加 100 宽 0.1em
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w800dp-h1200dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AppCustomFontRenderingTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val application = ApplicationProvider.getApplicationContext<Application>()

    @After
    fun forgetFont() = AppFontLoader.clearCache()

    @Test
    fun `big screen and driving texts use the chosen font`() {
        showWith(install(WIDE)) {
            Column {
                BigLine("Hero", BigText.hero)
                BigLine("Page", BigText.page)
                BigLine("Section", BigText.section)
                BigLine("Title", BigText.title)
                BigLine("Body", BigText.body)
                BigLine("Label", BigText.label)
                Text("Drive", style = CarDriveTitle)
            }
        }

        listOf("Hero", "Page", "Section", "Title", "Body", "Label", "Drive").forEach { assertEm(1f, it) }
    }

    @Test
    fun `lyrics on the cover page use the chosen font`() {
        val lyrics = listOf(
            LyricEntry("Sung", 0L, 10_000L, translation = "Meaning"),
            LyricEntry("Next", 10_000L, 20_000L)
        )
        showWith(install(WIDE)) {
            SyncedLyricsView(
                lyrics = lyrics,
                currentTimeMs = 1_000L,
                modifier = Modifier.size(600.dp, 800.dp),
                textColor = Color.White,
                fontSize = 20.sp
            )
        }

        listOf("Sung", "Meaning", "Next").forEach { assertEm(1f, it) }
    }

    @Test
    fun `a variable font follows the weight instead of staying at its thin default`() {
        showWith(install(WEIGHTS)) {
            // 字号够大，像素取整才不影响量出来的宽度
            val style = TextStyle(fontSize = 100.sp).inAppFont()
            Column(Modifier.fillMaxSize()) {
                Text("Normal", style = style, fontWeight = FontWeight.Normal)
                Text("Medium", style = style, fontWeight = FontWeight.Medium)
                Text("Bold", style = style, fontWeight = FontWeight.Bold)
            }
        }

        assertEm(0.6f, "Normal")
        assertEm(0.7f, "Medium")
        assertEm(0.9f, "Bold")
        // 提示气泡是普通 View，直接拿这个字体用
        val toast = Paint().apply {
            typeface = AppFontLoader.currentTypefaceOrNull()
            textSize = 100f
        }
        assertEquals(60f, toast.measureText("A"), 1f)
    }

    @Test
    fun `the first frame says that the font is still loading`() {
        val path = install(WIDE)
        val states = mutableListOf<AppCustomFontState>()
        composeRule.setContent { states += rememberAppCustomFontState(path) }
        composeRule.waitUntil(WAIT_MS) { !states.last().loading }

        assertEquals(AppCustomFontState(loading = true), states.first())
        assertTrue(states.last().fontFamily != null)
    }

    @Test
    fun `a missing font ends loading with the system font`() {
        val states = mutableListOf<AppCustomFontState>()
        val path = File(application.filesDir, "custom_font/gone.ttf").path
        composeRule.setContent { states += rememberAppCustomFontState(path) }
        composeRule.waitUntil(WAIT_MS) { !states.last().loading }

        assertEquals(AppCustomFontState(), states.last())
    }

    @Test
    fun `without a custom font the styles stay untouched`() {
        val style = TextStyle(fontSize = 20.sp)
        var shown: TextStyle? = null
        composeRule.setContent { shown = style.inAppFont() }

        composeRule.runOnIdle { assertSame(style, shown) }
    }

    private fun showWith(path: String, content: @Composable () -> Unit) {
        var loading = true
        composeRule.setContent {
            val font = rememberAppCustomFontState(path)
            loading = font.loading
            CompositionLocalProvider(LocalAppCustomFont provides font) {
                NeriTheme(
                    followSystemDark = false, forceDark = false, dynamicColor = false,
                    seedColorHex = "885522", animateColors = false, content = content
                )
            }
        }
        composeRule.waitUntil(WAIT_MS) { !loading }
        composeRule.waitForIdle()
    }

    /** 同一句歌词可能叠着画几层，每一层都要是 [expected] 倍字号宽 */
    private fun assertEm(expected: Float, text: String) {
        val nodes = composeRule.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue("$text is not shown", nodes.isNotEmpty())
        nodes.forEach { node ->
            val layouts = mutableListOf<TextLayoutResult>()
            composeRule.runOnIdle { node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts) }
            val layout = layouts.single()
            val fontSize = with(layout.layoutInput.density) { layout.layoutInput.style.fontSize.toPx() }
            val width = (layout.getLineRight(0) - layout.getLineLeft(0)) / text.length / fontSize
            assertEquals(text, expected, width, 0.03f)
        }
    }

    private fun install(name: String): String {
        val target = File(application.filesDir, "custom_font/$name").apply { parentFile?.mkdirs() }
        checkNotNull(javaClass.getResourceAsStream("/font/$name")).use { input ->
            target.outputStream().use(input::copyTo)
        }
        return target.absolutePath
    }

    private companion object {
        const val WIDE = "neri_test_wide.ttf"
        const val WEIGHTS = "neri_test_weights.ttf"
        const val WAIT_MS = 10_000L
    }
}
