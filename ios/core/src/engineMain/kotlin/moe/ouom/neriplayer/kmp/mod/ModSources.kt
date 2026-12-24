package moe.ouom.neriplayer.kmp.mod

import kotlinx.coroutines.flow.combine
import moe.ouom.neriplayer.kmp.net.percentEncode
import moe.ouom.neriplayer.mod.audio.ModHome
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import moe.ouom.neriplayer.kmp.model.CollectionDetail
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.DetailSection
import moe.ouom.neriplayer.kmp.model.FeedPage
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.SearchKind
import moe.ouom.neriplayer.kmp.model.SearchPage
import moe.ouom.neriplayer.kmp.model.SectionKind
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.playback.Subscription
import moe.ouom.neriplayer.mod.ModManager
import moe.ouom.neriplayer.mod.audio.LxPlatform
import moe.ouom.neriplayer.mod.audio.ModAlbum
import moe.ouom.neriplayer.mod.audio.ModArtist
import moe.ouom.neriplayer.mod.audio.ModCatalog
import moe.ouom.neriplayer.mod.audio.ModExploreSection
import moe.ouom.neriplayer.mod.audio.ModItems
import moe.ouom.neriplayer.mod.audio.ModListType
import moe.ouom.neriplayer.mod.audio.ModPage
import moe.ouom.neriplayer.mod.audio.ModPlaylist
import moe.ouom.neriplayer.mod.audio.ModPlaylistEdits
import moe.ouom.neriplayer.mod.audio.ModSongPage
import moe.ouom.neriplayer.mod.audio.listType
import moe.ouom.neriplayer.mod.manifest.ModListKind
import moe.ouom.neriplayer.mod.manifest.ModPageTarget
import moe.ouom.neriplayer.mod.manifest.ModPermission
import moe.ouom.neriplayer.mod.page.ModBars
import moe.ouom.neriplayer.mod.source.ModCollections
import moe.ouom.neriplayer.mod.source.ModRadio
import moe.ouom.neriplayer.mod.store.InstalledMod

/** 这个音源现在需不需要用户去登录。[NOT_ALLOWED] 是能登录，但用户还没有给它登录的权限 */
enum class ModSourceLogin { NOT_NEEDED, NOT_ALLOWED, MISSING, EXPIRED }

/** 能搜的一类。[title] 为空时按 [type] 用应用自己的叫法 */
data class ModSourceKind(val id: String, val title: String, val type: SearchKind)

/** 音源放在首页的一排，用户可以拖动和藏起来。[key] 存进首页的顺序里，和安卓的写法一样 */
data class ModHomeShelf(val key: String, val section: DetailSection)

/** 探索页的一个分类 */
data class ModTopic(val id: String, val title: String)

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
    val page: ModPageLink? = null, val shapes: List<ModShape> = emptyList(),
    /** 媒体库和探索里不用应用画的，换成模组自己的这一页。标签还是音源的，登录提示和歌曲菜单里的“添加到歌单”都不变 */
    val libraryPage: ModPageLink? = null, val explorePage: ModPageLink? = null,
    /** 空的就是只能搜歌 */
    val kinds: List<ModSourceKind> = emptyList(),
    val topics: List<ModTopic> = emptyList(),
    val canSuggest: Boolean = false,
    /** 账号里收藏的专辑和关注的歌手，歌单在 [hasPlaylists] */
    val hasAlbums: Boolean = false, val hasArtists: Boolean = false,
    /** 平台能自己选歌一直放下去 */
    val hasRadio: Boolean = false,
    /** 画得出专辑页和歌手页，歌曲菜单里才有对应的入口 */
    val opensAlbums: Boolean = false, val opensArtists: Boolean = false,
    /** 变了说明模组换了一份或者换了账号，从它那里取到的内容要重新取 */
    val owner: String = ""
)

/** 评论没取到的原因记在这个名下，查的时候也用它 */
internal fun commentsOf(sourceId: String): String = "$sourceId/comments"

/** 账号里的一组歌单，[title] 是音源写的，没有写的排在最前面 */
data class ModPlaylistGroup(val title: String, val playlists: List<CollectionRef>)

/** [missing] 是在这个音源里没找到同一首的有几首 */
class ModAdded(val added: Int, val missing: Int)

