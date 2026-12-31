package moe.ouom.neriplayer.kmp

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.runTest
import moe.ouom.neriplayer.data.model.sync.SyncData
import moe.ouom.neriplayer.data.model.sync.SyncResult
import moe.ouom.neriplayer.data.model.sync.SyncResultMessage
import moe.ouom.neriplayer.data.model.sync.SyncSystemPlaylist
import moe.ouom.neriplayer.data.sync.engine.SyncEngine
import moe.ouom.neriplayer.data.sync.engine.SyncSystemPlaylists
import moe.ouom.neriplayer.data.sync.merge.engine.SyncDataMerger
import moe.ouom.neriplayer.data.sync.merge.host.SyncMergeHost
import moe.ouom.neriplayer.data.sync.runtime.SyncBackend
import moe.ouom.neriplayer.data.sync.runtime.SyncSession
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncDataset
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncDatasetRemoteSnapshot
import moe.ouom.neriplayer.data.sync.runtime.dataset.SyncPlaybackDatasetStore
import moe.ouom.neriplayer.kmp.library.DislikeRule
import moe.ouom.neriplayer.kmp.library.Dislikes
import moe.ouom.neriplayer.kmp.library.LibraryBackup
import moe.ouom.neriplayer.kmp.library.PlaylistAction
import moe.ouom.neriplayer.kmp.library.PlaylistHistory
import moe.ouom.neriplayer.kmp.library.RestoreReport
import moe.ouom.neriplayer.kmp.library.RevertOutcome
import moe.ouom.neriplayer.kmp.library.SongEdit
import moe.ouom.neriplayer.kmp.library.SongEditStore
import moe.ouom.neriplayer.kmp.library.dislikeBook
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.playback.ListeningSession

class LibraryBackupTest {
    private var time = 1_790_000_000_000L
    private val clock = { time++ }
    private val path = temporaryDatabasePath() + ".json"

    private fun Device.backup(hasSynced: Boolean = false) = LibraryBackup(context, sync) { hasSynced }

    @Test
    fun restoringOnAnotherDeviceBringsEverythingBack() = runTest {
        val phone = Device("手机", clock).also { it.fill() }
        val tablet = Device("平板", clock).also { it.library.ensureFavorites() }
        phone.backup().write(path)
        assertEquals(RestoreReport(createdPlaylists = 1, mergedPlaylists = 1, addedSongs = 4), tablet.backup().restore(path))
        tablet.assertFilled()
        // 再恢复一次什么都不会变多
        assertEquals(RestoreReport(0, 0, 0), tablet.backup().restore(path))
        tablet.assertFilled()
        // 恢复来的歌在下次同步时和自己加的一样
        tablet.sync.snapshot().use { dataset ->
            val songs = dataset.data.playlists.flatMap { it.songs }
            assertEquals(4, songs.flatMap { it.syncMembershipTokens }.distinct().size)
        }
    }

    private suspend fun Device.fill() {
        library.ensureFavorites()
        val running = library.createPlaylist("跑步")
        library.addToPlaylist(running, songs(3))
        library.setFavorite(song("BV1GJ411x7h7", platform = Platform.BILIBILI), true)
        library.recordPlay(song("1"))
        library.recordPlay(song("2"))
        listening.record(song("1"), 60_000, ListeningSession(running))
        collections.setSaved(CollectionRef(Platform.NETEASE, CollectionKind.ALBUM, "18905", "叶惠美", trackCount = 11), true)
    }

    private suspend fun Device.assertFilled() {
        assertEquals(setOf("我喜欢的音乐", "跑步"), names().toSet())
        assertEquals(listOf("1", "2", "3"), songsOf("跑步"))
        assertEquals(listOf("BV1GJ411x7h7"), songsOf("我喜欢的音乐"))
        assertEquals(listOf("2", "1"), library.recentlyPlayed(5).map { it.song.id })
        assertEquals(60_000L, heard())
        assertEquals(listOf("叶惠美"), collections.saved().map { it.title })
    }

    private suspend fun Device.heard() = listening.report(null, 10).totalMs

    /** 换手机时先恢复备份、再连上同步，同一张歌单不能变成两张 */
    @Test
    fun aRestoredPlaylistIsStillTheSameOneForSync() = runTest {
        val phone = Device("手机", clock).also { it.fill() }
        phone.backup().write(path)
        val tablet = Device("平板", clock).also { it.library.ensureFavorites() }
        tablet.backup().restore(path)
        phone.passHistoryTo(tablet)
        tablet.assertFilled()
        assertEquals(phone.library.playlists().map { it.id }.toSet(), tablet.library.playlists().map { it.id }.toSet())
        // 编号已经给了别的歌单，或者删掉过，就另起一个
        val taken = Device("旧平板", clock).also { it.library.ensureFavorites() }
        taken.backup().restore(path)
        val running = taken.library.playlists().single { it.name == "跑步" }.id
        taken.library.deletePlaylists(listOf(running))
        assertEquals(1, assertNotNull(taken.backup().restore(path)).createdPlaylists)
        assertTrue(taken.library.playlists().single { it.name == "跑步" }.id != running)
    }

