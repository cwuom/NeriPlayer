package moe.ouom.neriplayer.ui.screen.tab.library.roaming

import android.app.Application
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.common.R as CoreCommonR
import moe.ouom.neriplayer.core.di.AppContainer
import moe.ouom.neriplayer.core.roaming.LocalRoaming
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.database.entity.stats.toEntity
import moe.ouom.neriplayer.data.model.insight.InsightSource
import moe.ouom.neriplayer.data.model.insight.MoodShare
import moe.ouom.neriplayer.data.model.insight.MusicMood
import moe.ouom.neriplayer.data.model.insight.TrackMood
import moe.ouom.neriplayer.data.model.stats.TrackStat
import moe.ouom.neriplayer.data.roaming.RoamingChoice
import moe.ouom.neriplayer.data.roaming.RoamingFeeling
import moe.ouom.neriplayer.data.stats.insight.InsightAnswer
import moe.ouom.neriplayer.data.stats.insight.TrackInsightRecord
import moe.ouom.neriplayer.ui.screen.tab.settings.SettingsAppRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 用真的播放统计和分析记录走一遍：分析够了自己解锁、选心情、打开自动歌单
 *
 * JVM 上没有 AndroidKeyStore，歌单仓库不让写，所以歌都来自播放统计；按歌单选范围在 LocalRoamingLibraryTest
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w411dp-h891dp")
class LocalRoamingTabTest {
    @get:Rule(order = 0)
    val app = SettingsAppRule()

    @get:Rule(order = 1)
    val rule = createComposeRule()

    private val keys = List(40) { "roaming-$it" }
    private val opened = mutableListOf<RoamingChoice>()
    private val clicked = mutableListOf<String>()
    private val database get() = NeriUserDataDatabase.getInstance(AppContainer.applicationContext)

    @Before
    fun listenedTo() = runBlocking<Unit> {
        LocalRoaming.choose(RoamingChoice())
        database.playbackStatsDao().upsertStats(keys.mapIndexed { index, key -> played(key, index).toEntity() })
        analyze(keys.take(8))
        // 界面先用上次的结果，别让它拿到前一个测试的
        awaitAnalyzed(8)
    }

    @After
    fun forgetTheChoice() = LocalRoaming.choose(RoamingChoice())

    private fun played(key: String, index: Int) = TrackStat(
        identityKey = key, id = 7_000L + index, name = "roaming song $index", artist = "artist", album = "album", albumId = 1L,
        coverUrl = null, durationMs = 200_000L, totalListenMs = 200_000L, playCount = 1, lastPlayedAt = 1_000L + index, firstPlayedAt = 1_000L,
        mediaUri = null, localFilePath = null, localFileName = null, customName = null, customArtist = null, customCoverUrl = null
    )

    private suspend fun analyze(keys: List<String>) = keys.forEach { key ->
        val mood = TrackMood(listOf(MoodShare(MusicMood.Calm, 1f)), emptyList(), source = InsightSource.Local)
        AppContainer.trackInsightRepo.save(
            key, TrackInsightRecord(InsightSource.Local, null, InsightAnswer(mood), revision = 1, updatedAt = 1_000L)
        )
    }

    private suspend fun awaitAnalyzed(count: Int) =
        withTimeout(20_000) { LocalRoaming.library.catalog(emptySet()).first { it.tracks.size == count } }

    private fun text(id: Int, vararg args: Any) = ApplicationProvider.getApplicationContext<Application>().getString(id, *args)

    private fun waitFor(text: String) = rule.waitUntil(20_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun theTabUnlocksItselfAndOpensItsPlaylists() {
        rule.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalRoamingMixOpener provides { opened += it }) { LocalRoamingTab(rememberLazyListState()) }
            }
        }
        waitFor(text(CoreCommonR.string.local_roaming_too_small, 10))

        runBlocking { analyze(keys.subList(8, 32)) }
        waitFor(text(CoreCommonR.string.local_roaming_matches, 32))

        rule.onNodeWithText(text(CoreCommonR.string.local_roaming_scope)).performClick()
        waitFor(text(CoreCommonR.string.action_done))
        rule.onNodeWithText(text(CoreCommonR.string.action_done)).performClick()
        rule.waitUntil(20_000) { rule.onAllNodesWithText(text(CoreCommonR.string.action_done)).fetchSemanticsNodes().isEmpty() }

        val calm = rule.onAllNodesWithText(text(CoreCommonR.string.music_mood_calm))
        calm.onFirst().performSemanticsAction(SemanticsActions.OnClick)
        rule.runOnIdle { assertEquals(RoamingChoice(RoamingFeeling.CALM), LocalRoaming.choice.value) }
        calm.onLast().performClick()
        rule.runOnIdle { assertEquals(listOf(RoamingChoice(RoamingFeeling.CALM)), opened) }
    }

    @Test
    fun theOpenedPlaylistListsItsSongs() {
        runBlocking { analyze(keys); awaitAnalyzed(40) }
        rule.setContent {
            MaterialTheme { LocalRoamingMixScreen(RoamingChoice(RoamingFeeling.CALM), {}, { songs, index -> clicked += songs[index].name }, offlineMode = false) }
        }
        waitFor("roaming song 39")
        rule.onNodeWithText("roaming song 39").performClick()
        rule.runOnIdle { assertEquals("the last one listened to comes first", listOf("roaming song 39"), clicked) }
    }
}
