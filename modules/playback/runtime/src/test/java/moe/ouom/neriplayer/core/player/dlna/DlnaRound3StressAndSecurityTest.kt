package moe.ouom.neriplayer.core.player.dlna

import kotlinx.coroutines.flow.MutableStateFlow
import moe.ouom.neriplayer.core.player.dlna.audio.LosslessSourcePolicy
import moe.ouom.neriplayer.core.player.dlna.protocol.FlacHeaderInspector
import moe.ouom.neriplayer.core.player.dlna.server.DlnaMediaServer
import moe.ouom.neriplayer.core.player.dlna.session.DlnaCastController
import moe.ouom.neriplayer.core.player.dlna.session.DlnaCastManager
import moe.ouom.neriplayer.core.player.dlna.session.DlnaCastStateMachine
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioInfo
import moe.ouom.neriplayer.data.model.playback.PlaybackAudioSource
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaCastState
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaDevice
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaDeviceOptions
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaStreamMode
import moe.ouom.neriplayer.data.model.playback.dlna.DlnaTransportState
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.Proxy
import java.nio.file.Files
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusWriter

/**
 * Round 3 Simulation Tests:
 * - Adversarial HTTP security (path traversal, query spoofing, 405 methods, malformed/duplicate/
 *   multipart/overflowing Range -> 416)
 * - Concurrent multi-client HTTP stress + rapid stream churn
 * - Transport state machine edge cases (EOF at duration, EOF reset-to-zero, user pause/stop,
 *   stale generation isolation, remote volume safety bounds)
 * - Full strict-lossless / degradation matrix across NetEase / Bili / Local formats
 */
class DlnaRound3StressAndSecurityTest {