    /** 手机备份以后又排过顺序、改过歌名。平板恢复那份旧备份再连同步，手机上后来改的都要留着 */
    @Test
    fun anOldBackupDoesNotUndoWhatWasChangedLater() = runTest {
        val phone = Device("手机", clock).also { it.fill() }
        phone.library.addToPlaylist(-1001, listOf(song("8"), song("9")))
        phone.backup().write(path)
        for (name in listOf("跑步", "我喜欢的音乐")) {
            val list = phone.library.playlists().single { it.name == name }.id
            phone.library.reorderPlaylist(list, phone.library.playlistSongs(list).map { it.key }.reversed())
            phone.library.addToPlaylist(list, listOf(song("7")))
        }
        SongEditStore(phone.context).save(song("2"), SongEdit(title = "后来改的名字"))
        val tablet = Device("平板", clock).also { it.library.ensureFavorites() }
        tablet.backup().restore(path)
        phone.passHistoryTo(tablet)
        tablet.passHistoryTo(phone)
        for (device in listOf(phone, tablet)) {
            assertEquals(listOf("7", "3", "2", "1"), device.songsOf("跑步"))
            assertEquals(listOf("7", "BV1GJ411x7h7", "9", "8"), device.songsOf("我喜欢的音乐"))
            assertEquals("后来改的名字", device.library.playlistSongs(device.library.playlists().single { it.name == "跑步" }.id).single { it.id == "2" }.title)
        }
    }

    /** 新装的平板上先点了两首喜欢，再恢复旧备份、连上同步：备份里的歌还是跟着手机上后来的样子，平板自己点的也在 */
    @Test
    fun heartsMadeBeforeARestoreDoNotBringTheOldOrderBack() = runTest {
        val phone = Device("手机", clock).also { it.library.ensureFavorites() }
        phone.library.addToPlaylist(-1001, listOf(song("8"), song("9")))
        phone.backup().write(path)
        phone.library.reorderPlaylist(-1001, listOf("9", "8").map { song(it).key })
        SongEditStore(phone.context).save(song("8"), SongEdit(title = "后来改的名字"))
        val tablet = Device("平板", clock).also { it.library.ensureFavorites() }
        tablet.library.setFavorite(song("5"), true)
        tablet.backup().restore(path)
        phone.passHistoryTo(tablet)
        tablet.passHistoryTo(phone)
        for (device in listOf(phone, tablet)) {
            assertEquals(listOf("9", "8"), device.songsOf("我喜欢的音乐") - "5")
            assertEquals(3, device.songsOf("我喜欢的音乐").size)
            assertEquals("后来改的名字", device.library.playlistSongs(-1001).single { it.id == "8" }.title)
        }
        // 已经在同步的设备上，恢复就是在这里往歌单里加歌
        val before = tablet.sync.snapshot().use { it.data.playlists.first().modifiedAt }
        phone.library.addToPlaylist(-1001, listOf(song("6")))
        phone.backup().write(path)
        tablet.backup(hasSynced = true).restore(path)
        assertTrue(tablet.sync.snapshot().use { it.data.playlists.first().modifiedAt } > before)
    }

    /** 平板上自己改过的歌名比手机上的改动都新。恢复旧备份只是补歌，第一次同步不能把它换回去 */
    @Test
    fun labelsEditedBeforeARestoreSurviveTheFirstSync() = runTest {
        for (isEditedLater in listOf(false, true)) {
            val phone = Device("手机", clock).also { it.library.ensureFavorites() }
            phone.library.addToPlaylist(-1001, listOf(song("7"), song("8")))
            phone.backup().write(path)
            phone.library.addToPlaylist(-1001, listOf(song("9")))
            val tablet = Device("平板", clock).also { it.library.ensureFavorites() }
            tablet.library.setFavorite(song("8"), true)
            SongEditStore(tablet.context).save(song("8"), SongEdit(title = "平板上起的名字", lyricOffsetMs = 300))
            tablet.backup().restore(path)
            if (isEditedLater) SongEditStore(phone.context).save(song("8"), SongEdit(title = "手机后来改的"))
            phone.passHistoryTo(tablet)
            tablet.passHistoryTo(phone)
            phone.passHistoryTo(tablet)
            for (device in listOf(phone, tablet)) {
                val songs = device.library.playlistSongs(-1001)
                assertEquals(setOf("7", "8", "9"), songs.mapTo(HashSet()) { it.id })
                assertEquals(if (isEditedLater) "手机后来改的" else "平板上起的名字", songs.single { it.id == "8" }.title)
            }
            if (!isEditedLater) assertEquals(300, SongEditStore(phone.context).edit(song("8").key)?.lyricOffsetMs)
        }
    }

