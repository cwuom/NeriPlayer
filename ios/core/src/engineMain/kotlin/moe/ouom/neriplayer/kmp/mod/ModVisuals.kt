package moe.ouom.neriplayer.kmp.mod

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.playback.Subscription
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.crash.ModCrashWatch
import moe.ouom.neriplayer.mod.crash.ModWork
import moe.ouom.neriplayer.mod.manifest.ModBackground
import moe.ouom.neriplayer.mod.manifest.ModCoverMotion
import moe.ouom.neriplayer.mod.manifest.ModEffect
import moe.ouom.neriplayer.mod.manifest.ModIcon
import moe.ouom.neriplayer.mod.ui.CoverMotion
import moe.ouom.neriplayer.mod.ui.CoverPose
import moe.ouom.neriplayer.mod.ui.ModAppearance
import moe.ouom.neriplayer.mod.ui.ModColors
import moe.ouom.neriplayer.mod.ui.OwnedEffect
import moe.ouom.neriplayer.mod.ui.ShaderUniforms

/** 模组画的一层。[key] 变了才需要重新编译，只改了参数时 [key] 不变 */
@ConsistentCopyVisibility
data class ModLayer internal constructor(val key: String, val alpha: Double, internal val owned: OwnedEffect) {
    private val declared = ShaderUniforms(owned.effect.shader)
    internal val readsMusic: Boolean get() = MUSIC.containsMatchIn(owned.effect.shader)

    /** 模组给的参数，按 [shader] 声明的顺序，每个占四个数，没给的是 0 */
    fun values(shader: MetalShader): List<Float> {
        val given = declared.values(owned.effect.uniforms)
        return shader.inputs.flatMap { input -> List(4) { given[input.name]?.getOrNull(it) ?: 0f } }
    }

    internal companion object {
        private val MUSIC = Regex("""\buniform\s+float\s+[^;]*\b(level|beat)\b""")

        fun of(owned: OwnedEffect) = ModLayer(owned.key, owned.effect.alpha.toDouble().coerceIn(0.0, 1.0), owned)
    }
}

/** 对内置流动背景的调整，都限制在不会闪烁、不会糊成一片的范围内。[colors] 是 `0xRRGGBB`，空的表示照旧 */
data class ModTuning(val speed: Double, val reactivity: Double, val saturation: Double, val brightness: Double, val colors: List<Int>) {
    internal companion object {
        fun of(background: ModBackground) = ModTuning(
            factor(background.speed), factor(background.reactivity), offset(background.saturation), offset(background.brightness),
            background.colors.orEmpty().mapNotNull(ModColors::parse).take(MAX_COLORS).map { it and 0xFFFFFF }
        )

        private fun factor(value: Float?): Double = (value ?: 1f).toDouble().coerceIn(0.0, 3.0)
        private fun offset(value: Float?): Double = (value ?: 0f).toDouble().coerceIn(-0.5, 0.5)
        private const val MAX_COLORS = 5
    }
}

/** 换掉的图标。[selected] 为空时选中与否都用 [shapes] */
data class ModIconLook(val modId: String, val slot: String, val shapes: List<ModShape>, val selected: List<ModShape>)

/** 一张封面这一刻的样子。[x]、[y] 以封面的边长为单位，角度都是度数，[anchorX]、[anchorY] 是转轴在哪里，0.5 是正中间 */
data class ModCoverPlace(
    val x: Double, val y: Double, val scale: Double, val rotate: Double, val rotateX: Double, val rotateY: Double, val alpha: Double,
    val anchorX: Double, val anchorY: Double
)

enum class ModCoverFront { NEAREST, PREVIOUS, NEXT }

/** 换歌时封面怎样过渡，算法和安卓是同一份。位置以张为单位：0 是停着的样子，1 是后一首，-1 是前一首 */
@ConsistentCopyVisibility
data class ModCoverStyle internal constructor(private val spec: ModCoverMotion) {
    private val motion = CoverMotion(spec)
    private val pose = CoverPose()

    /** 不管怎么换的歌都要这样过渡，否则只在拖动封面和点上一首、下一首时 */
    val always: Boolean get() = motion.always
    val stiffness: Double get() = motion.stiffness.toDouble()
    val damping: Double get() = motion.damping.toDouble()

    /** 手指拖过封面边长的这么多倍，正好换一张 */
    val span: Double get() = motion.span.toDouble()

    /** 两张叠在一起时哪张在上面 */
    val front: ModCoverFront get() = ModCoverFront.entries[motion.top.ordinal]

    /** 只在主线程调用 */
    fun place(at: Double): ModCoverPlace {
        motion.pose(at.toFloat(), pose)
        return with(pose) {
            ModCoverPlace(
                x.toDouble(), y.toDouble(), scale.toDouble(), rotate.toDouble(), rotateX.toDouble(), rotateY.toDouble(), alpha.toDouble(),
                pivotX.toDouble(), pivotY.toDouble()
            )
        }
    }
}

