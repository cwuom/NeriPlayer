package moe.ouom.neriplayer.core.player.persistence

import android.app.Application
import androidx.media3.exoplayer.ExoPlayer
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.gson.Gson
import java.io.File
import kotlin.random.Random
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.core.player.heartbeat.PlaybackHeartbeat
import moe.ouom.neriplayer.core.player.host.PlayerDownloadAccess
import moe.ouom.neriplayer.core.player.host.PlayerRepositoryDependencies
import moe.ouom.neriplayer.core.player.lifecycle.runtime.PlayerEngineHandles
import moe.ouom.neriplayer.core.player.persistence.metadata.SongMetadataMutations
import moe.ouom.neriplayer.core.player.persistence.metadata.SongMetadataPublication
import moe.ouom.neriplayer.core.player.persistence.metadata.SongMetadataPublicationPort
import moe.ouom.neriplayer.core.player.playback.attempt.PlaybackAttemptOwner
import moe.ouom.neriplayer.core.player.queue.policy.PlayerQueueEditOwner
import moe.ouom.neriplayer.core.player.queue.policy.PlayerQueueNavigationOwner
import moe.ouom.neriplayer.core.player.queue.policy.QueueRepeatMode
import moe.ouom.neriplayer.core.player.queue.state.PlayerQueueStateStore
import moe.ouom.neriplayer.core.player.runtime.persistence.PlaybackStatePersistenceCoordinator
import moe.ouom.neriplayer.core.player.runtime.progress.PlaybackStatusOwner
import moe.ouom.neriplayer.core.player.session.AppQueueSongIdentity
import moe.ouom.neriplayer.core.player.session.PlayerQueueSessionBindings
import moe.ouom.neriplayer.core.player.state.NowPlayingStateOwner
import moe.ouom.neriplayer.core.player.state.PlaybackResumeOwner
import moe.ouom.neriplayer.data.history.PlayHistoryRepository
import moe.ouom.neriplayer.data.identity.sameIdentityAs
import moe.ouom.neriplayer.data.identity.stableKey
import moe.ouom.neriplayer.data.local.database.NeriUserDataDatabase
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistRepository
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.playback.PersistedPlaybackState
import moe.ouom.neriplayer.data.model.playback.PlaybackCommandSource
import moe.ouom.neriplayer.data.model.playback.queue.QueueInsertPlacement
import moe.ouom.neriplayer.data.model.playlist.LocalPlaylist
import moe.ouom.neriplayer.data.playlist.usage.PlaylistUsageRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.RETURNS_DEFAULTS
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 同一首歌在队列里排了几次时，换任何一处都可能让别处认错在播的是哪一份
 *
 * 这里不一个个猜，用一个很简单的模型对照真正的队列：模型里每一行都是不同的条目，不需要去认。
 * 几千步随机操作里每一步以后，歌的先后、每一份从哪里放、在播的那一行和接下来的一首都要和模型一样
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class RepeatedSongQueueModelTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun `whatever is done to a queue with several copies of songs, the right copy keeps playing and the right song follows`() {
        val online = song(7L, null)
        val downloaded = copyFrom(DOWNLOAD, online)
        assertTrue("both are the same song", online.sameIdentityAs(downloaded) && online != downloaded)

        QueueWalk(seed = 20_261_229, sources = listOf(null, DOWNLOAD)).run(count = 4_000)
    }

    /** 下载好的那一份重启后不再和在线的算同一首歌，一直是这样，所以这里的几份来自两张歌单 */
    @Test
    fun `restarting the app in between changes nothing about it`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val database = Room.inMemoryDatabaseBuilder(app, NeriUserDataDatabase::class.java).allowMainThreadQueries().build()
        try {
            QueueWalk(seed = 1_049, sources = listOf("list 1", "list 2")) { saved ->
                val store = PlaybackQueueRoomStore(database)
                store.replaceSnapshot(saved.toPersistedState())
                val loaded = preloadRestoredPlayerState(
                    app, keepLastPlaybackProgressEnabled = true, keepPlaybackModeStateEnabled = true,
                    startupStateFile = File(temporary.root, "last_playlist.json"),
                    startupPlaybackStateFile = File(temporary.root, "last_playback_state.json"),
                    createRoomStore = { store }, readLyricOverrides = { emptyList() }
                )
                requireNotNull((loaded as RestoredPlayerStatePreload.Completed).snapshot)
            }.run(count = 3_000)
        } finally {
            database.close()
        }
    }
}

