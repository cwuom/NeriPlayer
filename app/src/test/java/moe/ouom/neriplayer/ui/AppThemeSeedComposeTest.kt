package moe.ouom.neriplayer.ui

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import moe.ouom.neriplayer.ui.playback.visual.NowPlayingCoverAssetRefresh
import moe.ouom.neriplayer.ui.playback.visual.PlaybackCoverSeed
import moe.ouom.neriplayer.ui.playback.visual.PlaybackVisualCoverState
import moe.ouom.neriplayer.ui.theme.biasCoverSeedTowardBlue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class AppThemeSeedComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `switching songs never passes through the default seed while a cover sample is pending`() {
        val coverSeedState = mutableStateOf<PlaybackCoverSeed?>(PlaybackCoverSeed(COVER_A, "AA2200", "song-a"))
        var visual by mutableStateOf(visual(COVER_A, "song-a", coverSeedState))
        var unrelatedRecomposition by mutableIntStateOf(0)
        val cachedSamples = mutableMapOf<String, String>()
        val appliedSeeds = mutableListOf<String>()
        composeRule.setContent {
            unrelatedRecomposition
            val themeSeed = rememberAppThemeSeed(visual, true, DEFAULT_SEED) { cachedSamples[it] }
            SideEffect { appliedSeeds += themeSeed.seedHex }
        }
        val seedA = biasCoverSeedTowardBlue("AA2200")
        composeRule.runOnIdle {
            assertEquals(listOf(seedA), appliedSeeds)
            visual = visual(COVER_B, "song-b", coverSeedState)
        }
        // 样本未到时的后续重组仍要读到上一帧提交的封面色
        composeRule.runOnIdle { unrelatedRecomposition++ }
        composeRule.runOnIdle {
            assertTrue(appliedSeeds.size >= 3)
            assertTrue(appliedSeeds.all { it == seedA })
            coverSeedState.value = PlaybackCoverSeed(COVER_B, "00BB44", "song-b")
        }
        composeRule.runOnIdle {
            assertEquals(biasCoverSeedTowardBlue("00BB44"), appliedSeeds.last())
            cachedSamples[COVER_C] = "3344CC"
            appliedSeeds.clear()
            visual = visual(COVER_C, "song-c", coverSeedState)
        }
        composeRule.runOnIdle {
            assertEquals(listOf(biasCoverSeedTowardBlue("3344CC")), appliedSeeds)
        }
    }

    @Test
    fun `a failed sample or a coverless song releases the held seed`() {
        val coverSeedState = mutableStateOf<PlaybackCoverSeed?>(PlaybackCoverSeed(COVER_A, "AA2200", "song-a"))
        var visual by mutableStateOf(visual(COVER_A, "song-a", coverSeedState))
        var latest: AppThemeSeed? = null
        composeRule.setContent {
            val themeSeed = rememberAppThemeSeed(visual, true, DEFAULT_SEED) { null }
            SideEffect { latest = themeSeed }
        }
        composeRule.runOnIdle { visual = visual(COVER_B, "song-b", coverSeedState) }
        composeRule.runOnIdle {
            assertEquals(biasCoverSeedTowardBlue("AA2200"), latest?.seedHex)
            coverSeedState.value = null
        }
        composeRule.runOnIdle {
            assertEquals(AppThemeSeed(null, DEFAULT_SEED, false), latest)
            coverSeedState.value = PlaybackCoverSeed(COVER_B, "00BB44", "song-b")
        }
        composeRule.runOnIdle {
            assertEquals(biasCoverSeedTowardBlue("00BB44"), latest?.seedHex)
            visual = visual(null, "song-c", coverSeedState)
        }
        composeRule.runOnIdle {
            assertEquals(AppThemeSeed(null, DEFAULT_SEED, true), latest)
        }
    }

    private fun visual(
        coverUrl: String?,
        songKey: String,
        coverSeedState: MutableState<PlaybackCoverSeed?>
    ) = AppPlaybackVisual(
        song = null,
        displayCoverUrl = coverUrl,
        coverState = PlaybackVisualCoverState(coverUrl, songKey),
        songVisualKey = songKey,
        songVisualKeyAliases = emptyList(),
        coverAssetRefresh = NowPlayingCoverAssetRefresh(0, 0L),
        coverAssetRefreshKey = 0,
        coverSeedState = coverSeedState
    )

    private companion object {
        const val DEFAULT_SEED = "112233"
        const val COVER_A = "https://img.example/a.jpg"
        const val COVER_B = "https://img.example/b.jpg"
        const val COVER_C = "https://img.example/c.jpg"
    }
}
