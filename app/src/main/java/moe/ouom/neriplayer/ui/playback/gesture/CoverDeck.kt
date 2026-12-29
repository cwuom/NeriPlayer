package moe.ouom.neriplayer.ui.playback.gesture

import android.animation.ValueAnimator
import androidx.compose.animation.core.animate
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.mod.manifest.GestureArea
import moe.ouom.neriplayer.mod.manifest.GestureKind
import moe.ouom.neriplayer.mod.manifest.ModCoverMotion
import moe.ouom.neriplayer.mod.ui.CoverMotion
import moe.ouom.neriplayer.mod.ui.CoverPose
import moe.ouom.neriplayer.mod.ui.CoverTop
import moe.ouom.neriplayer.ui.playback.visual.mod.LocalModVisuals
import moe.ouom.neriplayer.ui.theme.NeriMotion

private val FlingSpeed = 800.dp

/** 拖过封面宽度的这么多就算数 */
private const val COMMIT_FRACTION = 0.28f

/** 前后没有歌时拖不动多远 */
private const val RUBBER = 0.25f

/** 模组没有换歌时，等这么久封面就回来 */
private const val SONG_WAIT_MILLIS = 1_500L

/** 歌还没换过来时最多先拖出去这么多首。再往外的封面还没有备好，得等前面的换过来 */
internal const val COVERS_AHEAD = 2

/** 甩得再快，每秒也不超过这么多张，不然会冲过头露出再下一首 */
private const val MAX_SPEED = 9f

private const val CAMERA_DISTANCE = 14f

/** 图层里镜头的距离一格是这么多像素 */
private const val CAMERA_UNIT = 72f

/** 平常的滑动，模组和样式都没有自己的过渡时用它 */
private val PlainMotion = CoverMotion(ModCoverMotion())

/**
 * 拖动封面时问谁、告诉谁。[hasSong] 说离正在放的那么多首的地方有没有歌，[step] 在松手后换歌
 *
 * [step] 的第二个参数是滑到中间的那张和正在放的隔着几首。歌还没换过来时又拖了一次，就不止一首
 */
internal class CoverSteps(val hasSong: (Int) -> Boolean, val step: (Boolean, Int) -> Unit)

/**
 * 队列里的一个位置。[song] 是哪一首歌；同一首歌可以排好几次，[place] 说的是哪一次，说不准时是 null
 *
 * 自己的队列改动以后，同一首歌的 [place] 会跟着变，那不是换了歌，所以只有 [queue] 一样时才比 [place]
 */
internal data class CoverSpot(val song: String, val place: String? = null, val queue: Int = 0) {
    fun isSameAs(other: CoverSpot): Boolean =
        song == other.song && (place == other.place || place == null || other.place == null || queue != other.queue)
}

/** 应用自己想让封面怎样动。[steps] 是 null 时不能用手拖，[motion] 自带纵深，见 [TurntableMotion] */
internal class CoverDeckStyle(val steps: CoverSteps?, val motion: CoverMotion = TurntableMotion)

/**
 * 谁也不拖动封面，按按钮切歌时也没有自己的过渡，就是 null，封面照原来的样子画
 *
 * 模组和 [own] 都有要求时听模组的。模组接手了封面上的左滑或右滑时，应用也不再拖
 */
@Composable
internal fun rememberCoverDeck(own: CoverDeckStyle? = null): CoverDeck? {
    val gestures = LocalModGestures.current
    val spec = LocalModVisuals.current?.appearance?.coverMotion
    val motion = remember(spec, own) { spec?.let(::CoverMotion) ?: own?.motion ?: PlainMotion }
    val steps = remember(gestures, own) { if (gestures == null) own?.steps else gestures.coverSteps(own?.steps) }
    if (steps == null && !motion.always) return null
    val scope = rememberCoroutineScope()
    val deep = spec == null && own != null
    val deck = remember(scope) { CoverDeck(scope).apply { adjust(motion, steps, deep) } }
    SideEffect { deck.adjust(motion, steps, deep) }
    return deck
}

private fun ModGestures.coverSteps(own: CoverSteps?): CoverSteps? = when {
    takes(GestureArea.Cover, GestureKind.Drag) -> CoverSteps({ canStep(it > 0) }) { forward, _ ->
        perform(GestureArea.Cover, GestureKind.Drag, if (forward) "next" else "previous")
    }
    takesAny(GestureArea.Cover, oneFingerSwipes) -> null
    else -> own
}

/**
 * 一排封面，正在放的那张停在中间，前后几首在两边
 *
 * 每张封面有一个固定的序号，[scroll] 是现在看着第几张。手指和弹簧只改这一个数，画面只在图层里读它，拖动时不用重组。
 * 换歌以后，正在放的那张换到新的序号上（[place]），画面上什么都没有动，所以歌什么时候真的换过来都接得上
 */