private const val DOWNLOAD = "download"
private const val SONGS = 9L

private fun song(id: Long, source: String?) = copyFrom(
    source, SongItem(id, "Song $id", "Artist", "Netease", 0L, 1_000L, null, channelId = "netease", audioId = "$id")
)

private fun copyFrom(source: String?, online: SongItem): SongItem {
    if (source != DOWNLOAD) return online.copy(playlistContextId = source)
    val file = "/music/${online.id}.mp3"
    return online.copy(
        mediaUri = file, localFilePath = file, localFileName = "${online.id}.mp3", durationMs = 2_000L, sourceStableKey = online.stableKey()
    )
}

private fun SongItem.brief() = "$id ${localFilePath ?: playlistContextId ?: "online"} ${customName ?: name}"

/** 模型里的一行。[unsure]：随机播放时换过版本，或者重启后有另一份和它一模一样，说不出它原来排在哪里 */
private class Row(var song: SongItem, var unsure: Boolean = true)

private class QueueModel(var rows: List<Row>, var playing: Row) {
    var beforeShuffle: List<Row>? = null
        private set

    fun place(moving: List<Row>, placement: QueueInsertPlacement) {
        val others = rows.filter { it !in moving }
        val at = if (placement == QueueInsertPlacement.END) others.size else others.indexOf(playing) + 1
        rows = others.take(at) + moving + others.drop(at)
    }

    /** 从别处放进来的歌：没在播的那一份挪过来并换成新的版本，队列里没有就多一行 */
    fun handedIn(song: SongItem): Row {
        val copies = rows.filter { it.song.id == song.id }
        val row = copies.firstOrNull { it !== playing } ?: copies.firstOrNull() ?: return Row(song)
        row.song = song
        row.unsure = true
        return row
    }

    fun move(from: Int, to: Int) {
        rows = rows.toMutableList().apply { add(to, removeAt(from)) }
    }

    /** 删掉在播的那一行就接着放后面的一首，后面没有了就放最后一首 */
    fun remove(indices: Set<Int>) {
        val left = rows.filterIndexed { index, _ -> index !in indices }
        if (playing !in left) playing = rows.drop(rows.indexOf(playing)).firstOrNull { it in left } ?: left.last()
        rows = left
    }

    fun rename(id: Long, title: String) {
        everyRow().filter { it.song.id == id }.forEach { it.song = it.song.copy(customName = title) }
    }

    fun shuffleOn(order: List<Int>) {
        beforeShuffle = rows
        rows.forEach { it.unsure = false }
        val shuffled = listOf(playing) + order.map(rows::get)
        // 打乱后看上去和原来一样时，队列一行都不动
        if (rows.first() !== playing || shuffled.map { it.song } != rows.map { it.song }) rows = shuffled
    }

    /** 回到原来的顺序，歌有增减时留在现在的顺序。同一首歌有两份以上说不清原来在哪里时，哪份在前都行，照 [shown] 的来 */
    fun shuffleOff(shown: List<SongItem>, playingRow: Int) {
        val before = requireNotNull(beforeShuffle)
        beforeShuffle = null
        if (rows.map { it.song.id }.sorted() != before.map { it.song.id }.sorted()) return
        val known = before.map { row -> row.takeIf { it in rows && !it.unsure } }
        val left = rows.filter { it !in known }
        if (left.distinctBy { it.song.id }.size == left.size) {
            rows = before.mapIndexed { index, row -> known[index] ?: left.first { it.song.id == row.song.id } }
        } else if (shown.map { it.id } == before.map { it.song.id }) {
            follow(shown, playingRow)
        }
    }

