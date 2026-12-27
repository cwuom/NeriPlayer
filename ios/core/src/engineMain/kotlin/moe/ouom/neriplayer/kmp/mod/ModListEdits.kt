package moe.ouom.neriplayer.kmp.mod

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.DetailSection
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.SearchPage
import moe.ouom.neriplayer.kmp.model.Shelf
import moe.ouom.neriplayer.kmp.model.ShelfId
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.guarded
import moe.ouom.neriplayer.kmp.playback.Subscription
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.audio.ModSongs
import moe.ouom.neriplayer.mod.hook.ModCard
import moe.ouom.neriplayer.mod.hook.ModLists
import moe.ouom.neriplayer.mod.manifest.ModHook
import moe.ouom.neriplayer.mod.store.ModAnswerer
import moe.ouom.neriplayer.ui.viewmodel.mod.ModSearchWords

/** 有没有模组要整理歌单和首页，没有时是 0。数字变了就是模组、授权或设置变了，之前的答案要重新问 */
data class ModArranging(val playlists: Int = 0, val shelves: Int = 0)

/** 让模组改搜索的文字、整理搜索结果、歌单和首页推荐。歌单和首页先照原样显示，模组答了再换上 */
class ModListEdits internal constructor(private val manager: ModManager, private val songs: SongBridge, private val ui: CoroutineScope) {
    private val lists = ModLists(manager)
    private val words = ModSearchWords(lists::query)

    fun observe(onChange: (ModArranging) -> Unit): Subscription = Subscription(ui.launch {
        val playlists = Turns()
        val shelves = Turns()
        manager.mods.map {
            ModArranging(playlists.count(manager.answering(ModHook.LoadPlaylist)), shelves.count(manager.answering(ModHook.Recommendations)))
        }.distinctUntilChanged().collect { onChange(it) }
    })

    private class Turns {
        private var last = emptyList<ModAnswerer>()
        private var changes = 0

        fun count(now: List<ModAnswerer>): Int {
            if (now != last) changes++
            last = now
            return if (now.isEmpty()) 0 else changes
        }
    }

    // region 搜索

    /** [load] 拿到的是真正要搜的文字。本机和服务器上的歌是用户自己的，照原样搜 */
    internal suspend fun search(
        platform: Platform, sourceId: String?, query: String, isFirstPage: Boolean, load: suspend (words: String) -> SearchPage
    ): SearchPage {
        val source = when (platform) {
            Platform.NETEASE -> ModSongs.SOURCE_NETEASE
            Platform.BILIBILI -> ModSongs.SOURCE_BILIBILI
            Platform.YOUTUBE -> ModSongs.SOURCE_YOUTUBE
            Platform.MOD -> sourceId
            Platform.SUBSONIC, Platform.LOCAL -> null
        } ?: return load(query)
        val found = load(words.of(source, query, page = if (isFirstPage) 1 else 2))
        return found.copy(songs = songs.arranged(found.songs) { lists.search(source, query, it) })
    }

    // endregion

    // region 歌单

    /** 歌手页和一个视频的分集不是歌单，不问。视频收藏夹只能挑选和排序，不能改名 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun playlist(ref: CollectionRef, songs: List<Song>): List<Song> {
        val (source, id) = place(ref) ?: return songs
        return arrange(songs) { items ->
            if (ref.platform == Platform.BILIBILI) lists.playlistOf(source, id, ref.title, items) { it } else lists.playlist(source, id, ref.title, items)
        }
    }

    /** 本地歌单只能挑选和排序，改过名字的歌会被写回用户自己的歌单 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun localPlaylist(id: Long, title: String, songs: List<Song>): List<Song> =
        arrange(songs) { lists.playlist(ModSongs.SOURCE_LOCAL, id.toString(), title, it) }

    private suspend fun arrange(songs: List<Song>, change: suspend (List<SongItem>) -> List<SongItem>): List<Song> =
        guarded { withContext(Dispatchers.Default) { this@ModListEdits.songs.arranged(songs, change) } }

    /** 来源和编号的写法和安卓一样 */
    private fun place(ref: CollectionRef): Pair<String, String>? = when (ref.platform) {
        Platform.NETEASE -> when (ref.kind) {
            CollectionKind.ARTIST, CollectionKind.CREATOR_ITEMS -> null
            CollectionKind.ALBUM -> ModSongs.SOURCE_NETEASE to "album-${ref.id}"
            CollectionKind.PODCAST -> "netease-podcast" to ref.id
            else -> ModSongs.SOURCE_NETEASE to ref.id
        }
        Platform.BILIBILI -> when (ref.kind) {
            CollectionKind.FAVORITE_FOLDER -> if (ref.ownerId.isEmpty()) "created_favorite" else "collected_favorite"
            CollectionKind.SEASON -> "collection"
            CollectionKind.SERIES -> "series"
            CollectionKind.WATCH_LATER -> "watch_later"
            else -> null
        }?.let { ModSongs.SOURCE_BILIBILI to "$it-${ref.id}" }
        Platform.YOUTUBE -> if (ref.kind == CollectionKind.PLAYLIST || ref.kind == CollectionKind.ALBUM) ModSongs.SOURCE_YOUTUBE to ref.id else null
        // 交出去的只有摘要，看不出是哪台服务器
        Platform.SUBSONIC -> if (ref.kind == CollectionKind.ARTIST) null else ModSongs.SOURCE_SERVER to ref.key
        Platform.MOD -> ref.id.substringBefore(':') to ref.id.substringAfter(':')
        Platform.LOCAL -> null
    }