@Stable
internal class CoverDeck(private val scope: CoroutineScope) {
    private var steps: CoverSteps? = null
    private var spot: CoverSpot? = null
    private var beside: (Int) -> CoverSpot? = { null }
    private var base = 0
    private var start = 0f
    private var pulled = 0f

    /** 手里拖着的时候别的地方换了歌，松手时不能再拿它去换一首 */
    private var outdated = false
    private var speed = 0f
    private var goal = 0
    private var flight: Job? = null
    private var patience: Job? = null

    var motion by mutableStateOf(PlainMotion)
        private set

    /** 用的是应用自己带纵深的动效。模组写了过渡时完全照模组的画 */
    var deep by mutableStateOf(false)
        private set

    /** 手指按着、抓着时封面的样子 */
    val grip = CoverGrip(scope)

    /** 现在看着第几张，拖动时是小数。只能在图层里读 */
    var scroll by mutableFloatStateOf(0f)
        private set

    /** 停下来以后在第几张。松手就定了，歌可能要过一会儿才换过来 */
    var target by mutableIntStateOf(0)
        private set
    var moving by mutableStateOf(false)
        private set

    /** 手指正按着 */
    var held by mutableStateOf(false)
        private set
    private var touched by mutableStateOf(false)

    /** 正在动，或者手指已经放上来了，两边的封面随时会露出来 */
    val awake: Boolean get() = touched || moving

    /** 能不能用手拖，只改了过渡时不能 */
    var draggable by mutableStateOf(false)
        private set
    private val front by derivedStateOf { scroll.roundToInt() }

    fun adjust(motion: CoverMotion, steps: CoverSteps?, deep: Boolean) {
        this.motion = motion
        this.deep = deep
        this.steps = steps
        draggable = steps != null
    }

    /**
     * 正在放的这首排在第几张，重组时调用。同一首歌问几次都一样，换了歌才会挪
     *
     * [beside] 说出和它隔着几首的是哪一首
     */
    fun place(spot: CoverSpot?, beside: (Int) -> CoverSpot?): Int {
        val before = this.spot
        this.spot = spot
        if (before != null && spot != null && !spot.isSameAs(before)) turn(spot)
        this.beside = beside
        return base
    }

    private fun turn(spot: CoverSpot) {
        val waited = target - base
        val distance = distanceTo(spot, waited)
        when {
            waited != 0 -> {
                base += distance ?: waited.sign
                // 换到了别的方向，或者一下子换过了头，不用再等原来那首
                if ((target - base).sign == -waited.sign || (distance ?: waited).sign != waited.sign) giveUpWaiting()
            }
            held -> {
                outdated = true
                // 换过来的正是手里拖出来的那张，松手以后它接着滑到中间
                if (distance != null && distance.sign == sign(pulled).toInt()) {
                    base += distance.sign
                    target = base
                }
            }
            // 没有拖动，也没有谁要改所有的切歌，就照原来的样子在原地渐变
            // 从列表里点了隔着几首的歌也只滑一张，不然旧的那张一开始就不见了
            motion.always -> {
                base += distance?.sign ?: 1
                target = base
                moving = true
            }
        }
    }

    /**
     * 先看松手时去的方向，两边是同一首歌时才不会认错
     *
     * 那一边还不知道是哪一首（随机播放回到开头时会重新洗牌），来的就是它。它也可能是另一边的旧邻居，不能到那边去认
     */
    private fun distanceTo(spot: CoverSpot, waited: Int): Int? {
        val expected = listOf(waited, waited.sign).filter { it != 0 }
        val found = expected.firstOrNull { isAt(it, spot) }
        if (found != null || expected.any { beside(it) == null }) return found
        return listOf(1, -1, 2, -2).firstOrNull { isAt(it, spot) }
    }

    private fun isAt(distance: Int, spot: CoverSpot) = beside(distance)?.isSameAs(spot) == true

    /** 停回正在放的那张。手里还拖着的是照原来那一排算的，松手也不算数了 */
    private fun giveUpWaiting() {
        target = base
        outdated = held
    }

    /** 不是拖动引起的换歌，从现在的位置过去 */
    fun follow() {
        if (!held && scroll != target.toFloat() && (flight?.isActive != true || goal != target)) fly(speed)
    }

    fun touch(down: Boolean) {
        touched = down
    }

    fun grab() {
        flight?.cancel()
        held = true
        outdated = false
        moving = true
        start = scroll
        pulled = 0f
        grip.pullBack()
    }

    /** [amount] 和 [width] 都是像素。往左拖是下一首 */
    fun pull(amount: Float, width: Float) {
        pulled -= amount / (width * motion.span)
        val wanted = start + pulled
        // 一次最多拖一张，没有歌的那一边拖不动多远
        val low = if (canStep(false)) target - 1 else minOf(base, target)
        val high = if (canStep(true)) target + 1 else maxOf(base, target)
        val inside = wanted.coerceIn(low.toFloat(), high.toFloat())
        scroll = inside + (wanted - inside) * RUBBER
    }

