package moe.ouom.neriplayer.ui.playback.visual.mod

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.HardwareRenderer
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.media.ImageReader
import androidx.compose.ui.geometry.Size
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.manifest.ModContributions
import moe.ouom.neriplayer.mod.manifest.ModEffect
import moe.ouom.neriplayer.mod.manifest.ModKind
import moe.ouom.neriplayer.mod.manifest.ModManifest
import moe.ouom.neriplayer.mod.manifest.ModUiContributions
import moe.ouom.neriplayer.mod.store.InstalledMod
import moe.ouom.neriplayer.mod.ui.ShaderUniforms
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ModLiveTexturesTest {
    private val example = File("../np-submodule/NeriPlayer-Core/mod/examples/spectrum-bars.js").readText().substringAfter("const SHADER = `").substringBefore('`')

    private fun draw(shader: ModShader): Bitmap {
        val node = RenderNode("sound").apply { setPosition(0, 0, WIDTH, HEIGHT) }
        shader.prepare(Size(WIDTH.toFloat(), HEIGHT.toFloat()))
        node.beginRecording().apply {
            drawColor(0xFF14121F.toInt())
            drawPaint(Paint().apply { this.shader = shader.shader })
        }
        node.endRecording()
        val reader = ImageReader.newInstance(WIDTH, HEIGHT, PixelFormat.RGBA_8888, 1)
        val renderer = HardwareRenderer()
        renderer.setSurface(reader.surface)
        renderer.setContentRoot(node)
        renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw()
        val plane = checkNotNull(reader.acquireNextImage()).planes[0]
        return Bitmap.createBitmap(plane.rowStride / 4, HEIGHT, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(plane.buffer) }
            .also { renderer.destroy(); reader.close() }
    }

    /** 每一列从下往上亮了多高 */
    private fun heights(picture: Bitmap) = (0 until 40).map { column ->
        val x = ((column + 0.5f) * WIDTH / 40).toInt()
        (HEIGHT - 1 downTo 0).firstOrNull { y -> Color.blue(picture.getPixel(x, y)) < 0x30 }?.let { HEIGHT - 1 - it } ?: HEIGHT
    }

    @Test
    fun theBarsFollowTheSound() {
        val shader = ModShader(ModEffect(example, ModEffect.SLOT_BACKDROP, JsonObject(mapOf("height" to JsonPrimitive(0.2)))))
        shader.setAccent(0xFF8E9BFF.toInt())
        shader.freeze(seconds = 3f, level = 0f, beat = 0f)
        val silent = heights(draw(shader))
        shader.freeze(seconds = 3f, level = 0.7f, beat = 1f)
        val loud = heights(draw(shader))
        assertTrue("$silent", silent.max() < 6)
        assertTrue("$loud", loud.take(8).average() > 60 && loud.take(8).average() > loud.takeLast(8).average())
    }

    @Test
    fun nothingIsPreparedForAShaderThatDoesNotAsk() {
        val plain = "half4 main(float2 position) { return half4(0.0); }"
        assertNull(ModLiveTextures.of(RuntimeShader(plain), ShaderUniforms(plain)))
        val wave = "uniform shader waveform; half4 main(float2 position) { return half4(waveform.eval(position).r); }"
        assertNotNull(ModLiveTextures.of(RuntimeShader(wave), ShaderUniforms(wave)))
    }

    /** 名字写错时着色器读到的是空的，画面上什么也没有，所以保存时要说出来 */
    @Test
    fun aMisspelledInputIsReported() = runBlocking {
        val effect = ModEffect("uniform shader spectrun; half4 main(float2 position) { return spectrun.eval(position); }", ModEffect.SLOT_BACKDROP)
        val mod = InstalledMod(
            ModManifest("a.b", ModKind.Neri, "Test"), sha256 = "",
            contributions = ModContributions(ui = ModUiContributions(effects = mapOf("bars" to effect)))
        )
        val stage = AppModStage(ApplicationProvider.getApplicationContext(), mock(ModManager::class.java))
        val problem = stage.problems(mod).single().message
        assertTrue(problem, "no input called spectrun, use one of spectrum, waveform" in problem)
    }

    private companion object {
        const val WIDTH = 900
        const val HEIGHT = 1620
    }
}