    // endregion

    // region 首页

    /** 模组把一组全拿掉时返回空的，界面连标题一起不显示 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun shelf(shelf: Shelf): Shelf {
        val (source, section) = section(shelf.id) ?: return shelf
        val songs = when {
            shelf.songs.isEmpty() -> shelf.songs
            // 安卓把这一组视频当成卡片交给模组
            shelf.id == ShelfId.BILI_HOT -> guarded { lists.recommendedCards(source, section, shelf.songs) { ModCard(it.id, it.title, it.artist) } }
            else -> arrange(shelf.songs) { lists.recommendedSongs(source, section, it) }
        }
        return shelf.copy(songs = songs, collections = cards(source, section, shelf.collections))
    }

    /** YouTube Music 首页的一排，也可能被拿空 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun youtubeSection(row: DetailSection): DetailSection {
        val source = ModSongs.SOURCE_YOUTUBE
        val songs = if (row.songs.isEmpty()) row.songs else guarded {
            lists.recommendedCards(source, row.title, row.songs) { ModCard(it.id, it.title, it.artist) }
        }
        return row.copy(songs = songs, collections = cards(source, row.title, row.collections))
    }

    private suspend fun cards(source: String, section: String, items: List<CollectionRef>): List<CollectionRef> =
        if (items.isEmpty()) items else guarded { lists.recommendedCards(source, section, items) { ModCard(it.id, it.title, it.subtitle) } }

    /** 安卓也有的几组用同样的名字。服务器上的是用户自己的内容，不问；播客和安卓一样不交给模组整理 */
    private fun section(id: ShelfId): Pair<String, String>? = when (id) {
        ShelfId.DAILY_SONGS -> "daily_recommend"
        ShelfId.DAILY_PLAYLISTS -> "daily_resource"
        ShelfId.RECOMMENDED_PLAYLISTS -> "personalized"
        ShelfId.SELECTED_PLAYLISTS -> "high_quality"
        ShelfId.RADAR_PLAYLISTS -> "radar_playlists"
        ShelfId.PRIVATE_RADAR -> "personal_radar"
        ShelfId.LATEST_SONGS -> "personalized_new_songs"
        ShelfId.SOARING_SONGS -> "top_soaring"
        ShelfId.HOT_SONGS -> "top_hot"
        ShelfId.NEW_SONGS -> "top_new"
        ShelfId.LATEST_ALBUMS, ShelfId.HOT_ARTISTS, ShelfId.CHARTS -> id.name.lowercase()
        ShelfId.BILI_HOT -> return ModSongs.SOURCE_BILIBILI to "music_hot"
        ShelfId.BILI_CHARTS -> return ModSongs.SOURCE_BILIBILI to "music_charts"
        ShelfId.YOUTUBE_PICKS -> return ModSongs.SOURCE_YOUTUBE to "picks"
        ShelfId.SERVER_RECENT, ShelfId.SERVER_RANDOM, ShelfId.PODCASTS, ShelfId.HOT_PODCASTS -> return null
    }.let { ModSongs.SOURCE_NETEASE to it }

    // endregion
}