    /** [velocity] 是每秒走多少像素，超过 [fling] 就算甩 */
    fun release(velocity: Float, fling: Float, width: Float) {
        held = false
        grip.comeForward()
        val forward = pulled > 0f
        if (isMeant(velocity, fling) && canStep(forward)) {
            target += if (forward) 1 else -1
            steps?.step?.invoke(forward, target - base)
            awaitSong()
        }
        fly((-velocity / (width * motion.span)).coerceIn(-MAX_SPEED, MAX_SPEED))
    }

    /** 拖得够远或者甩出去了，就是真的想换歌 */
    private fun isMeant(velocity: Float, fling: Float): Boolean {
        if (pulled == 0f || outdated) return false
        val fast = abs(velocity) >= fling
        // 往回甩是反悔了
        return if (fast) sign(velocity) == -sign(pulled) else abs(pulled) * motion.span >= COMMIT_FRACTION
    }

    /** 手势被系统或别的控件收走了，不管拖了多远都不算数 */
    fun cancel() {
        held = false
        grip.comeForward()
        fly(0f)
    }

    /** 从停着的那张再往一边走一张。走过去以后的那一首得真的有，歌还没换过来时离正在放的不止一首 */
    private fun canStep(forward: Boolean): Boolean = hasSong(target - base + if (forward) 1 else -1)

    /** 离正在放的有 [distance] 首的地方有没有歌。正在放的那首一直都在，等着换歌时随时可以拖回去 */
    fun hasSong(distance: Int): Boolean =
        steps?.let { distance == 0 || abs(distance) <= COVERS_AHEAD && it.hasSong(distance) } == true

    /** 模组可能不想换歌，歌也可能没有换成 */
    private fun awaitSong() {
        patience?.cancel()
        patience = scope.launch {
            delay(SONG_WAIT_MILLIS.milliseconds)
            if (target != base) {
                giveUpWaiting()
                if (!held) fly(0f)
            }
        }
    }

    /** 系统里关掉了动画时直接到位 */
    private fun fly(from: Float) {
        flight?.cancel()
        goal = target
        moving = true
        val end = goal.toFloat()
        flight = scope.launch {
            if (ValueAnimator.areAnimatorsEnabled()) {
                animate(scroll, end, from, NeriMotion.spring(motion.damping, motion.stiffness)) { value, velocity ->
                    scroll = value
                    speed = velocity
                }
            }
            scroll = end
            speed = 0f
            moving = false
        }
    }

    /** 第 [index] 张现在的样子，写进 [into]。只能在图层里或者画的时候调用 */
    fun poseOf(index: Int, into: CoverPose) {
        motion.pose(index - scroll, into)
        if (deep) grip.hold(into)
    }

    /** 叠在一起时谁在上面，数大的在上面 */
    fun height(index: Int): Float = when (motion.top) {
        CoverTop.Near -> if (index == front) 1f else 0f
        CoverTop.Previous -> -index.toFloat()
        CoverTop.Next -> index.toFloat()
    }
}

/** 排在第 [index] 张的封面，按现在的位置摆好 */
@Composable
internal fun Modifier.coverCard(deck: CoverDeck, index: Int): Modifier {
    val pose = remember { CoverPose() }
    return layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        layout(placeable.width, placeable.height) { placeable.place(0, 0, zIndex = deck.height(index)) }
    }.graphicsLayer {
        deck.poseOf(index, pose)
        translationX = pose.x * size.width
        translationY = pose.y * size.height
        scaleX = pose.scale
        scaleY = pose.scale
        rotationX = pose.rotateX
        rotationY = pose.rotateY
        rotationZ = pose.rotate
        alpha = pose.alpha
        transformOrigin = TransformOrigin(pose.pivotX, pose.pivotY)
        cameraDistance = if (deck.deep) DEPTH_CAMERA * size.width / CAMERA_UNIT else CAMERA_DISTANCE
        // 直接按透明度画，不用先画到另一张画布上，投影也不会被裁掉
        compositingStrategy = CompositingStrategy.ModulateAlpha
    }
}

/** 封面跟着手指左右走，松手时把方向交给 [CoverSteps]。位移和回弹都在这里，接手的只决定要不要换歌 */
internal fun Modifier.coverDrag(deck: CoverDeck): Modifier =
    if (deck.draggable) pointerInput(deck) { detectSidewaysDrag(DeckDrag(deck, this)) } else this

private class DeckDrag(private val deck: CoverDeck, private val touched: PointerInputScope) : SidewaysDrag {
    private val width: Float get() = touched.size.width.toFloat()

    override fun touch(down: Boolean) = deck.touch(down)

    override fun start() = deck.grab()

    override fun move(amount: Float) = deck.pull(amount, width)

    // 拖起来以后又往下拉走了，不是想换歌
    override fun end(release: SidewaysRelease) =
        if (release.sideways) deck.release(release.speed, with(touched) { FlingSpeed.toPx() }, width) else deck.cancel()

    override fun cancel() = deck.cancel()
}
