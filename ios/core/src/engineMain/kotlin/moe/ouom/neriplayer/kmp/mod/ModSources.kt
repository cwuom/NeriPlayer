package moe.ouom.neriplayer.kmp.mod

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import moe.ouom.neriplayer.kmp.model.CollectionDetail
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.DetailSection
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.SearchPage
import moe.ouom.neriplayer.kmp.model.SectionKind
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.playback.Subscription
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.audio.LxPlatform
import moe.ouom.neriplayer.mod.audio.ModCatalog
import moe.ouom.neriplayer.mod.audio.ModPlaylist
import moe.ouom.neriplayer.mod.audio.ModPlaylistEdits
import moe.ouom.neriplayer.mod.audio.ModSongPage
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.page.ModBars
import moe.ouom.neriplayer.mod.store.InstalledMod

/** 这个音源现在需不需要用户去登录。[NOT_ALLOWED] 是能登录，但用户还没有给它登录的权限 */
enum class ModSourceLogin { NOT_NEEDED, NOT_ALLOWED, MISSING, EXPIRED }

/** 一个能浏览的来源：模组自己的音源，或者洛雪脚本支持的某个平台 */
data class ModSource(
    val id: String,
    /** 洛雪的平台由界面按 [platform] 起名，这里为空 */
    val name: String,
    /** 洛雪平台的缩写 tx、kg、wy，其余为空 */
    val platform: String = "",
    /** 几个来源共同的名字，好几个脚本合在一起时为空 */
    val family: String = name,
    val canSearch: Boolean = false, val canExplore: Boolean = false, val hasPlaylists: Boolean = false,
    val canCreate: Boolean = false, val canAdd: Boolean = false, val canRemove: Boolean = false,
    val accountName: String? = null, val login: ModSourceLogin = ModSourceLogin.NOT_NEEDED,
    /** 不为空时这个标签是模组自己的一个页面，没有上面那些 */
    val page: ModPageLink? = null, val shapes: List<ModShape> = emptyList()
)

/** [missing] 是在这个音源里没找到同一首的有几首 */
class ModAdded(val added: Int, val missing: Int)

