package moe.ouom.neriplayer.kmp

import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import moe.ouom.neriplayer.kmp.mod.MetalShader
import platform.Foundation.NSError
import platform.Foundation.NSProcessInfo
import platform.Metal.MTLClearColorMake
import platform.Metal.MTLCreateSystemDefaultDevice
import platform.Metal.MTLLoadActionClear
import platform.Metal.MTLPixelFormatRGBA32Float
import platform.Metal.MTLPrimitiveTypeTriangle
import platform.Metal.MTLRegionMake2D
import platform.Metal.MTLRenderPassDescriptor
import platform.Metal.MTLRenderPipelineDescriptor
import platform.Metal.MTLStoreActionStore
import platform.Metal.MTLTextureDescriptor
import platform.Metal.MTLTextureUsageRenderTarget
import platform.Metal.MTLTextureUsageShaderRead

/** 用这台电脑的显卡真的编译、真的画，看改写以后的着色器和 AGSL 的意思是不是一样 */
@OptIn(ExperimentalForeignApi::class)
class MetalShaderTest {
    private val device = MTLCreateSystemDefaultDevice()

    private fun assets() = File(NSProcessInfo.processInfo.environment["NERI_MOD_ASSETS"] as String)

    /** 写在脚本的反引号里，或者单独放成一个 .agsl 文件 */
    private fun shaders(folder: String): Map<String, List<String>> = files(File(assets(), folder)).associate { file ->
        val text = file.readBytes().decodeToString()
        file.path.substringAfter("$folder/") to when {
            file.name.endsWith(".agsl") -> listOf(text)
            file.name.endsWith(".js") -> Regex("`([^`]*\\bmain\\s*\\([^`]*)`").findAll(text).map { it.groupValues[1] }.toList()
            else -> emptyList()
        }
    }.filterValues { it.isNotEmpty() }

    private fun files(folder: File): List<File> = folder.listFiles().orEmpty().flatMap { if (it.isDirectory) files(it) else listOf(it) }