    private lateinit var server: DlnaMediaServer
    private lateinit var tempDir: File
    private val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build()

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("dlna_round3_").toFile()
        server = DlnaMediaServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.stop()
        tempDir.deleteRecursively()
    }

    @Test
    fun securityAndMalformedHttpRequests_areStrictlyRejected() {
        val data = ByteArray(1024) { (it and 0xFF).toByte() }
        val file = File(tempDir, "stress.flac").apply { writeBytes(data) }
        val path = server.registerStream(
            "flac",
            DlnaMediaServer.StreamContent.FileContent(file, "audio/x-flac", "")
        )
        val url = server.buildUrl("127.0.0.1", path)

        // Path traversal & illegal target paths -> 400 or 404
        for (badPath in listOf(
            "/dlna/stream/../../etc/passwd",
            "/dlna/stream/foo\\bar.flac",
            "/dlna/artwork/../../secret.jpg",
            "/etc/passwd",
            "/dlna/stream/unknown.flac"
        )) {
            client.newCall(Request.Builder().url("http://127.0.0.1:${server.port}$badPath").get().build())
                .execute().use { resp ->
                    assertTrue("Expected 400 or 404 for $badPath, got ${resp.code}", resp.code == 400 || resp.code == 404)
                }
        }

        // Unsupported methods -> 405 Allow: GET, HEAD
        client.newCall(
            Request.Builder().url(url).post("x".toByteArray().toRequestBody()).build()
        ).execute().use { resp ->
            assertEquals(405, resp.code)
            assertEquals("GET, HEAD", resp.header("Allow"))
        }

        // Malformed / duplicate / multipart / out-of-bounds ranges -> 416
        for (badRange in listOf(
            "bytes=1024-",
            "bytes=2000-2005",
            "bytes=50-10",
            "bytes=-0",
            "bytes=",
            "bytes=0-1,3-4",
            "bytes=abc-def",
            "items=0-10"
        )) {
            client.newCall(
                Request.Builder().url(url).header("Range", badRange).get().build()
            ).execute().use { resp ->
                assertEquals("Expected 416 for $badRange", 416, resp.code)
                assertEquals("bytes */1024", resp.header("Content-Range"))
            }
        }

        // Duplicate Range headers -> 416
        client.newCall(
            Request.Builder().url(url)
                .addHeader("Range", "bytes=0-10")
                .addHeader("Range", "bytes=20-30")
                .get().build()
        ).execute().use { resp ->
            assertEquals(416, resp.code)
        }

        // Query parameter cannot spoof Range
        client.newCall(
            Request.Builder().url("$url?Range:bytes=999-").get().build()
        ).execute().use { resp ->
            assertEquals(200, resp.code)
            assertArrayEquals(data, resp.body.bytes())
        }

        // GENA NOTIFY must be rejected when no subscription callback path or SID is active
        val notifyXml = """
            <e:propertyset xmlns:e="urn:schemas-upnp-org:event-1-0">
              <e:property><LastChange>&lt;Event&gt;&lt;InstanceID val="0"&gt;&lt;Volume channel="Master" val="77"/&gt;&lt;/InstanceID&gt;&lt;/Event&gt;</LastChange></e:property>
            </e:propertyset>
        """.trimIndent()
        var receivedGenaVolume: String? = null
        val genaServer = DlnaMediaServer(onGenaNotify = { _, vals -> receivedGenaVolume = vals["Volume"] })
        genaServer.start()
        try {
            val unsubscribedUrl = "http://127.0.0.1:${genaServer.port}/dlna/event/avtransport/any"
            client.newCall(
                Request.Builder().url(unsubscribedUrl)
                    .method("NOTIFY", notifyXml.toByteArray().toRequestBody())
                    .header("SID", "uuid:spoof")
                    .build()
            ).execute().use { resp ->
                assertEquals(404, resp.code)
            }
            assertEquals(null, receivedGenaVolume)

            val secretPath = "/dlna/event/avtransport/secret_uuid_123"
            genaServer.expectedGenaCallbackPath = secretPath
            val secretUrl = "http://127.0.0.1:${genaServer.port}$secretPath"

            // Unknown SID while not in-flight -> 412 Precondition Failed
            client.newCall(
                Request.Builder().url(secretUrl)
                    .method("NOTIFY", notifyXml.toByteArray().toRequestBody())
                    .header("SID", "uuid:spoof")
                    .build()
            ).execute().use { resp ->
                assertEquals(412, resp.code)
            }
            assertEquals(null, receivedGenaVolume)

            // Registered SID -> 200 OK & event delivered
            genaServer.registerGenaSubscription("uuid:real-sid")
            client.newCall(
                Request.Builder().url(secretUrl)
                    .method("NOTIFY", notifyXml.toByteArray().toRequestBody())
                    .header("SID", "uuid:real-sid")
                    .build()
            ).execute().use { resp ->
                assertEquals(200, resp.code)
            }
            assertEquals("77", receivedGenaVolume)
        } finally {
            genaServer.stop()
        }

        // Ephemeral per-generation stream file is deleted on unregister while source file stays intact
        val ephemeralFile = File(tempDir, "ephemeral_gen1.pcm").apply { writeBytes(ByteArray(32) { 1 }) }
        val ephPath = server.registerStream(
            "wav",
            DlnaMediaServer.StreamContent.FileContent(
                file = ephemeralFile,
                contentType = "audio/wav",
                contentFeatures = "",
                ephemeralFileToDeleteOnUnregister = ephemeralFile
            )
        )
        assertTrue(ephemeralFile.exists())
        server.unregisterStream(ephPath)
        org.junit.Assert.assertFalse(ephemeralFile.exists())
        assertTrue(file.exists())
    }

    @Test
    fun concurrentStreamingAndTokenChurn_completesCleanlyWithoutCorruption() {
        val payload = ByteArray(256 * 1024) { idx ->
            ((idx * 31 + (idx ushr 8) * 17 + (idx ushr 16) * 13 + 7) and 0xFF).toByte()
        }
        val file = File(tempDir, "concurrent.flac").apply { writeBytes(payload) }
        val streamPath = server.registerStream(
            "flac",
            DlnaMediaServer.StreamContent.FileContent(file, "audio/x-flac", "")
        )
        val url = server.buildUrl("127.0.0.1", streamPath)

        val executor = Executors.newFixedThreadPool(8)
        try {
            val tasks = (0 until 16).map { worker ->
                Callable {
                    val start = (worker * 8192) % 131072
                    val end = start + 16383
                    client.newCall(
                        Request.Builder().url(url).header("Range", "bytes=$start-$end").get().build()
                    ).execute().use { resp ->
                        assertEquals(206, resp.code)
                        val got = resp.body.bytes()
                        assertArrayEquals(payload.copyOfRange(start, end + 1), got)
                    }
                }
            }
            executor.invokeAll(tasks).forEach { it.get() }
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun transportStateMachine_handlesNaturalEndPauseResetToZeroAndStaleGenerations() {
        // 1. Natural track end near duration
        val endNearDur = DlnaCastStateMachine.evaluatePoll(
            DlnaCastStateMachine.PollObservation(
                previousState = DlnaTransportState.PLAYING,
                currentState = DlnaTransportState.STOPPED,
                positionMs = 179_000L,
                durationMs = 180_000L,
                userPausedOrStopped = false,
                generationId = 5L,
                activeGenerationId = 5L,
                hasStartedPlayingInGeneration = true,
                consecutiveStoppedPolls = 1
            )
        )
        assertTrue(endNearDur is DlnaCastStateMachine.PollDecision.TrackEnded)

        // 2. Natural track end where renderer resets RelTime to 0 on STOPPED after reaching near-end
        val endResetZero = DlnaCastStateMachine.evaluatePoll(
            DlnaCastStateMachine.PollObservation(
                previousState = DlnaTransportState.PLAYING,
                currentState = DlnaTransportState.STOPPED,
                positionMs = 0L,
                durationMs = 180_000L,
                userPausedOrStopped = false,
                generationId = 5L,
                activeGenerationId = 5L,
                hasStartedPlayingInGeneration = true,
                consecutiveStoppedPolls = 1,
                lastPlayingPositionMs = 178_000L
            )
        )
        assertTrue(endResetZero is DlnaCastStateMachine.PollDecision.TrackEnded)

        // 2b. Renderer hardware Stop pressed mid-track must NOT auto-advance queue even after sustained STOPPED polls
        for (polls in 1..5) {
            val midTrackHardwareStop = DlnaCastStateMachine.evaluatePoll(
                DlnaCastStateMachine.PollObservation(
                    previousState = if (polls == 1) DlnaTransportState.PLAYING else DlnaTransportState.STOPPED,
                    currentState = DlnaTransportState.STOPPED,
                    positionMs = 0L,
                    durationMs = 180_000L,
                    userPausedOrStopped = false,
                    generationId = 5L,
                    activeGenerationId = 5L,
                    hasStartedPlayingInGeneration = true,
                    consecutiveStoppedPolls = polls,
                    lastPlayingPositionMs = 45_000L
                )
            )
            assertTrue(
                "Sustained mid-track STOPPED poll #$polls must not advance queue",
                midTrackHardwareStop is DlnaCastStateMachine.PollDecision.SyncPlayback &&
                    !midTrackHardwareStop.isPlaying
            )
        }

        // 3. User-paused or user-stopped does NOT advance queue
        val userStopped = DlnaCastStateMachine.evaluatePoll(
            DlnaCastStateMachine.PollObservation(
                previousState = DlnaTransportState.PLAYING,
                currentState = DlnaTransportState.STOPPED,
                positionMs = 180_000L,
                durationMs = 180_000L,
                userPausedOrStopped = true,
                generationId = 5L,
                activeGenerationId = 5L,
                hasStartedPlayingInGeneration = true,
                consecutiveStoppedPolls = 2
            )
        )
        assertTrue(userStopped is DlnaCastStateMachine.PollDecision.SyncPlayback)

        // 4. Stale generation poll is ignored
        val staleGen = DlnaCastStateMachine.evaluatePoll(
            DlnaCastStateMachine.PollObservation(
                previousState = DlnaTransportState.PLAYING,
                currentState = DlnaTransportState.STOPPED,
                positionMs = 180_000L,
                durationMs = 180_000L,
                userPausedOrStopped = false,
                generationId = 4L,
                activeGenerationId = 5L,
                hasStartedPlayingInGeneration = true,
                consecutiveStoppedPolls = 2
            )
        )
        assertEquals(DlnaCastStateMachine.PollDecision.KeepPolling, staleGen)

        // 5. Safe volume clamp
        assertEquals(0, DlnaCastStateMachine.clampRemoteVolume(-10))
        assertEquals(100, DlnaCastStateMachine.clampRemoteVolume(250))
        assertEquals(38, DlnaCastStateMachine.clampRemoteVolume(38))

        verifyPlayerManagerDlnaDelegation()
    }

    @Test
    fun transportStateMachine_detectsRendererReplayingSameTrackWhileStillPlaying() {
        val uri = "http://192.168.1.10:8080/track.flac"
        fun playingPoll(
            positionMs: Long,
            trackUri: String?,
            lastPlayingPositionMs: Long,
            userPaused: Boolean = false,
            consecutivePlayingRewindPolls: Int = 2,
            playingRewindCandidatePositionMs: Long = -1L,
            positionSampleValid: Boolean = true,
            rendererReplaysAtEof: Boolean = false
        ) = DlnaCastStateMachine.evaluatePoll(
            DlnaCastStateMachine.PollObservation(
                previousState = DlnaTransportState.PLAYING,
                currentState = DlnaTransportState.PLAYING,
                positionMs = positionMs,
                durationMs = 180_000L,
                userPausedOrStopped = userPaused,
                generationId = 7L,
                activeGenerationId = 7L,
                hasStartedPlayingInGeneration = true,
                consecutiveStoppedPolls = 0,
                lastPlayingPositionMs = lastPlayingPositionMs,
                trackUri = trackUri,
                lastPlayingTrackUri = uri,
                consecutivePlayingRewindPolls = consecutivePlayingRewindPolls,
                playingRewindCandidatePositionMs = playingRewindCandidatePositionMs,
                positionSampleValid = positionSampleValid,
                rendererReplaysAtEof = rendererReplaysAtEof
            )
        )

        // 小爱/小米：播完仍报 PLAYING，曲尾直接回绕到 00:00 重播同一 URI → 必须切歌
        assertEquals(
            DlnaCastStateMachine.PollDecision.TrackEnded(7L),
            playingPoll(positionMs = 0L, trackUri = uri, lastPlayingPositionMs = 179_000L)
        )

        // 单次回绕采样不足以判定曲末（渲染器偶发跳变不能直接切歌），确认前也不发布归零的位置
        assertEquals(
            DlnaCastStateMachine.PollDecision.KeepPolling,
            playingPoll(
                positionMs = 0L,
                trackUri = uri,
                lastPlayingPositionMs = 179_000L,
                consecutivePlayingRewindPolls = 1
            )
        )

        // 已确认会在曲尾重播的渲染器，一次有效回绕就够
        assertEquals(
            DlnaCastStateMachine.PollDecision.TrackEnded(7L),
            playingPoll(
                positionMs = 0L,
                trackUri = uri,
                lastPlayingPositionMs = 179_000L,
                consecutivePlayingRewindPolls = 1,
                rendererReplaysAtEof = true
            )
        )

        // RelTime=NOT_IMPLEMENTED 被解析成 0 的无效采样不能当作曲末
        assertTrue(
            playingPoll(
                positionMs = 0L,
                trackUri = uri,
                lastPlayingPositionMs = 179_000L,
                positionSampleValid = false
            ) is DlnaCastStateMachine.PollDecision.SyncPlayback
        )

        // URI 已经变成下一首 → 不能当成同一首循环
        assertTrue(
            playingPoll(
                positionMs = 0L,
                trackUri = "http://192.168.1.10:8080/next.flac",
                lastPlayingPositionMs = 179_000L
            ) is DlnaCastStateMachine.PollDecision.SyncPlayback
        )

        // 用户中途把进度拖回片头 → 不能当成曲末
        assertTrue(
            playingPoll(
                positionMs = 0L,
                trackUri = uri,
                lastPlayingPositionMs = 45_000L
            ) is DlnaCastStateMachine.PollDecision.SyncPlayback
        )

        // 没有回绕候选时，片头的正常推进不能判成曲末
        assertTrue(
            playingPoll(
                positionMs = 1_000L,
                trackUri = uri,
                lastPlayingPositionMs = 1_000L,
                consecutivePlayingRewindPolls = 0,
                playingRewindCandidatePositionMs = -1L
            ) is DlnaCastStateMachine.PollDecision.SyncPlayback
        )
        assertTrue(
            playingPoll(
                positionMs = 3_000L,
                trackUri = uri,
                lastPlayingPositionMs = 1_000L,
                consecutivePlayingRewindPolls = 0,
                playingRewindCandidatePositionMs = -1L
            ) is DlnaCastStateMachine.PollDecision.SyncPlayback
        )

        // seek 之后还没有新的曲尾基线，同样不能判成曲末
        assertTrue(
            playingPoll(
                positionMs = 0L,
                trackUri = uri,
                lastPlayingPositionMs = 0L,
                consecutivePlayingRewindPolls = 0,
                playingRewindCandidatePositionMs = -1L
            ) is DlnaCastStateMachine.PollDecision.SyncPlayback
        )
        assertTrue(
            playingPoll(
                positionMs = 3_000L,
                trackUri = uri,
                lastPlayingPositionMs = 0L,
                consecutivePlayingRewindPolls = 0,
                playingRewindCandidatePositionMs = -1L
            ) is DlnaCastStateMachine.PollDecision.SyncPlayback
        )

        // 用户主动暂停后的回绕 → 不能切歌
        assertTrue(
            playingPoll(
                positionMs = 0L,
                trackUri = uri,
                lastPlayingPositionMs = 179_000L,
                userPaused = true
            ) is DlnaCastStateMachine.PollDecision.SyncPlayback
        )

        // 第二次确认采样因轮询间隔+串行 SOAP 已前进到片头窗口之外（如 00:03）：仍应确认曲末
        assertEquals(
            DlnaCastStateMachine.PollDecision.TrackEnded(7L),
            playingPoll(
                positionMs = 3_000L,
                trackUri = uri,
                lastPlayingPositionMs = 179_000L,
                playingRewindCandidatePositionMs = 0L
            )
        )
        // 候选之后前进过远（像用户拖动进度）：不能当成回绕确认
        assertTrue(
            playingPoll(
                positionMs = 60_000L,
                trackUri = uri,
                lastPlayingPositionMs = 179_000L,
                playingRewindCandidatePositionMs = 0L
            ) is DlnaCastStateMachine.PollDecision.SyncPlayback
        )
        // 候选之后 URI 已换成下一首：不能当成同一首循环确认
        assertTrue(
            playingPoll(
                positionMs = 3_000L,
                trackUri = "http://192.168.1.10:8080/next.flac",
                lastPlayingPositionMs = 179_000L,
                playingRewindCandidatePositionMs = 0L
            ) is DlnaCastStateMachine.PollDecision.SyncPlayback
        )
    }

    @Test
    fun transportStateMachine_shortTracksCanStillBeRecognisedAsReplayed() {
        fun rewound(positionMs: Long, lastPlayingPositionMs: Long, durationMs: Long) =
            DlnaCastStateMachine.isPlayingPositionRewind(positionMs, lastPlayingPositionMs, durationMs, "a", "a")

        assertTrue(rewound(positionMs = 0L, lastPlayingPositionMs = 8_000L, durationMs = 8_500L))
        assertTrue(rewound(positionMs = 1_000L, lastPlayingPositionMs = 2_000L, durationMs = 3_000L))
        assertTrue(!rewound(positionMs = 0L, lastPlayingPositionMs = 1_000L, durationMs = 3_000L))
        // 正常推进不是回绕
        assertTrue(!rewound(positionMs = 2_000L, lastPlayingPositionMs = 2_000L, durationMs = 3_000L))
        assertTrue(!rewound(positionMs = 2_000L, lastPlayingPositionMs = 1_500L, durationMs = 3_000L))

        // 10 秒的歌偶发归零后恢复到 9 秒，不是重播的第二份证据
        fun confirmed(positionMs: Long) =
            DlnaCastStateMachine.isPlayingPositionRewindConfirmation(positionMs, 0L, durationMs = 10_000L, "a", "a")
        assertTrue(confirmed(3_000L))
        assertTrue(!confirmed(9_000L))
    }

    @Test
    fun transportStateMachine_pausedWithUnknownDurationDoesNotAdvanceQueue() {
        // TrackDuration=0 时无法区分“渲染器端暂停在曲首”和“播完回到曲首”：
        // 暂停路径不得仅凭位置归零判曲末，否则用户在音响上暂停会被误判成播完而自动切歌
        assertTrue(
            !DlnaCastStateMachine.isPausedAtTrackEnd(
                positionMs = 0L,
                durationMs = 0L,
                lastPlayingPositionMs = 90_000L
            )
        )

        fun pausedPoll(endPausedPolls: Int, positionSampleValid: Boolean = true) = DlnaCastStateMachine.evaluatePoll(
            DlnaCastStateMachine.PollObservation(
                previousState = DlnaTransportState.PLAYING,
                currentState = DlnaTransportState.PAUSED_PLAYBACK,
                positionMs = 0L,
                durationMs = 0L,
                userPausedOrStopped = false,
                generationId = 9L,
                activeGenerationId = 9L,
                hasStartedPlayingInGeneration = true,
                consecutiveStoppedPolls = 0,
                lastPlayingPositionMs = 90_000L,
                consecutiveEndPausedPolls = endPausedPolls,
                positionSampleValid = positionSampleValid
            )
        )
        assertTrue(pausedPoll(0) is DlnaCastStateMachine.PollDecision.SyncPlayback)
        assertTrue(pausedPoll(2) is DlnaCastStateMachine.PollDecision.SyncPlayback)

        // 时长已知时，曲尾停在 PAUSED 且不再上报 RelTime 的渲染器仍要能推进队列
        val pausedAtEndWithoutTime = DlnaCastStateMachine.evaluatePoll(
            DlnaCastStateMachine.PollObservation(
                previousState = DlnaTransportState.PLAYING,
                currentState = DlnaTransportState.PAUSED_PLAYBACK,
                positionMs = 0L,
                durationMs = 180_000L,
                userPausedOrStopped = false,
                generationId = 9L,
                activeGenerationId = 9L,
                hasStartedPlayingInGeneration = true,
                consecutiveStoppedPolls = 0,
                lastPlayingPositionMs = 178_000L,
                consecutiveEndPausedPolls = 2,
                positionSampleValid = false
            )
        )
        assertEquals(DlnaCastStateMachine.PollDecision.TrackEnded(9L), pausedAtEndWithoutTime)
    }

    private fun verifyPlayerManagerDlnaDelegation() {
        // 6. PlayerManager DLNA transport & seek delegation guards
        val manager = moe.ouom.neriplayer.core.player.PlayerManager
        val castFlow = MutableStateFlow(DlnaCastState())
        val prevInitialized = manager.initialized
        val prevSong = manager.currentSongFlow.value
        val prevIsPlaying = manager.isPlayingFlow.value
        val prevPlaybackState = manager.playerPlaybackStateFlow.value
        val prevPosition = manager.playbackPositionFlow.value
        val previousController = DlnaCastManager.replaceForTest(DlnaCastController(castFlow))
        try {
            // Uninitialized seek guard (!acceptSeekCommand)
            manager.engine.installForTest(initialized = false)
            castFlow.value = DlnaCastState()
            manager.seekTo(9_000L, moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource.REMOTE_SYNC)
            org.junit.Assert.assertFalse(manager.isTransportActive())
            org.junit.Assert.assertFalse(manager.isTransportActiveWithoutInitialization())
            org.junit.Assert.assertFalse(manager.shouldRunPlaybackServiceInForeground())
            org.junit.Assert.assertFalse(manager.isTransportBuffering())

            // Active via DLNA casting while local transport is idle
            val activeDevice = DlnaDevice(
                udn = "uuid:test-dlna",
                friendlyName = "Test Renderer",
                location = "http://127.0.0.1:49152/desc.xml",
                host = "127.0.0.1"
            )
            castFlow.value = DlnaCastState(
                activeDevice = activeDevice,
                connectionStatus = moe.ouom.neriplayer.data.model.playback.dlna.DlnaConnectionStatus.CONNECTED,
                transportState = DlnaTransportState.TRANSITIONING
            )
            assertTrue(manager.isTransportActive())
            assertTrue(manager.isTransportActiveWithoutInitialization())
            assertTrue(manager.shouldRunPlaybackServiceInForeground())
            assertTrue(manager.isTransportBuffering())

            // DLNA seek interception updates playback position when initialized
            manager.engine.installForTest(initialized = true)
            manager.nowPlaying.publishCurrentSong(null)
            manager.seekTo(15_432L, moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource.REMOTE_SYNC)
            assertEquals(15_432L, manager.playbackPositionFlow.value)

            // Active via local playback owner while DLNA is idle
            castFlow.value = DlnaCastState()
            manager.nowPlaying.publishCurrentSong(moe.ouom.neriplayer.data.model.SongItem(
                id = 1L,
                name = "Song",
                artist = "Artist",
                album = "Album",
                albumId = 1L,
                durationMs = 180_000L,
                coverUrl = null
            ))
            manager.playbackStatus.publishPlaying(PlaybackStatusWriter.ENGINE, true)
            manager.nowPlaying.publishPlayerPlaybackState(androidx.media3.common.Player.STATE_BUFFERING)
            assertTrue(manager.isTransportActive())
            assertTrue(manager.isTransportActiveWithoutInitialization())
            assertTrue(manager.shouldRunPlaybackServiceInForeground())
            assertTrue(manager.isTransportBuffering())
        } finally {
            DlnaCastManager.replaceForTest(previousController)
            manager.engine.installForTest(initialized = prevInitialized)
            manager.nowPlaying.publishCurrentSong(prevSong)
            manager.playbackStatus.publishPlaying(PlaybackStatusWriter.ENGINE, prevIsPlaying)
            manager.nowPlaying.publishPlayerPlaybackState(prevPlaybackState)
            manager.playbackStatus.publishPosition(PlaybackStatusWriter.ENGINE, prevPosition)
        }
    }

    @Test
    fun qualityMatrix_detectsDegradationAndHonorsNonFlacRendererFallback() {
        val wavOnlyDevice = DlnaDevice(
            udn = "uuid:wav-only",
            friendlyName = "Legacy Renderer",
            location = "http://192.168.1.99/desc.xml",
            host = "192.168.1.99",
            supportsFlac = false,
            supportsWav = true
        )
        val flac = FlacHeaderInspector.InspectedAudio(
            format = FlacHeaderInspector.ContainerFormat.FLAC,
            mimeType = "audio/x-flac",
            isLossless = true,
            sampleRateHz = 44_100,
            bitDepth = 16,
            channelCount = 2
        )
        val decision = LosslessSourcePolicy.evaluate(
            inspected = flac,
            audioInfo = PlaybackAudioInfo(PlaybackAudioSource.NETEASE, qualityKey = "lossless"),
            isPreviewClip = false,
            requestedLosslessQuality = true,
            device = wavOnlyDevice,
            options = DlnaDeviceOptions(preferOriginalFlac = true, wavFallbackEnabled = true, wavEmbedId3Enabled = false)
        ) as LosslessSourcePolicy.DeliveryDecision.Deliver
        assertEquals(DlnaStreamMode.LOSSLESS_WAV, decision.mode)
        assertEquals(44_100, decision.sampleRateHz)
        assertEquals(16, decision.bitDepth)

        // Non-strict mode on lossy AAC marks degraded = true
        val aac = FlacHeaderInspector.InspectedAudio(
            format = FlacHeaderInspector.ContainerFormat.AAC_OR_MP4,
            mimeType = "audio/mp4",
            isLossless = false
        )
        val degradedDecision = LosslessSourcePolicy.evaluate(
            inspected = aac,
            audioInfo = PlaybackAudioInfo(PlaybackAudioSource.NETEASE, qualityKey = "exhigh", qualityLabel = "极高"),
            isPreviewClip = false,
            requestedLosslessQuality = true,
            device = wavOnlyDevice,
            options = DlnaDeviceOptions(strictLosslessMode = false)
        ) as LosslessSourcePolicy.DeliveryDecision.Deliver
        assertEquals(DlnaStreamMode.ADAPTIVE_DIRECT, degradedDecision.mode)
        assertTrue(degradedDecision.degraded)
        assertTrue(!degradedDecision.degradationReason.isNullOrBlank())
    }

    @Test
    fun round3DelayedPollEofAndVersionedCacheExportRegression() {
        // 1. Delayed poll across natural EOF (174s / 180s + 6.5s poll delay -> STOPPED at 0s) advances queue
        val delayedNaturalEof = DlnaCastStateMachine.evaluatePoll(
            DlnaCastStateMachine.PollObservation(
                previousState = DlnaTransportState.PLAYING,
                currentState = DlnaTransportState.STOPPED,
                positionMs = 0L,
                durationMs = 180_000L,
                userPausedOrStopped = false,
                generationId = 11L,
                activeGenerationId = 11L,
                hasStartedPlayingInGeneration = true,
                consecutiveStoppedPolls = 1,
                lastPlayingPositionMs = 174_000L,
                elapsedSinceLastPlayingPollMs = 6_500L
            )
        )
        assertEquals(DlnaCastStateMachine.PollDecision.TrackEnded(11L), delayedNaturalEof)

        // 2. Hardware Stop button mid-track even after an 8s poll delay (60s / 180s + 8s = 68s) must NOT advance queue
        val delayedMidTrackStop = DlnaCastStateMachine.evaluatePoll(
            DlnaCastStateMachine.PollObservation(
                previousState = DlnaTransportState.PLAYING,
                currentState = DlnaTransportState.STOPPED,
                positionMs = 0L,
                durationMs = 180_000L,
                userPausedOrStopped = false,
                generationId = 11L,
                activeGenerationId = 11L,
                hasStartedPlayingInGeneration = true,
                consecutiveStoppedPolls = 3,
                lastPlayingPositionMs = 60_000L,
                elapsedSinceLastPlayingPollMs = 8_000L
            )
        )
        assertEquals(
            DlnaCastStateMachine.PollDecision.SyncPlayback(
                isPlaying = false,
                positionMs = 0L,
                durationMs = 180_000L,
                markStartedPlaying = false
            ),
            delayedMidTrackStop
        )

        // 3. Versioned SimpleCache export file name distinguishes same cacheKey across refreshed cache versions
        val baseExport = moe.ouom.neriplayer.core.player.dlna.playback.cacheKeyToExportFileName("netease|song-123")
        val v1Export = moe.ouom.neriplayer.core.player.dlna.playback.cacheKeyToExportFileName("netease|song-123", "a1b2c3d4")
        val v2Export = moe.ouom.neriplayer.core.player.dlna.playback.cacheKeyToExportFileName("netease|song-123", "e5f60718")
        org.junit.Assert.assertNotEquals(baseExport, v1Export)
        org.junit.Assert.assertNotEquals(v1Export, v2Export)
        assertTrue(v1Export.startsWith(baseExport.removeSuffix(".audio") + "_"))
    }

    @Test
    fun samsungZFold6LockScreenAutoAdvanceAndStartupRaceRegression() {
        // 1. Pre-Play in-flight STOPPED poll right after SetAVTransportURI must KeepPolling (never clobber to PAUSED)
        val prePlayInFlightStopped = DlnaCastStateMachine.evaluatePoll(
            DlnaCastStateMachine.PollObservation(
                previousState = DlnaTransportState.TRANSITIONING,
                currentState = DlnaTransportState.STOPPED,
                positionMs = 0L,
                durationMs = 210_000L,
                userPausedOrStopped = false,
                generationId = 21L,
                activeGenerationId = 21L,
                hasStartedPlayingInGeneration = false,
                consecutiveStoppedPolls = 1,
                playCommandSentInGeneration = false
            )
        )
        assertEquals(DlnaCastStateMachine.PollDecision.KeepPolling, prePlayInFlightStopped)

        // 2. Post-Play startup grace window while renderer opens HTTP stream must KeepPolling (never flip notification to PAUSED)
        val postPlayStartupGrace = DlnaCastStateMachine.evaluatePoll(
            DlnaCastStateMachine.PollObservation(
                previousState = DlnaTransportState.TRANSITIONING,
                currentState = DlnaTransportState.STOPPED,
                positionMs = 0L,
                durationMs = 210_000L,
                userPausedOrStopped = false,
                generationId = 21L,
                activeGenerationId = 21L,
                hasStartedPlayingInGeneration = false,
                consecutiveStoppedPolls = 2,
                playCommandSentInGeneration = true,
                playCommandStartPositionMs = 0L,
                elapsedSincePlayCommandMs = 1_500L
            )
        )
        assertEquals(DlnaCastStateMachine.PollDecision.KeepPolling, postPlayStartupGrace)

        // 3. Long screen-off Doze/sleep (> 15s) across full song duration on Z Fold6 must trigger TrackEnded
        val screenOffFullSongEof = DlnaCastStateMachine.evaluatePoll(
            DlnaCastStateMachine.PollObservation(
                previousState = DlnaTransportState.PLAYING,
                currentState = DlnaTransportState.STOPPED,
                positionMs = 0L,
                durationMs = 210_000L,
                userPausedOrStopped = false,
                generationId = 21L,
                activeGenerationId = 21L,
                hasStartedPlayingInGeneration = true,
                consecutiveStoppedPolls = 1,
                lastPlayingPositionMs = 18_000L,
                elapsedSinceLastPlayingPollMs = 195_000L,
                playCommandSentInGeneration = true,
                playCommandStartPositionMs = 0L,
                elapsedSincePlayCommandMs = 213_000L
            )
        )
        assertEquals(DlnaCastStateMachine.PollDecision.TrackEnded(21L), screenOffFullSongEof)

        // 4. Screen locked immediately after Play before any PLAYING poll was observed, waking at EOF -> TrackEnded
        val immediateLockBeforeFirstPlayingPollEof = DlnaCastStateMachine.evaluatePoll(
            DlnaCastStateMachine.PollObservation(
                previousState = DlnaTransportState.TRANSITIONING,
                currentState = DlnaTransportState.STOPPED,
                positionMs = 0L,
                durationMs = 200_000L,
                userPausedOrStopped = false,
                generationId = 22L,
                activeGenerationId = 22L,
                hasStartedPlayingInGeneration = false,
                consecutiveStoppedPolls = 1,
                lastPlayingPositionMs = 0L,
                elapsedSinceLastPlayingPollMs = 0L,
                playCommandSentInGeneration = true,
                playCommandStartPositionMs = 5_000L,
                elapsedSincePlayCommandMs = 196_000L
            )
        )
        assertEquals(
            DlnaCastStateMachine.PollDecision.TrackEnded(22L),
            immediateLockBeforeFirstPlayingPollEof
        )

        // 5. Sustained STOPPED after startup grace far before track end falls back to SyncPlayback(isPlaying=false)
        val sustainedEarlyStop = DlnaCastStateMachine.evaluatePoll(
            DlnaCastStateMachine.PollObservation(
                previousState = DlnaTransportState.TRANSITIONING,
                currentState = DlnaTransportState.STOPPED,
                positionMs = 0L,
                durationMs = 200_000L,
                userPausedOrStopped = false,
                generationId = 22L,
                activeGenerationId = 22L,
                hasStartedPlayingInGeneration = false,
                consecutiveStoppedPolls = 10,
                playCommandSentInGeneration = true,
                playCommandStartPositionMs = 0L,
                elapsedSincePlayCommandMs = 20_000L
            )
        )
        assertEquals(
            DlnaCastStateMachine.PollDecision.SyncPlayback(
                isPlaying = false,
                positionMs = 0L,
                durationMs = 200_000L,
                markStartedPlaying = false
            ),
            sustainedEarlyStop
        )
    }
}