    /** 反过来云端是很久以前的，备份才是最新的，就要听备份的 */
    @Test
    fun aNewerBackupWinsOverAnOldCloud() = runTest {
        val phone = Device("手机", clock).also { it.fill() }
        val cloud = Device("云端", clock).also { it.library.ensureFavorites() }
        phone.passHistoryTo(cloud)
        val list = phone.library.playlists().single { it.name == "跑步" }.id
        phone.library.reorderPlaylist(list, listOf("3", "1", "2").map { song(it).key })
        SongEditStore(phone.context).save(song("2"), SongEdit(title = "后来改的名字"))
        phone.backup().write(path)
        val tablet = Device("平板", clock).also { it.library.ensureFavorites() }
        tablet.backup().restore(path)
        cloud.passHistoryTo(tablet)
        assertEquals(listOf("3", "1", "2"), tablet.songsOf("跑步"))
        assertEquals("后来改的名字", tablet.library.playlistSongs(list).single { it.id == "2" }.title)
    }

    /** 备份以后在平板上删掉了那张歌单，又在新手机上把它恢复回来：恢复是后来的决定，不能一同步又没了 */
    @Test
    fun aRestoredPlaylistOutlivesAnEarlierDeletion() = runTest {
        val old = Device("旧手机", clock).also { it.fill() }
        val tablet = Device("平板", clock).also { it.library.ensureFavorites() }
        old.passHistoryTo(tablet)
        old.backup().write(path)
        val list = tablet.library.playlists().single { it.name == "跑步" }.id
        tablet.library.deletePlaylists(listOf(list))
        val phone = Device("新手机", clock).also { it.library.ensureFavorites() }
        phone.backup().restore(path)
        val edits = phone.context.edits.value
        tablet.passHistoryTo(phone)
        assertEquals(listOf("1", "2", "3"), phone.songsOf("跑步"))
        assertTrue(phone.context.edits.value > edits, "还要再同步一次，平板才会知道")
        phone.passHistoryTo(tablet)
        assertEquals(listOf("1", "2", "3"), tablet.songsOf("跑步"))
        tablet.passHistoryTo(phone)
        assertEquals(listOf("1", "2", "3"), phone.songsOf("跑步"))
        // 恢复以后才删的照样删掉
        tablet.library.deletePlaylists(listOf(list))
        tablet.passHistoryTo(phone)
        assertEquals(listOf("我喜欢的音乐"), phone.names())
    }

    /** 备份以后在旧手机上取消收藏的专辑、清掉的历史，也和歌单一样留得住。备份里没有的照样删掉 */
    @Test
    fun restoredAlbumsAndHistoryOutliveEarlierDeletionsFromElsewhere() = runTest {
        val old = Device("旧手机", clock).also { it.fill() }
        old.backup().write(path)
        val (album) = old.collections.saved()
        old.collections.setSaved(album, false)
        old.library.recordPlay(song("9"))
        old.library.clearHistory()
        val phone = Device("新手机", clock).also { it.library.ensureFavorites() }
        phone.library.recordPlay(song("9"), playedAt = time - 1_000)
        phone.backup().restore(path)
        old.passHistoryTo(phone)
        phone.passHistoryTo(old)
        for (device in listOf(old, phone)) {
            assertEquals(listOf(album.title), device.collections.saved().map { it.title })
            assertEquals(listOf("2", "1"), device.library.recentlyPlayed(9).map { it.song.id })
        }
        // 恢复以后才删的照样删掉
        old.collections.setSaved(album, false)
        old.library.clearHistory()
        old.passHistoryTo(phone)
        assertEquals(emptyList(), phone.collections.saved())
        assertEquals(emptyList(), phone.library.recentlyPlayed(9))
    }

    /** 自己点一次同步就够了：说成功的时候，恢复回来的歌单在云端也不再是删掉的样子 */
    @Test
    fun oneSyncSendsARestoredPlaylistOut() = runTest {
        val old = Device("旧手机", clock).also { it.fill() }
        old.backup().write(path)
        val list = old.library.playlists().single { it.name == "跑步" }.id
        old.library.deletePlaylists(listOf(list))
        val cloud = MemoryCloud(SyncEngine.datasetStore("$path-cloud"))
        cloud.sync(old)
        assertTrue(cloud.playlist(list).isDeleted)
        val phone = Device("新手机", clock).also { it.library.ensureFavorites() }
        phone.backup().restore(path)
        assertEquals(SyncResultMessage.MERGED, cloud.sync(phone).messageKind)
        assertEquals(listOf("1", "2", "3"), phone.songsOf("跑步"))
        assertFalse(cloud.playlist(list).isDeleted)
        assertEquals(3, cloud.playlist(list).songs.size)
    }

