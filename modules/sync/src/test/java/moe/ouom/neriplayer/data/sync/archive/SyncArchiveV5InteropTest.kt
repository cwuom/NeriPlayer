package moe.ouom.neriplayer.data.sync.archive

import java.io.File
import kotlinx.coroutines.runBlocking
import moe.ouom.neriplayer.data.model.sync.SyncData
import moe.ouom.neriplayer.data.model.sync.SyncPlaylist
import moe.ouom.neriplayer.data.model.sync.SyncRecentPlay
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.model.sync.SyncTrackStat
import moe.ouom.neriplayer.data.sync.merge.song.SyncSongLyricMergePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 两端各自写出同一份数据，互相读取后内容必须一致；桌面端仓库保存同名样本 */
class SyncArchiveV5InteropTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun song(index: Int): SyncSong {
        val lyric = (1..8).joinToString("\n") { "[00:0$it.${index + 10}]第 $index 首第 $it 句 😀" }
        return SyncSong(id = index.toLong(), name = "歌曲$index", artist = "歌手", album = "netease", matchedLyric = lyric,
            matchedTranslatedLyric = if (index % 3 == 0) "" else "translation $index", originalLyric = lyric,
            matchedLyricSource = "CLOUD_MUSIC", matchedSongId = "$index", lyricSyncRevision = 100L + index, lyricSyncEdited = true)
    }
    private val songs = (1..30).map(::song)
    private val legacy = listOf(
        SyncSong(id = 1, album = "netease", matchedLyric = songs[0].matchedLyric, originalLyric = "另一份旧原词"),
        SyncSong(id = 77, album = "bilibili|1", channelId = "bilibili", audioId = "BV1", subAudioId = "2",
            originalLyric = "只有原词", originalRomanizedLyric = ""))
    private val input = SyncData(deviceId = "fixture", deviceName = "fixture", lastModified = 1_700_000_000_000,
        playlists = listOf(SyncPlaylist(id = 7, name = "歌单", songs = songs, createdAt = 1, modifiedAt = 2)),
        recentPlays = listOf(SyncRecentPlay(songId = 1, song = songs[0], playedAt = 9, deviceId = "fixture")),
        playbackStats = listOf(SyncTrackStat(identityKey = "track-1", id = 1, playCount = 3, totalListenMs = 90_000)))

    /** 在上一份归档之上删两首、加一首、改名、多听一次，其余记录应当全部来自基线 */
    private val edited = input.copy(
        playlists = input.playlists.map { it.copy(name = "歌单改名", songs = it.songs.drop(2) + song(31), modifiedAt = 3) },
        playbackStats = input.playbackStats.map { it.copy(playCount = 4) })

    @Test fun theDesktopArchiveRestoresTheSameLibraryAndLegacySource() = runBlocking {
        verify(desktop("v5-desktop"), input)
        verify(desktop("v5-desktop-patched"), edited)
    }

    /** 旧来源已经并入过的设备再次发布时，两端的编码逐字节一致，不会互相重写 */
    @Test fun republishingTheDesktopArchiveUploadsNothing() = runBlocking {
        val recovered = object : SyncLegacyLyricRecovery {
            override fun isCompleted(sourceHash: String) = true
            override fun recover(sourceHash: String, data: SyncData) = error("already recovered")
        }
        for (fixture in listOf("v5-desktop", "v5-desktop-patched")) {
            val files = desktop(fixture)
            val repository = SyncArchiveRepository(temporary.newFolder(), recovered)
            repository.open(files).use { dataset ->
                repository.prepareExpanded(dataset).use { assertEquals(files.keys - SyncArchiveRepository.MANIFEST_FILE_NAME, it.paths) }
            }
        }
    }

    @Test fun theAndroidArchiveFollowsTheSameContract() = runBlocking {
        val writer = SyncArchiveRepository(temporary.newFolder())
        writer.captureLegacyLyrics(SyncData(lyricOverrides = legacy))
        val files = writer.export(input)
        verify(files, input)
        writer.open(files).close()
        val patched = writer.export(edited)
        assertTrue(patched.keys.count { it !in files } <= 3)
        verify(patched, edited)
        val destination = System.getenv("NERI_CODEC_FIXTURE_DIR") ?: return@runBlocking
        for ((name, content) in listOf("v5-android" to files, "v5-android-patched" to patched)) {
            val directory = File(destination, name).apply { deleteRecursively(); mkdirs() }
            content.forEach { (path, bytes) -> File(directory, path).writeBytes(bytes) }
        }
    }

    private fun desktop(name: String): Map<String, ByteArray> {
        val fixture = File(checkNotNull(javaClass.getResource("/sync/$name")) { "missing desktop fixture" }.toURI())
        return fixture.listFiles().orEmpty().associate { it.name to it.readBytes() }
    }

    private suspend fun SyncArchiveRepository.open(files: Map<String, ByteArray>) =
        readDataset(files.getValue(SyncArchiveRepository.MANIFEST_FILE_NAME), playbackDatasets, { it }, { it }) {
            Result.success(files.getValue(it))
        }.getOrThrow()

    private suspend fun SyncArchiveRepository.export(data: SyncData): Map<String, ByteArray> =
        playbackDatasets.fromLegacy(data).use { dataset ->
            prepareExpanded(dataset).use { prepared ->
                prepared.objects.associate { it.path to it.content } + (SyncArchiveRepository.MANIFEST_FILE_NAME to prepared.content)
            }
        }

    private suspend fun verify(files: Map<String, ByteArray>, source: SyncData) {
        val manifest = files.getValue(SyncArchiveRepository.MANIFEST_FILE_NAME)
        assertEquals(5, SyncArchiveRepository.protocolVersion(manifest))
        var ledger = emptyList<SyncSong>()
        val recovery = object : SyncLegacyLyricRecovery {
            override fun isCompleted(sourceHash: String) = false
            override fun recover(sourceHash: String, data: SyncData) { ledger = data.lyricOverrides }
        }
        val restored = SyncArchiveRepository(temporary.newFolder(), recovery).read(manifest) {
            Result.success(files.getValue(it))
        }.getOrThrow()
        val expected = SyncSongLyricMergePolicy.converge(source.copy(
            lyricOverrides = legacy.map { SyncSongLyricMergePolicy.prepareLegacy(it) }))
        assertEquals(expected.playlists, restored.playlists)
        assertEquals(expected.recentPlays, restored.recentPlays)
        assertEquals(expected.playbackStats, restored.playbackStats)
        assertEquals(expected.lyricOverrides, restored.lyricOverrides)
        assertEquals(legacy.toSet(), ledger.toSet())
        assertTrue(restored.lyricOverrides.any { it.id == 77L })
    }
}