/** 浏览模组的音源：搜索、推荐、账号里的歌单，还有它的专辑和歌手。都用 [CollectionRef] 表示，和平台的共用同一个页面 */
class ModSources internal constructor(
    private val manager: ModManager, private val catalog: ModCatalog, private val songs: SongBridge, private val ui: CoroutineScope
) {
    private val edits = ModPlaylistEdits(manager, catalog)
    private val radio = ModRadio(manager)
    private val collections = ModCollections(manager)
    private val troubles = ConcurrentHashMap<String, ModTrouble>()
    private val turn = Mutex()

    /** 每次搜索、每张歌单已经给过哪些内容，新用到的排在后面 */
    private val trails = LinkedHashMap<String, HashSet<String?>>()

    fun observe(onChange: (List<ModSource>) -> Unit): Subscription = Subscription(ui.launch {
        // 更新以后重新启动要几秒，标签先沿用原来的
        manager.steadyMods.filterNotNull().map(::sources).distinctUntilChanged().collect { onChange(it) }
    })

    /** 这个来源最近一次没取到内容是因为什么 */
    fun trouble(sourceId: String): ModTrouble? = troubles[sourceId]

    private fun sources(mods: List<InstalledMod>): List<ModSource> {
        val usable = mods.filter { it.running && it.isGranted(ModPermission.Source) }
        return usable.mapNotNull(::own) + scripted(usable.filter { it.contributions.lxSources.isNotEmpty() }) + tabs(mods, ModBars.LIBRARY_TAB) +
            tabs(mods, ModBars.EXPLORE_TAB)
    }

    /** 模组放在媒体库和探索页里的标签，和音源排在一起 */
    private fun tabs(mods: List<InstalledMod>, place: String): List<ModSource> = ModBars.tabs(mods, place).filterNot { it.forSource }.map {
        ModSource(
            "${it.modId}/$place/${it.id}", it.title, canExplore = place == ModBars.EXPLORE_TAB, hasPlaylists = place == ModBars.LIBRARY_TAB,
            page = ModPageLink(it.modId, it.target), shapes = it.icon?.shapes().orEmpty()
        )
    }

    private fun ownPage(mod: InstalledMod, place: String): ModPageLink? =
        ModBars.tabs(listOf(mod), place).firstOrNull { it.forSource }?.let { ModPageLink(it.modId, it.target) }

    private fun own(mod: InstalledMod): ModSource? {
        val source = mod.contributions.source ?: return null
        return ModSource(
            mod.id, source.name, canSearch = source.supports(SEARCH), canExplore = source.supports("explore"), hasPlaylists = source.supports("playlists"),
            canCreate = edits.canCreate(mod), canAdd = edits.canAdd(mod), canRemove = edits.canRemove(mod), accountName = mod.accountName, login = login(mod),
            shapes = source.icon?.shapes().orEmpty(), libraryPage = ownPage(mod, ModBars.LIBRARY_TAB), explorePage = ownPage(mod, ModBars.EXPLORE_TAB),
            kinds = source.kinds.map { ModSourceKind(it.id, it.title.orEmpty(), it.listType.searched) },
            topics = source.tags.map { ModTopic(it.id, it.title) }, canSuggest = source.supports("suggest"),
            hasAlbums = source.supports("savedAlbums"), hasArtists = source.supports("savedArtists"), hasRadio = radio.canStart(mod.id, song = null),
            opensAlbums = source.supports("album"), opensArtists = source.supports("artist"), owner = mod.contentOwner
        )
    }

    internal fun login(mod: InstalledMod): ModSourceLogin = when {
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

    // region 浏览

    /** [topic] 是用户选的分类，[cursor] 是上一页给的 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun explore(sourceId: String, topic: String?, cursor: String?): FeedPage = browsing(sourceId) {
        val page = pageOf(cursor)
        val loaded = catalog.explore(sourceId, topic, page)
        FeedPage(sections(sourceId, loaded.sections), next = "${page + 1}".takeIf { loaded.hasMore && loaded.sections.isNotEmpty() })
    }

    /** 首页上由音源放的几排。先给上次存下的，不启动模组，取到新的再给一次 */
    fun observeHome(onChange: (List<ModHomeShelf>) -> Unit): Subscription = Subscription(ui.launch {
        manager.awaitLoaded()
        manager.home.open()
        combine(manager.mods.map { it.filter(ModHome::hasHome) }.distinctUntilChanged(), manager.home.sections, ::Pair).map { (mods, given) ->
            mods.flatMap { mod ->
                val owner = mod.contributions.source?.name ?: mod.manifest.name
                val own = given[mod.id]?.of(mod).orEmpty()
                own.zip(sections(mod.id, own)) { section, shown -> ModHomeShelf("mod:${mod.id}:${percentEncode(section.id)}", shown.copy(title = shown.title.ifBlank { owner })) }
            }
        }.distinctUntilChanged().collect { onChange(it) }
    })

    /** 不久前刚取过的不再取，[isForced] 时都重新取。没取到的留着原来的 */
    @Throws(CancellationException::class)
    suspend fun refreshHome(isForced: Boolean) {
        manager.awaitLoaded()
        manager.home.refresh(isForced)
    }

    private suspend fun sections(modId: String, given: List<ModExploreSection>): List<DetailSection> = given.map {
        DetailSection(
            SectionKind.OTHER, refs(it.items), songs.songs(it.songs), it.title, more = if (it.more) itemsRef(modId, it) else null
        )
    }

    /** [kindId] 为空时搜歌 */
    internal suspend fun search(sourceId: String, query: String, kindId: String?, cursor: String?): SearchPage = browsing(sourceId) {
        val page = pageOf(cursor)
        val kind = manager.find(sourceId)?.contributions?.source?.kinds?.firstOrNull { it.id == kindId }
        follow("search $sourceId $kindId $query", page, catalog.search(sourceId, query, page, kind))
    }

    /** 搜索建议。[text] 为空时是大家都在搜的 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun suggest(sourceId: String, text: String): List<String> = modGuarded { catalog.suggest(sourceId, text) }

    internal suspend fun playlists(sourceId: String): List<CollectionRef> =
        browsing(sourceId) { catalog.playlists(sourceId).map(::ref).distinctBy(CollectionRef::key) }

    /** 账号里的歌单，照音源分的组排 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun playlistGroups(sourceId: String): List<ModPlaylistGroup> = browsing(sourceId) {
        catalog.playlists(sourceId).distinctBy(ModPlaylist::id).groupBy(ModPlaylist::group).toList().sortedBy { (title, _) -> title.isNotEmpty() }
            .map { (title, playlists) -> ModPlaylistGroup(title, playlists.map(::ref)) }
    }

    /** 账号里收藏的专辑，[isArtists] 时是关注的歌手。[page] 从 1 开始 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun saved(sourceId: String, isArtists: Boolean, page: Int): SearchPage = browsing(sourceId) {
        val found = if (isArtists) collections.artists(sourceId, page) else collections.albums(sourceId, page)
        SearchPage(collections = found.items.mapNotNull { it.ref() }, hasMore = found.hasMore)
    }

    internal suspend fun detail(ref: CollectionRef): CollectionDetail = browsing(ref.modId) {
        when (ref.kind) {
            CollectionKind.ARTIST -> artistDetail(ref)
            CollectionKind.ALBUM -> {
                val loaded = catalog.albumSongs(album(ref), 1)
                val album = loaded.album ?: album(ref)
                val listed = follow(ref.key, 1, loaded.page)
                CollectionDetail(ref(album), album.description, listed.songs, next = listed.cursor)
            }
            else -> {
                val loaded = catalog.playlistSongs(playlist(ref), 1)
                val playlist = loaded.playlist ?: playlist(ref)
                val listed = follow(ref.key, 1, loaded.page)
                // 简介在页面上另外显示，标题下面只写是谁的歌单
                CollectionDetail(ref(playlist).copy(subtitle = playlist.creator), playlist.description, listed.songs, next = listed.cursor)
            }
        }
    }

    /** 歌曲那一栏直接列出来，其余几栏各露出一排，点“全部”再看完整的 */
    private suspend fun artistDetail(ref: CollectionRef): CollectionDetail = coroutineScope {
        val page = catalog.artist(artist(ref))
        val tabs = page.tabs.take(MAX_ARTIST_TABS)
        val lists = tabs.map { tab -> async { runCatchingIo { catalog.artistItems(page.artist, tab, 1) } } }.awaitAll()
        if (lists.isNotEmpty() && lists.all { it.isFailure }) lists.first().getOrThrow()
        val main = tabs.indexOfFirst { it.listType == ModListType.Songs }
        val listed = lists.getOrNull(main)?.getOrNull()?.let { follow("${ref.key} ${tabs[main].id}", 1, it) } ?: SearchPage()
        val shelves = tabs.indices.filter { it != main }.mapNotNull { index ->
            val loaded = lists[index].getOrNull()?.takeUnless { it.items.isEmpty } ?: return@mapNotNull null
            val tab = tabs[index]
            DetailSection(
                tab.sectionKind, refs(loaded.items), songs.songs(loaded.songs).take(SHELF_SONGS), tab.title.orEmpty(),
                more = if (loaded.hasMore || loaded.songs.size > SHELF_SONGS) itemsRef(ref, tab) else null
            )
        }
        CollectionDetail(
            ref(page.artist).copy(subtitle = page.facts.joinToString(" · ").ifEmpty { page.artist.detail }), page.description, listed.songs, shelves,
            next = listed.cursor?.let { "$it/${tabs[main].id}" }
        )
    }

    /** 歌手页的下一页还要说明是哪一栏，写在页码后面 */
    internal suspend fun more(ref: CollectionRef, cursor: String?): SearchPage = browsing(ref.modId) {
        val page = pageOf(cursor?.substringBefore('/'))
        when (ref.kind) {
            CollectionKind.ALBUM -> follow(ref.key, page, catalog.albumSongs(album(ref), page).page)
            CollectionKind.ARTIST -> {
                val tab = ModListKind(cursor.orEmpty().substringAfter('/'), type = ModListType.Songs.id)
                follow("${ref.key} ${tab.id}", page, catalog.artistItems(artist(ref), tab, page)).let { it.copy(cursor = it.cursor?.let { next -> "$next/${tab.id}" }) }
            }
            CollectionKind.CREATOR_ITEMS -> follow("${ref.key} ${ref.ownerId}", page, items(ref, page))
            else -> follow(ref.key, page, catalog.playlistSongs(playlist(ref), page).page)
        }
    }

    // endregion

    // region 改歌单

    @Throws(NeriException::class, CancellationException::class)
    suspend fun create(sourceId: String, title: String): CollectionRef = modGuarded { ref(edits.create(sourceId, title.trim())) }

    /** 别处来的歌先在这个音源里找同一首，拿不准的不加 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun add(ref: CollectionRef, songs: List<Song>): ModAdded =
        modGuarded { edits.add(playlist(ref), this.songs.items(songs)).let { ModAdded(it.added, it.missing.size) } }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun remove(ref: CollectionRef, songs: List<Song>) = modGuarded { edits.remove(playlist(ref), this.songs.items(songs)) }

    // endregion

    internal suspend fun <T> browsing(sourceId: String, load: suspend () -> T): T = modGuarded {
        try {
            load().also { troubles.remove(sourceId) }
        } catch (error: IOException) {
            troubles[sourceId] = troubleOf(error)
            throw error
        }
    }

    /** 有的来源翻到头以后会一直重复最后一页，没有新内容就停下 */
    private suspend fun follow(request: String, page: Int, loaded: ModPage): SearchPage {
        val isFresh = turn.withLock {
            val known = trails.remove(request).takeIf { page > 1 } ?: HashSet()
            trails[request] = known
            if (trails.size > MAX_TRAILS) trails.remove(trails.keys.first())
            loaded.items.ids.count { known.add(it) } > 0
        }
        val hasMore = loaded.hasMore && isFresh
        return SearchPage(songs.songs(loaded.songs), refs(loaded.items), hasMore, cursor = if (hasMore) "${page + 1}" else null)
    }

    // region 换算

    private fun refs(items: ModItems): List<CollectionRef> = items.albums.map(::ref) + items.artists.map(::ref) + items.playlists.map(::ref)

    private fun ref(playlist: ModPlaylist) = CollectionRef(
        Platform.MOD, CollectionKind.PLAYLIST, modItemId(playlist.modId, playlist.id), playlist.title, playlist.creator.ifEmpty { playlist.description },
        playlist.coverUrl, playlist.songCount ?: 0, playlist.playCount ?: 0, ownerId = playlist.creator, isEditable = playlist.editable
    )

    private fun ref(album: ModAlbum) = CollectionRef(
        Platform.MOD, CollectionKind.ALBUM, modItemId(album.modId, album.id), album.title, album.artist.ifEmpty { album.date }, album.coverUrl, album.songCount ?: 0
    )

    private fun ref(artist: ModArtist) =
        CollectionRef(Platform.MOD, CollectionKind.ARTIST, modItemId(artist.modId, artist.id), artist.name, artist.detail, artist.coverUrl)

    /** 探索页或者首页的一排完整的内容 */
    private fun itemsRef(modId: String, section: ModExploreSection) = CollectionRef(
        Platform.MOD, CollectionKind.CREATOR_ITEMS, modItemId(modId, section.id), section.title, ownerId = "$SECTION/${section.type.id}"
    )

    /** 歌手的某一栏 */
    private fun itemsRef(artist: CollectionRef, tab: ModListKind) =
        CollectionRef(Platform.MOD, CollectionKind.CREATOR_ITEMS, artist.id, tab.title ?: artist.title, ownerId = "$TAB/${tab.type}/${tab.id}")

    private suspend fun items(ref: CollectionRef, page: Int): ModPage {
        val (from, type, tab) = ref.ownerId.split('/', limit = 3) + ""
        return if (from == TAB) catalog.artistItems(artist(ref), ModListKind(tab, type = type), page)
        else catalog.exploreMore(ref.modId, ref.ownId, ModListType.of(type) ?: ModListType.Songs, page)
    }

    /** 模组要打开的歌单、专辑、歌手或者一排完整的内容。模组已经不在了时为 null */
    internal fun collection(modId: String, target: ModPageTarget): CollectionRef? =
        target.playlist?.let { catalog.playlistOf(modId, it) }?.let(::ref) ?: target.album?.let { catalog.albumOf(modId, it) }?.let(::ref)
            ?: target.artist?.let { catalog.artistOf(modId, it) }?.let(::ref) ?: target.section?.let(ModExploreSection::of)?.let { itemsRef(modId, it) }

    private val CollectionRef.modId: String get() = id.substringBefore(':')

    /** 模组标识里没有冒号，第一个冒号后面都是模组自己的编号 */
    private val CollectionRef.ownId: String get() = id.substringAfter(':')

    private fun playlist(ref: CollectionRef) = ModPlaylist(
        ref.modId, ref.ownId, ref.title, description = if (ref.ownerId.isEmpty()) ref.subtitle else "", ref.coverUrl, ref.trackCount.takeIf { it > 0 },
        editable = ref.isEditable, creator = ref.ownerId
    )

    private fun album(ref: CollectionRef) =
        ModAlbum(ref.modId, ref.ownId, ref.title, artist = ref.subtitle, coverUrl = ref.coverUrl, songCount = ref.trackCount.takeIf { it > 0 })

    private fun artist(ref: CollectionRef) = ModArtist(ref.modId, ref.ownId, ref.title, ref.coverUrl, ref.subtitle)

    private val ModSongPage.page: ModPage get() = ModPage(ModItems(songs), hasMore)

    // endregion

    private companion object {
        const val SEARCH = "search"
        const val SECTION = "section"
        const val TAB = "tab"
        const val MAX_TRAILS = 16
        const val MAX_ARTIST_TABS = 5

        /** 歌手页上另外几栏歌曲只露出这么多 */
        const val SHELF_SONGS = 12

        fun pageOf(cursor: String?): Int = cursor?.toIntOrNull() ?: 1

        val ModListType.searched: SearchKind
            get() = when (this) {
                ModListType.Songs -> SearchKind.SONGS
                ModListType.Albums -> SearchKind.ALBUMS
                ModListType.Artists -> SearchKind.ARTISTS
                ModListType.Playlists -> SearchKind.PLAYLISTS
            }

        /** 模组起了名字就用它的 */
        val ModListKind.sectionKind: SectionKind
            get() = when {
                title != null -> SectionKind.OTHER
                listType == ModListType.Songs -> SectionKind.SONGS
                listType == ModListType.Albums -> SectionKind.ALBUMS
                listType == ModListType.Artists -> SectionKind.ARTISTS
                else -> SectionKind.PLAYLISTS
            }

        suspend fun <T> runCatchingIo(load: suspend () -> T): Result<T> = try {
            Result.success(load())
        } catch (error: IOException) {
            Result.failure(error)
        }
    }
}
