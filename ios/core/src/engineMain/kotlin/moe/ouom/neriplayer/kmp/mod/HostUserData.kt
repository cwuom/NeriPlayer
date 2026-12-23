package moe.ouom.neriplayer.kmp.mod

import moe.ouom.neriplayer.kmp.library.CollectionStore
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.library.ListeningStore
import moe.ouom.neriplayer.mod.audio.ModSongs
import moe.ouom.neriplayer.mod.broker.data.ModConsent
import moe.ouom.neriplayer.mod.broker.data.ModUserData

/** 用户自己的更多数据。会删掉东西或者要用流量的，每次都由 [screen] 弹窗问过用户 */
internal fun hostUserData(
    screen: HostScreen, songs: SongBridge, library: LibraryStore, listening: ListeningStore, collections: CollectionStore, platforms: List<HostAccount>,
    nowMs: () -> Long
): ModUserData {
    val shelves = HostShelves(platforms)
    return ModUserData(
        history = HostHistory(listening, songs, nowMs),
        downloads = HostDownloads(library, songs, screen),
        playlists = HostPlaylistEdits(library, songs),
        saved = HostCollections(collections, songs) { id -> shelves.origin(ModSongs.SOURCE_BILIBILI, id) },
        shelves = shelves,
        consent = ModConsent { modName, request -> screen.confirm(modName, request) }
    )
}
