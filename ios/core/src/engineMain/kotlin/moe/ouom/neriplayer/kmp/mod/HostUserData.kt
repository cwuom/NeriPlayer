package moe.ouom.neriplayer.kmp.mod

import java.io.IOException
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.mod.broker.ModLibraryPlaylist
import moe.ouom.neriplayer.mod.broker.ModLyrics
import moe.ouom.neriplayer.mod.broker.data.ModCollection
import moe.ouom.neriplayer.mod.broker.data.ModConsent
import moe.ouom.neriplayer.mod.broker.data.ModDownloadPage
import moe.ouom.neriplayer.mod.broker.data.ModDownloads
import moe.ouom.neriplayer.mod.broker.data.ModHistory
import moe.ouom.neriplayer.mod.broker.data.ModHistoryQuery
import moe.ouom.neriplayer.mod.broker.data.ModHistorySummary
import moe.ouom.neriplayer.mod.broker.data.ModLibraryEdits
import moe.ouom.neriplayer.mod.broker.data.ModPlatformShelves
import moe.ouom.neriplayer.mod.broker.data.ModPlayedDay
import moe.ouom.neriplayer.mod.broker.data.ModPlayedGroup
import moe.ouom.neriplayer.mod.broker.data.ModPlayedSong
import moe.ouom.neriplayer.mod.broker.data.ModPlays
import moe.ouom.neriplayer.mod.broker.data.ModSavedCollections
import moe.ouom.neriplayer.mod.broker.data.ModUserData

internal fun hostUserData(screen: HostScreen) = ModUserData(
    NotYet, NotYet, NotYet, NotYet, NotYet, ModConsent { modName, request -> screen.confirm(modName, request) }
)

/** 还没有接上的几样，接好一样就从这里拿掉一样 */
private object NotYet : ModHistory, ModDownloads, ModLibraryEdits, ModSavedCollections, ModPlatformShelves {
    private fun missing(): Nothing = throw IOException("not available on iOS yet")
    override suspend fun summary(query: ModHistoryQuery): ModHistorySummary = missing()
    override suspend fun records(query: ModHistoryQuery): List<ModPlayedSong> = missing()
    override suspend fun songs(query: ModHistoryQuery): List<ModPlayedSong> = missing()
    override suspend fun artists(query: ModHistoryQuery): List<ModPlayedGroup> = missing()
    override suspend fun albums(query: ModHistoryQuery): List<ModPlayedGroup> = missing()
    override suspend fun days(query: ModHistoryQuery): List<ModPlayedDay> = missing()
    override suspend fun of(songs: List<SongItem>): List<ModPlays?> = missing()
    override suspend fun list(query: String, after: Int, limit: Int): ModDownloadPage = missing()
    override suspend fun has(songs: List<SongItem>): List<Boolean> = missing()
    override suspend fun start(songs: List<SongItem>): Int = missing()
    override suspend fun delete(songs: List<SongItem>): Int = missing()
    override suspend fun own(playlistId: Long): ModLibraryPlaylist = missing()
    override suspend fun rename(playlistId: Long, title: String): String = missing()
    override suspend fun reorder(playlistId: Long, songs: List<SongItem>) = missing()
    override suspend fun delete(playlistId: Long) = missing()
    override suspend fun all(): List<ModCollection> = missing()
    override suspend fun songs(item: ModCollection): List<SongItem> = missing()
    override suspend fun save(item: ModCollection, songs: List<SongItem>) = missing()
    override suspend fun remove(item: ModCollection) = missing()
    override suspend fun offers(platform: String): List<String> = missing()
    override suspend fun collections(platform: String, what: String): List<ModCollection> = missing()
    override suspend fun tracks(platform: String, what: String): List<SongItem> = missing()
    override suspend fun song(platform: String, id: String): SongItem? = missing()
    override suspend fun lyrics(platform: String, id: String): ModLyrics? = missing()
}