/** 浏览模组的音源：搜索、推荐、账号里的歌单。歌单用 [CollectionRef] 表示，和平台的歌单共用同一个页面 */
class ModSources internal constructor(
    private val manager: ModManager, private val catalog: ModCatalog, private val songs: SongBridge, private val ui: CoroutineScope
) {
    private val edits = ModPlaylistEdits(manager, catalog)
    private val troubles = ConcurrentHashMap<String, ModTrouble>()
    private val turn = Mutex()

    /** 每次搜索、每张歌单已经给过哪些歌，新用到的排在后面 */
    private val trails = LinkedHashMap<String, HashSet<String?>>()

    fun observe(onChange: (List<ModSource>) -> Unit): Subscription = Subscription(ui.launch {
        manager.mods.map(::sources).distinctUntilChanged().collect { onChange(it) }
    })

    /** 这个来源最近一次没取到内容是因为什么 */
    fun trouble(sourceId: String): ModTrouble? = troubles[sourceId]

    private fun sources(mods: List<InstalledMod>): List<ModSource> {
        val usable = mods.filter { it.running && it.isGranted(ModPermission.Source) }
        return usable.mapNotNull(::own) + scripted(usable.filter { it.contributions.lxSources.isNotEmpty() }) + tabs(mods, ModBars.LIBRARY_TAB) +
            tabs(mods, ModBars.EXPLORE_TAB)
    }

    /** 模组放在媒体库和探索页里的标签，和音源排在一起 */
    private fun tabs(mods: List<InstalledMod>, place: String): List<ModSource> = ModBars.tabs(mods, place).map {
        ModSource(
            "${it.modId}/$place/${it.id}", it.title, canExplore = place == ModBars.EXPLORE_TAB, hasPlaylists = place == ModBars.LIBRARY_TAB,
            page = ModPageLink(it.modId, it.target), shapes = it.icon?.shapes().orEmpty()
        )
    }

    private fun own(mod: InstalledMod): ModSource? {
        val source = mod.contributions.source ?: return null
        val methods = source.methods.toSet()
        return ModSource(
            mod.id, source.name, canSearch = SEARCH in methods, canExplore = "explore" in methods, hasPlaylists = "playlists" in methods,
            canCreate = edits.canCreate(mod), canAdd = edits.canAdd(mod), canRemove = edits.canRemove(mod), accountName = mod.accountName, login = login(mod)
        )
    }

    private fun login(mod: InstalledMod): ModSourceLogin = when {
        mod.contributions.source?.login == null -> ModSourceLogin.NOT_NEEDED
        !mod.isGranted(ModPermission.Account) -> ModSourceLogin.NOT_ALLOWED
        mod.accountName == null -> ModSourceLogin.MISSING
        mod.accountExpired -> ModSourceLogin.EXPIRED
        else -> ModSourceLogin.NOT_NEEDED
    }

    /** 洛雪脚本自己不会搜索，歌由应用来搜，所以按脚本支持的平台列出来 */
    private fun scripted(scripts: List<InstalledMod>): List<ModSource> {
        val family = scripts.singleOrNull()?.manifest?.name.orEmpty()
        return LxPlatform.entries.filter { platform -> scripts.any { platform.id in it.contributions.lxSources } }
            .map { ModSource(it.sourceId, "", it.id, family, canSearch = true) }
    }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun explore(sourceId: String): List<DetailSection> = browsing(sourceId) {
        catalog.explore(sourceId).map { DetailSection(SectionKind.OTHER, it.playlists.map(::ref), songs.songs(it.songs), it.title) }
    }

    internal suspend fun search(sourceId: String, query: String, cursor: String?): SearchPage = browsing(sourceId) {
        val page = cursor?.toIntOrNull() ?: 1
        follow("search $sourceId $query", page, catalog.search(sourceId, query, page))
    }

    internal suspend fun playlists(sourceId: String): List<CollectionRef> =
        browsing(sourceId) { catalog.playlists(sourceId).map(::ref).distinctBy(CollectionRef::key) }

    internal suspend fun detail(ref: CollectionRef): CollectionDetail =
        more(ref, null).let { CollectionDetail(ref.copy(subtitle = ""), ref.subtitle, it.songs, next = it.cursor) }

    internal suspend fun more(ref: CollectionRef, cursor: String?): SearchPage {
        val playlist = playlist(ref)
        val page = cursor?.toIntOrNull() ?: 1
        return browsing(playlist.modId) { follow(ref.key, page, catalog.playlistSongs(playlist, page)) }
    }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun create(sourceId: String, title: String): CollectionRef = modGuarded { ref(edits.create(sourceId, title.trim())) }

    /** 别处来的歌先在这个音源里找同一首，拿不准的不加 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun add(ref: CollectionRef, songs: List<Song>): ModAdded =
        modGuarded { edits.add(playlist(ref), this.songs.items(songs)).let { ModAdded(it.added, it.missing.size) } }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun remove(ref: CollectionRef, songs: List<Song>) = modGuarded { edits.remove(playlist(ref), this.songs.items(songs)) }

    private suspend fun <T> browsing(sourceId: String, load: suspend () -> T): T = modGuarded {
        try {
            load().also { troubles.remove(sourceId) }
        } catch (error: IOException) {
            troubles[sourceId] = troubleOf(error)
            throw error
        }
    }

    /** 有的来源翻到头以后会一直重复最后一页，没有新歌就停下 */
    private suspend fun follow(request: String, page: Int, loaded: ModSongPage): SearchPage {
        val isFresh = turn.withLock {
            val known = trails.remove(request).takeIf { page > 1 } ?: HashSet()
            trails[request] = known
            if (trails.size > MAX_TRAILS) trails.remove(trails.keys.first())
            loaded.songs.count { known.add(it.audioId) } > 0
        }
        val hasMore = loaded.hasMore && isFresh
        return SearchPage(songs.songs(loaded.songs), hasMore = hasMore, cursor = if (hasMore) "${page + 1}" else null)
    }

    private fun ref(playlist: ModPlaylist) = CollectionRef(
        Platform.MOD, CollectionKind.PLAYLIST, "${playlist.modId}:${playlist.id}", playlist.title, playlist.description, playlist.coverUrl,
        playlist.songCount ?: 0, isEditable = playlist.editable
    )

    internal fun playlist(modId: String, given: JsonElement): CollectionRef? = catalog.playlistOf(modId, given)?.let(::ref)

    /** 模组标识里没有冒号，第一个冒号后面都是歌单自己的编号 */
    private fun playlist(ref: CollectionRef) = ModPlaylist(ref.id.substringBefore(':'), ref.id.substringAfter(':'), ref.title, editable = ref.isEditable)

    private companion object {
        const val SEARCH = "search"
        const val MAX_TRAILS = 16
    }
}
