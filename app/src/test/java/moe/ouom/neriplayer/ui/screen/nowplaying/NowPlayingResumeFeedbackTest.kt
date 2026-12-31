package moe.ouom.neriplayer.ui.screen.nowplaying

import android.app.Application
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.player.runtime.progress.ResumedPlayback
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.ui.onboarding.StartupPreviewPlaybackSource
import moe.ouom.neriplayer.ui.onboarding.buildStartupPreviewLyrics
import moe.ouom.neriplayer.ui.onboarding.startupPreviewTestSong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class NowPlayingResumeFeedbackTest {
    @get:Rule val rule = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val song = startupPreviewTestSong()
    private val preview = StartupPreviewPlaybackSource(song, buildStartupPreviewLyrics(listOf("a")))
    private val position = MutableStateFlow(0L)
    private val current = MutableStateFlow<SongItem?>(song)
    private val seeks = ArrayList<Long>()
    private val player = object : NowPlayingPlaybackSource by preview {
        override val currentSongFlow = current
        override val playbackPositionFlow = position
        override val secondaryActionsEnabled = true
        override fun seekTo(positionMs: Long) { seeks += positionMs }
    }
    private val resumed = MutableStateFlow<ResumedPlayback?>(null)
    private val host = SnackbarHostState()
    private var pageOpen by mutableStateOf(true)
    private var now = 5_000L

    private fun open(source: NowPlayingPlaybackSource = player) {
        rule.setContent {
            CompositionLocalProvider(LocalNowPlayingPlaybackSource provides source) {
                if (pageOpen) NowPlayingResumeFeedback(host, resumed) { now }
            }
        }
        rule.waitForIdle()
    }

    private fun continueAt(positionMs: Long, of: SongItem = song) {
        resumed.value = ResumedPlayback(of, positionMs, now)
        rule.waitForIdle()
    }

    private fun shown() = rule.runOnIdle { host.currentSnackbarData?.visuals?.message }
    private val notice = context.getString(CoreCommonR.string.player_resumed_at, "12:30")

    @Test
    fun itSaysWhereItContinuesAndOneTapStartsOver() {
        open()
        assertNull(shown())
        position.value = 751_000L
        continueAt(750_000L)
        assertEquals(notice, shown())
        assertEquals(context.getString(CoreCommonR.string.player_restart), host.currentSnackbarData?.visuals?.actionLabel)

        rule.runOnIdle { host.currentSnackbarData?.performAction() }
        rule.waitForIdle()
        assertEquals(listOf(0L), seeks)
        assertNull(shown())
    }

    @Test
    fun itWaitsUntilTheSoundReallyGoesOn() {
        open()
        position.value = 2_400_000L
        continueAt(750_000L)
        assertNull("the bar still shows the last song", shown())
        position.value = 750_000L
        rule.mainClock.advanceTimeBy(8_000L)
        assertNull("still loading", shown())
        position.value = 750_200L
        rule.waitForIdle()
        assertEquals(notice, shown())
    }

    @Test
    fun openingThePageAgainOrLateSaysNothing() {
        open()
        position.value = 751_000L
        continueAt(750_000L)
        assertEquals(notice, shown())
        rule.runOnIdle { host.currentSnackbarData?.dismiss() }
        pageOpen = false
        rule.waitForIdle()
        pageOpen = true
        rule.waitForIdle()
        assertNull("told already", shown())

        position.value = 750_000L + RESUME_NOTICE_WINDOW_MS + 1L
        continueAt(750_000L)
        rule.mainClock.advanceTimeBy(5_000L)
        assertNull("it has been playing for a while", shown())
    }

    /** 接上几秒就暂停，过了几分钟才打开播放页 */
    @Test
    fun thePageOpenedMinutesAfterAPauseSaysNothing() {
        position.value = 752_000L
        continueAt(750_000L)
        now += RESUME_NOTICE_LIFETIME_MS
        open()
        assertNull(shown())
    }

    @Test
    fun anotherSongTakesTheButtonAway() {
        open()
        position.value = 751_000L
        continueAt(750_000L)
        assertEquals(notice, shown())
        resumed.value = null
        rule.waitForIdle()
        assertNull(shown())
        assertEquals(emptyList<Long>(), seeks)
    }

    /** 投屏时播放器自己接着放下一首，续播的记录还留着 */
    @Test
    fun aSongChangeAloneTakesTheButtonAwayToo() {
        open()
        position.value = 751_000L
        continueAt(750_000L)
        assertEquals(notice, shown())
        current.value = song.copy(id = song.id + 1)
        rule.waitForIdle()
        assertNull(shown())
        assertEquals(emptyList<Long>(), seeks)
    }

    @Test
    fun aSongThatIsNotPlayingStaysQuiet() {
        position.value = 751_000L
        open()
        continueAt(750_000L, of = song.copy(id = song.id + 1))
        rule.mainClock.advanceTimeBy(5_000L)
        assertNull(shown())
    }

    @Test
    fun theOnboardingPreviewStaysQuiet() {
        open(preview)
        continueAt(0L)
        assertNull(shown())
    }
}
