package moe.ouom.neriplayer.ui.component.lyrics

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionTracer
import androidx.compose.runtime.InternalComposeTracingApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import moe.ouom.neriplayer.data.model.lyrics.LyricEntry
import moe.ouom.neriplayer.data.model.lyrics.WordTiming
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(InternalComposeTracingApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w400dp-h800dp-mdpi")
class AdvancedLyricsRecompositionTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var position by mutableLongStateOf(8_100L)
    private val listCompositions = AtomicInteger()
    private val writtenMaps = CopyOnWriteArrayList<SnapshotStateMap<*, *>>()
    private val writes = Snapshot.registerGlobalWriteObserver { state ->
        if (state is SnapshotStateMap<*, *> && writtenMaps.none { it === state }) writtenMaps += state
    }

    @After
    fun stopTracing() {
        Composer.setTracer(null)
        writes.dispose()
    }

    /** 歌词列表和里面各行一共组合了多少次 */
    private fun composedWhile(block: () -> Unit): Int {
        listCompositions.set(0)
        block()
        return listCompositions.get()
    }

    private fun play(positions: Iterable<Long>) = positions.forEach { ms ->
        position = ms
        composeRule.waitForIdle()
    }

    private fun show(lyrics: List<LyricEntry>) {
        Composer.setTracer(object : CompositionTracer {
            override fun isTraceInProgress() = true
            override fun traceEventEnd() = Unit
            override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) {
                if ("KaraokeLyricsView" in info) listCompositions.incrementAndGet()
            }
        })
        composeRule.setContent {
            MaterialTheme {
                Box(Modifier.size(320.dp, 640.dp)) {
                    AdvancedLyricsView(
                        lyrics = lyrics,
                        currentTimeMs = position,
                        textColor = Color.White,
                        lyricFontScale = 1f,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
        composeRule.waitUntil(10_000L) {
            composeRule.onAllNodesWithText("translated 2", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        // 逐字的行另外在后台量宽度，量好一行列表就更新一次。机器慢时要等很久，全部量完才能开始数
        val sungLines = lyrics.count { it.words != null }
        composeRule.waitUntil(30_000L) {
            // 量好的结果要回到主线程才写进列表，光等不会轮到它
            composeRule.waitForIdle()
            sungLines == 0 || writtenMaps.any { it.size == sungLines }
        }
        composeRule.mainClock.advanceTimeBy(2_000L)
        composeRule.waitForIdle()
    }

    private fun entry(index: Int, sung: Boolean): LyricEntry {
        val start = index * 4_000L
        val words = listOf(WordTiming(start, start + 2_000L, 2), WordTiming(start + 2_000L, start + 4_000L, 2))
        return LyricEntry("Line", start, start + 4_000L, if (sung) words else null, translation = "translated $index")
    }

    private fun composesLinesOnlyWhenTheNextOneStarts(sung: Boolean) {
        show(List(12) { entry(it, sung) })

        assertEquals("within one line", 0, composedWhile { play(8_180L..11_900L step 80L) })
        assertTrue("the next line starts", composedWhile { play(listOf(12_050L)) } > 0)
        composeRule.mainClock.advanceTimeBy(2_000L)
        assertEquals("within the next line", 0, composedWhile { play(12_130L..15_900L step 80L) })
        assertTrue("a jump back", composedWhile { play(listOf(8_100L)) } > 0)
    }

    @Test
    fun `progress within a sung line leaves the list of lyrics alone`() = composesLinesOnlyWhenTheNextOneStarts(sung = true)

    @Test
    fun `progress within a plain line leaves the list of lyrics alone`() = composesLinesOnlyWhenTheNextOneStarts(sung = false)
}