    /** 画一张 8×8 的图，返回 (4, 4) 那个点。[values] 按声明的顺序，每个占四个数 */
    private fun draw(agsl: String, values: Map<String, List<Float>> = emptyMap()): List<Float> {
        val gpu = assertNotNull(device)
        val shader = MetalShader.translate(agsl)
        return memScoped {
            val error = alloc<ObjCObjectVar<NSError?>>()
            val library = gpu.newLibraryWithSource(shader.source, null, error.ptr)
                ?: throw AssertionError("${error.value?.localizedDescription}\n${shader.source.substringAfter("#line 1")}")
            val pipeline = gpu.newRenderPipelineStateWithDescriptor(MTLRenderPipelineDescriptor().apply {
                vertexFunction = library.newFunctionWithName("modVertex")
                fragmentFunction = library.newFunctionWithName("modFragment")
                colorAttachments.objectAtIndexedSubscript(0u).pixelFormat = MTLPixelFormatRGBA32Float
            }, error.ptr) ?: throw AssertionError(error.value?.localizedDescription)
            val described = MTLTextureDescriptor.texture2DDescriptorWithPixelFormat(MTLPixelFormatRGBA32Float, 8u, 8u, false)
            described.usage = MTLTextureUsageRenderTarget or MTLTextureUsageShaderRead
            val target = assertNotNull(gpu.newTextureWithDescriptor(described))
            val picture = assertNotNull(gpu.newTextureWithDescriptor(described))
            // 封面的红色从左到右由 0 到 7/8，绿色从上到下
            FloatArray(256) { index -> if (index % 4 == 0) index / 4 % 8 / 8f else if (index % 4 == 1) index / 32 / 8f else if (index % 4 == 3) 1f else 0f }
                .usePinned { picture.replaceRegion(MTLRegionMake2D(0u, 0u, 8u, 8u), 0u, it.addressOf(0), 128u) }
            val buffer = assertNotNull(assertNotNull(gpu.newCommandQueue()).commandBuffer())
            val encoder = assertNotNull(buffer.renderCommandEncoderWithDescriptor(MTLRenderPassDescriptor().apply {
                colorAttachments.objectAtIndexedSubscript(0u).apply {
                    texture = target
                    loadAction = MTLLoadActionClear
                    storeAction = MTLStoreActionStore
                    clearColor = MTLClearColorMake(0.0, 0.0, 0.0, 0.0)
                }
            }))
            encoder.setRenderPipelineState(pipeline)
            val inputs = shader.inputs.flatMap { input -> List(4) { values[input.name]?.getOrNull(it) ?: 0f } }.ifEmpty { List(4) { 0f } }.toFloatArray()
            inputs.usePinned { encoder.setFragmentBytes(it.addressOf(0), (inputs.size * 4).toULong(), 0u) }
            floatArrayOf(8f, 8f, 1f, 0f).usePinned { encoder.setFragmentBytes(it.addressOf(0), 16u, 1u) }
            encoder.setFragmentTexture(picture, 0u)
            // 频谱从左到右越来越响，最高处总是多一点；波形停在中间
            for ((place, points) in mapOf(1uL to 64, 2uL to 128)) {
                val strip = MTLTextureDescriptor.texture2DDescriptorWithPixelFormat(MTLPixelFormatRGBA32Float, points.toULong(), 1u, false)
                val texture = assertNotNull(gpu.newTextureWithDescriptor(strip))
                FloatArray(points * 4) { index -> if (index % 4 > 1) 0f else if (place == 2uL) 0.5f else index / 4 / 64f + index % 4 * 0.125f }
                    .usePinned { texture.replaceRegion(MTLRegionMake2D(0u, 0u, points.toULong(), 1u), 0u, it.addressOf(0), (points * 16).toULong()) }
                encoder.setFragmentTexture(texture, place)
            }
            encoder.drawPrimitives(MTLPrimitiveTypeTriangle, 0u, 3u)
            encoder.endEncoding()
            buffer.commit()
            buffer.waitUntilCompleted()
            assertEquals(null, buffer.error?.localizedDescription)
            val pixels = FloatArray(256)
            pixels.usePinned { target.getBytes(it.addressOf(0), 128u, MTLRegionMake2D(0u, 0u, 8u, 8u), 0u) }
            List(4) { pixels[(4 * 8 + 4) * 4 + it] }
        }
    }

    private fun assertDraws(expected: List<Double>, agsl: String, values: Map<String, List<Float>> = emptyMap()) {
        if (device == null) return
        val drawn = draw(agsl, values)
        assertTrue(expected.zip(drawn).all { (a, b) -> abs(a - b) < 0.004 }, "expected $expected but drew $drawn")
    }

    /** 自带的和新建模组用的示例，一个都不能少 */
    @Test
    fun everyShippedShaderCompilesAndDraws() {
        val found = shaders("bundled") + shaders("starters")
        assertTrue(found.size >= 10 && found.keys.any { it.endsWith(".agsl") }, "only found ${found.keys}")
        if (device == null) return
        val values = mapOf("resolution" to listOf(8f, 8f), "time" to listOf(12f), "level" to listOf(0.4f), "beat" to listOf(0.5f), "accent" to listOf(0.6f, 0.4f, 0.9f))
        for ((name, sources) in found) for (source in sources) {
            val drawn = try {
                draw(source, values)
            } catch (error: Throwable) {
                throw AssertionError("$name: ${error.message}")
            }
            assertTrue(drawn.all { it.isFinite() }, "$name drew $drawn")
        }
    }

    @Test
    fun numbersMixTheWayTheyDoInAgsl() {
        // 整数当小数用、向量配单个数、反着写的 smoothstep、负数的乘方
        assertDraws(listOf(0.5, 1.0, 0.25, 1.0), """
            half4 main(float2 p) {
                float3 v = max(float3(0.5, 2.0, 0.0), 0);
                float edge = smoothstep(1.0, 0.0, 0.5);
                return half4(min(v.x, 1), clamp(v, 0.0, 1.0).y, pow(-0.5, 2.0), edge * 2);
            }
        """)
        assertDraws(listOf(0.75, 0.25, 0.5, 1.0), "half4 main(float2 p) { return half4(mod(-0.25, 1.0), fract(3.25), mix(0.0, 1.0, 0.5), step(0.2, 0.3)); }")
    }

    @Test
    fun uniformsArriveInOrder() = assertDraws(
        listOf(0.5, 0.25, 0.5, 1.0),
        """
            layout(color) uniform half4 tone;
            uniform float2 resolution; // 注释里的 uniform float nothing;
            uniform float missing;
            half4 main(float2 p) { return half4(tone.r, missing + 0.25, p.x / resolution.x - 0.0625, tone.a); }
        """,
        mapOf("tone" to listOf(0.5f, 0f, 0f, 1f), "resolution" to listOf(8f, 8f))
    )

    @Test
    fun helpersConstantsStructsAndOutParametersWork() = assertDraws(
        listOf(0.6, 0.5, 0.4, 1.0),
        """
            const float PART = 0.1;
            const int TURNS = 3;
            struct Ray { float3 p; float r; };
            float later(float x);
            void bump(inout float value, float amount) { value += amount; }
            half4 main(float2 position) {
                float sum = 0.0;
                float weights[TURNS];
                for (int i = 0; i < TURNS; i++) weights[i] = PART * 2.0;
                for (int i = TURNS - 1; i >= 0; --i) { if (i == 7) continue; bump(sum, weights[i]); }
                Ray ray;
                ray.p = float3(0.4, 0.5, 0.0);
                ray.r = later(0.25);
                mat2 turn = mat2(0.0, 1.0, -1.0, 0.0);
                float2 spun = turn * ray.p.xy;
                return half4(sum, ray.r, spun.ts.x, 1.0);
            }
            float later(float x) { return x * 2.0; }
        """
    )

    @Test
    fun theCoverIsReadInItsOwnPixels() {
        assertDraws(listOf(0.5, 0.5, 0.0, 1.0), "uniform shader image; half4 main(float2 p) { return image.eval(p); }")
        // 超出封面的地方是透明的
        assertDraws(listOf(0.0, 0.0, 0.0, 0.0), "uniform shader image; half4 main(float2 p) { return image.eval(p + 100.0); }")
        assertTrue(MetalShader.translate("uniform shader image; half4 main(float2 p) { return image.eval(p); }").usesImage)
    }

    @Test
    fun theSoundIsReadPointByPoint() {
        assertDraws(listOf(0.5, 0.625, 0.5, 1.0), """
            uniform shader spectrum;
            uniform shader waveform;
            half4 main(float2 p) { return half4(spectrum.eval(float2(32.5, 0.5)).rg, waveform.eval(float2(90.0, 0.5)).r, 1.0); }
        """)
        // 两个点之间平滑过渡，两头以外停在最边上的那个
        assertDraws(listOf(0.507812, 0.0, 0.984375, 1.0), """
            uniform shader spectrum;
            half4 main(float2 p) { return half4(spectrum.eval(float2(33.0, 0.5)).r, spectrum.eval(float2(-20.0, 9.0)).r, spectrum.eval(float2(500.0, 0.5)).r, 1.0); }
        """)
        val heard = MetalShader.translate("uniform shader spectrum; half4 main(float2 p) { return spectrum.eval(p); }")
        assertTrue(heard.usesSpectrum && !heard.usesWaveform && !heard.usesImage)
    }

    /** 名字撞上 Metal 的关键字和函数也不要紧 */
    @Test
    fun namesNeverReachMetal() = assertDraws(listOf(1.0, 0.5, 0.25, 1.0), """
        float vertex(float device) { return device; }
        float mix(float kernel) { return kernel * 0.5; }
        half4 main(float2 thread) { float sample = 0.25; float texture = vertex(1.0); return half4(texture, mix(texture), sample, 1.0); }
    """)

    @Test
    fun whatAgslCannotDoIsRefused() {
        val refused = mapOf(
            "pointers" to "half4 main(float2 p) { float *q; return half4(*q); }",
            "address" to "half4 main(float2 p) { float x = 1.0; return half4(&x); }",
            "struct pointers" to "struct S { float v; }; half4 main(float2 p) { S * q; return half4(1.0); }",
            "references" to "half4 main(float2 p) { float && q = 1.0; return half4(q); }",
            "casts" to "half4 main(float2 p) { return half4((float) p.x); }",
            "directives" to "#include \"secret\"\nhalf4 main(float2 p) { return half4(1.0); }",
            "attributes" to "half4 main(float2 p [[position]]) { return half4(1.0); }",
            "lambdas" to "half4 main(float2 p) { return half4([]() { return 1.0; }()); }",
            "scopes" to "half4 main(float2 p) { return half4(metal::abs(1.0)); }",
            "endless loops" to "half4 main(float2 p) { while (true) {} return half4(1.0); }",
            "open loops" to "half4 main(float2 p) { for (;;) {} return half4(1.0); }",
            "unknown lengths" to "half4 main(float2 p) { for (int i = 0; i < int(p.x); i++) {} return half4(1.0); }",
            "standing still" to "half4 main(float2 p) { for (int i = 0; i < 4; i += 0) {} return half4(1.0); }",
            "too much work" to "half4 main(float2 p) { float x = 0.0; for (int i = 0; i < 4000; i++) for (int j = 0; j < 4000; j++) x += 1.0; return half4(x); }",
            "recursion" to "float f(float x) { return f(x); } half4 main(float2 p) { return half4(f(1.0)); }",
            "other pictures" to "uniform shader screen; half4 main(float2 p) { return screen.eval(p); }",
            "no main" to "float f(float x) { return x; }",
            "strings" to "half4 main(float2 p) { asm(\"nop\"); return half4(1.0); }"
        )
        for ((name, source) in refused) assertFailsWith<IllegalArgumentException>(name) { MetalShader.translate(source) }
    }

    /** 循环变量在循环体里改不了，次数因此是写死的 */
    @Test
    fun loopsCannotBeExtendedFromInside() {
        val gpu = device ?: return
        fun compiles(body: String): Boolean {
            val shader = MetalShader.translate("half4 main(float2 p) { float x = 0.0; for (int i = 0; i < 4; i++) { $body } return half4(x); }")
            return gpu.newLibraryWithSource(shader.source, null, error = null) != null
        }
        assertTrue(compiles("x += 1.0;"))
        assertFalse(compiles("i = 0; x += 1.0;"))
    }

    @Test
    fun problemsNameTheLine() {
        val error = assertFailsWith<IllegalArgumentException> { MetalShader.translate("half4 main(float2 p) {\n  float x = 1.0;\n  while (true) {}\n  return half4(x);\n}") }
        assertEquals("line 3: while is not supported", error.message)
    }
}
