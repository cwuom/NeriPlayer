package moe.ouom.neriplayer.ui.playback.visual.mod

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.HardwareRenderer
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.Shader
import android.hardware.HardwareBuffer
import android.media.ImageReader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas as ComposeCanvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import java.io.ByteArrayOutputStream
import java.io.IOException
import moe.ouom.neriplayer.mod.authoring.StageLight
import moe.ouom.neriplayer.mod.authoring.StagePicture
import moe.ouom.neriplayer.mod.crash.ModCrashWatch
import moe.ouom.neriplayer.mod.crash.ModWork
import moe.ouom.neriplayer.mod.manifest.ModEffect
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.mod.ui.ModAppearance
import moe.ouom.neriplayer.mod.ui.ModColors
import moe.ouom.neriplayer.mod.ui.OwnedEffect

/**
 * 画一张示意图：上面是播放页，下面是首页标题和导航栏
 *
 * 画布和真机上动效用的一样大，画完再缩小，所以线条粗细和疏密与实际看到的一致。不涉及用户屏幕上的内容
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal class ModSketch(private val look: ModAppearance, private val light: StageLight, private val drawable: List<OwnedEffect>) {
    private val problems = ArrayList<String>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun draw(): StagePicture {
        val node = RenderNode("mod sketch").apply { setPosition(0, 0, WIDTH, HEIGHT) }
        val canvas = node.beginRecording()
        player(canvas)
        home(canvas)
        node.endRecording()
        return StagePicture(jpeg(render(node)), problems)
    }

    // ---------- 播放页 ----------

    private fun player(canvas: Canvas) {
        val area = RectF(0f, 0f, WIDTH.toFloat(), PLAYER_HEIGHT)
        val colors = look.background?.background?.colors.orEmpty().mapNotNull(ModColors::parse).toIntArray()
        paint.shader = LinearGradient(0f, 0f, area.right, area.bottom, if (colors.size > 1) colors else BASE, null, Shader.TileMode.CLAMP)
        canvas.drawRect(area, paint)
        look.background?.shader?.let { layer(canvas, it, area) }
        layers(canvas, area, below = true)
        cover(canvas)
        controls(canvas)
        layers(canvas, area, below = false)
    }

    private fun layers(canvas: Canvas, area: RectF, below: Boolean) =
        look.layers.filter { (it.effect.slot == BACKDROP) == below }.forEach { layer(canvas, it, area) }

    private fun layer(canvas: Canvas, effect: OwnedEffect, area: RectF) {
        val shader = compiled(effect, Size(area.width(), area.height())) ?: return
        canvas.drawRect(area, Paint().apply {
            this.shader = shader.shader
            // 刚开始的几秒是淡入的，和真正显示时一样
            alpha = (effect.effect.alpha.coerceIn(0f, 1f) * shader.opacity * OPAQUE).toInt()
        })
    }

    private fun compiled(effect: OwnedEffect, size: Size): ModShader? {
        if (effect !in drawable) return null
        return try {
            ModCrashWatch.during(ModWork.Shader, effect.modId) { ModShader(effect.effect) }.apply {
                setAccent(ACCENT)
                setDark(true)
                freeze(light.seconds, light.level, light.beat)
                prepare(size)
            }
        } catch (error: IllegalArgumentException) {
            problems += "effect ${effect.id} does not compile: ${error.message.orEmpty().trim()}"
            null
        }
    }

    /** 画一张假的封面，模组的封面效果作用在它上面 */
    private fun cover(canvas: Canvas) {
        val node = RenderNode("cover").apply {
            setPosition(COVER_LEFT, COVER_TOP, COVER_LEFT + COVER_SIZE, COVER_TOP + COVER_SIZE)
            setOutline(Outline().apply { setRoundRect(0, 0, COVER_SIZE, COVER_SIZE, COVER_SIZE * 0.06f) })
            clipToOutline = true
        }
        val art = node.beginRecording()
        val size = COVER_SIZE.toFloat()
        paint.shader = LinearGradient(0f, 0f, size, size, intArrayOf(0xFFE8A87C.toInt(), 0xFFC38D9E.toInt(), 0xFF41B3A3.toInt()), null, Shader.TileMode.CLAMP)
        art.drawRect(0f, 0f, size, size, paint)
        paint.shader = null
        paint.color = 0x66FFFFFF
        art.drawCircle(size * 0.34f, size * 0.36f, size * 0.15f, paint)
        paint.color = 0x55203040
        art.drawRect(0f, size * 0.7f, size, size, paint)
        node.endRecording()
        look.cover?.let { effect -> compiled(effect, Size(size, size)) }?.let { node.setRenderEffect(it.renderEffect()) }
        canvas.drawRenderNode(node)
    }

    private fun controls(canvas: Canvas) {
        fun bar(left: Float, top: Float, width: Float, height: Float, color: Int) {
            paint.color = color
            canvas.drawRoundRect(left, top, left + width, top + height, height / 2, height / 2, paint)
        }
        paint.shader = null
        bar(COVER_LEFT.toFloat(), 1130f, 380f, 38f, 0xE6FFFFFF.toInt())
        bar(COVER_LEFT.toFloat(), 1192f, 240f, 24f, 0x99FFFFFF.toInt())
        bar(COVER_LEFT.toFloat(), 1296f, COVER_SIZE.toFloat(), 8f, 0x40FFFFFF)
        bar(COVER_LEFT.toFloat(), 1296f, COVER_SIZE * 0.4f, 8f, 0xE6FFFFFF.toInt())
        for ((x, radius) in listOf(240f to 28f, 450f to 58f, 660f to 28f)) canvas.drawCircle(x, 1420f, radius, paint)
    }

    // ---------- 首页标题和导航栏 ----------

    private fun home(canvas: Canvas) {
        val surface = if (light.dark) 0xFF141218.toInt() else 0xFFFDF8FF.toInt()
        val content = if (light.dark) 0xFFE6E0E9.toInt() else 0xFF1D1B20.toInt()
        paint.shader = null
        paint.color = surface
        canvas.drawRect(0f, PLAYER_HEIGHT, WIDTH.toFloat(), HEIGHT.toFloat(), paint)
        paint.color = content
        paint.textSize = 56f
        canvas.drawText("NeriPlayer", 48f, PLAYER_HEIGHT + 92f, paint)
        icon(canvas, HOME_TITLE, 48f + paint.measureText("NeriPlayer") + 20f, PLAYER_HEIGHT + 40f, selected = false, content)
        NAV_SLOTS.forEachIndexed { index, slot ->
            icon(canvas, slot, WIDTH * (index + 0.5f) / NAV_SLOTS.size - ICON_SIZE / 2, PLAYER_HEIGHT + 158f, selected = index == 0, content)
        }
    }

    /** 模组没有换的位置画一个浅浅的圆 */
    private fun icon(canvas: Canvas, slot: String, x: Float, y: Float, selected: Boolean, tint: Int) {
        val owned = look.icons[slot]
        if (owned == null) {
            if (slot == HOME_TITLE) return
            paint.color = (tint and 0xFFFFFF) or 0x33000000
            canvas.drawCircle(x + ICON_SIZE / 2, y + ICON_SIZE / 2, ICON_SIZE / 3, paint)
            return
        }
        val art = try {
            ModIconArt(owned.icon)
        } catch (error: IllegalArgumentException) {
            problems += "icon $slot is not usable: ${error.message.orEmpty()}"
            return
        }
        canvas.save()
        canvas.translate(x, y)
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, ComposeCanvas(canvas), Size(ICON_SIZE, ICON_SIZE)) {
            with(art) { draw(selected, if (selected) Color(ACCENT) else Color(tint)) }
        }
        canvas.restore()
    }

    // ---------- 交给显卡画 ----------

    /** 着色器只有显卡能画，所以不用普通的位图画布 */
    private fun render(node: RenderNode): Bitmap {
        val usage = HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT
        val reader = ImageReader.newInstance(WIDTH, HEIGHT, PixelFormat.RGBA_8888, 1, usage)
        val renderer = HardwareRenderer()
        try {
            renderer.setSurface(reader.surface)
            renderer.setContentRoot(node)
            renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw()
            val image = reader.acquireNextImage() ?: throw IOException("the picture could not be drawn")
            return image.use { frame ->
                val buffer = frame.hardwareBuffer ?: throw IOException("the picture could not be read")
                buffer.use { copy(it) }
            }
        } finally {
            renderer.destroy()
            reader.close()
            node.discardDisplayList()
        }
    }

    private fun copy(buffer: HardwareBuffer): Bitmap {
        val full = Bitmap.wrapHardwareBuffer(buffer, null)?.copy(Bitmap.Config.ARGB_8888, false) ?: throw IOException("the picture could not be read")
        return Bitmap.createScaledBitmap(full, WIDTH / SHRINK, HEIGHT / SHRINK, true).also { if (it !== full) full.recycle() }
    }

    private fun jpeg(bitmap: Bitmap): ByteArray = ByteArrayOutputStream().also {
        bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, it)
        bitmap.recycle()
    }.toByteArray()

    private companion object {
        /** 与 [ModPlayerLayers] 里动效画布的上限相同 */
        const val WIDTH = 900
        const val PLAYER_HEIGHT = 1_620f
        const val HEIGHT = 1_890
        const val SHRINK = 2
        const val QUALITY = 88
        const val OPAQUE = 255
        const val COVER_LEFT = 130
        const val COVER_TOP = 400
        const val COVER_SIZE = 640
        const val ICON_SIZE = 72f
        const val ACCENT = 0xFF8E9BFF.toInt()
        val BASE = intArrayOf(0xFF2A2740.toInt(), 0xFF14121F.toInt())
    }
}

private const val BACKDROP = ModEffect.SLOT_BACKDROP
private const val HOME_TITLE = ModIcon.HOME_TITLE
private val NAV_SLOTS = listOf("nav.home", "nav.explore", "nav.library", "nav.settings")