    /** 放在内存里的云端，走真正的同步流程 */
    private class MemoryCloud(private val datasets: SyncPlaybackDatasetStore) {
        private var data: SyncData? = null
        private var version = 0

        fun playlist(id: Long) = data!!.playlists.single { it.id == id }

        suspend fun sync(device: Device): SyncResult = SyncSession(
            local = device.sync, merger = SyncDataMerger(Host), datasetStore = datasets, noChangeMessage = "", initialUploadMessage = "",
            inProgressError = { IllegalStateException() }, deferredMessage = "", requestedTargetId = "memory"
        ).execute { Connection() }.getOrThrow()

        private inner class Connection : SyncBackend<Int> {
            override val isFirstSync = true
            override val lastSyncTime = 0L
            override val mutationConflictMessage = ""
            override suspend fun fetch() = Result.success(SyncDatasetRemoteSnapshot(data?.let { datasets.fromLegacy(it) }, version))
            override suspend fun refetch(version: Int) = fetch()
            override suspend fun upload(data: SyncDataset, version: Int): Result<Int> {
                this@MemoryCloud.data = data.data
                return Result.success(++this@MemoryCloud.version)
            }
            override fun remoteChanged(version: Int) = true
            override fun isConflict(error: Throwable?) = false
            override fun saveRemoteVersion(version: Int) = Unit
            override fun saveSyncTime(timestamp: Long) = Unit
            override fun saveCompletedSyncTime(timestamp: Long) = true
            override fun scheduleFollowUp() = Unit
            override fun onFailure(error: Throwable) = Unit
        }
    }

    /** 恢复只添不减：备份那台取消过的，这台还不喜欢就留着 */
    @Test
    fun whatIsStillDislikedStaysDisliked() = runTest {
        val phone = Device("手机", clock).also { it.library.ensureFavorites() }
        val tablet = Device("平板", clock).also { it.library.ensureFavorites() }
        val dislikes = listOf(phone, tablet).map { Dislikes(it.context, CoroutineScope(coroutineContext)) }
        dislikes.reversed().forEach { assertTrue(it.toggle(song("1"))) }
        assertFalse(dislikes[0].toggle(song("1")))
        phone.backup().write(path)
        tablet.backup().restore(path)
        assertEquals(1, tablet.context.database.use { dislikeBook() }.entries.size)
    }

    /** 备份里已经取消了的，恢复到新设备以后，别处还没更新的那条不能又把它带回来 */
    @Test
    fun aDislikeTakenBackInTheBackupStaysTakenBack() = runTest {
        val (phone, old, tablet) = listOf("手机", "旧手机", "平板").map { name -> Device(name, clock).also { it.library.ensureFavorites() } }
        val dislikes = Dislikes(phone.context, CoroutineScope(coroutineContext))
        assertTrue(dislikes.toggle(song("1")))
        phone.passHistoryTo(old)
        assertFalse(dislikes.toggle(song("1")))
        phone.backup().write(path)
        tablet.backup().restore(path)
        old.passHistoryTo(tablet)
        assertEquals(emptyList(), tablet.context.database.use { dislikeBook() }.entries)
        tablet.passHistoryTo(old)
        assertEquals(emptyList(), old.context.database.use { dislikeBook() }.entries)
    }

    /** 恢复错了再撤销，只该从这台设备拿掉。留下删除记录的话，同步时别的设备上的原件也会被删 */
    @Test
    fun undoingARestoreLeavesTheOriginalAlone() = runTest {
        val phone = Device("手机", clock).also { it.fill() }
        val tablet = Device("平板", clock).also { it.library.ensureFavorites() }
        phone.backup().write(path)
        tablet.backup().restore(path)
        val history = PlaylistHistory(tablet.context)
        assertEquals(RevertOutcome.DONE, history.undo(history.list(0).first { it.action == PlaylistAction.IMPORT }.id, 0))
        assertEquals(listOf("我喜欢的音乐"), tablet.names())
        tablet.passHistoryTo(phone)
        assertEquals(listOf("1", "2", "3"), phone.songsOf("跑步"))
        phone.passHistoryTo(tablet)
        assertEquals(listOf("1", "2", "3"), tablet.songsOf("跑步"))
    }

    /** 备份时还是空的，后来在手机上加了歌。平板恢复了空的那张再同步，不能把手机上的清空 */
    @Test
    fun anEmptyPlaylistInTheBackupDoesNotEmptyTheRealOne() = runTest {
        val phone = Device("手机", clock).also { it.library.ensureFavorites() }
        val list = phone.library.createPlaylist("新歌")
        phone.backup().write(path)
        phone.library.addToPlaylist(list, songs(2))
        val tablet = Device("平板", clock).also { it.library.ensureFavorites() }
        tablet.backup().restore(path)
        tablet.passHistoryTo(phone)
        assertEquals(listOf("1", "2"), phone.library.playlistSongs(list).map { it.id })
    }