    private fun follow(shown: List<SongItem>, playingRow: Int) {
        val left = (rows - playing).toMutableList()
        rows = shown.mapIndexed { index, song ->
            val row = if (index == playingRow) playing else left.firstOrNull { it.song == song }
            row?.also { left.remove(it) } ?: return
        }
    }

    /** 存下来的只有歌的内容，随机播放前后的两份顺序要靠它对起来 */
    fun restart() {
        if (beforeShuffle == null) return
        everyRow().groupBy { it.song.id }.values
            .filter { copies -> copies.any { it.unsure } || copies.distinctBy { it.song }.size < copies.size }
            .forEach { copies -> copies.forEach { it.unsure = true } }
    }

    private fun everyRow(): List<Row> = (rows + beforeShuffle.orEmpty()).distinct()
}

/** 同样的操作各做一遍，真正的这边走应用自己用的入口 */
private class QueueWalk(
    seed: Int,
    private val sources: List<String?>,
    private val saveAndLoad: (suspend (PlaybackStatePersistenceSnapshot) -> RestoredPlayerStateSnapshot)? = null
) {
    private val random = Random(seed)
    private val done = ArrayDeque<String>()
    private val titles = mutableMapOf<Long, String>()
    private lateinit var model: QueueModel

    private val steps = listOfNotNull(
        ::playNext, ::addToEnd, ::placeRow, ::placeRow, ::moveRow, ::moveRow, ::removeRows, ::addMany, ::rename,
        ::toggleShuffle, ::toggleShuffle, ::skip, ::skip, ::tapRow, ::restart.takeIf { saveAndLoad != null }
    )

    fun run(count: Int) {
        startPlaylist()
        assertSameAsModel()
        repeat(count) {
            nextStep()()
            assertSameAsModel()
        }
    }

    /** 从别处加歌不会多出一份，删着删着就没有重复的歌了，隔一阵换一张有重复歌的歌单 */
    private fun nextStep(): () -> Unit = when {
        model.rows.size > 25 -> ::removeRows
        model.rows.size < 5 || random.nextInt(40) == 0 -> ::startPlaylist
        else -> steps.random(random)
    }

    private fun assertSameAsModel() {
        val shown = queue.snapshot()
        val at = "after\n" + done.joinToString("\n") + "\n"
        assertEquals("$at the songs in the queue", model.rows.map { it.song.brief() }, shown.playlist.map { it.brief() })
        assertEquals("$at everything else about them", model.rows.map { it.song }, shown.playlist)
        assertEquals("$at the row that plays", model.rows.indexOf(model.playing), shown.currentIndex)
        assertEquals("$at the song that plays", model.playing.song.id, nowPlaying.currentSong.value?.id)
        val next = PlayerQueueNavigationOwner.nextStep(shown.playlist.size, shown.currentIndex, QueueRepeatMode.OFF, force = false)
        val expected = model.rows.getOrNull(model.rows.indexOf(model.playing) + 1)
        assertEquals("$at the song that follows by itself", expected?.song, next?.let { shown.playlist[it.index] })
    }

    private fun note(step: String) {
        done += step
        if (done.size > 20) done.removeFirst()
    }

    private fun anyRow() = random.nextInt(model.rows.size)

    private fun anyPlacement() = QueueInsertPlacement.entries.random(random)

    /** 歌名改过以后，别处的这首歌也是新的名字 */
    private fun fromLibrary(songs: Long = SONGS): SongItem =
        song(1L + random.nextLong(songs), sources.random(random)).let { it.copy(customName = titles[it.id]) }

    private fun startPlaylist() {
        val songs = List(random.nextInt(6, 13)) { fromLibrary(songs = SONGS - 3L) }
        val first = random.nextInt(songs.size)
        note("start at $first: ${songs.map { it.brief() }}")
        var order: List<Int>? = null
        bindings.startPlaylist(songs, first, PlaybackCommandSource.LOCAL) { it.shuffle(random); order = it.toList() }
        select(queue.snapshot().currentIndex)

        val rows = songs.map { Row(it) }
        model = QueueModel(rows, rows[first])
        order?.let(model::shuffleOn)
    }

    private fun playNext() {
        val song = fromLibrary()
        note("play next: ${song.brief()}")
        commands.addToQueueNextImpl(song)
        val row = model.handedIn(song)
        // 队列里只有在播的这一份时，它已经在最该在的地方
        if (row !== model.playing) model.place(listOf(row), QueueInsertPlacement.NEXT)
    }

    private fun addToEnd() {
        val song = fromLibrary()
        note("add to the end: ${song.brief()}")
        commands.addToQueueEndImpl(song)
        model.place(listOf(model.handedIn(song)), QueueInsertPlacement.END)
    }

    private fun placeRow() {
        val row = anyRow()
        val placement = anyPlacement()
        note("row $row to $placement")
        commands.placeQueueItemImpl(row, queue.snapshot().playlist[row], placement)
        if (model.rows[row] !== model.playing) model.place(listOf(model.rows[row]), placement)
    }

    private fun moveRow() {
        val from = anyRow()
        val to = anyRow()
        note("drag row $from to $to")
        commands.moveQueueItemImpl(from, to)
        model.move(from, to)
    }

    private fun removeRows() {
        val rows = model.rows.indices.shuffled(random).take(random.nextInt(1, 4)).toSet()
        note("remove rows $rows")
        commands.removeQueueItemsImpl(rows)
        model.remove(rows)
    }

    private fun addMany() {
        val songs = List(random.nextInt(2, 7)) { fromLibrary() }
        val placement = anyPlacement()
        note("add ${songs.map { it.brief() }} to $placement")
        commands.addAllToQueueImpl(songs, placement) {}
        val added = songs.distinctBy { it.id }.filter { it.id != model.playing.song.id }
        model.place(added.map(model::handedIn), placement)
    }

    private fun rename() {
        val song = queue.snapshot().playlist[anyRow()]
        val title = "Title ${random.nextInt(1_000)}"
        note("rename ${song.brief()} to $title")
        runBlocking { publication.updateSongInAllPlaces(song, song.copy(customName = title), triggerSync = true) }
        titles[song.id] = title
        model.rename(song.id, title)
    }

    private fun toggleShuffle() {
        val on = model.beforeShuffle == null
        note("shuffle ${if (on) "on" else "off"}")
        var order = emptyList<Int>()
        queue.setLocalShuffle(on, nowPlaying.currentSong.value) { it.shuffle(random); order = it.toList() }
        val shown = queue.snapshot()
        nowPlaying.publishCurrentSong(shown.playlist[shown.currentIndex])
        if (on) model.shuffleOn(order) else model.shuffleOff(shown.playlist, shown.currentIndex)
    }

    private fun skip() {
        val shown = queue.snapshot()
        val next = PlayerQueueNavigationOwner.nextStep(shown.playlist.size, shown.currentIndex, QueueRepeatMode.ALL, force = false)
        note("next song: row ${next?.index}")
        select(requireNotNull(next).index)
        model.playing = model.rows[(model.rows.indexOf(model.playing) + 1) % model.rows.size]
    }

    private fun tapRow() {
        val row = anyRow()
        note("tap row $row")
        select(row)
        model.playing = model.rows[row]
    }

    private fun restart() {
        note("restart")
        val saved = PlaybackStatePersistenceSnapshot(
            queue.sessionSnapshot(), PersistedPlaybackState(queue.snapshot().currentIndex), keepShuffleMode = true
        )
        val loaded = runBlocking { requireNotNull(saveAndLoad)(saved) }
        bindings.prepareForNewEngine()
        bindings.restore(loaded)
        nowPlaying.publishCurrentSong(loaded.playlist[loaded.currentIndex])
        model.restart()
    }

    private fun select(row: Int) {
        queue.select(row)
        nowPlaying.publishCurrentSong(queue.snapshot().playlist[row])
    }

    private inline fun <reified T : Any> replaced(): T = mock(T::class.java)

    private val exoPlayer = replaced<ExoPlayer>()
    private val engine = replaced<PlayerEngineHandles>().also {
        `when`(it.initialized).thenReturn(true)
        `when`(it.player).thenReturn(exoPlayer)
    }
    private val nowPlaying = NowPlayingStateOwner()
    private val queue = PlayerQueueStateStore(AppQueueSongIdentity)
    private val bindings = PlayerQueueSessionBindings(queue)
    private val status = PlaybackStatusOwner()
    private val resume = replaced<PlaybackResumeOwner>()
    private val attempt = replaced<PlaybackAttemptOwner>()
    private val heartbeat = replaced<PlaybackHeartbeat>()

    /** 平时不写盘，只有 [restart] 存一次 */
    private val persistence = PlayerStatePersistence(
        engine = engine, runtimeSession = replaced(), nowPlaying = nowPlaying, queueStore = queue,
        queueSessionBindings = bindings, playbackStatus = status, playbackResume = resume, playbackAttempt = attempt,
        currentMedia = replaced(), playerPreferences = replaced(), listenTogetherGate = replaced(),
        statePersistClock = replaced(), statePersistenceWriter = replaced(),
        statePersistenceCoordinator = PlaybackStatePersistenceCoordinator<PlaybackStatePersistenceSnapshot>().apply { close() },
        heartbeat = heartbeat, listenTogetherStreams = replaced(), downloads = { replaced() }, gson = Gson(), port = replaced()
    ).apply { replaceScheduleForTest { _, _, _ -> } }

    private val commands = PlaybackQueueCommands(
        engine = engine, nowPlaying = nowPlaying, queueStore = queue, queueEdits = PlayerQueueEditOwner(AppQueueSongIdentity),
        playbackStatus = status, playbackResume = resume, playbackAttempt = attempt, heartbeat = heartbeat,
        persistence = persistence, genericUrlPrefetch = replaced(),
        port = mock(PlaybackQueueCommandsPort::class.java) { call ->
            when (call.method.name) {
                "updateCurrentQueue" -> queue.update(call.getArgument(1))
                "isTransportActiveWithoutInitialization" -> true
                "playAtIndex" -> null.also { select(call.getArgument(0)) }
                else -> RETURNS_DEFAULTS.answer(call)
            }
        }
    )

    private val playlists = mock(LocalPlaylistRepository::class.java) { call ->
        if (call.method.name == "getPlaylists") MutableStateFlow(emptyList<LocalPlaylist>()) else RETURNS_DEFAULTS.answer(call)
    }
    private val downloads = replaced<PlayerDownloadAccess>()
    private val history = replaced<PlayHistoryRepository>()
    private val usage = replaced<PlaylistUsageRepository>()
    private val repositories = replaced<PlayerRepositoryDependencies>().also {
        `when`(it.playHistoryRepo).thenReturn(history)
        `when`(it.playlistUsageRepo).thenReturn(usage)
    }
    private val publication = SongMetadataPublication(
        runtimeSession = replaced(), nowPlaying = nowPlaying, queueStore = queue, playbackAttempt = attempt,
        listenTogetherGate = replaced(), persistence = persistence, mutations = SongMetadataMutations(),
        localRepo = { playlists }, downloads = { downloads }, repositories = { repositories },
        port = mock(SongMetadataPublicationPort::class.java) { call ->
            when (call.method.name) {
                "isCurrentSong" -> nowPlaying.currentSong.value?.sameIdentityAs(call.getArgument(0)) == true
                "setCurrentSongForPlayback" -> null.also { nowPlaying.publishCurrentSong(call.getArgument(0)) }
                else -> RETURNS_DEFAULTS.answer(call)
            }
        }
    )
}
