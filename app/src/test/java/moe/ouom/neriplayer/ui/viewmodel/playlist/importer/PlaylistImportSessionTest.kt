package moe.ouom.neriplayer.ui.viewmodel.playlist.importer

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.lyrics.matching.EditableLyricMatchSource
import moe.ouom.neriplayer.platform.bilibili.playback.resolver.buildBiliSongAlbum
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportEntry
import moe.ouom.neriplayer.platform.playlistimport.PlaylistImportReading
import moe.ouom.neriplayer.platform.playlistimport.enrich.ImportTrackLyrics
import moe.ouom.neriplayer.platform.playlistimport.enrich.ImportTrackMetadata
import moe.ouom.neriplayer.platform.playlistimport.link.PlaylistImportLink
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchCandidate
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchResult
import moe.ouom.neriplayer.platform.playlistimport.match.ImportMatchSource
import moe.ouom.neriplayer.platform.playlistimport.source.RemoteImportPlaylist
import moe.ouom.neriplayer.platform.playlistimport.text.MAX_PLAYLIST_IMPORT_ENTRIES
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlaylistImportSessionTest {
    private var sessionScope: CoroutineScope? = null

    @After
    fun tearDown() {
        sessionScope?.cancel()
    }

    @Test
    fun `typing parses the text and suggests no name for plain lists`() = runTest {
        val session = session(FakePorts())

        session.setText("晴天 - 周杰伦\n海阔天空 - Beyond")
        assertTrue(session.state.value.parsing)
        advanceUntilIdle()

        val state = session.state.value
        assertFalse(state.parsing)
        assertEquals(2, state.draft.entries.size)
        assertTrue(state.canStart)
    }

    @Test
    fun `confident matches are ticked and uncertain ones wait for the user`() = runTest {
        val ports = FakePorts(
            scores = mapOf("晴天" to candidate(1, "晴天", 96), "夜曲" to candidate(2, "夜曲", 58, ImportMatchSource.BILIBILI))
        )
        val session = session(ports)

        session.setText("晴天 - 周杰伦\n夜曲 - 周杰伦\n不存在的歌 - 谁")
        advanceUntilIdle()
        session.startMatching()
        advanceUntilIdle()

        val state = session.state.value
        assertEquals(PlaylistImportStage.REVIEW, state.stage)
        assertEquals(
            listOf(PlaylistImportRowStatus.MATCHED, PlaylistImportRowStatus.UNCERTAIN, PlaylistImportRowStatus.UNMATCHED),
            state.rows.map { it.status }
        )
        assertEquals(listOf(true, false, false), state.rows.map { it.willImport })
        val summary = summarizeImportRows(state.rows)
        assertEquals(1, summary.neteaseFound)
        assertEquals(1, summary.bilibiliFound)
        assertEquals(1, summary.selected)
    }

    @Test
    fun `rows can be filtered by the source they ended up on`() = runTest {
        val ports = FakePorts(
            scores = mapOf("晴天" to candidate(1, "晴天", 96), "夜曲" to candidate(2, "夜曲", 90, ImportMatchSource.BILIBILI))
        )
        val session = session(ports)
        session.setText("晴天 - 周杰伦\n夜曲 - 周杰伦\n不存在的歌 - 谁")
        advanceUntilIdle()
        session.startMatching()
        advanceUntilIdle()

        fun titles(filter: PlaylistImportFilter) =
            session.state.value.rows.filter { it.matches(filter) }.map { it.entry.title }
        assertEquals(listOf("晴天"), titles(PlaylistImportFilter.NETEASE))
        assertEquals(listOf("夜曲"), titles(PlaylistImportFilter.BILIBILI))
        assertEquals(listOf("不存在的歌"), titles(PlaylistImportFilter.UNMATCHED))

        // 批量勾选只作用于筛选出来的歌
        session.setFilter(PlaylistImportFilter.BILIBILI)
        session.setAllIncluded(false)
        assertEquals(listOf(true, false, false), session.state.value.rows.map { it.included })
    }

    @Test
    fun `import writes the ticked songs with cover and lyrics`() = runTest {
        val ports = FakePorts(
            scores = mapOf("晴天" to candidate(1, "晴天", 96), "夜曲" to candidate(2, "【4K】夜曲 现场", 80, ImportMatchSource.BILIBILI)),
            metadata = ImportTrackMetadata("夜曲", "周杰伦", "https://example.test/cover.jpg", "mid"),
            lyrics = ImportTrackLyrics("[00:01.00]夜曲", null, EditableLyricMatchSource.KUGOU, "hash")
        )
        val session = session(ports)

        session.setText("晴天 - 周杰伦\n夜曲 - 周杰伦")
        advanceUntilIdle()
        session.startMatching()
        advanceUntilIdle()
        session.setPlaylistName("  周杰伦精选  ")
        session.confirmImport()
        advanceUntilIdle()

        val state = session.state.value
        assertEquals(PlaylistImportStage.DONE, state.stage)
        val result = requireNotNull(state.result)
        assertEquals("周杰伦精选", result.playlistName)
        assertFalse(result.appended)
        assertEquals(2, result.addedCount)
        assertEquals(1, result.neteaseCount)
        assertEquals(1, result.bilibiliCount)
        assertEquals(1, result.lyricCount)
        val saved = ports.created.single().second
        val bili = saved.single { !it.isNeteaseSource() }
        assertEquals("夜曲", bili.customName)
        assertEquals("https://example.test/cover.jpg", bili.customCoverUrl)
        assertEquals("[00:01.00]夜曲", bili.matchedLyric)
    }

    @Test
    fun `an existing playlist with the same name is appended to`() = runTest {
        val ports = FakePorts(scores = mapOf("晴天" to candidate(1, "晴天", 96)), existing = mapOf("旧歌单" to 42L))
        val session = session(ports)

        session.setText("晴天 - 周杰伦")
        advanceUntilIdle()
        session.startMatching()
        advanceUntilIdle()
        session.setPlaylistName("旧歌单")
        assertTrue(session.state.value.appendsToExisting)
        session.confirmImport()
        advanceUntilIdle()

        val result = requireNotNull(session.state.value.result)
        assertTrue(result.appended)
        assertEquals(42L, result.playlistId)
        assertTrue(ports.created.isEmpty())
        assertEquals(listOf(42L), ports.appended.map { it.first })
    }

    @Test
    fun `reserved names and empty selections are refused`() = runTest {
        val ports = FakePorts(scores = mapOf("晴天" to candidate(1, "晴天", 96)), reserved = setOf("我喜欢的音乐"))
        val session = session(ports)
        val notices = mutableListOf<PlaylistImportNotice>()
        collectNotices(session, notices)
        runCurrent()

        session.setText("晴天 - 周杰伦")
        advanceUntilIdle()
        session.startMatching()
        advanceUntilIdle()
        session.setPlaylistName("我喜欢的音乐")
        session.confirmImport()
        session.setPlaylistName("可以用的名字")
        session.setAllIncluded(false)
        session.confirmImport()
        advanceUntilIdle()

        assertEquals(PlaylistImportStage.REVIEW, session.state.value.stage)
        assertEquals(listOf(PlaylistImportNotice.NAME_RESERVED, PlaylistImportNotice.NOTHING_SELECTED), notices)
        assertTrue(ports.created.isEmpty())
    }

    @Test
    fun `links are expanded and failures are reported without losing the rest`() = runTest {
        val ports = FakePorts(
            scores = mapOf("晴天" to candidate(1, "晴天", 96), "稻香" to candidate(3, "稻香", 93)),
            remote = mapOf(
                PlaylistImportLink.NeteasePlaylist(123L) to RemoteImportPlaylist(
                    name = "链接里的歌单",
                    entries = listOf(PlaylistImportEntry("稻香", "周杰伦")),
                    declaredCount = 3
                )
            )
        )
        val session = session(ports)

        session.setText("晴天 - 周杰伦\nhttps://music.163.com/playlist?id=123\nhttps://music.163.com/playlist?id=999")
        advanceUntilIdle()
        session.startMatching()
        advanceUntilIdle()

        val state = session.state.value
        assertEquals(PlaylistImportStage.REVIEW, state.stage)
        assertEquals(listOf("晴天", "稻香"), state.rows.map { it.entry.title })
        assertEquals(1, state.failedLinkCount)
        assertEquals(2, state.missingRemoteCount)
        assertEquals("链接里的歌单", state.playlistName)
    }

    @Test
    fun `songs that fall off the cap after expanding a link are counted`() = runTest {
        val remoteEntries = (1..MAX_PLAYLIST_IMPORT_ENTRIES + 3).map { PlaylistImportEntry("歌曲$it", "歌手") }
        val ports = FakePorts(
            remote = mapOf(PlaylistImportLink.NeteasePlaylist(123L) to RemoteImportPlaylist("大歌单", remoteEntries))
        )
        val session = session(ports)

        session.setText("晴天 - 周杰伦\nhttps://music.163.com/playlist?id=123")
        advanceUntilIdle()
        session.startMatching()
        advanceUntilIdle()

        val state = session.state.value
        assertEquals(MAX_PLAYLIST_IMPORT_ENTRIES, state.rows.size)
        // 平台给全了，缺的 4 首是被上限挤掉的
        assertEquals(0, state.missingRemoteCount)
        assertEquals(4, state.truncatedLinkCount)

        session.backToInput()
        assertEquals(0, session.state.value.truncatedLinkCount)
    }

    @Test
    fun `choosing another candidate re-ticks the row and skipping unticks it`() = runTest {
        val first = candidate(1, "晴天", 96)
        val second = candidate(9, "晴天 (Live)", 74, ImportMatchSource.BILIBILI)
        val session = session(FakePorts(scores = mapOf("晴天" to first), extraCandidates = listOf(second)))

        session.setText("晴天 - 周杰伦")
        advanceUntilIdle()
        session.startMatching()
        advanceUntilIdle()
        session.selectCandidate(0, null)
        assertFalse(session.state.value.rows.single().willImport)
        session.selectCandidate(0, second.key)
        advanceUntilIdle()

        val row = session.state.value.rows.single()
        assertTrue(row.willImport)
        assertEquals(second.key, row.selected?.key)
    }

    @Test
    fun `stopping midway keeps finished rows and marks the rest unmatched`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val ports = FakePorts(scores = mapOf("晴天" to candidate(1, "晴天", 96)), pauseAfterFirst = gate)
        val session = session(ports)

        session.setText("晴天 - 周杰伦\n夜曲 - 周杰伦")
        advanceUntilIdle()
        session.startMatching()
        advanceUntilIdle()
        assertEquals(PlaylistImportStage.MATCHING, session.state.value.stage)
        session.stopMatching()
        advanceUntilIdle()

        val state = session.state.value
        assertEquals(PlaylistImportStage.REVIEW, state.stage)
        assertEquals(
            listOf(PlaylistImportRowStatus.MATCHED, PlaylistImportRowStatus.UNMATCHED),
            state.rows.map { it.status }
        )
    }

    @Test
    fun `a failed save returns to review with a notice`() = runTest {
        val ports = FakePorts(scores = mapOf("晴天" to candidate(1, "晴天", 96)), failSave = true)
        val session = session(ports)
        val notices = mutableListOf<PlaylistImportNotice>()
        collectNotices(session, notices)
        runCurrent()

        session.setText("晴天 - 周杰伦")
        advanceUntilIdle()
        session.startMatching()
        advanceUntilIdle()
        session.confirmImport()
        advanceUntilIdle()

        assertEquals(PlaylistImportStage.REVIEW, session.state.value.stage)
        assertNull(session.state.value.result)
        assertEquals(listOf(PlaylistImportNotice.SAVE_FAILED), notices)
    }

    @Test
    fun `starting matches the text on screen even while it is still being parsed`() = runTest {
        val ports = FakePorts(scores = mapOf("夜曲" to candidate(2, "夜曲", 96)))
        val session = session(ports)

        session.setText("晴天 - 周杰伦")
        advanceUntilIdle()
        // 刚改完、防抖还没到就点了开始：要匹配的是现在这段，不是上一次解析出来的
        session.setText("夜曲 - 周杰伦")
        session.startMatching()
        advanceUntilIdle()

        assertEquals(listOf("夜曲"), session.state.value.rows.map { it.entry.title })
        assertEquals(PlaylistImportStage.REVIEW, session.state.value.stage)
    }

    @Test
    fun `editing the text right after pressing start calls the start off`() = runTest {
        val ports = FakePorts(scores = mapOf("晴天" to candidate(1, "晴天", 96)))
        val session = session(ports)

        session.setText("晴天 - 周杰伦")
        advanceUntilIdle()
        session.startMatching()
        session.setText("")
        advanceUntilIdle()

        assertEquals(PlaylistImportStage.INPUT, session.state.value.stage)
        assertEquals(0, ports.matchCalls)
        assertTrue(session.state.value.draft.isEmpty)
    }

    @Test
    fun `the write cannot be cancelled once it has started`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val ports = FakePorts(scores = mapOf("晴天" to candidate(1, "晴天", 96)), saveGate = gate)
        val session = session(ports)

        session.setText("晴天 - 周杰伦")
        advanceUntilIdle()
        session.startMatching()
        advanceUntilIdle()
        session.confirmImport()
        advanceUntilIdle()
        assertTrue(session.state.value.committing)

        session.cancelImport()
        session.backToInput()
        assertEquals(PlaylistImportStage.IMPORTING, session.state.value.stage)

        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(PlaylistImportStage.DONE, session.state.value.stage)
        assertFalse(session.state.value.committing)
        assertEquals(1, ports.created.size)
    }

    @Test
    fun `lyrics count only for songs that were really added and the saved name is reported`() = runTest {
        val scores = mapOf(
            "晴天" to candidate(1, "晴天", 96),
            "夜曲" to candidate(2, "夜曲 现场", 80, ImportMatchSource.BILIBILI)
        )
        val lyrics = ImportTrackLyrics("[00:01.00]夜曲", null, EditableLyricMatchSource.KUGOU, "hash")
        val appending = FakePorts(scores, lyrics = lyrics, existing = mapOf("旧歌单" to 42L), alreadyThere = setOf(2L))
        val session = session(appending)

        session.setText("晴天 - 周杰伦\n夜曲 - 周杰伦")
        advanceUntilIdle()
        session.startMatching()
        advanceUntilIdle()
        session.setPlaylistName("旧歌单")
        session.confirmImport()
        advanceUntilIdle()

        val appended = requireNotNull(session.state.value.result)
        assertEquals(1, appended.addedCount)
        assertEquals(1, appended.skippedCount)
        assertEquals(1, appended.neteaseCount)
        assertEquals(0, appended.bilibiliCount)
        // 带歌词的那首歌单里本来就有，没被改动
        assertEquals(0, appended.lyricCount)

        session.reset()
        val renaming = FakePorts(scores, savedName = "精选 (2)")
        val second = PlaylistImportSession(
            requireNotNull(sessionScope),
            renaming,
            workDispatcher = StandardTestDispatcher(testScheduler),
            parseDebounceMs = 10L
        )
        second.setText("晴天 - 周杰伦")
        advanceUntilIdle()
        second.startMatching()
        advanceUntilIdle()
        second.setPlaylistName("精选")
        second.confirmImport()
        advanceUntilIdle()
        assertEquals("精选 (2)", second.state.value.result?.playlistName)
    }

    @Test
    fun `the same overflowing song behind two links is counted once`() = runTest {
        fun link(id: Long) = PlaylistImportLink.NeteasePlaylist(id)
        fun song(id: Long) = PlaylistImportEntry("歌曲$id", "歌手", neteaseSongId = id)
        val ports = FakePorts(
            remote = mapOf(
                link(1) to RemoteImportPlaylist("满的", (1L..MAX_PLAYLIST_IMPORT_ENTRIES).map(::song)),
                link(2) to RemoteImportPlaylist("多一首", listOf(song(MAX_PLAYLIST_IMPORT_ENTRIES + 1L))),
                link(3) to RemoteImportPlaylist("还是那首", listOf(song(MAX_PLAYLIST_IMPORT_ENTRIES + 1L)))
            )
        )
        val session = session(ports)

        session.setText((1..3).joinToString("\n") { "https://music.163.com/playlist?id=$it" })
        advanceUntilIdle()
        session.startMatching()
        advanceUntilIdle()

        assertEquals(MAX_PLAYLIST_IMPORT_ENTRIES, session.state.value.rows.size)
        assertEquals(1, session.state.value.truncatedLinkCount)
    }

    @Test
    fun `a first line taken as the playlist name can be turned back into a song`() = runTest {
        val session = session(FakePorts())

        session.setText("Imagine\nYellow - Coldplay\nFix You - Coldplay")
        advanceUntilIdle()
        assertEquals("Imagine", session.state.value.draft.leadingTitle)
        assertEquals("Imagine", session.state.value.playlistName)
        assertEquals(2, session.state.value.draft.entries.size)

        session.setFirstLineIsSong(true)
        advanceUntilIdle()
        assertNull(session.state.value.draft.leadingTitle)
        assertEquals("", session.state.value.playlistName)
        assertEquals(listOf("Imagine", "Yellow", "Fix You"), session.state.value.draft.entries.map { it.title })

        // 换了一段文本，上一段的改判不带过来
        session.setText("我的收藏\n晴天 - 周杰伦\n稻香 - 周杰伦")
        advanceUntilIdle()
        assertFalse(session.state.value.firstLineIsSong)
        assertEquals("我的收藏", session.state.value.draft.name)
    }

    /** backgroundScope 里的协程不会被 advanceUntilIdle 推进，所以会话用一个单独的作用域 */
    private fun TestScope.session(ports: FakePorts): PlaylistImportSession {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        sessionScope = scope
        return PlaylistImportSession(scope, ports, workDispatcher = dispatcher, parseDebounceMs = 10L)
    }

    private fun collectNotices(session: PlaylistImportSession, into: MutableList<PlaylistImportNotice>) {
        requireNotNull(sessionScope).launch { session.notices.collect { into += it } }
    }
}