    /** 空歌单会另给编号。备份那台的时钟快时，不能正好给成后面那张的，不然那张的歌会混进来 */
    @Test
    fun aNewNumberDoesNotCollideWithTheRestOfTheBackup() = runTest {
        var ahead = time + 3_600_000
        val phone = Device("手机") { ahead }.also { it.library.ensureFavorites() }
        val empty = phone.library.createPlaylist("空的")
        ahead += 1_000
        val first = phone.library.createPlaylist("第一张")
        val last = phone.library.createPlaylist("第三张")
        assertEquals(first + 1, last)
        phone.library.addToPlaylist(first, songs(1))
        phone.library.addToPlaylist(last, listOf(song("9")))
        phone.library.reorderPlaylists(listOf(first, empty, last))
        phone.backup().write(path)
        val tablet = Device("平板", clock).also { it.library.ensureFavorites() }
        assertEquals(RestoreReport(3, 0, 2), tablet.backup().restore(path))
        assertEquals(listOf(listOf("1"), listOf(), listOf("9")), listOf("第一张", "空的", "第三张").map { tablet.songsOf(it) })
    }

    /** 撤销恢复不留删除记录，那个编号仍然是别的设备上那张歌单的，不能给新建的用，不然一同步两张就成了一张 */
    @Test
    fun aNumberTakenBackByAnUndoIsNotGivenAway() = runTest {
        var ahead = time + 3_600_000
        val phone = Device("手机") { ahead }.also { it.library.ensureFavorites() }
        val tablet = Device("平板", clock).also { it.library.ensureFavorites() }
        for ((name, id) in listOf("第一张" to "1", "第二张" to "2")) {
            phone.library.addToPlaylist(phone.library.createPlaylist(name), listOf(song(id)))
            phone.backup().write(path)
            tablet.backup().restore(path)
        }
        val history = PlaylistHistory(tablet.context)
        assertEquals(RevertOutcome.DONE, history.undo(history.list(0).first { it.action == PlaylistAction.IMPORT }.id, 0))
        assertEquals(listOf("第一张"), tablet.names().filter { it.startsWith("第") })
        tablet.library.addToPlaylist(tablet.library.createPlaylist("平板的"), listOf(song("3")))
        tablet.passHistoryTo(phone)
        assertEquals(listOf(listOf("1"), listOf("2"), listOf("3")), listOf("第一张", "第二张", "平板的").map { phone.songsOf(it) })
    }

    /** 本机已经有“Mix”，备份里的“mix”会改名成“mix 2”，不能和备份里本来就叫“mix 2”的那张混在一起 */
    @Test
    fun aRenamedPlaylistDoesNotSwallowAnother() = runTest {
        val phone = Device("手机", clock).also { it.library.ensureFavorites() }
        for ((name, id) in listOf("mix" to "1", "mix 2" to "2")) phone.library.addToPlaylist(phone.library.createPlaylist(name), listOf(song(id)))
        phone.backup().write(path)
        val tablet = Device("平板", clock).also { it.library.ensureFavorites() }
        tablet.library.addToPlaylist(tablet.library.createPlaylist("Mix"), listOf(song("3")))
        assertEquals(RestoreReport(2, 0, 2), tablet.backup().restore(path))
        assertEquals(setOf(listOf("1"), listOf("2"), listOf("3")), tablet.names().filter { it.startsWith("mix", ignoreCase = true) }.map { tablet.songsOf(it) }.toSet())
        // 再恢复一次还认得出是哪两张
        assertEquals(RestoreReport(0, 0, 0), tablet.backup().restore(path))
    }

    /** 重名的那张改叫别的，不能正好用掉备份里下一张的名字，不然再恢复一次两张就混在一起了 */
    @Test
    fun restoringTwiceKeepsNumberedPlaylistsApart() = runTest {
        val phone = Device("手机", clock).also { it.library.ensureFavorites() }
        phone.library.addToPlaylist(phone.library.createPlaylist("mix"), listOf(song("1")))
        phone.library.addToPlaylist(phone.library.createPlaylist("mix 2"), listOf(song("2")))
        phone.backup().write(path)
        val tablet = Device("平板", clock).also { it.library.ensureFavorites() }
        // 以前恢复过又删掉的，编号不能再用，只能靠名字认
        assertNotNull(tablet.backup().restore(path))
        tablet.library.deletePlaylists(tablet.library.playlists().filter { it.name in setOf("mix", "mix 2") }.map { it.id })
        tablet.library.createPlaylist("Mix")
        repeat(2) { assertNotNull(tablet.backup().restore(path)) }
        val songs = tablet.names().filter { it.startsWith("mix", ignoreCase = true) }.map { tablet.songsOf(it) }
        assertTrue(songs.all { it.size <= 1 }, songs.toString())
        assertEquals(setOf("1", "2"), songs.flatten().toSet())
    }