/** 全部模组合起来的外观，今天生效的那一份 */
data class ModScene(
    /** 代替整个播放页背景的一层 */
    val background: ModLayer? = null,
    val tuning: ModTuning? = null,
    /** 衬在封面和按键后面的，按先后排列 */
    val backdrop: List<ModLayer> = emptyList(),
    /** 盖在播放页最上面的 */
    val overlay: List<ModLayer> = emptyList(),
    val cover: ModLayer? = null,
    val icons: List<ModIconLook> = emptyList(),
    /** `0xRRGGBB`，没有模组换主题色时为 null */
    val themeColor: Int? = null,
    /** 正在播放的封面取得到颜色时用封面的 */
    val themeFollowsCover: Boolean = false,
    /** 换掉的界面文字，以中文为键 */
    val texts: Map<String, String> = emptyMap(),
    /** 换歌时封面怎样过渡，null 是应用自己的样子 */
    val coverMotion: ModCoverStyle? = null
) {
    /** 有画面跟着音乐动，要有人量音量。没有的话不用量，省电 */
    val followsMusic: Boolean get() = (backdrop + overlay + listOfNotNull(background, cover)).any(ModLayer::readsMusic)

    internal companion object {
        fun of(look: ModAppearance, texts: Map<String, String>) = ModScene(
            look.background?.shader?.let(ModLayer::of), look.background?.background?.let(ModTuning::of),
            look.layers.filter { it.effect.slot == ModEffect.SLOT_BACKDROP }.map(ModLayer::of),
            look.layers.filter { it.effect.slot == ModEffect.SLOT_OVERLAY }.map(ModLayer::of),
            look.cover?.let(ModLayer::of),
            look.icons.map { (slot, owned) -> owned.icon.look(owned.modId, slot) },
            look.theme?.seedHex?.toInt(16), look.theme?.followCover == true, texts,
            look.coverMotion?.let(::ModCoverStyle)
        )

        private fun ModIcon.look(modId: String, slot: String) =
            ModIconLook(modId, slot, layers.map(ModShape::of), selected.orEmpty().map(ModShape::of))
    }
}

/**
 * 模组改的外观。着色器在应用自己的进程里画，写坏了可能把应用一起弄崩，
 * 所以画之前先 [prepare]：记录写进磁盘以后才给出能编译的源码，平稳画过一阵再报 [passed]
 */
class ModVisuals internal constructor(
    private val manager: ModManager, private val ui: CoroutineScope, private val wording: ModWording, private val language: String
) {
    /** 模组还没读出来时外观也是空的，这时不报，不然上次留下的文字会先换掉再换回来 */
    @OptIn(FlowPreview::class)
    fun observe(onChange: (ModScene) -> Unit): Subscription = Subscription(ui.launch {
        manager.mods.first { it.isNotEmpty() }
        manager.appearance.debounce { if (it == ModAppearance.None) EMPTY_SETTLES_MILLIS else 0L }
            .map { ModScene.of(it, texts(it)) }.distinctUntilChanged().collect { onChange(it) }
    })

    private suspend fun texts(look: ModAppearance): Map<String, String> =
        if (look.texts.isEmpty()) emptyMap() else withContext(Dispatchers.Default) { wording.of(look.texts(language)) }

    /**
     * 返回 null 时不要画：没能记下这次试运行，或者源码写错了，后一种已经写进模组的日志。
     * 返回了源码的话，不画了要用 [left] 说一声，正好一次
     */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun prepare(layer: ModLayer): MetalShader? = modGuarded {
        if (!manager.beginEffectTrial(layer.owned)) return@modGuarded null
        ModCrashWatch.enter(ModWork.Shader, layer.owned.modId)
        var ready: MetalShader? = null
        try {
            ready = withContext(Dispatchers.Default) { MetalShader.translate(layer.owned.effect.shader) }.also {
                require(layer.owned.effect.slot != ModEffect.SLOT_COVER || it.usesImage) { "a cover effect must declare uniform shader image" }
                ModCrashWatch.settle()
            }
        } catch (error: IllegalArgumentException) {
            stop(layer, error.message.orEmpty())
        } finally {
            if (ready == null) left(layer)
        }
        ready
    }

    /** 平稳地画过一阵，以后不用再试。之后还会接着画 */
    fun passed(layer: ModLayer) = manager.finishEffectTrial(layer.owned, passed = true)

    /** 这一处不再画了 */
    fun left(layer: ModLayer) {
        ModCrashWatch.leave(ModWork.Shader, layer.owned.modId)
        manager.finishEffectTrial(layer.owned, passed = false)
    }

    /** 编译不了或一直掉帧，停掉这一个效果。模组的其他功能照常。之后仍然要 [left] */
    fun stop(layer: ModLayer, reason: String) = manager.stopEffect(layer.owned, reason)

    /** 图标画不出来时用回应用自己的，原因写进模组的日志 */
    fun reportIcon(icon: ModIconLook) = manager.reportIcon(icon.modId, icon.slot, "the path or the color is not valid")

    private companion object {
        /** 读出模组以后，合成外观还要一小会儿 */
        const val EMPTY_SETTLES_MILLIS = 200L
    }
}
