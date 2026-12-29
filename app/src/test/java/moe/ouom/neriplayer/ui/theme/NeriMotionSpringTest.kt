package moe.ouom.neriplayer.ui.theme

import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TargetBasedAnimation
import androidx.compose.animation.core.VectorConverter
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import java.io.File
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NeriMotionSpringTest {

    /** 弹簧到终点前的最后一步走多远；Compose 会在这一步把剩下的距离一次跳完。 */
    private fun lastStep(spec: SpringSpec<Float>, from: Float): Float {
        val animation = TargetBasedAnimation(spec, Float.VectorConverter, from, 1f)
        val end = animation.durationNanos
        return abs(1f - animation.getValueFromNanos(end - 1_000_000L))
    }

    @Test
    fun `springs come to rest instead of jumping the last bit`() {
        // 一千像素宽的卡片上，最后一步不到一个像素
        listOf(NeriMotion.smooth<Float>(), NeriMotion.snappy(), NeriMotion.bouncy(), NeriMotion.spring(0.76f, 460f))
            .forEach { spec -> assertTrue("$spec", lastStep(spec, from = 0.62f) * 1_000f < 1f) }
    }

    @Test
    fun `an explicit threshold wins and other types keep their own`() {
        assertEquals(0.5f, NeriMotion.smooth(0.5f).visibilityThreshold)
        assertNull(NeriMotion.smooth<Dp>().visibilityThreshold)
        assertNull(NeriMotion.spring<IntOffset>().visibilityThreshold)
    }

    @Test
    fun `nothing builds a spring behind the back of NeriMotion`() {
        val sources = File("src/main/java")
        assertTrue("source root not found from ${File(".").absolutePath}", sources.isDirectory)
        val offenders = sources.walkTopDown()
            .filter { it.extension == "kt" && composeSpring.containsMatchIn(it.readText()) }
            .map { it.relativeTo(sources).invariantSeparatorsPath }
            .toList()
        assertTrue("use NeriMotion.spring in: $offenders", offenders.isEmpty())
    }

    @Test
    fun `the check sees the spring of Compose however it is written`() {
        listOf(
            "import androidx.compose.animation.core.spring\n",
            "import androidx.compose.animation.core.spring as composeSpring\n",
            "import androidx.compose.animation.core.*\n",
            "val spec = androidx.compose.animation.core.spring(0.8f)"
        ).forEach { assertTrue(it, composeSpring.containsMatchIn(it)) }
        assertFalse(composeSpring.containsMatchIn("import androidx.compose.animation.core.tween\nval spec = NeriMotion.spring(0.8f, 380f)"))
    }

    /** Compose 自带的 spring 会在离终点 0.01 处停下再跳过去，放大到整张卡片就是一次闪动 */
    private val composeSpring = Regex(
        """^import androidx\.compose\.animation\.core\.(spring( as \w+)?|\*)$|androidx\.compose\.animation\.core\.spring\(""",
        RegexOption.MULTILINE
    )
}