    /** 手机把“通勤”改名成“跑步”，又建了一张“通勤”。平板上还叫“通勤”的是改名前的那张，新的不能因为同名混进去 */
    @Test
    fun aRenamedPlaylistIsNotMistakenForTheNewOne() = runTest {
        val phone = Device("手机", clock).also { it.library.ensureFavorites() }
        val old = phone.library.createPlaylist("通勤")
        phone.library.addToPlaylist(old, listOf(song("1")))
        val tablet = Device("平板", clock).also { it.library.ensureFavorites() }
        phone.passHistoryTo(tablet)
        phone.library.renamePlaylist(old, "跑步")
        phone.library.addToPlaylist(phone.library.createPlaylist("通勤"), listOf(song("2")))
        phone.backup().write(path)
        assertEquals(1, assertNotNull(tablet.backup().restore(path)).createdPlaylists)
        assertEquals(listOf("1"), tablet.songsOf("通勤"))
        assertEquals(setOf(listOf("1"), listOf("2")), tablet.names().filter { "通勤" in it }.map { tablet.songsOf(it) }.toSet())
    }

    /** 现在是永久的，备份里那条限时的就算改得更晚也不能换掉它 */
    @Test
    fun aPermanentDislikeIsNotLoosenedByABackup() = runTest {
        val phone = Device("手机", clock).also { it.library.ensureFavorites() }
        val tablet = Device("平板", clock).also { it.library.ensureFavorites() }
        val (mine, saved) = listOf(tablet, phone).map { Dislikes(it.context, CoroutineScope(coroutineContext)) }
        mine.toggle(song("1"))
        saved.setDefaultRule(DislikeRule(false, 0, 7))
        saved.toggle(song("1"))
        saved.toggle(song("2"))
        phone.backup().write(path)
        tablet.backup().restore(path)
        val entries = tablet.context.database.use { dislikeBook() }.entries.associateBy { it.key }
        assertEquals(setOf(song("1").key, song("2").key), entries.keys)
        assertNull(assertNotNull(entries[song("1").key]).blockUntilMs)
        assertNotNull(assertNotNull(entries[song("2").key]).blockUntilMs)
    }

    @Test
    fun existingPlaylistsOnlyGainWhatIsMissing() = runTest {
        val phone = Device("手机", clock).also { it.library.ensureFavorites() }
        val list = phone.library.createPlaylist("通勤")
        phone.library.addToPlaylist(list, songs(3))
        phone.backup().write(path)
        phone.library.removeFromPlaylist(list, listOf(song("2").key))
        phone.library.addToPlaylist(list, listOf(song("9")))
        assertEquals(RestoreReport(0, 1, 1), phone.backup().restore(path))
        assertEquals(listOf("2", "9", "1", "3"), phone.songsOf("通勤"))
    }

    @Test
    fun statisticsClearedLaterStillComeBack() = runTest {
        val phone = Device("手机", clock).also { it.fill() }
        phone.backup().write(path)
        phone.listening.clear()
        assertEquals(0L, phone.heard())
        phone.backup().restore(path)
        assertEquals(60_000L, phone.heard())
        // 再听一次，恢复的部分还在；传到另一台设备也是全的
        phone.listening.record(song("1"), 30_000, ListeningSession())
        assertEquals(90_000L, phone.heard())
        val tablet = Device("平板", clock).also { it.library.ensureFavorites() }
        phone.sync.snapshot().use { assertTrue(tablet.sync.apply(it, true, tablet.sync.mutationVersion())) }
        assertEquals(90_000L, tablet.heard())
        phone.sync.snapshot().use { assertTrue(phone.sync.apply(it, true, phone.sync.mutationVersion())) }
        assertEquals(90_000L, phone.heard())
    }

    @Test
    fun aCollectionRemovedLaterComesBackAndStays() = runTest {
        val phone = Device("手机", clock).also { it.fill() }
        phone.backup().write(path)
        val album = phone.collections.saved().single()
        phone.collections.setSaved(album, false)
        val deletion = phone.sync.snapshot().use { it.data.favoritePlaylists.single() }
        phone.backup().restore(path)
        assertEquals(listOf(album.title), phone.collections.saved().map { it.title })
        val restored = phone.sync.snapshot().use { it.data.favoritePlaylists.single() }
        assertTrue(restored.modifiedAt > deletion.modifiedAt && !restored.isDeleted)
    }

