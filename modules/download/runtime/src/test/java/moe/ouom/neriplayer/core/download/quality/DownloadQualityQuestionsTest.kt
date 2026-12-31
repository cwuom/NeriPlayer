package moe.ouom.neriplayer.core.download.quality

import android.content.Context
import android.content.ContextWrapper
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.core.download.GlobalDownloadManager
import moe.ouom.neriplayer.core.download.ManagedDownloadStorage
import moe.ouom.neriplayer.core.download.execution.host.DownloadExecutionHosts
import moe.ouom.neriplayer.core.download.execution.persistence.DownloadExecutionRoomFixture
import moe.ouom.neriplayer.core.download.execution.persistence.request
import moe.ouom.neriplayer.core.download.execution.persistence.testSong
import moe.ouom.neriplayer.core.download.host.DownloadCredentials
import moe.ouom.neriplayer.core.download.host.DownloadEnvironment
import moe.ouom.neriplayer.core.download.host.DownloadHostBindings
import moe.ouom.neriplayer.core.download.host.DownloadHosts
import moe.ouom.neriplayer.core.download.host.DownloadLyricServices
import moe.ouom.neriplayer.core.download.host.DownloadSourceServices
import moe.ouom.neriplayer.core.download.host.DownloadedPlaybackHost
import moe.ouom.neriplayer.core.player.download.AudioDownloadManager
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.download.DownloadStatus
import moe.ouom.neriplayer.data.model.extension.ModAudioProvider
import moe.ouom.neriplayer.data.model.extension.ModLevelOption
import moe.ouom.neriplayer.data.model.extension.ModQualityUse
import moe.ouom.neriplayer.data.model.extension.ModSongRef
import moe.ouom.neriplayer.data.model.extension.ModSourceLevels
import moe.ouom.neriplayer.data.model.server.ServerSongRef
import moe.ouom.neriplayer.data.model.settings.download.DownloadAudioQualitySelection
import moe.ouom.neriplayer.data.model.traffic.TrafficNetworkType
import moe.ouom.neriplayer.data.settings.AutoSettingsSchema
import moe.ouom.neriplayer.data.settings.setAutoSetting
import moe.ouom.neriplayer.data.settings.download.resolveDownloadAudioQualitySelection
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class DownloadQualityQuestionsTest {
    @get:Rule
    val directory = TemporaryFolder()

    private val fixture = DownloadExecutionRoomFixture()
    private val manager = GlobalDownloadManager
    private val questions = DownloadQualityQuestions
    private var previousDatabase: NeriUserDataDatabase? = null
    private var previousHosts: DownloadHostBindings? = null
    private var previousManagerJobs = emptySet<Job>()
    private var previousSnapshotJobs = emptySet<Job>()
    private lateinit var context: Context
    private val connectivity = mock(ConnectivityManager::class.java)
    private val capabilities = mock(NetworkCapabilities::class.java)
    private val sources = mock(DownloadSourceServices::class.java)
    private val lossless = DownloadAudioQualitySelection("lossless", "very_high", "hires")

    @Before
    fun prepareFixture() {
        previousManagerJobs = managerJobs()
        previousSnapshotJobs = ManagedDownloadStorage.snapshotJobsForTest()
        previousDatabase = NeriUserDataDatabase.replaceForTest(fixture.database)
        val network = mock(Network::class.java)
        `when`(connectivity.activeNetwork).thenReturn(network)
        `when`(connectivity.getNetworkCapabilities(network)).thenReturn(capabilities)
        `when`(capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)).thenReturn(true)
        `when`(capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)).thenReturn(true)
        `when`(capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING)).thenReturn(true)
        useMobileData(false)
        val files = directory.newFolder("files")
        val external = directory.newFolder("external")
        context = object : ContextWrapper(fixture.context) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = files
            override fun getExternalFilesDir(type: String?): File = external
            override fun getSystemService(name: String): Any? =
                if (name == CONNECTIVITY_SERVICE) connectivity else super.getSystemService(name)
        }
        previousHosts = DownloadHosts.replaceForTest(DownloadHostBindings(
            environment = object : DownloadEnvironment {
                override val applicationContext: Context get() = context
                override val sharedOkHttpClient = OkHttpClient()
                override val instrumentationTestActive = true
                override fun recordDownloadBytes(networkType: TrafficNetworkType, bytes: Long) = Unit
                override suspend fun mobileDataHighRiskPromptEnabled(): Boolean = true
                override suspend fun awaitInteractiveContent() = Unit
                override fun scheduleQuarantineRecovery(context: Context) = Unit
            },
            sources = sources,
            lyrics = mock(DownloadLyricServices::class.java),
            credentials = mock(DownloadCredentials::class.java),
            playback = mock(DownloadedPlaybackHost::class.java)
        ))
        setAsking(true)
    }

    @After
    fun closeFixture() = runBlocking {
        try {
            questions.requests.value.forEach(questions::dismiss)
            setAsking(false)
            // 关着的时候问一次，上次选的音质就忘掉了，不带进下一个用例
            questions.ask(context, listOf(testSong(1L)), isBatch = false, DownloadQualityChoice.Ask)
            withTimeout(5_000L) {
                managerJobs().filterNot { it in previousManagerJobs }.forEach { it.cancelAndJoin() }
                ManagedDownloadStorage.snapshotJobsForTest()
                    .filterNot { it in previousSnapshotJobs }.toList().forEach { it.cancelAndJoin() }
            }
            // 这里没有能接活的后台任务，下载会一直等着再试，不清掉就会写进下一个用例的数据库
            DownloadExecutionHosts.default.cancelAll(context, fixture.operationDao.findAll().map { it.operationId })
            val tasks = manager.taskStore.currentTasks().associate { it.song.stableKey() to it.attemptId }
            manager.taskStore.removeDownloadTasks(tasks)
            tasks.keys.forEach(manager.executionState::dropArtifactLeaseForTest)
            AudioDownloadManager.operationRegistry.removeNetworkPolicyPaused(tasks.keys)
            manager.clearBatchDownloadPresentation()
        } finally {
            DownloadHosts.replaceForTest(previousHosts)
            NeriUserDataDatabase.replaceForTest(previousDatabase)
            fixture.close()
        }
    }

    @Test
    fun `nothing is asked and the stored quality is used while the setting is off`() = runBlocking {
        setAsking(false)
        val song = testSong(93_001L)

        manager.startDownload(context, song)

        assertEquals(resolveDownloadAudioQualitySelection(context), storedQuality(song))
        assertTrue(questions.requests.value.isEmpty())
    }

    @Test
    fun `a dismissed question leaves nothing behind`() = runBlocking {
        val song = testSong(93_002L)
        manager.startDownload(context, song)
        val single = nextQuestion()
        assertFalse(single.isBatch)
        assertEquals(listOf(song), single.songs)
        assertEquals(listOf(DownloadQualityPlatform.Netease), single.platforms)
        assertEquals("the stored quality is preselected", resolveDownloadAudioQualitySelection(context), single.suggested)
        questions.dismiss(single)

        val songs = listOf(testSong(93_003L), testSong(93_004L))
        manager.startBatchDownload(context, songs)
        val batch = nextQuestion()
        assertTrue(batch.isBatch)
        assertEquals(songs, batch.songs)
        questions.dismiss(batch)

        delay(300.milliseconds)
        assertEquals(emptyList<String>(), fixture.operationDao.findAll().map { "${it.operationId} ${it.stableKey}" })
        assertTrue(fixture.batchDao.findOpenBatches().isEmpty())
        assertTrue(manager.taskStore.currentTasks().isEmpty())
        questions.answer(context, batch, lossless)
        delay(300.milliseconds)
        assertTrue("a closed question cannot start a download", fixture.operationDao.findAll().isEmpty())
    }

    @Test
    fun `the chosen quality belongs to this download and is suggested next time`() = runBlocking {
        val stored = resolveDownloadAudioQualitySelection(context)
        val song = testSong(93_005L)
        manager.startDownload(context, song)
        questions.answer(context, nextQuestion(), lossless)
        assertEquals(lossless, storedQuality(song))

        val songs = listOf(testSong(93_006L), testSong(93_007L))
        manager.startBatchDownload(context, songs)
        val next = nextQuestion()
        assertEquals("only the level that was on screen is remembered", stored.copy(neteaseQuality = "lossless"), next.suggested)
        val high = next.suggested.copy(neteaseQuality = "exhigh")
        questions.answer(context, next, high)
        songs.forEach { assertEquals(high, storedQuality(it)) }

        assertEquals("the settings are not touched", stored, resolveDownloadAudioQualitySelection(context))
    }

    @Test
    fun `the mobile data prompt comes after the quality and keeps it`() = runBlocking {
        useMobileData(true)
        val song = testSong(93_008L)
        val songs = listOf(testSong(93_009L), testSong(93_010L))
        for ((start, expected) in listOf(
            { manager.startDownload(context, song) } to listOf(song),
            { manager.startBatchDownload(context, songs) } to songs
        )) {
            start()
            val question = nextQuestion()
            val prompt = async(start = CoroutineStart.UNDISPATCHED) { manager.trafficRiskDownloadRequests.first() }
            questions.answer(context, question, lossless)
            val traffic = withTimeout(TIMEOUT_MS) { prompt.await() }
            assertEquals(lossless, traffic.quality)
            assertEquals(expected, traffic.songs)
            assertTrue(fixture.operationDao.findAll().none { row -> expected.any { it.stableKey() == row.stableKey } })

            manager.confirmTrafficRiskDownload(context, traffic)
            expected.forEach { assertEquals(lossless, storedQuality(it)) }
        }
    }

    @Test
    fun `the page hears about a batch only once it has really started`() = runBlocking {
        useMobileData(true)
        val started = AtomicInteger()
        val songs = listOf(testSong(93_025L), testSong(93_026L))
        manager.startBatchDownload(context, songs) { started.incrementAndGet() }
        questions.dismiss(nextQuestion())
        manager.startBatchDownload(context, songs) { started.incrementAndGet() }
        val question = nextQuestion()
        val prompt = async(start = CoroutineStart.UNDISPATCHED) { manager.trafficRiskDownloadRequests.first() }
        questions.answer(context, question, lossless)
        val traffic = withTimeout(TIMEOUT_MS) { prompt.await() }
        assertEquals(0, started.get())

        manager.confirmTrafficRiskDownload(context, traffic)
        withTimeout(TIMEOUT_MS) { while (started.get() == 0) delay(20.milliseconds) }
        songs.forEach { assertEquals(lossless, storedQuality(it)) }
        assertEquals(1, started.get())
    }

    @Test
    fun `downloading a failed song again uses the new choice`() = runBlocking {
        val songs = listOf(testSong(93_011L), testSong(93_012L))
        val old = DownloadAudioQualitySelection("standard", "low", "low")
        songs.forEach { fixture.upsert(request(it).copy(downloadAudioQuality = old), "RETRYABLE") }

        manager.startBatchDownload(context, songs)
        questions.answer(context, nextQuestion(), lossless)

        withTimeout(TIMEOUT_MS) {
            while (songs.any { fixture.read("op-${it.id}")?.downloadAudioQuality != lossless }) delay(20.milliseconds)
        }
        assertEquals("the same downloads go on", songs.map { "op-${it.id} ${it.stableKey()}" }, fixture.operationDao.findAll().map { "${it.operationId} ${it.stableKey}" }.sorted())
    }

    @Test
    fun `a stopped download goes on in the new quality and a running one is left alone`() = runBlocking {
        val old = DownloadAudioQualitySelection("standard", "low", "low")
        val stopped = testSong(93_021L)
        val running = testSong(93_022L)
        listOf(stopped, running).forEach { fixture.upsert(request(it).copy(downloadAudioQuality = old), "RUNNING") }
        fixture.rewrite("op-${stopped.id}") { it.copy(stopRequestedByUser = true) }

        manager.startBatchDownload(context, listOf(stopped, running))
        questions.answer(context, nextQuestion(), lossless)

        withTimeout(TIMEOUT_MS) { while (qualities(stopped).none { it == lossless }) delay(20.milliseconds) }
        delay(300.milliseconds)
        assertEquals(listOf(old), qualities(running))
    }

    @Test
    fun `refusing mobile data leaves a queued download as it was`() = runBlocking {
        useMobileData(true)
        val song = testSong(93_023L)
        val old = DownloadAudioQualitySelection("standard", "low", "low")
        fixture.upsert(request(song, userInitiated = false).copy(downloadAudioQuality = old), "QUEUED")
        val before = fixture.row("op-${song.id}")

        manager.startDownload(context, song)
        val question = nextQuestion()
        val prompt = async(start = CoroutineStart.UNDISPATCHED) { manager.trafficRiskDownloadRequests.first() }
        questions.answer(context, question, lossless)
        val traffic = withTimeout(TIMEOUT_MS) { prompt.await() }
        assertEquals(before, fixture.row("op-${song.id}"))

        manager.confirmTrafficRiskDownload(context, traffic)
        withTimeout(TIMEOUT_MS) { while (qualities(song) != listOf(lossless)) delay(20.milliseconds) }
    }

    @Test
    fun `a download that ran out of retries is tried again in its own quality`() = runBlocking {
        val song = testSong(93_024L)
        fixture.upsert(request(song).copy(downloadAudioQuality = lossless), "INVALID")
        assertEquals(DownloadQualityChoice.Chosen(lossless), questions.previousChoice(context, song.stableKey()))
        assertEquals(DownloadQualityChoice.FromSettings, questions.previousChoice(context, "unknown"))
        manager.taskStore.ensureDownloadTasks(listOf(song), status = DownloadStatus.FAILED)

        manager.resumeDownloadTask(context, song.stableKey())

        withTimeout(TIMEOUT_MS) { while (qualities(song).size < 2) delay(20.milliseconds) }
        assertEquals(setOf(lossless), qualities(song).toSet())
        assertTrue(questions.requests.value.isEmpty())
        setAsking(false)
        assertEquals(DownloadQualityChoice.FromSettings, questions.previousChoice(context, song.stableKey()))
    }

    @Test
    fun `a platform that is not shown keeps its stored quality`() {
        val stored = DownloadAudioQualitySelection("exhigh", "high", "hires")
        val last = DownloadAudioQualitySelection("standard", "low", "low", mapOf("com.example.demo" to "standard"))
        assertEquals(stored.copy(neteaseQuality = "standard"), stored.withLast(last, listOf(DownloadQualityPlatform.Netease)))
        assertEquals(stored.copy(youtubeQuality = "low", biliQuality = "low"),
            stored.withLast(last, listOf(DownloadQualityPlatform.YouTube, DownloadQualityPlatform.Bilibili)))
        assertEquals(stored, stored.withLast(null, DownloadQualityPlatform.entries))
    }

    @Test
    fun `a download waiting for file cleanup keeps the chosen quality`() = runBlocking {
        val song = testSong(93_013L)
        val songs = listOf(testSong(93_014L), testSong(93_015L))
        val keys = (songs + song).map(SongItem::stableKey)
        manager.catalogDeletion.beginDownloadedSongDeletion(keys)
        try {
            manager.startDownload(context, song)
            questions.answer(context, nextQuestion(), lossless)
            assertEquals(lossless, storedQuality(song))
            manager.startBatchDownload(context, songs)
            questions.answer(context, nextQuestion(), lossless)
            songs.forEach { assertEquals(lossless, storedQuality(it)) }
        } finally {
            manager.catalogDeletion.endDownloadedSongDeletion(keys)
        }
    }

    @Test
    fun `starting a cancelled download again asks once more`() = runBlocking {
        val song = testSong(93_016L)
        fixture.upsert(request(song), "CANCELLED")
        manager.taskStore.ensureDownloadTasks(listOf(song), status = DownloadStatus.CANCELLED)

        manager.resumeDownloadTask(context, song.stableKey())
        val question = nextQuestion()
        assertEquals(listOf(song), question.songs)
        assertEquals("nothing is cleaned up before the answer", "CANCELLED", fixture.state("op-${song.id}"))
        questions.answer(context, question, lossless)

        withTimeout(TIMEOUT_MS) { while (qualities(song).none { it == lossless }) delay(20.milliseconds) }
        withTimeout(TIMEOUT_MS) {
            while (manager.taskStore.findTask(song.stableKey())?.status == DownloadStatus.CANCELLED) delay(20.milliseconds)
        }
    }

    @Test
    fun `a failed download goes on without asking`() = runBlocking {
        val song = testSong(93_017L)
        fixture.upsert(request(song).copy(downloadAudioQuality = lossless), "RETRYABLE")
        manager.taskStore.ensureDownloadTasks(listOf(song), status = DownloadStatus.FAILED)

        manager.resumeDownloadTask(context, song.stableKey())

        withTimeout(TIMEOUT_MS) {
            while (manager.taskStore.findTask(song.stableKey())?.status == DownloadStatus.FAILED) delay(20.milliseconds)
        }
        assertEquals(lossless, storedQuality(song))
        assertTrue(questions.requests.value.isEmpty())
    }

    @Test
    fun `questions wait for each other and songs without a choice are not asked about`() = runBlocking {
        val server = testSong(93_018L).copy(channelId = ServerSongRef.CHANNEL)
        assertFalse(questions.ask(context, listOf(server), isBatch = false, DownloadQualityChoice.Ask))
        assertFalse(questions.ask(context, emptyList(), isBatch = true, DownloadQualityChoice.Ask))
        assertFalse(questions.ask(context, listOf(testSong(1L)), isBatch = false, DownloadQualityChoice.FromSettings))
        assertFalse(questions.ask(context, listOf(testSong(1L)), isBatch = false, DownloadQualityChoice.Chosen(lossless)))

        val bili = testSong(93_019L).copy(album = "bilibili")
        assertTrue(questions.ask(context, listOf(bili, server, testSong(2L)), isBatch = true, DownloadQualityChoice.Ask))
        assertTrue(questions.ask(context, listOf(testSong(3L)), isBatch = false, DownloadQualityChoice.Ask))
        val (first, second) = questions.requests.value
        assertEquals(listOf(DownloadQualityPlatform.Netease, DownloadQualityPlatform.Bilibili), first.platforms)
        questions.dismiss(first)
        assertEquals(listOf(second), questions.requests.value)
    }

    @Test
    fun `each mod is asked about once with the level chosen last time`() = runBlocking {
        val asked = mutableListOf<Pair<String, ModQualityUse>>()
        val mods = mock(ModAudioProvider::class.java) { call ->
            if (call.method.name != "levelsFor") return@mock null
            val modId = ModSongRef.from(call.getArgument(0))?.modId.orEmpty()
            asked += modId to call.getArgument(2)
            if (modId == "com.example.plain") null
            else ModSourceLevels(modId, "Demo", listOf(ModLevelOption("standard"), ModLevelOption("mod:master", "Master")), "standard")
        }
        val songs = listOf("com.example.one" to "1", "com.example.one" to "2", "com.example.two" to "1", "com.example.plain" to "1")
            .map { (mod, id) -> testSong(1L).copy(mediaUri = ModSongRef(mod, id).mediaUri) }
        val last = mapOf("com.example.one" to "mod:master", "com.example.two" to "mod:gone")

        val levels = modLevelsOf(songs + testSong(2L), "exhigh", last, ModQualityUse.Stream) { mods }

        assertEquals(listOf("com.example.one" to "mod:master", "com.example.two" to "standard"), levels.map { it.modId to it.current })
        assertEquals(listOf("com.example.one", "com.example.two", "com.example.plain").map { it to ModQualityUse.Stream }, asked)
        assertTrue(modLevelsOf(songs, "exhigh", last, ModQualityUse.Stream) { null }.isEmpty())
        assertTrue(platformsOf(songs).isEmpty())
        assertNull(DownloadQualityChoice.Ask.chosen)
    }

    private suspend fun nextQuestion(): DownloadQualityRequest =
        withTimeout(TIMEOUT_MS) { questions.requests.first { it.isNotEmpty() }.first() }

    private suspend fun storedQuality(song: SongItem): DownloadAudioQualitySelection? = withTimeout(TIMEOUT_MS) {
        var row = operationOf(song)
        while (row == null) {
            delay(20.milliseconds)
            row = operationOf(song)
        }
        fixture.read(row)?.downloadAudioQuality
    }

    private suspend fun qualities(song: SongItem): List<DownloadAudioQualitySelection?> =
        fixture.operationDao.findAll().filter { it.stableKey == song.stableKey() }.map { fixture.read(it.operationId)?.downloadAudioQuality }

    private suspend fun operationOf(song: SongItem): String? =
        fixture.operationDao.findAll().firstOrNull { it.stableKey == song.stableKey() }?.operationId

    private fun setAsking(ask: Boolean) = runBlocking {
        context.setAutoSetting(AutoSettingsSchema.download.downloadAskAudioQuality, ask)
    }

    private fun useMobileData(mobile: Boolean) {
        `when`(capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)).thenReturn(!mobile)
        `when`(capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)).thenReturn(mobile)
    }

    private fun managerJobs(): Set<Job> = checkNotNull(manager.scope.coroutineContext[Job]).children.toSet()

    private companion object {
        const val TIMEOUT_MS = 15_000L
    }
}