private fun candidate(
    id: Long,
    name: String,
    score: Int,
    source: ImportMatchSource = ImportMatchSource.NETEASE
): ImportMatchCandidate {
    val bili = source == ImportMatchSource.BILIBILI
    return ImportMatchCandidate(
        song = SongItem(
            id = id,
            name = name,
            artist = if (bili) "某个UP主" else "周杰伦",
            album = if (bili) buildBiliSongAlbum(cid = id, bvid = "BV1xx411c7m$id") else "专辑",
            albumId = 0L,
            durationMs = 240_000L,
            coverUrl = if (bili) "https://example.test/frame.jpg" else "https://example.test/album.jpg",
            channelId = if (bili) "bilibili" else "netease"
        ),
        source = source,
        score = score,
        reading = PlaylistImportReading(name, "周杰伦")
    )
}

/** 按歌名查表给出匹配结果的假依赖，歌单写入只记录调用 */
private class FakePorts(
    private val scores: Map<String, ImportMatchCandidate> = emptyMap(),
    private val extraCandidates: List<ImportMatchCandidate> = emptyList(),
    private val metadata: ImportTrackMetadata? = null,
    private val lyrics: ImportTrackLyrics? = null,
    private val remote: Map<PlaylistImportLink, RemoteImportPlaylist> = emptyMap(),
    private val existing: Map<String, Long> = emptyMap(),
    private val reserved: Set<String> = emptySet(),
    private val pauseAfterFirst: CompletableDeferred<Unit>? = null,
    private val failSave: Boolean = false,
    /** 写入卡在这里，用来观察「正在写入」的中间状态 */
    private val saveGate: CompletableDeferred<Unit>? = null,
    /** 追加时歌单里已经有的歌 */
    private val alreadyThere: Set<Long> = emptySet(),
    /** 仓库因为撞名实际用的名字 */
    private val savedName: String? = null
) : PlaylistImportPorts {
    val created = mutableListOf<Pair<String, List<SongItem>>>()
    val appended = mutableListOf<Pair<Long, List<SongItem>>>()
    var matchCalls = 0

    override val maxPlaylistNameLength: Int = 40

    override suspend fun resolveLink(link: PlaylistImportLink): RemoteImportPlaylist =
        remote[link] ?: throw IOException("unreachable")

    override suspend fun match(
        entries: List<PlaylistImportEntry>,
        onResult: suspend (index: Int, result: ImportMatchResult) -> Unit
    ) {
        matchCalls++
        entries.forEachIndexed { index, entry ->
            if (index == 1) pauseAfterFirst?.await()
            val best = scores[entry.title]
            onResult(index, ImportMatchResult(entry, best, listOfNotNull(best) + if (best == null) emptyList() else extraCandidates))
        }
    }

    override suspend fun findMetadata(entry: PlaylistImportEntry, candidate: ImportMatchCandidate): ImportTrackMetadata? =
        metadata.takeIf { candidate.source == ImportMatchSource.BILIBILI }

    override suspend fun findLyrics(
        entry: PlaylistImportEntry,
        candidate: ImportMatchCandidate,
        metadata: ImportTrackMetadata?
    ): ImportTrackLyrics? = lyrics.takeIf { candidate.source == ImportMatchSource.BILIBILI }

    override fun defaultPlaylistName(): String = "导入的歌单"

    override fun isReservedPlaylistName(name: String): Boolean = name in reserved

    override fun findPlaylistIdByName(name: String): Long? = existing[name]

    override suspend fun savePlaylist(name: String, songs: List<SongItem>): PlaylistImportSaveOutcome {
        saveGate?.await()
        if (failSave) throw IOException("disk full")
        val existingId = existing[name]
        if (existingId != null) {
            appended += existingId to songs
            return PlaylistImportSaveOutcome(existingId, name, appended = true, songs.filterNot { it.id in alreadyThere })
        }
        created += name to songs
        return PlaylistImportSaveOutcome(7L, savedName ?: name, appended = false, songs)
    }
}