    /** 删除记录已经传到平板，恢复之后照样要留得住，先后顺序也不变 */
    @Test
    fun historyClearedLaterComesBackAndSurvivesSync() = runTest {
        val phone = Device("手机", clock).also { it.fill() }
        val tablet = Device("平板", clock).also { it.library.ensureFavorites() }
        phone.library.recordPlay(song("3"))
        phone.backup().write(path)
        phone.library.removeFromHistory(listOf(song("3").key))
        phone.library.clearHistory()
        phone.passHistoryTo(tablet)
        phone.library.recordPlay(song("9"))
        phone.backup().restore(path)
        assertTrue(phone.sync.snapshot().use { it.data.recentPlayDeletions }.isEmpty())
        tablet.passHistoryTo(phone)
        phone.passHistoryTo(tablet)
        for (device in listOf(phone, tablet)) {
            assertEquals(listOf("3", "2", "1"), device.library.recentlyPlayed(9).map { it.song.id } - "9")
            assertEquals(4, device.library.recentlyPlayed(9).size)
        }
        // 再恢复一次不会又挪一遍
        val times = phone.library.recentlyPlayed(9)
        phone.backup().restore(path)
        assertEquals(times, phone.library.recentlyPlayed(9))
    }

    /** 只删了其中一首：备份里的歌还是原来的先后，备份里没有的那首时间不变 */
    @Test
    fun aSingleRestoredPlayKeepsItsPlace() = runTest {
        val phone = Device("手机", clock).also { it.library.ensureFavorites() }
        val tablet = Device("平板", clock).also { it.library.ensureFavorites() }
        for (id in listOf("1", "2", "3")) phone.library.recordPlay(song(id))
        phone.backup().write(path)
        phone.library.recordPlay(song("4"))
        phone.library.rememberPosition(song("3"), 5_000)
        val outside = phone.library.recentlyPlayed(9).single { it.song.id == "4" }
        phone.library.removeFromHistory(listOf(song("1").key))
        phone.passHistoryTo(tablet)
        time += 1_000
        phone.library.recordPlay(song("5"))
        val newest = phone.library.recentlyPlayed(1)
        phone.backup().restore(path)
        assertEquals(newest, phone.library.recentlyPlayed(1), "删除之后才听的不用动")
        tablet.passHistoryTo(phone)
        phone.passHistoryTo(tablet)
        for (device in listOf(phone, tablet)) assertEquals(listOf("5", "3", "2", "1", "4"), device.library.recentlyPlayed(9).map { it.song.id })
        assertEquals(outside, phone.library.recentlyPlayed(9).last())
        val resumed = phone.sync.snapshot().use { dataset -> dataset.data.recentPlays.single { it.songId == 3L } }
        assertEquals(5_000L, resumed.resumePositionMs)
    }

    /** 平板删掉了一首备份里没有的歌，手机恢复备份以后才收到，它不能又冒出来 */
    @Test
    fun aDeletionFromAnotherDeviceStillCountsAfterARestore() = runTest {
        val phone = Device("手机", clock).also { it.library.ensureFavorites() }
        val tablet = Device("平板", clock).also { it.library.ensureFavorites() }
        phone.library.recordPlay(song("1"))
        phone.backup().write(path)
        phone.library.recordPlay(song("2"))
        phone.passHistoryTo(tablet)
        tablet.library.removeFromHistory(listOf(song("2").key))
        phone.library.removeFromHistory(listOf(song("1").key))
        phone.backup().restore(path)
        tablet.passHistoryTo(phone)
        phone.passHistoryTo(tablet)
        for (device in listOf(phone, tablet)) assertEquals(listOf("1"), device.library.recentlyPlayed(9).map { it.song.id })
    }

    /** 先后恢复过两次。第二次恢复的歌要留住，不能连第一次恢复、后来又在别处删掉的也一起带回来 */
    @Test
    fun aLaterRestoreDoesNotUndoDeletionsOfEarlierOnes() = runTest {
        val phone = Device("手机", clock).also { it.library.ensureFavorites() }
        val tablet = Device("平板", clock).also { it.library.ensureFavorites() }
        phone.library.recordPlay(song("1"))
        phone.backup().write("$path-1")
        phone.library.removeFromHistory(listOf(song("1").key))
        phone.library.recordPlay(song("2"))
        phone.backup().write(path)
        phone.library.removeFromHistory(listOf(song("2").key))
        phone.backup().restore(path)
        phone.passHistoryTo(tablet)
        tablet.library.removeFromHistory(listOf(song("2").key))
        tablet.library.recordPlay(song("1"))
        tablet.library.removeFromHistory(listOf(song("1").key))
        phone.backup().restore("$path-1")
        tablet.passHistoryTo(phone)
        phone.passHistoryTo(tablet)
        for (device in listOf(phone, tablet)) assertEquals(listOf("1"), device.library.recentlyPlayed(9).map { it.song.id })
    }

