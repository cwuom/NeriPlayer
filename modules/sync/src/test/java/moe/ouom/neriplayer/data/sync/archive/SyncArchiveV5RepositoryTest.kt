@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package moe.ouom.neriplayer.data.sync.archive

import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToByteArray
import kotlinx.serialization.protobuf.ProtoBuf
import moe.ouom.neriplayer.data.model.sync.SyncData
import moe.ouom.neriplayer.data.model.sync.SyncPlaybackHourTotal
import moe.ouom.neriplayer.data.model.sync.SyncPlaybackStatBucket
import moe.ouom.neriplayer.data.model.sync.SyncPlaylist
import moe.ouom.neriplayer.data.model.sync.SyncRecentPlay
import moe.ouom.neriplayer.data.model.sync.SyncSong
import moe.ouom.neriplayer.data.model.sync.SyncTrackStat
import moe.ouom.neriplayer.data.sync.archive.budget.SyncArchiveCapacityException
import moe.ouom.neriplayer.data.sync.archive.budget.SyncArchiveExpandedLimits
import moe.ouom.neriplayer.data.sync.archive.budget.SyncArchiveMetadataLimits
import moe.ouom.neriplayer.data.sync.archive.compact.SyncLyricBodyCodec
import moe.ouom.neriplayer.data.sync.archive.v4.SyncArchiveV4Format
import moe.ouom.neriplayer.data.sync.archive.v4.SyncArchiveV4Objects
import moe.ouom.neriplayer.data.sync.archive.v4.SyncArchiveV4Stream
import moe.ouom.neriplayer.data.sync.archive.v5.SyncArchiveV5Format
import moe.ouom.neriplayer.data.sync.archive.v5.SyncArchiveV5Manifest
import moe.ouom.neriplayer.data.sync.archive.v5.SyncArchiveV5Pool
import moe.ouom.neriplayer.data.sync.archive.v5.SyncLyricGroupReader
import moe.ouom.neriplayer.data.sync.archive.v5.SyncLyricKey
import moe.ouom.neriplayer.data.sync.archive.v5.SyncLyricPoolBodies
import moe.ouom.neriplayer.data.sync.archive.v5.SyncLyricPoolBuilder
import moe.ouom.neriplayer.data.sync.archive.v5.SyncLyricPoolIndex
import moe.ouom.neriplayer.data.sync.archive.v5.SyncLyricPoolReader
import moe.ouom.neriplayer.data.sync.archive.v5.SyncLyricPoolWriter
import moe.ouom.neriplayer.data.sync.archive.v5.SyncSharedLegacyStore
import moe.ouom.neriplayer.data.sync.dataset.disk.FileSyncPlaybackDatasetStore
import moe.ouom.neriplayer.data.sync.merge.song.SyncSongLyricMergePolicy
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncDataset
import moe.ouom.neriplayer.data.sync.runtime.dataset.readForTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SyncArchiveV5RepositoryTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun lyric(index: Int) = (1..12).joinToString("\n") { "[00:${it.toString().padStart(2, '0')}.${index % 100}]第 $index 首第 $it 句 😀" }

    private fun song(index: Int, edited: Boolean = true) = SyncSong(
        id = index.toLong(), name = "歌曲$index", artist = "歌手", album = "netease",
        matchedLyric = lyric(index), matchedTranslatedLyric = if (index % 2 == 0) "" else "译文$index",
        originalLyric = lyric(index), lyricSyncEdited = edited, lyricSyncRevision = if (edited) 10L + index else 0L)

    private fun library(count: Int) = SyncData(lastModified = 5,
        playlists = listOf(SyncPlaylist(id = 1, songs = (1..count).map(::song))),
        recentPlays = listOf(SyncRecentPlay(songId = 1, song = song(1), playedAt = 3)),
        playbackStats = (1L..700L).map { SyncTrackStat(identityKey = "track-$it", id = it, playCount = 2) },
        playbackStatBuckets = listOf(SyncPlaybackStatBucket(identityKey = "track-1", totalListenMs = 9,
            hourlyTotals = listOf(SyncPlaybackHourTotal("phone", 0, 0, 3, 9)))))

    @Test fun aLibraryWithSharedLyricsRoundTripsAndStoresEachBodyOnce() = runBlocking {
        val input = library(300)
        val published = publish(input) { it.prepareV5(this) }
        val manifest = SyncArchiveV5Format.readManifest(published.content)
        assertEquals(5, SyncArchiveRepository.protocolVersion(published.content))
        assertTrue(SyncArchiveRepository.isManifest(published.content))
        assertEquals(450L, manifest.pool.bodies)
        read(published).use { restored ->
            val expected = SyncSongLyricMergePolicy.converge(input)
            val actual = restored.readForTest()
            assertEquals(expected.playlists, actual.playlists)
            assertEquals(expected.recentPlays, actual.recentPlays)
            assertEquals(expected.lyricOverrides, actual.lyricOverrides)
            assertEquals(input.playbackStats.toSet(), actual.playbackStats.toSet())
            assertEquals(input.playbackStatBuckets, actual.playbackStatBuckets)
            val first = actual.lyricOverrides.first()
            assertSame(first.matchedLyric, first.originalLyric)
        }
        val materialized = SyncArchiveRepository(temporary.newFolder()).read(published.content, published::fetch).getOrThrow()
        assertEquals(SyncSongLyricMergePolicy.converge(input).playlists, materialized.playlists)
        assertEquals(input.playbackStats.toSet(), materialized.playbackStats.toSet())
    }

    @Test fun republishingTheSameLibraryReusesEveryObject() = runBlocking {
        val published = publish(library(200)) { it.prepareV5(this) }
        val reader = SyncArchiveRepository(temporary.newFolder())
        dataset(reader, published).use { dataset ->
            reader.prepareV5(dataset).use { again ->
                assertEquals(published.objects.keys, again.paths)
                assertTrue(again.objects(published.objects.keys).none())
            }
        }
        val changed = library(200).let { it.copy(playlists = listOf(it.playlists.single().let { list ->
            list.copy(songs = list.songs + song(999)) })) }
        read(published, reader).close()
        val incremental = publish(changed, reader) { it.prepareV5(this) }
        val before = SyncArchiveV5Format.readManifest(published.content)
        val after = SyncArchiveV5Format.readManifest(incremental.content)
        assertEquals(before.main.base, after.main.base)
        assertEquals(before.legacy, after.legacy)
        assertTrue(after.main.patch.root != null)
        assertTrue(incremental.objects.keys.containsAll(listOfNotNull(before.main.base.stream.root?.path)))
        read(Published(incremental, published)).use { restored ->
            assertEquals(SyncSongLyricMergePolicy.converge(changed).playlists, restored.readForTest().playlists)
        }
        // 改回原样时补丁消失，又回到与基线完全相同的归档
        read(Published(incremental, published), reader).close()
        val reverted = publish(library(200), reader) { it.prepareV5(this) }
        assertEquals(before.main, SyncArchiveV5Format.readManifest(reverted.content).main)
    }

    @Test fun aLibraryBeyondTheV4LimitsIsPublishedWhole() = runBlocking {
        val oversized = library(60)
        val directory = temporary.newFolder()
        val writer = SyncArchiveRepository(directory, SyncArchiveMetadataLimits(maxPayloadBytes = 40_000))
        writer.playbackDatasets.fromLegacy(oversized).use { dataset ->
            assertTrue(runCatching { writer.prepareCancellable(dataset).close() }.exceptionOrNull() is SyncArchiveCapacityException)
            val published = Published(writer.prepareV5(dataset))
            read(published).use { assertEquals(SyncSongLyricMergePolicy.converge(oversized).playlists, it.readForTest().playlists) }
        }
        assertNoWorkspace(directory)
    }

    @Test fun duplicatedLegacyCandidatesAreTidiedWhileMovingToV5() = runBlocking {
        val candidate = SyncSong(id = 8, matchedLyric = lyric(8))
        val source = V4SourceFixture(temporary, (1..200).map { candidate.copy(name = "仅展示字段不同$it") })
        val reader = SyncArchiveRepository(temporary.newFolder())
        source.adopt(reader)
        val published = publish(library(3), reader) { it.prepareV5(this) }
        assertEquals(1L, SyncArchiveV5Format.readManifest(published.content).legacy.records)
    }

    @Test fun movingToV5CarriesTheWholeLegacySourceAndKeepsItStable() = runBlocking {
        val candidates = listOf(song(1).copy(matchedLyric = "旧版全文".repeat(30), lyricSyncEdited = null, lyricSyncRevision = 0),
            SyncSong(id = 2, album = "netease", matchedLyric = "", originalLyric = "只有原词".repeat(30)))
            .map { it.copy(name = "", artist = "") }
        val writer = SyncArchiveRepository(temporary.newFolder())
        writer.captureLegacyLyrics(SyncData(lyricOverrides = candidates))
        val v4 = writer.playbackDatasets.fromLegacy(library(2)).use { Published(writer.prepareCancellable(it)) }

        val recovery = LedgerRecovery()
        val device = SyncArchiveRepository(temporary.newFolder(), recovery)
        val first = dataset(device, v4).use { Published(device.prepareV5(it)) }
        val other = SyncArchiveRepository(temporary.newFolder(), recovery)
        val second = dataset(other, first).use { Published(other.prepareV5(it)) }
        val firstManifest = SyncArchiveV5Format.readManifest(first.content)
        assertEquals(firstManifest.legacy, SyncArchiveV5Format.readManifest(second.content).legacy)
        assertEquals(2L, firstManifest.legacy.records)
        assertEquals(candidates.toSet(), recovery.ledger.toSet())
        assertEquals(2, recovery.receipts.size)

        val fresh = LedgerRecovery()
        read(second, SyncArchiveRepository(temporary.newFolder(), fresh)).close()
        assertEquals(candidates.toSet(), fresh.ledger.toSet())
    }

    @Test fun aLargeChangeOrADamagedLocalBaseWritesANewBaseInsteadOfALongPatch() = runBlocking {
        val published = publish(library(200)) { it.prepareV5(this) }
        val before = SyncArchiveV5Format.readManifest(published.content)
        val random = Random(11)
        fun noisy(count: Int, length: Int) = library(200).let { data -> data.copy(recentPlays = (1..count).map { index ->
            SyncRecentPlay(songId = index.toLong(), playedAt = index.toLong(), song = song(index).copy(
                name = String(CharArray(length) { random.nextInt(0x4E00, 0x9FA5).toChar() })))
        }) }
        // 第一份的原始补丁在上限内，压缩后才超出；第二份连原始补丁都放不下
        for (data in listOf(noisy(40, 160), noisy(2_000, 160))) {
            val device = SyncArchiveRepository(temporary.newFolder())
            read(published, device).close()
            val next = publish(data, device) { it.prepareV5(this) }
            val main = SyncArchiveV5Format.readManifest(next.content).main
            assertNull(main.patch.root)
            assertNotEquals(before.main.base, main.base)
            read(Published(next, published)).use {
                assertEquals(SyncSongLyricMergePolicy.converge(data).recentPlays, it.readForTest().recentPlays)
            }
        }
        val directory = temporary.newFolder()
        val device = SyncArchiveRepository(directory)
        read(published, device).close()
        File(directory, "v5-base.records").let { base -> base.writeBytes(base.readBytes().also { it[20] = (it[20] + 1).toByte() }) }
        val edited = library(200).copy(recentPlays = emptyList())
        val next = publish(edited, device) { it.prepareV5(this) }
        assertNull(SyncArchiveV5Format.readManifest(next.content).main.patch.root)
        read(Published(next, published)).use { assertTrue(it.readForTest().recentPlays.isEmpty()) }
    }

    @Test fun everyDeclaredTotalIsCheckedBeforeAnyDownload() = runBlocking {
        val manifest = SyncArchiveV5Format.readManifest(publish(library(40)) { it.prepareV5(this) }.content)
        val main = manifest.main
        val pool = manifest.pool
        val stream = main.base.stream
        fun totals(records: Long, rawBytes: Long) = manifest.copy(main = main.copy(base = main.base.copy(records = records, rawBytes = rawBytes)))
        val forged = listOf(
            manifest.copy(schema = 2),
            totals(main.base.records, -1), totals(-1, main.base.rawBytes), totals(main.base.rawBytes, main.base.rawBytes),
            totals(0, 5), totals(1, 5),
            // 没有补丁时结果就是基线本身，大小也必须相同
            manifest.copy(main = main.copy(rawBytes = main.rawBytes - 1)),
            manifest.copy(legacy = main.base.copy(rawBytes = SyncArchiveV5Format.MAX_LEGACY_BYTES + 1)),
            manifest.copy(main = main.copy(patch = stream.copy(rawBytes = main.rawBytes * 8))),
            manifest.copy(main = main.copy(patch = stream, rawBytes = main.base.rawBytes + stream.rawBytes + 1)),
            manifest.copy(pool = pool.copy(bodyBytes = -1)),
            manifest.copy(pool = pool.copy(bodyBytes = SyncArchiveV5Format.MAX_POOL_BYTES + 1)),
            manifest.copy(pool = pool.copy(bodies = pool.stream.chunks - 1)),
            manifest.copy(pool = pool.copy(bodies = pool.bodyBytes + 1)),
            manifest.copy(pool = pool.copy(bodyBytes = SyncArchiveV5Format.MAX_POOL_BYTES, bodies = SyncArchiveV5Format.MAX_BODIES + 1)))
        for ((index, value) in forged.withIndex()) {
            val failure = SyncArchiveRepository(temporary.newFolder()).read(forge(value)) { error("must not download") }.exceptionOrNull()
            assertTrue("manifest $index: $failure", failure is IllegalArgumentException)
        }
    }

    @Test fun damagedLocalCopiesOfALegacySourceStopThePublication() = runBlocking {
        val candidates = SyncData(lyricOverrides = listOf(SyncSong(id = 1, album = "netease", originalLyric = "旧歌词".repeat(40))))
        for (length in listOf(0, -1, Int.MAX_VALUE)) {
            val directory = temporary.newFolder()
            val source = SyncSharedLegacyStore(directory)
            source.capture(candidates.lyricOverrides.asSequence(), Long.MAX_VALUE / 8)
            File(directory, "legacy-v5.bodies").let { it.writeBytes(ByteBuffer.allocate(4).putInt(length).array() + it.readBytes().drop(4)) }
            SyncLyricPoolBuilder(SyncLyricPoolIndex.EMPTY, directory, SyncLyricGroupReader(SyncArchiveV4Objects(directory), directory) {},
                { error("nothing to write") }) {}.use { pool ->
                val failure = runCatching { checkNotNull(source.current).copyBodies(SyncLyricPoolWriter(pool, Long.MAX_VALUE / 8)) {} }.exceptionOrNull()
                assertTrue("$length: $failure", failure is IllegalArgumentException)
            }
        }
    }

    @Test fun corruptedOrMissingPartsNeverProduceADataset() = runBlocking {
        val published = publish(library(40)) { it.prepareV5(this) }
        for (path in published.objects.keys) {
            val staging = temporary.newFolder()
            val reader = SyncArchiveRepository(temporary.newFolder())
            val result = reader.readDataset(published.content, FileSyncPlaybackDatasetStore(staging), { it }, { it }) {
                if (it == path) Result.success(byteArrayOf(1, 2, 3)) else published.fetch(it)
            }
            assertTrue(result.isFailure)
            assertTrue(staging.listFiles().orEmpty().isEmpty())
            assertTrue(reader.lastReferencedPaths.isEmpty())
        }
        val manifest = SyncArchiveV5Format.readManifest(published.content)
        val forged = listOf(
            manifest.copy(main = manifest.main.copy(rawHash = "0".repeat(64))),
            manifest.copy(main = manifest.main.copy(records = manifest.main.records - 1)),
            manifest.copy(pool = manifest.pool.copy(bodies = manifest.pool.bodies - 1)),
            manifest.copy(pool = manifest.pool.copy(bodyBytes = manifest.pool.bodyBytes + 1)),
            manifest.copy(pool = manifest.legacy.let { manifest.pool.copy(stream = it.stream, bodies = 0, bodyBytes = 0) }),
            manifest.copy(main = manifest.main.copy(base = manifest.main.base.copy(rawHash = "0".repeat(64)), rawHash = "0".repeat(64))),
            manifest.copy(main = manifest.main.copy(patch = manifest.main.base.stream)),
            // 声明零条却带着内容的来源若被当成空来源，下一次发布就会丢掉它
            manifest.copy(legacy = manifest.main.base.copy(records = 0)),
            manifest.copy(legacy = manifest.legacy.copy(rawHash = "0".repeat(64))),
            manifest.copy(pool = manifest.pool.copy(bodyBytes = 0, bodies = 0)))
        for (value in forged) {
            val result = SyncArchiveRepository(temporary.newFolder()).read(forge(value), published::fetch)
            assertTrue(result.isFailure)
        }
        assertTrue(runCatching { SyncArchiveV5Format.manifest(manifest.copy(protocol = 6)) }.isFailure)
        assertTrue(runCatching { SyncArchiveV5Format.manifest(manifest.copy(header = library(1))) }.isFailure)
        assertTrue(runCatching { SyncArchiveV5Format.manifest(manifest.copy(main = manifest.main.copy(rawBytes = Long.MAX_VALUE))) }.isFailure)
    }

    @Test fun anArchiveLargerThanTheDeviceStorageStopsBeforeAnyDownload() = runBlocking {
        val published = publish(library(3)) { it.prepareV5(this) }
        val manifest = SyncArchiveV5Format.readManifest(published.content)
        val huge = SyncArchiveV5Format.manifest(manifest.copy(main = manifest.main.copy(rawBytes = 1L shl 55, base = manifest.main.base.copy(rawBytes = 1L shl 55, rawHash = "0".repeat(64)), rawHash = "0".repeat(64))))
        val failure = SyncArchiveRepository(temporary.newFolder()).read(huge) { error("must not download") }.exceptionOrNull()
        assertTrue(failure is SyncArchiveCapacityException)
    }

    @Test fun aRetainedBaseDoesNotNeedRoomForASecondCopy() = runBlocking {
        val published = publish(library(200)) { it.prepareV5(this) }
        val manifest = SyncArchiveV5Format.readManifest(published.content)
        val folder = temporary.newFolder()
        var free = Long.MAX_VALUE
        val device = SyncArchiveRepository(object : File(folder.path) { override fun getUsableSpace() = free })
        read(published, device).close()
        free = manifest.pool.bodyBytes
        assertTrue(manifest.main.base.rawBytes > 0)
        read(published, device).close()
        File(folder, "v5-base.records").delete()
        val failure = device.read(published.content) { error("must not download") }.exceptionOrNull()
        assertTrue("$failure", failure is SyncArchiveCapacityException)
    }

    @Test fun verifyingAPublicationKeepsTheStateOfTheNextOne() = runBlocking {
        val writer = SyncArchiveRepository(temporary.newFolder())
        writer.captureLegacyLyrics(SyncData(lyricOverrides = listOf(SyncSong(id = 9, album = "netease", originalLyric = "旧歌词".repeat(40)))))
        val published = publish(library(20), writer) { it.prepareV5(this) }
        val device = SyncArchiveRepository(temporary.newFolder())
        dataset(device, published).use { dataset ->
            assertEquals(published.objects.keys, device.verifyRemoteClosure(published.content, published::fetch).getOrThrow())
            device.prepareV5(dataset).use { again -> assertEquals(published.objects.keys, again.paths) }
        }
    }

    @Test fun aSharedLegacySourceIsNeverLeftOutOfAV4Archive() = runBlocking {
        val old = SyncSong(id = 9, album = "netease", originalLyric = "旧歌词".repeat(40))
        val writer = SyncArchiveRepository(temporary.newFolder())
        writer.captureLegacyLyrics(SyncData(lyricOverrides = listOf(old)))
        val published = publish(library(2), writer) { it.prepareV5(this) }
        val reader = SyncArchiveRepository(temporary.newFolder())
        dataset(reader, published).use { dataset ->
            for (prepare in listOf<suspend () -> SyncPreparedArchive>(
                { reader.prepare(library(2)) }, { reader.prepareCancellable(library(2)) }, { reader.prepareCancellable(dataset) })) {
                val failure = runCatching { prepare().close() }.exceptionOrNull()
                assertTrue("$failure", failure is SyncArchiveCapacityException)
            }
            val legacy = SyncArchiveV5Format.readManifest(published.content).legacy
            assertEquals(1L, legacy.records)
            assertEquals(legacy, SyncArchiveV5Format.readManifest(Published(reader.prepareV5(dataset)).content).legacy)
        }
    }

    @Test fun aRecoveredLegacySourceStillCountsTowardsTheExpandedLyrics() = runBlocking {
        val text = "歌词".repeat(50)
        val legacy = SyncSong(id = 99, album = "netease", matchedLyric = text)
        fun main(count: Int) = SyncData(lastModified = 1, lyricOverrides = (1L..count).map {
            SyncSong(id = it, album = "netease", matchedLyric = text, lyricSyncEdited = true, lyricSyncRevision = 2) })
        // 展开上限是正文上限的四倍，来源自己也占一份
        for ((count, fits) in listOf(3 to true, 4 to false)) {
            val writer = SyncArchiveRepository(temporary.newFolder())
            writer.captureLegacyLyrics(SyncData(lyricOverrides = listOf(legacy)))
            val published = publish(main(count), writer) { it.prepareV5(this) }
            val manifest = SyncArchiveV5Format.readManifest(published.content)
            for (recovered in listOf(false, true)) {
                val recovery = LedgerRecovery().apply { if (recovered) receipts += manifest.legacy.rawHash }
                val reader = SyncArchiveRepository(temporary.newFolder(), SyncArchiveMetadataLimits(), recovery,
                    SyncArchiveExpandedLimits(SyncArchiveMetadataLimits(), manifest.pool.bodyBytes))
                val result = reader.readDataset(published.content, reader.playbackDatasets, { it }, { it }, published::fetch)
                result.getOrNull()?.close()
                assertEquals("$count songs, recovered=$recovered: ${result.exceptionOrNull()}", fits, result.isSuccess)
                if (!fits) assertTrue(result.exceptionOrNull() is SyncArchiveCapacityException)
            }
        }
    }

    @Test fun aLargeLegacySourceFitsEvenWhenTheLibraryItselfIsSmall() = runBlocking {
        val huge = listOf("甲", "乙").mapIndexed { index, text ->
            SyncSong(id = index + 1L, album = "netease", originalLyric = text.repeat(1_100_000)) }
        val writer = SyncArchiveRepository(temporary.newFolder())
        writer.captureLegacyLyrics(SyncData(lyricOverrides = huge))
        val published = publish(SyncData(lastModified = 1), writer) { it.prepareV5(this) }
        val recovery = LedgerRecovery()
        read(published, SyncArchiveRepository(temporary.newFolder(), recovery)).close()
        assertEquals(huge, recovery.ledger)
    }

    @Test fun aDamagedRetainedSourceIsNeverPublishedUnderANewHash() = runBlocking {
        val source = SyncArchiveRepository(temporary.newFolder())
        source.captureLegacyLyrics(SyncData(lyricOverrides = listOf(SyncSong(id = 1, album = "netease", originalLyric = "ORIGINAL TEXT"))))
        val published = publish(library(2), source) { it.prepareCancellable(this) }
        val directory = temporary.newFolder()
        val repository = SyncArchiveRepository(directory, LedgerRecovery())
        read(published, repository).close()
        val retained = File(directory, "legacy-source.raw")
        val text = retained.readText(Charsets.ISO_8859_1)
        assertTrue("ORIGINAL TEXT" in text)
        retained.writeText(text.replace("ORIGINAL TEXT", "REPLACED TEXT"), Charsets.ISO_8859_1)
        assertTrue(runCatching { publish(library(2), repository) { it.prepareV5(this) } }.isFailure)
    }

    @Test fun sharedBodiesAreBoundedByTheirExpandedSizeAndMustBeValidText() = runBlocking {
        val valid = "歌词".repeat(50).toByteArray()
        val broken = byteArrayOf(0xC3.toByte(), 0x28)
        val objects = SyncArchiveV4Objects(temporary.newFolder())
        suspend fun load(vararg bodies: ByteArray): SyncLyricPoolBodies {
            val workspace = temporary.newFolder()
            val content = SyncLyricBodyCodec.encode(bodies.toList(), workspace) {}.fold(ByteArray(0)) { all, part -> all + part.readBytes() }
            val leaves = listOf(requireNotNull(objects.store(content, false)))
            val pool = SyncArchiveV5Pool(SyncArchiveV4Stream(leaves.single(), content.size.toLong(), 1L), bodies.size.toLong(), bodies.sumOf { it.size.toLong() })
            return SyncLyricPoolBodies.load(leaves, pool, File(workspace, "lyrics"), SyncLyricGroupReader(objects, workspace) {})
        }
        assertTrue(runCatching { load(valid, broken) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { load(valid, valid) }.exceptionOrNull() is IllegalArgumentException)
        load(valid).use { pool ->
            val song = SyncSong(id = 1, matchedLyric = SyncLyricKey.of(valid).reference())
            val reader = SyncLyricPoolReader(pool, valid.size.toLong())
            repeat(4) { assertEquals(String(valid), reader.override(song).matchedLyric) }
            assertTrue(runCatching { reader.override(song) }.exceptionOrNull() is SyncArchiveCapacityException)
        }
    }

    private fun forge(value: SyncArchiveV5Manifest): ByteArray =
        SyncArchiveV4Format.seal("NPSYNC05".toByteArray(), ProtoBuf.encodeToByteArray(value))

    @Test fun eachCapacityLimitIsExactAndReportedAsCapacity() = runBlocking {
        val input = library(20)
        val published = publish(input) { it.prepareV5(this) }
        val bytes = SyncArchiveV5Format.readManifest(published.content).pool.bodyBytes
        val metadata = SyncArchiveMetadataLimits()
        fun limits(lyricBytes: Long, values: SyncArchiveMetadataLimits = metadata) = SyncArchiveExpandedLimits(values, lyricBytes)
        fun repository(value: SyncArchiveExpandedLimits) = SyncArchiveRepository(temporary.newFolder(), metadata, expandedLimits = value)

        read(published, repository(limits(bytes))).close()
        publish(input, repository(limits(bytes))) { it.prepareV5(this) }
        for (small in listOf(limits(bytes - 1), limits(bytes, SyncArchiveMetadataLimits(maxPayloadBytes = 500)),
            limits(bytes, SyncArchiveMetadataLimits(maxObjects = 10)))) {
            val downloaded = ConcurrentHashMap.newKeySet<String>()
            val reader = repository(small)
            val failure = reader.readDataset(published.content, reader.playbackDatasets, { it }, { it }) {
                downloaded += it
                published.fetch(it)
            }.exceptionOrNull()
            assertTrue(failure is SyncArchiveCapacityException)
            if (small.lyricBytes < bytes) assertTrue(downloaded.isEmpty())
            val writer = repository(small)
            val rejected = runCatching { publish(input, writer) { it.prepareV5(this) } }.exceptionOrNull()
            assertTrue(rejected is SyncArchiveCapacityException)
            assertTrue(writer.lastReferencedPaths.isEmpty())
        }
    }

    @Test fun textThatLooksLikeAReferenceAndOversizedTextKeepTheirExactContent() = runBlocking {
        val huge = "长".repeat(800_000)
        val songs = listOf("#" + "a".repeat(64), "=等号开头", "#", huge, "\uFEFF带标记")
            .mapIndexed { index, text -> SyncSong(id = index + 1L, album = "netease", matchedLyric = text, lyricSyncEdited = true, lyricSyncRevision = 2) }
        val input = SyncData(lastModified = 1, lyricOverrides = songs)
        val published = publish(input) { it.prepareV5(this) }
        read(published).use { restored ->
            assertEquals(songs.map { it.matchedLyric }, restored.data.lyricOverrides.sortedBy { it.id }.map { it.matchedLyric })
        }
    }

    @Test fun webDavPublicationsGetTheirOwnIdentityWithoutChangingTheClosure() = runBlocking {
        val published = publish(library(5)) { it.prepareV5(this) }
        val first = SyncArchiveRepository.webDavPublicationContent(published.content)
        val second = SyncArchiveRepository.webDavPublicationContent(published.content)
        assertFalse(first.contentEquals(second))
        assertNotEquals(SyncArchiveV5Format.readManifest(first).publicationId, SyncArchiveV5Format.readManifest(second).publicationId)
        assertEquals(SyncArchiveV5Format.readManifest(published.content), SyncArchiveV5Format.readManifest(first).copy(publicationId = null))
        assertEquals(published.objects.keys,
            SyncArchiveRepository(temporary.newFolder()).verifyRemoteClosure(first, published::fetch).getOrThrow())
    }

    @Test fun anEmptyDatasetIsAValidV5Archive() = runBlocking {
        val published = publish(SyncData(lastModified = 7)) { it.prepareV5(this) }
        val repository = SyncArchiveRepository(temporary.newFolder())
        dataset(repository, published).use { assertEquals(SyncData(lastModified = 7), it.readForTest()) }
        assertNull(repository.read(published.content, published::fetch).exceptionOrNull())
    }

    private class LedgerRecovery : SyncLegacyLyricRecovery {
        val receipts = HashSet<String>()
        val ledger = ArrayList<SyncSong>()
        override fun isCompleted(sourceHash: String) = sourceHash in receipts
        override fun recover(sourceHash: String, data: SyncData) {
            ledger += data.lyricOverrides.filter { it !in ledger }
            receipts += sourceHash
        }
        override fun preservedLyrics(): List<SyncSong> = ledger.toList()
    }

    private suspend fun publish(data: SyncData, writer: SyncArchiveRepository = SyncArchiveRepository(temporary.newFolder()),
        prepare: suspend SyncDataset.(SyncArchiveRepository) -> SyncPreparedArchive): Published =
        writer.playbackDatasets.fromLegacy(data).use { Published(it.prepare(writer)) }

    private suspend fun read(published: Published, reader: SyncArchiveRepository = SyncArchiveRepository(temporary.newFolder())) =
        dataset(reader, published)

    private suspend fun dataset(reader: SyncArchiveRepository, published: Published): SyncDataset =
        reader.readDataset(published.content, reader.playbackDatasets, { it }, { it }, published::fetch).getOrThrow()

    private fun assertNoWorkspace(directory: File) {
        assertFalse(directory.listFiles().orEmpty().any { it.name.startsWith("sync-stage-") || it.name.endsWith(".tmp") })
    }

    private class Published private constructor(val content: ByteArray, val protocol: Int, val objects: Map<String, ByteArray>) : Closeable {
        constructor(archive: SyncPreparedArchive) : this(archive.content, archive.protocol, archive.use { prepared ->
            prepared.objects.associate { it.path to it.content } })

        /** 远端仍保留上一次发布的对象 */
        constructor(next: Published, previous: Published) : this(next.content, next.protocol, previous.objects + next.objects)

        suspend fun fetch(path: String): Result<ByteArray> = Result.success(objects.getValue(path))
        override fun close() = Unit
    }
}
