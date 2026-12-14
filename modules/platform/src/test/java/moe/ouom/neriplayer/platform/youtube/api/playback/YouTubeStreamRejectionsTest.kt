package moe.ouom.neriplayer.platform.youtube.api.playback

import moe.ouom.neriplayer.platform.youtube.api.protocol.YOUTUBE_PLAYER_ANDROID_VR_CLIENT_NAME
import moe.ouom.neriplayer.platform.youtube.api.protocol.YOUTUBE_PLAYER_TV_CLIENT_NAME
import moe.ouom.neriplayer.platform.youtube.api.protocol.YOUTUBE_PLAYER_VISIONOS_CLIENT_NAME
import moe.ouom.neriplayer.platform.youtube.api.protocol.YOUTUBE_PLAYER_WEB_CREATOR_CLIENT_NAME
import moe.ouom.neriplayer.platform.youtube.api.protocol.YOUTUBE_PLAYER_WEB_REMIX_CLIENT_NAME
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class YouTubeStreamRejectionsTest {
    private val nowMs = 1_700_000_000_000L
    private val minuteMs = 60_000L

    @Before
    @After
    fun reset() = YouTubeStreamRejections.reset()

    private fun stream(index: Int) = "https://rr1---sn.googlevideo.com/videoplayback?id=stream-$index"

    private fun reject(videoId: String, client: String, hadPoToken: Boolean, index: Int, at: Long = nowMs) =
        YouTubeStreamRejections.record(videoId, client, hadPoToken, stream(index), at)

    @Test
    fun `a rejected client is pushed back only for that video`() {
        reject("video-a", YOUTUBE_PLAYER_VISIONOS_CLIENT_NAME, false, 1)

        assertEquals(
            setOf(YOUTUBE_PLAYER_VISIONOS_CLIENT_NAME),
            YouTubeStreamRejections.deprioritizedClients("video-a", nowMs)
        )
        assertTrue(YouTubeStreamRejections.deprioritizedClients("video-b", nowMs).isEmpty())
    }

    @Test
    fun `a per-video rejection expires`() {
        reject("video-a", YOUTUBE_PLAYER_WEB_REMIX_CLIENT_NAME, true, 2)

        assertTrue(YouTubeStreamRejections.deprioritizedClients("video-a", nowMs + 31 * minuteMs).isEmpty())
    }

    @Test
    fun `two tokenized WEB_REMIX rejections push every token client back for every video`() {
        reject("video-a", YOUTUBE_PLAYER_WEB_REMIX_CLIENT_NAME, true, 3)
        assertFalse(YouTubeStreamRejections.isGvsCoolingDown(nowMs))

        reject("video-b", YOUTUBE_PLAYER_WEB_REMIX_CLIENT_NAME, true, 4)

        assertTrue(YouTubeStreamRejections.isGvsCoolingDown(nowMs))
        assertEquals(
            setOf(
                YOUTUBE_PLAYER_WEB_REMIX_CLIENT_NAME,
                YOUTUBE_PLAYER_WEB_CREATOR_CLIENT_NAME,
                YOUTUBE_PLAYER_TV_CLIENT_NAME
            ),
            YouTubeStreamRejections.deprioritizedClients("video-c", nowMs)
        )
        // 冷却结束后重新计数, 单独一次拒绝不会立刻再冷却
        assertFalse(YouTubeStreamRejections.isGvsCoolingDown(nowMs + 31 * minuteMs))
        reject("video-d", YOUTUBE_PLAYER_WEB_REMIX_CLIENT_NAME, true, 5, at = nowMs + 32 * minuteMs)
        assertFalse(YouTubeStreamRejections.isGvsCoolingDown(nowMs + 32 * minuteMs))
    }

    @Test
    fun `a rejection that lands after the cooldown expired starts a fresh count`() {
        reject("video-a", YOUTUBE_PLAYER_WEB_REMIX_CLIENT_NAME, true, 13)
        reject("video-b", YOUTUBE_PLAYER_WEB_REMIX_CLIENT_NAME, true, 14)

        // 探测在冷却到期前发出、到期后才回 403, 中间没人查过冷却状态
        reject("video-c", YOUTUBE_PLAYER_WEB_REMIX_CLIENT_NAME, true, 15, at = nowMs + 31 * minuteMs)

        assertFalse(YouTubeStreamRejections.isGvsCoolingDown(nowMs + 31 * minuteMs))
    }

    @Test
    fun `a probe answered after a session reset leaves the new session alone`() {
        val oldSession = YouTubeStreamRejections.currentGeneration()
        YouTubeStreamRejections.reset()

        assertFalse(
            YouTubeStreamRejections.record(
                "video-a", YOUTUBE_PLAYER_WEB_REMIX_CLIENT_NAME, true, stream(16), nowMs, expectedGeneration = oldSession
            )
        )
        assertTrue(YouTubeStreamRejections.deprioritizedClients("video-a", nowMs).isEmpty())

        // 新会话自己的 403 照常记录
        assertTrue(
            YouTubeStreamRejections.record(
                "video-a", YOUTUBE_PLAYER_WEB_REMIX_CLIENT_NAME, true, stream(17), nowMs,
                expectedGeneration = YouTubeStreamRejections.currentGeneration()
            )
        )
        assertEquals(
            setOf(YOUTUBE_PLAYER_WEB_REMIX_CLIENT_NAME),
            YouTubeStreamRejections.deprioritizedClients("video-a", nowMs)
        )
    }

    @Test
    fun `an accepted probe from a previous session does not reset the new count`() {
        val oldSession = YouTubeStreamRejections.currentGeneration()
        YouTubeStreamRejections.reset()
        reject("video-a", YOUTUBE_PLAYER_WEB_REMIX_CLIENT_NAME, true, 18)

        YouTubeStreamRejections.recordGvsAccepted(nowMs, expectedGeneration = oldSession)
        reject("video-b", YOUTUBE_PLAYER_WEB_REMIX_CLIENT_NAME, true, 19)

        assertTrue(YouTubeStreamRejections.isGvsCoolingDown(nowMs))
    }

    @Test
    fun `an accepted token in between keeps WEB_REMIX in front`() {
        reject("video-a", YOUTUBE_PLAYER_WEB_REMIX_CLIENT_NAME, true, 6)
        YouTubeStreamRejections.recordGvsAccepted()
        reject("video-b", YOUTUBE_PLAYER_WEB_REMIX_CLIENT_NAME, true, 7)

        assertFalse(YouTubeStreamRejections.isGvsCoolingDown(nowMs))
    }

    @Test
    fun `rejections without a token or from tokenless clients do not start a cooldown`() {
        reject("video-a", YOUTUBE_PLAYER_WEB_REMIX_CLIENT_NAME, false, 8)
        reject("video-b", YOUTUBE_PLAYER_WEB_CREATOR_CLIENT_NAME, false, 9)
        reject("video-c", YOUTUBE_PLAYER_VISIONOS_CLIENT_NAME, true, 10)
        reject("video-d", YOUTUBE_PLAYER_ANDROID_VR_CLIENT_NAME, true, 11)

        assertFalse(YouTubeStreamRejections.isGvsCoolingDown(nowMs))
    }

    @Test
    fun `a stream rejected for lacking a token sends every video to tokenless clients first`() {
        reject("video-a", YOUTUBE_PLAYER_WEB_CREATOR_CLIENT_NAME, false, 30)

        val loggedInOrder = listOf(
            YOUTUBE_PLAYER_WEB_REMIX_CLIENT_NAME,
            YOUTUBE_PLAYER_TV_CLIENT_NAME,
            YOUTUBE_PLAYER_WEB_CREATOR_CLIENT_NAME,
            YOUTUBE_PLAYER_VISIONOS_CLIENT_NAME,
            YOUTUBE_PLAYER_ANDROID_VR_CLIENT_NAME
        )
        assertEquals(
            listOf(
                YOUTUBE_PLAYER_VISIONOS_CLIENT_NAME,
                YOUTUBE_PLAYER_ANDROID_VR_CLIENT_NAME,
                YOUTUBE_PLAYER_WEB_REMIX_CLIENT_NAME,
                YOUTUBE_PLAYER_TV_CLIENT_NAME,
                YOUTUBE_PLAYER_WEB_CREATOR_CLIENT_NAME
            ),
            reorderPlayerClientsAfterStreamRejection(
                loggedInOrder, { it }, YouTubeStreamRejections.deprioritizedClients("video-b", nowMs)
            )
        )
        // 和带 token 被拒的冷却分开计: 不影响冷却计数, 半小时后自动恢复登录态顺序
        assertFalse(YouTubeStreamRejections.isGvsCoolingDown(nowMs))
        assertTrue(YouTubeStreamRejections.deprioritizedClients("video-b", nowMs + 31 * minuteMs).isEmpty())
    }

    @Test
    fun `a tokenless client rejection does not reorder other videos`() {
        reject("video-a", YOUTUBE_PLAYER_VISIONOS_CLIENT_NAME, false, 31)

        assertTrue(YouTubeStreamRejections.deprioritizedClients("video-b", nowMs).isEmpty())
    }

    @Test
    fun `a token the session could not mint sends later songs to tokenless clients first`() {
        val oldSession = YouTubeStreamRejections.currentGeneration()
        YouTubeStreamRejections.reset()
        YouTubeStreamRejections.recordGvsTokenUnavailable(nowMs, expectedGeneration = oldSession)
        assertTrue("换会话前的结论不能带进新会话", YouTubeStreamRejections.deprioritizedClients("video-a", nowMs).isEmpty())

        YouTubeStreamRejections.recordGvsTokenUnavailable(
            nowMs, expectedGeneration = YouTubeStreamRejections.currentGeneration()
        )

        assertEquals(
            setOf(
                YOUTUBE_PLAYER_WEB_REMIX_CLIENT_NAME,
                YOUTUBE_PLAYER_WEB_CREATOR_CLIENT_NAME,
                YOUTUBE_PLAYER_TV_CLIENT_NAME
            ),
            YouTubeStreamRejections.deprioritizedClients("video-a", nowMs)
        )
        YouTubeStreamRejections.reset()
        assertTrue(YouTubeStreamRejections.deprioritizedClients("video-a", nowMs).isEmpty())
    }

    @Test
    fun `a rejected WEB_CREATOR token counts toward the same cooldown`() {
        // 登录态实测: WEB_CREATOR 挂的是同一个会话 GVS token, 被拒说明 WEB_REMIX 的也不会被认
        reject("video-a", YOUTUBE_PLAYER_WEB_CREATOR_CLIENT_NAME, true, 20)
        reject("video-b", YOUTUBE_PLAYER_WEB_REMIX_CLIENT_NAME, true, 21)

        assertTrue(YouTubeStreamRejections.isGvsCoolingDown(nowMs))
    }

    @Test
    fun `the same rejected stream reported twice counts once`() {
        // 下载端会把同一条链接报给播放和下载两个 repository
        assertTrue(
            reject("video-a", YOUTUBE_PLAYER_WEB_REMIX_CLIENT_NAME, true, 100)
        )
        assertFalse(
            reject("video-a", YOUTUBE_PLAYER_WEB_REMIX_CLIENT_NAME, true, 100)
        )

        assertFalse(YouTubeStreamRejections.isGvsCoolingDown(nowMs))
    }

    @Test
    fun `a stream without a known client records nothing per video`() {
        reject("video-a", "", false, 12)

        assertTrue(YouTubeStreamRejections.deprioritizedClients("video-a", nowMs).isEmpty())
    }

    @Test
    fun `reordering puts tokenless clients first and rejected ones last`() {
        val loggedInOrder = listOf(
            YOUTUBE_PLAYER_WEB_REMIX_CLIENT_NAME,
            YOUTUBE_PLAYER_TV_CLIENT_NAME,
            YOUTUBE_PLAYER_WEB_CREATOR_CLIENT_NAME,
            YOUTUBE_PLAYER_VISIONOS_CLIENT_NAME,
            YOUTUBE_PLAYER_ANDROID_VR_CLIENT_NAME
        )

        val reordered = reorderPlayerClientsAfterStreamRejection(
            loggedInOrder, { it }, setOf(YOUTUBE_PLAYER_WEB_REMIX_CLIENT_NAME)
        )

        assertEquals(
            listOf(
                YOUTUBE_PLAYER_VISIONOS_CLIENT_NAME,
                YOUTUBE_PLAYER_ANDROID_VR_CLIENT_NAME,
                YOUTUBE_PLAYER_TV_CLIENT_NAME,
                YOUTUBE_PLAYER_WEB_CREATOR_CLIENT_NAME,
                YOUTUBE_PLAYER_WEB_REMIX_CLIENT_NAME
            ),
            reordered
        )
        // 没有被拒的记录时保持原顺序, 包括用户手动选的来源
        assertEquals(loggedInOrder, reorderPlayerClientsAfterStreamRejection(loggedInOrder, { it }, emptySet()))
    }
}