    /** 删除记录来自时钟快一小时的平板，恢复的歌就比现在还晚。之后照样能放、能记进度、能清空 */
    @Test
    fun historyRestoredPastAFastClockCanStillBeUsed() = runTest {
        val phone = Device("手机", clock).also { it.library.ensureFavorites() }
        val tablet = Device("平板", { clock() + 3_600_000 }).also { it.library.ensureFavorites() }
        for (id in listOf("1", "2")) phone.library.recordPlay(song(id))
        phone.backup().write(path)
        phone.passHistoryTo(tablet)
        tablet.library.clearHistory()
        tablet.passHistoryTo(phone)
        assertEquals(emptyList(), phone.library.recentlyPlayed(9))
        phone.backup().restore(path)
        val restored = phone.library.recentlyPlayed(9)
        assertEquals(listOf("2", "1"), restored.map { it.song.id })

        for (position in listOf(60_000L, 20_000L)) {
            phone.library.rememberPosition(song("2"), position)
            phone.passHistoryTo(tablet)
            tablet.passHistoryTo(phone)
            assertEquals(position, phone.library.rememberedPosition(song("2")), "往回拖的进度不会被同步过的旧进度盖掉")
        }
        phone.library.recordPlay(song("7"))
        assertEquals(listOf("7", "2", "1"), phone.library.recentlyPlayed(9).map { it.song.id }, "刚放的排在最前")
        phone.passHistoryTo(tablet)
        phone.library.removeFromHistory(listOf(song("2").key))
        tablet.passHistoryTo(phone)
        assertEquals(listOf("7", "1"), phone.library.recentlyPlayed(9).map { it.song.id })
        phone.library.clearHistory()
        phone.passHistoryTo(tablet)
        tablet.passHistoryTo(phone)
        assertEquals(emptyList(), phone.library.recentlyPlayed(9))
        phone.library.recordPlay(song("7"))
        phone.library.recordPlay(song("8"))
        tablet.passHistoryTo(phone)
        phone.passHistoryTo(tablet)
        for (device in listOf(phone, tablet)) assertEquals(listOf("8", "7"), device.library.recentlyPlayed(9).map { it.song.id }, "清空以后重新听的留得住")
    }

    private object Host : SyncMergeHost {
        override val favoritesPlaylistId = SyncSystemPlaylists.FAVORITES_ID
        override val mergeSuccessMessage = ""
        override val initialUploadMessage = ""
        override fun systemPlaylist(id: Long, name: String): SyncSystemPlaylist? = null
        override fun localRenameMessage(name: String) = name
        override fun remoteRenameMessage(name: String) = name
    }

    /** 和真的同步用同一套合并规则，没写回去时也一样马上再来一次 */
    private suspend fun Device.passHistoryTo(other: Device) = sync.snapshot().use { mine ->
        assertTrue((1..2).any {
            other.sync.snapshot().use { theirs ->
                val merged = SyncDataMerger(Host).merge(theirs.data, mine.data, 0L).mergedData
                other.sync.apply(SyncDataset(merged, theirs.playback), true, other.sync.mutationVersion())
            }
        })
    }

    /** 安卓导出的样子：没有收藏的歌单，空值写成 null，多出不认识的字段 */
    @Test
    fun readsWhatAndroidWrites() = runTest {
        File(path).writeBytes(
            """{"version":"2.3","timestamp":1790000000000,"playlists":[
            {"id":-1001,"name":"我喜欢的音乐","songs":[{"id":186016,"name":"晴天","artist":"周杰伦","album":"Netease叶惠美","albumId":18905,"durationMs":269000,"coverUrl":"https://p1.music.126.net/a.jpg","mediaUri":null,"addedAt":1780000000000,"channelId":"netease","audioId":"186016","syncMembershipTokens":[{"deviceId":"a","counter":3}],"syncMetadataVersion":1,"legacyAddedAt":null}],"createdAt":0,"modifiedAt":1780000000000,"isDeleted":false,"songOrderVersion":2},
            {"id":1780000000001,"name":"夜里","songs":null,"futureField":{"a":[1,2]},"createdAt":1,"modifiedAt":2}],
            "recentPlays":[],"legacyLyricCandidates":null,"lyricOverrides":[],"dislikeEntries":[],"dislikeDeletions":[],"playbackStats":[],"playbackStatBuckets":[],"somethingNew":1,"playbackStatsClearedAt":0,"exportDate":"2026-12-23_10-00-00"}"""
                .encodeToByteArray()
        )
        val phone = Device("手机", clock).also { it.library.ensureFavorites() }
        assertEquals(RestoreReport(1, 1, 1), phone.backup().restore(path))
        assertEquals(listOf("晴天" to "叶惠美"), phone.library.playlistSongs(-1001).map { it.title to it.album })
        assertTrue("夜里" in phone.names())
    }

    @Test
    fun otherFilesAreLeftAlone() = runTest {
        val phone = Device("手机", clock).also { it.library.ensureFavorites() }
        for (text in listOf("", "not json", "[]", "{}", """{"version":"9.0","playlists":[]}""")) {
            File(path).writeBytes(text.encodeToByteArray())
            assertNull(phone.backup().restore(path))
        }
    }
}
