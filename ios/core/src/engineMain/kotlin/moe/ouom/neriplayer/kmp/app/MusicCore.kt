package moe.ouom.neriplayer.kmp.app

import java.io.File
import kotlin.concurrent.Volatile
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import moe.ouom.neriplayer.core.player.audio.analysis.TimedLyric
import moe.ouom.neriplayer.data.model.extension.ModUrlReason
import moe.ouom.neriplayer.data.model.settings.playback.FavoriteTarget
import moe.ouom.neriplayer.data.sync.store.FilePreferences
import moe.ouom.neriplayer.engine.account.PastedLogin
import moe.ouom.neriplayer.engine.network.TrafficCount
import moe.ouom.neriplayer.engine.network.TrafficSource
import moe.ouom.neriplayer.engine.youtube.YouTubeLogin
import moe.ouom.neriplayer.kmp.bilibili.BiliApi
import moe.ouom.neriplayer.kmp.bilibili.BiliCollections
import moe.ouom.neriplayer.kmp.bilibili.BiliMatcher
import moe.ouom.neriplayer.kmp.bilibili.SponsorBlock
import moe.ouom.neriplayer.kmp.comments.BiliComments
import moe.ouom.neriplayer.kmp.comments.NeteaseComments
import moe.ouom.neriplayer.kmp.comments.SongComments
import moe.ouom.neriplayer.kmp.insight.SongInsights
import moe.ouom.neriplayer.kmp.library.CollectionStore
import moe.ouom.neriplayer.kmp.library.Database
import moe.ouom.neriplayer.kmp.library.Dislikes
import moe.ouom.neriplayer.kmp.library.DownloadRecord
import moe.ouom.neriplayer.kmp.library.HiddenSongs
import moe.ouom.neriplayer.kmp.library.KeptAudio
import moe.ouom.neriplayer.kmp.library.KnownFile
import moe.ouom.neriplayer.kmp.library.LibraryAlbumPage
import moe.ouom.neriplayer.kmp.library.LibraryContext
import moe.ouom.neriplayer.kmp.library.LibraryFolderPage
import moe.ouom.neriplayer.kmp.library.LibraryIndex
import moe.ouom.neriplayer.kmp.library.LibraryShelves
import moe.ouom.neriplayer.kmp.library.LibraryStore
import moe.ouom.neriplayer.kmp.library.ListenedSong
import moe.ouom.neriplayer.kmp.library.ListeningOrder
import moe.ouom.neriplayer.kmp.library.ListeningRange
import moe.ouom.neriplayer.kmp.library.ListeningReport
import moe.ouom.neriplayer.kmp.library.ListeningStore
import moe.ouom.neriplayer.kmp.library.LocalFile
import moe.ouom.neriplayer.kmp.library.LocalPlaylist
import moe.ouom.neriplayer.kmp.library.PlayedSong
import moe.ouom.neriplayer.kmp.library.PlaylistHistory
import moe.ouom.neriplayer.kmp.library.RecentCollection
import moe.ouom.neriplayer.kmp.library.SearchGroup
import moe.ouom.neriplayer.kmp.library.ShelvedSong
import moe.ouom.neriplayer.kmp.library.ShownLabels
import moe.ouom.neriplayer.kmp.library.SongEditStore
import moe.ouom.neriplayer.kmp.library.SongIndex
import moe.ouom.neriplayer.kmp.library.VideoSkips
import moe.ouom.neriplayer.kmp.library.createDatabaseDispatcher
import moe.ouom.neriplayer.kmp.library.createSqliteDriver
import moe.ouom.neriplayer.kmp.library.filterGroups
import moe.ouom.neriplayer.kmp.library.platformPage
import moe.ouom.neriplayer.kmp.lyrics.LyricIndexFile
import moe.ouom.neriplayer.kmp.lyrics.LyricsRepository
import moe.ouom.neriplayer.kmp.lyrics.PlayedLyrics
import moe.ouom.neriplayer.kmp.lyrics.WordTimings
import moe.ouom.neriplayer.kmp.mod.LibraryEdits
import moe.ouom.neriplayer.kmp.mod.Mods
import moe.ouom.neriplayer.kmp.mod.ModsConfig
import moe.ouom.neriplayer.kmp.mod.createMods
import moe.ouom.neriplayer.kmp.mod.hostAccounts
import moe.ouom.neriplayer.kmp.model.AudioQuality
import moe.ouom.neriplayer.kmp.model.CollectionDetail
import moe.ouom.neriplayer.kmp.model.CollectionKind
import moe.ouom.neriplayer.kmp.model.CollectionRef
import moe.ouom.neriplayer.kmp.model.HotSearch
import moe.ouom.neriplayer.kmp.model.Platform
import moe.ouom.neriplayer.kmp.model.ResolvedStream
import moe.ouom.neriplayer.kmp.model.SearchKind
import moe.ouom.neriplayer.kmp.model.SearchPage
import moe.ouom.neriplayer.kmp.model.Shelf
import moe.ouom.neriplayer.kmp.model.ShelfId
import moe.ouom.neriplayer.kmp.model.Song
import moe.ouom.neriplayer.kmp.net.CountingTransport
import moe.ouom.neriplayer.kmp.net.ErrorKind
import moe.ouom.neriplayer.kmp.net.HttpTransport
import moe.ouom.neriplayer.kmp.net.LenientJson
import moe.ouom.neriplayer.kmp.net.NeriException
import moe.ouom.neriplayer.kmp.net.createPlatformHttpTransport
import moe.ouom.neriplayer.kmp.net.guarded
import moe.ouom.neriplayer.kmp.netease.NeteaseApi
import moe.ouom.neriplayer.kmp.netease.NeteaseDiscovery
import moe.ouom.neriplayer.kmp.netease.NeteaseEncyclopedia
import moe.ouom.neriplayer.kmp.netease.NeteaseEpisodes
import moe.ouom.neriplayer.kmp.netease.NeteaseLibrary
import moe.ouom.neriplayer.kmp.netease.NeteasePodcasts
import moe.ouom.neriplayer.kmp.netease.NeteaseLogin
import moe.ouom.neriplayer.kmp.netease.NeteaseSongFacts
import moe.ouom.neriplayer.kmp.netease.NeteaseTransport
import moe.ouom.neriplayer.kmp.netease.runCatchingApi
import moe.ouom.neriplayer.kmp.playback.ListeningSession
import moe.ouom.neriplayer.kmp.playback.PlaybackJournal
import moe.ouom.neriplayer.kmp.playback.PlaybackOptions
import moe.ouom.neriplayer.kmp.playback.PlayerController
import moe.ouom.neriplayer.kmp.playback.Subscription
import moe.ouom.neriplayer.kmp.playback.isMainThread
import moe.ouom.neriplayer.kmp.server.ServerLibrary
import moe.ouom.neriplayer.kmp.server.ServerLikes
import moe.ouom.neriplayer.kmp.sound.SoundStudio
import moe.ouom.neriplayer.kmp.sound.TextCache
import moe.ouom.neriplayer.kmp.subsonic.ServerAccount
import moe.ouom.neriplayer.kmp.subsonic.SubsonicApi
import moe.ouom.neriplayer.kmp.youtube.ContentChoices
import moe.ouom.neriplayer.kmp.youtube.YouTubeAccount
import moe.ouom.neriplayer.kmp.youtube.YouTubeApi
import moe.ouom.neriplayer.kmp.youtube.YouTubeCatalog
import moe.ouom.neriplayer.kmp.youtube.YouTubeRules
import okhttp3.OkHttpClient

/** 登录凭据的存放处，iOS 上是系统钥匙串 */
interface CredentialVault {
    fun read(name: String): String?

    /** [value] 为 null 时删除 */
    fun write(name: String, value: String?)

    /** 删掉这个应用存过的全部内容 */
    fun clear()
}

/** 凭据和 [save] 要存的账号信息要么都换掉，要么都不变，不然下次启动会把两个人的拼在一起 */
internal inline fun CredentialVault.replace(key: String, secret: String?, save: () -> Unit) {
    val old = read(key)
    try {
        write(key, secret)
        // 钥匙串写不进去时不会报错，读回来看一眼
        if (read(key) != secret) throw NeriException(ErrorKind.STORAGE, "the vault did not take the login")
        save()
    } catch (error: Throwable) {
        write(key, old)
        throw error
    }
}

class CoreConfig(
    val databasePath: String,
    /** 用户能在“文件”应用里看到的文稿目录 */
    val documentsPath: String,
    val downloadsPath: String,
    /** 放同步进度的目录，丢了只会多下载一次 */
    val syncPath: String,
    /** 放同步临时文件的目录，系统可以随时清掉 */
    val syncCachePath: String,
    /** 在其他设备的同步记录里显示的名字 */
    val deviceName: String,
    val mods: ModsConfig = ModsConfig(homePath = "$syncPath-mods", assetsPath = "", appVersion = "", installStamp = "", language = "zh-CN", textsPath = "")
)

/** [savedAtMs] 是最近一次登录或确认有效的时间，[isExpired] 表示平台说登录已经失效 */
@Serializable
data class AccountInfo(val userId: String, val name: String, val avatarUrl: String? = null, val savedAtMs: Long = 0, val isExpired: Boolean = false)

data class ServerInfo(val id: String, val name: String, val address: String, val username: String)

data class AccountsState(
    val netease: AccountInfo? = null,
    val bilibili: AccountInfo? = null,
    val youtube: AccountInfo? = null,
    val servers: List<ServerInfo> = emptyList()
)

/** 收发的字节数。[content] 是歌单、歌词、搜索和识曲这些 */
class TrafficUse(val content: Long, val sync: Long, val mods: Long, val rooms: Long)

/**
 * 界面能用到的全部能力都从这里进。
 *
 * 挂起函数只会抛 [NeriException]，已在每个入口声明，Swift 里就是普通的 `async throws`
 */
class MusicCore internal constructor(
    private val config: CoreConfig,
    private val vault: CredentialVault,
    transport: HttpTransport,
    database: Database,
    private val mainDispatcher: CoroutineDispatcher,
    serverHttp: OkHttpClient = TrafficCount.client(TrafficSource.CONTENT).build()
) {
    constructor(config: CoreConfig, vault: CredentialVault) : this(
        config = config,
        vault = vault,
        transport = createPlatformHttpTransport(),
        database = Database(config.databasePath, createSqliteDriver(), createDatabaseDispatcher()),
        mainDispatcher = Dispatchers.Main
    )

    private val http = CountingTransport(transport)
    internal val scope = CoroutineScope(SupervisorJob() + mainDispatcher)
    private val neteaseTransport = NeteaseTransport(http)
    private val netease = NeteaseApi(neteaseTransport)
    private val discovery = NeteaseDiscovery(neteaseTransport)
    private val neteaseLibrary = NeteaseLibrary(neteaseTransport)
    private val episodes = NeteaseEpisodes(neteaseTransport) { edits.original(it) }
    private val podcasts = NeteasePodcasts(neteaseTransport, episodes)
    private val bili = BiliApi(http)
    private val biliCollections = BiliCollections(bili)
    private val youtube = YouTubeApi(http).also { it.preferences = YouTubeRules { content } }
    private val youtubeAccount = YouTubeAccount(http, youtube) { vault.write(KEY_YOUTUBE, it) }.also { youtube.session = it }
    private val youtubeCatalog = YouTubeCatalog(youtube)
    private val subsonic = SubsonicApi(http)
    private val libraryContext = LibraryContext(database)
    private val library = LibraryStore(libraryContext)
    private val statistics = ListeningStore(libraryContext)
    private val collections = CollectionStore(libraryContext)
    private val edits = SongEditStore(libraryContext)
    /** 音乐服务器上的歌单、星标、评分、电台和公开链接 */
    val servers: ServerLibrary = ServerLibrary(scope, subsonic, serverHttp)
    private val lyricsRepository = LyricsRepository(database, netease, bili, edits).also { it.serverLyrics = servers::lyrics }
    private val accounts = MutableStateFlow(AccountsState())
    private val hearts = HeartKeeper(library, edits, likes = { likes }, isSignedIn = { neteaseTransport.isLoggedIn() }, account = { accounts.value.netease?.userId?.toLongOrNull() })

    /** 平台内容的偏好，界面改了设置就换一份 */
    @Volatile
    var content: ContentChoices = ContentChoices()

    /** 点网易云歌曲的红心时，收藏到哪里 */
    val favoriteTarget: FavoriteTarget get() = hearts.target

    /** 收藏或取消收藏网易云歌单时，是否同时更新网易云账号 */
    var syncsNeteasePlaylists: Boolean = false

    /** 自己划的跳过片段 */
    val videoSkips: VideoSkips = VideoSkips(libraryContext, SponsorBlock(http), bili::partOf, mainDispatcher) { player }

    val player: PlayerController = PlayerController(
        source = ::resolveForPlayback,
        dress = { edits.decorate(it) },
        plain = ShownLabels::original,
        skips = videoSkips.source,
        watcher = PlayReporter(scope, http, neteaseTransport, bili, subsonic, config.deviceName, libraryContext.now, ::accountOn) { playbackOptions },
        journal = object : PlaybackJournal {
            /** 模组还没答应记下的那首。长音频边放边记位置，这时也不能替它记 */
            private var withheld: String? = null

            override suspend fun recordPlay(song: Song) {
                // 回答有快有慢，按开始放的时间记，先放的才不会排到后放的前面
                val playedAt = libraryContext.now()
                withheld = song.key
                if (!mods.mayRemember(song)) return
                val isLatest = withheld == song.key
                if (isLatest) withheld = null
                library.recordPlay(song, playedAt.takeUnless { isLatest })
                sync.syncHistory()
            }
            override suspend fun recordListening(song: Song, heardMs: Long, session: ListeningSession) = statistics.record(song, heardMs, session)
            override suspend fun save(name: String, value: String?) = library.setValue(name, value)
            override suspend fun saveTogether(values: Map<String, String?>) = library.setValues(values)
            override suspend fun load(name: String): String? = library.value(name)
            override suspend fun rememberPosition(song: Song, positionMs: Long) {
                if (song.key != withheld) library.rememberPosition(song, positionMs)
            }
            override suspend fun rememberedPosition(song: Song): Long = library.rememberedPosition(song)
        },
        dispatcher = mainDispatcher,
        coder = Dispatchers.Default
    )
    private val playbackOptions: PlaybackOptions get() = player.options

    /** 缓存过的歌，没网也能放 */
    val keptAudio: KeptAudio = KeptAudio(database, libraryContext.now)

    val catalog: Catalog = Catalog(
        http, netease, neteaseLibrary, podcasts, bili, youtubeCatalog, subsonic, library,
        neteaseLogin = { neteaseLogin.value }, firstServer = { accounts.value.servers.firstOrNull()?.id }, unedited = edits::unedited
    )

    /** 听歌情绪与高潮 */
    val insights: SongInsights = SongInsights(libraryContext, statistics, NeteaseSongFacts(neteaseTransport)) { song, embedded ->
        runCatchingApi { lyricsRepository.load(song, embedded) }?.takeIf { it.isSynced }?.lines.orEmpty().map { TimedLyric(it.startMs, it.text) }
    }

    private val lyricIndex = LyricIndexFile("${config.syncCachePath}-lyrics")
    private val lyricSearch by lazy {
        LyricSearchEngine.create(PlayedLyrics(database) { lyricsRepository.cacheChanges.value }, lyricIndex, NeteaseApi(NeteaseTransport(http)))
    }

    /** 在整个媒体库里按歌词找歌，一个页面用一个 */
    fun searchLibraryLyrics(): LyricSongSearch = LyricSongSearch(scope, lyricSearch, LyricShelf.Everything(libraryContext, library, collections, edits))

    /** 只在一张列表里按歌词找歌，列着哪些歌由 [LyricSongSearch.setSongs] 告诉它 */
    fun searchListedLyrics(): LyricSongSearch = LyricSongSearch(scope, lyricSearch, LyricShelf.Listed(libraryContext, edits))

    private val neteaseComments = NeteaseComments(neteaseTransport, episodes) { neteaseLogin.value }
    val comments: SongComments = SongComments(neteaseComments, BiliComments(bili))

    val lyrics: SongLyrics = SongLyrics(
        lyricsRepository, edits, fromRoom = { song -> withContext(mainDispatcher) { lan.lyrics(song) } }, change = { song, found -> mods.lyrics.changed(song, found) },
        index = lyricIndex
    )
    val files: SongFiles = SongFiles(lyricsRepository)

    /** 给一整张歌单的文件补歌词和封面 */
    val curation: SongCuration = SongCuration(scope, library, lyricsRepository, edits, libraryContext::notifyChanged) { player.state.value.song?.key }

    /** 给一整张列表的在线歌曲补歌名、歌手、封面和歌词 */
    val completion: SongCompleter = SongCompleter(
        scope, library, edits, lyricsRepository.songs, prefersWordTimed = { lyricsRepository.preferences.prefersWordTimed }
    ) { songs -> withContext(mainDispatcher) { player.updateSongs(songs) } }

    /** 听着歌声给歌词补上逐字时间 */
    val wordTimings: WordTimings = WordTimings(database, now = libraryContext.now)

    /** 音效参数、预设和耳机校正 */
    val sound: SoundStudio = SoundStudio(http, object : TextCache {
        override suspend fun load(name: String): String? = library.value(name)
        override suspend fun save(name: String, value: String?) = library.setValue(name, value)
    })

    val details: SongDetails = SongDetails(NeteaseEncyclopedia(neteaseTransport, netease), statistics, edits, player, mainDispatcher)

    val dislikes: Dislikes = Dislikes(libraryContext, scope)
    private val playbackDislikes = PlaybackDislikes(dislikes, player, scope, libraryContext.now)

    val roaming: RoamingStation = RoamingStation(scope, player, playbackDislikes) { withContext(Dispatchers.Default) { neteaseLibrary.roaming(it) } }

    /** 让电脑上的 AI 工具查听歌统计 */
    val listeningData: ListeningDataServer = ListeningDataServer(scope, statistics)

    /** 和朋友同步听歌 */
    val together: ListenTogether = ListenTogether(
        scope, player, library, resolveOnline = { song -> withContext(Dispatchers.Default) { resolveOnline(song, playbackOptions.quality(song.platform)) } },
        mainDispatcher = mainDispatcher, isMainThread = ::isMainThread, onJoining = { lan.leaveForCloud() },
        isFollowing = { lan.isFollowing }, onJoined = ::stopStations
    )

    /** 和同一个 Wi-Fi 里的设备一起出声 */
    val lan: LanTogether = LanTogether(
        scope, player, library, resolve = { song -> withContext(Dispatchers.Default) { resolveAnywhere(song, playbackOptions) } },
        loadLyrics = { song, embedded -> runCatchingApi { lyrics.shown(song, embedded) } },
        isInCloudRoom = { together.isActive }, deviceName = config.deviceName, onJoined = ::stopStations
    )

    /** 房间里放什么由大家定，自动补歌的都停下 */
    private fun stopStations() {
        heartbeat.stop()
        roaming.stop()
        mods.radio.stop()
    }

    val heartbeat: HeartbeatStation = HeartbeatStation(scope, player, dislikes) { seed ->
        val login = neteaseLogin.value ?: throw NeriException(ErrorKind.LOGIN_REQUIRED, "netease login needed")
        withContext(Dispatchers.Default) { neteaseLibrary.heartbeat(seed.id, likedPlaylist(login)) }
    }

    /** 登录失效了也算没有，不然每首歌都要白发一次 */
    private fun accountOn(platform: Platform): String? = accounts.value.let { state ->
        when (platform) {
            Platform.NETEASE -> state.netease
            Platform.BILIBILI -> state.bilibili
            else -> null
        }
    }?.takeUnless { it.isExpired }?.userId

    /** 红心歌单的编号不会变，换账号才重新查 */
    private var likedPlaylist: Pair<Long, String>? = null

    private suspend fun likedPlaylist(login: NeteaseLogin): String {
        likedPlaylist?.let { (owner, id) -> if (owner == login.userId) return id }
        val id = neteaseLibrary.likedPlaylistId(login.userId, login.session) ?: throw NeriException(ErrorKind.UNAVAILABLE, "no liked playlist")
        likedPlaylist = login.userId to id
        return id
    }

    /** 界面上显示的那个网易云账号和它的登录，两样都换好了才一起变 */
    private val neteaseLogin = MutableStateFlow<NeteaseLogin?>(null)

    private suspend fun rememberLogin(account: AccountInfo?) {
        val user = account?.userId?.toLongOrNull()
        neteaseLogin.value = if (user == null) null else neteaseTransport.pin()?.let { NeteaseLogin(user, it) }
    }

    val likes: NeteaseLikes = NeteaseLikes(
        library, netease, neteaseLibrary, login = { neteaseLogin.value }, likedPlaylist = ::likedPlaylist,
        target = { hearts.target }, unsettled = { hearts.unsettledIds() }
    ) { hearts.refresh() }

    /** “我喜欢的音乐”和音乐服务器上的星标互相同步 */
    val serverLikes: ServerLikes = ServerLikes.create(
        scope, libraryContext, library, servers, subsonic, { FilePreferences(File("${config.syncPath}/server-likes.json")) }
    ) { hearts.refresh() }

    val organizer: PlaylistOrganizer = PlaylistOrganizer(library)

    val history: PlaylistHistory = PlaylistHistory(libraryContext)

    val imports: PlaylistImports = PlaylistImports(scope, netease, bili, library, edits)

    val recognition: SongRecognition = SongRecognition(scope, netease, bili, http, library, edits, player)

    /** 歌单、历史和统计的备份文件，和安卓通用 */
    val backup: LibraryArchive = LibraryArchive(libraryContext, config, { sync.hasSynced }) { reloadLibrary() }

    /** 用户安装的模组和自带的模组，界面准备好以后调用 [Mods.start] */
    val mods: Mods = createMods(
        config.mods, vault, scope, mainDispatcher, player, playbackDislikes, library, statistics, collections, insights, netease,
        lyricTexts = { lyricsRepository.timedTexts(it) },
        edits = object : LibraryEdits {
            override val syncsFavorites: Boolean get() = hearts.target == FavoriteTarget.BOTH
            override val syncsServerFavorites: Boolean get() = serverLikes.isOn

            override fun dressed(song: Song): Song = this@MusicCore.edits.decorate(song)

            override suspend fun setFavorite(song: Song, favorite: Boolean) {
                if (!hearts.isCloudOnly) return this@MusicCore.setFavorite(song, favorite)
                // 只收藏到网易云时，模组改的仍是本机的歌单，和安卓一样。动账号要另一项权限
                library.setFavorite(song, favorite)
                hearts.refresh()
            }

            override suspend fun add(playlistId: Long, songs: List<Song>): Int = addToPlaylist(playlistId, songs)
            override suspend fun remove(playlistId: Long, keys: List<String>) = removeFromPlaylist(playlistId, keys)
        }
    ) { songs ->
        hostAccounts(
            songs, netease, neteaseLibrary, neteaseLogin = { neteaseLogin.value },
            bili, biliUser = { accounts.value.bilibili?.userId?.toLongOrNull() }, youtube, youtubeCatalog, youtubeAccount,
            catalog::youtubeVideo
        )
    }.also {
        lyricsRepository.modLyrics = it.sounds::lyrics
        catalog.mods = it.sources
        catalog.modLists = it.lists
        catalog.modDeeds = it.deeds
        comments.mods = it.comments
    }

    val sync: CloudSync = CloudSync(scope, libraryContext, config, vault) { reloadLibrary() }

    /** 登录信息的备份，只写进加了密码的文件 */
    val logins: LoginArchive = LoginArchive(vault, library, sync, swapYouTube = youtubeAccount::restore) {
        // 备份里可能是另外的账号，正在登录的那些也不算数了
        Platform.entries.forEach(::abandonSignIn)
        switchAccount {
            // 导出之后才添加的服务器会排到前面，首页的歌就要从另一台来了
            val isMoved = readServers().map { it.toInfo().copy(name = "") } != accounts.value.servers.map { it.copy(name = "") }
            forgetShelves(*PERSONAL_SHELVES, ShelfId.YOUTUBE_PICKS, *(if (isMoved) SERVER_SHELVES else emptyArray())) { loadAccounts() }
            // 可能换了个人，断网时也不能还亮着上一个人的红心
            runCatching { hearts.refresh() }
        }
    }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun setFavoriteTarget(target: FavoriteTarget) = guarded {
        if (target == hearts.target) return@guarded
        hearts.target = target
        hearts.refresh()
    }

    /** 曲库被整批改写之后，常驻内存的几份名单跟着更新 */
    private suspend fun reloadLibrary() {
        hearts.refresh()
        edits.loadRenamed()
        dislikes.load()
    }

    /** 启动时调用一次：恢复登录、上次的队列和喜欢列表 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun start() = guarded {
        // 删掉应用再装回来，钥匙串里的旧登录还在，昵称和同步地址却没了，界面上看不到也退不掉
        if (library.isNew()) vault.clear()
        library.ensureFavorites()
        loadAccounts()
        hearts.refresh()
        edits.loadRenamed()
        dislikes.load()
        // 播放状态只允许在主线程改
        withContext(mainDispatcher) { player.restoreSession() }
        library.removeOrphans()
        serverLikes.start()
        sync.start()
    }

    private suspend fun loadAccounts() {
        val neteaseAccount = readAccount(KEY_NETEASE)
        val biliAccount = readAccount(KEY_BILI)
        neteaseTransport.setCookies(if (neteaseAccount == null) emptyMap() else readCookies(KEY_NETEASE))
        bili.setCookies(if (biliAccount == null) emptyMap() else readCookies(KEY_BILI), biliAccount?.userId)
        youtubeAccount.restore { vault.read(KEY_YOUTUBE) }
        val servers = readServers()
        useServers(servers)
        rememberLogin(neteaseAccount)
        accounts.value = AccountsState(
            netease = neteaseAccount,
            bilibili = biliAccount,
            youtube = if (vault.read(KEY_YOUTUBE) == null) null else readProfile(KEY_YOUTUBE),
            servers = servers.map { it.toInfo() }
        )
    }

    /** 上次问过以后又用了多少流量 */
    fun takeTraffic() = TrafficUse(
        content = http.take() + TrafficCount.take(TrafficSource.CONTENT), sync = TrafficCount.take(TrafficSource.SYNC),
        mods = TrafficCount.take(TrafficSource.MODS), rooms = TrafficCount.take(TrafficSource.ROOMS)
    )

    // region 观察

    /** 观察到的要晚一步，换账号时要知道这一刻的 */
    val currentAccounts: AccountsState get() = accounts.value

    fun observeAccounts(onChange: (AccountsState) -> Unit): Subscription =
        Subscription(scope.launch { accounts.collect { onChange(it) } })

    fun observeFavorites(onChange: (Hearts) -> Unit): Subscription =
        Subscription(scope.launch { hearts.shown.collect { onChange(it) } })

    /** 网易云账号里的喜欢歌单改过几次 */
    fun observeCloudLikes(onChange: (Int) -> Unit): Subscription = Subscription(scope.launch { likes.cloudEdits.collect { onChange(it) } })

    fun observeLibrary(onChange: (Long) -> Unit): Subscription =
        Subscription(scope.launch { libraryContext.revision.collect { onChange(it) } })

    /** 又放了一首歌或者又打开了一张歌单时通知，只有历史、统计和“继续播放”要跟着变 */
    fun observeVisits(onChange: (Long) -> Unit): Subscription =
        Subscription(scope.launch { libraryContext.visits.collect { onChange(it) } })

    /** 听歌时长写过多少次，和上次不一样就说明统计变了 */
    val listenedVersion: Long get() = libraryContext.listened

    // endregion

    // region 发现与搜索

    /** 上次成功载入的内容，打开应用时先用它，断网也有东西看。只要 [sinceMs] 之后载入的 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun cachedShelf(id: ShelfId, sinceMs: Long): Shelf? = guarded {
        if (id == ShelfId.SERVER_RANDOM) return@guarded shelfGate.withLock { lastRandom }
        if (sinceMs > (library.value("${shelfKey(id)}_at")?.toLongOrNull() ?: 0L)) return@guarded null
        library.value(shelfKey(id))?.let { text ->
            runCatching { LenientJson.decodeFromString(Shelf.serializer(), text) }.getOrNull()
        }
    }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun shelf(id: ShelfId): Shelf = guarded {
        withContext(Dispatchers.Default) {
            val turn = shelfGate.withLock { shelfTurn }
            loadShelf(id).also { shelf ->
                // 随机歌曲每次都不同，存了反而像没刷新。只记着这一批，首页点进完整列表时才对得上
                if (id == ShelfId.SERVER_RANDOM) {
                    shelfGate.withLock { if (turn == shelfTurn) lastRandom = shelf }
                } else if (shelf.songs.isNotEmpty() || shelf.collections.isNotEmpty()) {
                    shelfGate.withLock {
                        if (turn == shelfTurn) {
                            library.setValue(shelfKey(id), LenientJson.encodeToString(Shelf.serializer(), shelf))
                            library.setValue("${shelfKey(id)}_at", nowMs().toString())
                        }
                    }
                }
            }
        }
    }

    private val shelfGate = Mutex()
    private var shelfTurn = 0
    private var lastRandom: Shelf? = null

    /** 换了账号，上一个人的推荐不能再拿出来，还在路上的回来了也不存。[change] 没换完时谁来要都先等着，不然又会从上一个人那里存进来一份 */
    private suspend fun forgetShelves(vararg ids: ShelfId, change: suspend () -> Unit = {}) = shelfGate.withLock {
        shelfTurn++
        if (ShelfId.SERVER_RANDOM in ids) lastRandom = null
        ids.forEach { library.setValue(shelfKey(it), null) }
        change()
    }

    private fun shelfKey(id: ShelfId) = "shelf_${id.name}"

    private suspend fun loadShelf(id: ShelfId): Shelf {
        return when (id) {
            ShelfId.DAILY_SONGS -> netease.dailySongs()
            ShelfId.DAILY_PLAYLISTS -> Shelf(id, collections = netease.dailyPlaylists())
            ShelfId.RECOMMENDED_PLAYLISTS -> Shelf(id, collections = netease.recommendedPlaylists())
            ShelfId.LATEST_SONGS -> Shelf(id, songs = netease.newSongs())
            ShelfId.LATEST_ALBUMS -> Shelf(id, collections = discovery.newAlbums())
            ShelfId.HOT_ARTISTS -> Shelf(id, collections = discovery.hotArtists())
            ShelfId.CHARTS -> Shelf(id, collections = netease.charts())
            ShelfId.SOARING_SONGS -> Shelf(id, songs = netease.playlist(NeteaseLibrary.SOARING).songs.take(SHELF_SONGS))
            ShelfId.PRIVATE_RADAR -> Shelf(id, songs = netease.playlist(NeteaseLibrary.PRIVATE_RADAR).songs.take(SHELF_SONGS))
            ShelfId.RADAR_PLAYLISTS -> Shelf(id, collections = neteaseLibrary.radarPlaylists())
            ShelfId.SELECTED_PLAYLISTS -> Shelf(id, collections = neteaseLibrary.selectedPlaylists())
            ShelfId.PODCASTS -> Shelf(id, collections = podcasts.recommended())
            ShelfId.HOT_PODCASTS -> Shelf(id, collections = podcasts.hot())
            ShelfId.HOT_SONGS -> Shelf(id, songs = netease.playlist(NeteaseLibrary.HOT).songs.take(SHELF_SONGS))
            ShelfId.NEW_SONGS -> Shelf(id, songs = netease.playlist(NeteaseLibrary.NEW).songs.take(SHELF_SONGS))
            ShelfId.BILI_HOT -> Shelf(id, songs = bili.hotVideos())
            ShelfId.BILI_CHARTS -> Shelf(id, collections = catalog.biliCharts())
            ShelfId.YOUTUBE_PICKS -> Shelf(id, collections = youtubeCatalog.home(null).sections.flatMap { it.collections }.distinctBy { it.key }.take(SHELF_SONGS))
            ShelfId.SERVER_RECENT -> Shelf(id, collections = firstServer()?.let { subsonic.albums(it, "newest") }.orEmpty())
            ShelfId.SERVER_RANDOM -> Shelf(id, songs = firstServer()?.let { subsonic.randomSongs(it) }.orEmpty())
        }
    }

    private fun firstServer(): String? = accounts.value.servers.firstOrNull()?.id

    @Throws(NeriException::class, CancellationException::class)
    suspend fun hotSearches(): List<HotSearch> = guarded { discovery.hotSearches() }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun searchSuggestions(keyword: String): List<String> = guarded { discovery.suggestions(keyword) }

    /** 网易云的分类歌单，[category] 是网易云的分类名，例如“华语”“学习” */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun browse(category: String, page: Int): SearchPage = guarded { discovery.playlists(category, page) }

    /** 只有网易云和音乐服务器的歌有相似推荐 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun similarSongs(song: Song): List<Song> = guarded {
        when (song.platform) {
            Platform.NETEASE -> discovery.similarSongs(song.id)
            Platform.SUBSONIC -> servers.similarSongs(song)
            else -> emptyList()
        }
    }

    /** 把封面引用换成能直接请求的地址；普通网址原样返回，网易云的图顺便按显示尺寸取 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun imageUrl(reference: String, pixels: Int): String? = guarded {
        val serverCover = if (reference.startsWith(SubsonicApi.COVER_SCHEME)) reference else servers.coverReference(reference)
        when {
            serverCover != null -> subsonic.coverUrl(serverCover, pixels)
            !content.allowsCover(reference) -> null
            // 只有一行高的小图才问房主要，那边也只给这么大的
            pixels <= THUMBNAIL_PIXELS && lan.isActive -> withContext(mainDispatcher) { lan.thumbnail(reference) } ?: sized(reference, pixels)
            else -> sized(reference, pixels)
        }
    }

    private fun sized(reference: String, pixels: Int): String = when {
        ".music.126.net/" in reference -> "${reference.substringBefore('?')}?param=${pixels}y$pixels"
        ".hdslb.com/" in reference && '@' !in reference -> "$reference@${pixels}w_${pixels}h_1c.jpg"
        else -> reference
    }

    // endregion

    // region 取流

    /** 请求签名和加密都在后台线程算，不占主线程 */
    private suspend fun resolveForPlayback(song: Song, options: PlaybackOptions): ResolvedStream =
        withContext(Dispatchers.Default) {
            together.resolve(song) { allowsReplacement ->
                if (allowsReplacement) resolveAnywhere(song, options)
                else resolveAnywhere(song, options.copy(findsLocalSource = false, findsBiliSource = false), asksMods = false)
            }
        }

    /** [asksMods] 是能不能用模组找来的音源 */
    private suspend fun resolveAnywhere(song: Song, options: PlaybackOptions, asksMods: Boolean = true): ResolvedStream {
        if (song.isStation) return servers.stationStream(song)
        if (song.platform == Platform.LOCAL) {
            // 队列里存的可能还是文件挪动之前的位置
            val path = library.localPath(song.key) ?: hiddenPath(song) ?: library.leftoverPath(song) ?: throw NeriException(ErrorKind.UNAVAILABLE, "local song has no file")
            return localStream(song, "${config.documentsPath}/$path")
        }
        library.download(song)?.let { record ->
            val path = "${config.downloadsPath}/${record.fileName}"
            if (File(path).isFile) return localStream(song, path).copy(quality = record.quality?.let { AudioQuality.fromName(it) })
            // 用户在“文件”应用里删掉了，改回在线播放
            library.removeDownload(record.song.key)
        }
        val quality = options.quality(song.platform)
        // 用户让模组优先时先问模组
        if (asksMods) mods.sounds.replacement(song, quality, unavailable = false)?.let { return it }
        // 在房间里要把能用的地址分给别人，先问平台
        val wanted = if (song.platform == Platform.MOD) mods.sounds.wanted(song, quality) else quality
        return keptAudio.orResolve(song, wanted ?: quality, asksFirst = together.isActive || wanted == null) { resolveOrReplace(song, options, asksMods) }
    }

    private suspend fun resolveOrReplace(song: Song, options: PlaybackOptions, asksMods: Boolean): ResolvedStream {
        val original = try {
            resolveOnline(song, options.quality(song.platform))
        } catch (error: NeriException) {
            if (error.kind != ErrorKind.PURCHASE_REQUIRED && error.kind != ErrorKind.UNAVAILABLE) throw error
            return replacement(song, options, asksMods) ?: throw error
        }
        // 只给试听片段也算放不了，但没找到替代时试听总比没有强
        return if (original.isPreview) replacement(song, options, asksMods) ?: original else original
    }

    private val matcher = BiliMatcher(bili)

    /** 平台放不了时，先找本地同一首，再问模组，最后去哔哩哔哩找 */
    private suspend fun replacement(song: Song, options: PlaybackOptions, asksMods: Boolean): ResolvedStream? {
        if (options.findsLocalSource && song.platform == Platform.NETEASE) {
            library.localSongs().firstOrNull { it.isSameRecording(song) }?.let { local ->
                return localStream(local, "${config.documentsPath}/${local.relativePath}").copy(replacement = Platform.LOCAL)
            }
        }
        if (asksMods) mods.sounds.replacement(song, options.quality(song.platform), unavailable = true)?.let { return it }
        if (!options.findsBiliSource || song.platform != Platform.NETEASE) return null
        val video = matcher.find(song) ?: return null
        return runCatchingApi { bili.resolve(video, options.bilibili) }?.copy(replacement = Platform.BILIBILI)
    }

    private fun Song.isSameRecording(other: Song): Boolean {
        fun String.plain() = lowercase().filter { it.isLetterOrDigit() }
        return title.plain() == other.title.plain() && artist.plain() == other.artist.plain() &&
            (durationMs <= 0 || other.durationMs <= 0 || kotlin.math.abs(durationMs - other.durationMs) <= SAME_RECORDING_MS)
    }

    /** 从“本地文件”里移走的歌还能播。位置上已经是别的文件时，宁可不播也不能放成另一首 */
    private suspend fun hiddenPath(song: Song): String? {
        val hidden = library.hiddenFile(song.key) ?: return null
        val file = File("${config.documentsPath}/${hidden.path}")
        if (file.isFile && !hidden.hasSize(file.length())) throw NeriException(ErrorKind.UNAVAILABLE, "another file took the place of a hidden song")
        return hidden.path
    }

    private fun localStream(song: Song, path: String) = ResolvedStream(
        url = path,
        fileExtension = path.substringAfterLast('.', "mp3"),
        cacheKey = song.key,
        isLocalFile = true
    )

    private suspend fun resolveOnline(song: Song, quality: AudioQuality, reason: ModUrlReason = ModUrlReason.Play): ResolvedStream = when (song.platform) {
        Platform.NETEASE -> netease.resolve(song, quality)
        Platform.BILIBILI -> bili.resolve(song, quality)
        Platform.YOUTUBE -> youtube.resolve(song, quality)
        Platform.SUBSONIC -> subsonic.resolve(song)
        Platform.MOD -> mods.sounds.resolve(song, quality, reason)
        Platform.LOCAL -> throw NeriException(ErrorKind.UNAVAILABLE, "local songs are already on this device")
    }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun resolveForDownload(song: Song, quality: AudioQuality): ResolvedStream = guarded {
        if (song.isStation) throw NeriException(ErrorKind.UNSUPPORTED, "a station never ends")
        suspend fun fromMods(unavailable: Boolean) = if (song.platform == Platform.NETEASE) mods.sounds.replacement(song, quality, unavailable) else null
        fromMods(unavailable = false)?.let { return@guarded it }
        val refusal = try {
            val found = resolveOnline(song, quality, ModUrlReason.Download)
            if (!found.isPreview) return@guarded found
            NeriException(ErrorKind.PURCHASE_REQUIRED, "only a preview clip is available")
        } catch (error: NeriException) {
            if (error.kind != ErrorKind.PURCHASE_REQUIRED && error.kind != ErrorKind.UNAVAILABLE) throw error
            error
        }
        fromMods(unavailable = true) ?: throw refusal
    }

    // endregion

    // region 账号

    /** [cookies] 来自官方登录网页；会先向平台确认有效才保存 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun signIn(platform: Platform, cookies: Map<String, String>): AccountInfo = guarded { signIn(platform, PastedLogin(cookies)) }

    /** [text] 是用户粘贴的 Cookie、请求头或浏览器扩展导出的 JSON；里面没有登录信息时报 [ErrorKind.BAD_CREDENTIALS] */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun signInWithText(platform: Platform, text: String): AccountInfo = guarded {
        signIn(platform, PastedLogin.read(text) ?: throw NeriException(ErrorKind.BAD_CREDENTIALS, "no cookie in the text"))
    }

    /** 只有网易云和哔哩哔哩支持扫码 */
    fun qrSignIn(platform: Platform): QrSignIn =
        QrSignIn(scope, if (platform == Platform.NETEASE) NeteaseQrSource(http) else BiliQrSource(http)) { signIn(platform, PastedLogin(it)) }

    /** 用手机号登录网易云 */
    val neteasePhone: NeteasePhoneSignIn = NeteasePhoneSignIn(http) {
        val finish = beginSignIn(Platform.NETEASE)
        ({ cookies -> finish(PastedLogin(cookies)) })
    }

    private suspend fun signIn(platform: Platform, login: PastedLogin): AccountInfo = beginSignIn(platform)(login)

    /** 去问平台之前就排好先后。平台回答之前点了取消、退出，或者登录了别的账号，这一次就不算了 */
    private fun beginSignIn(platform: Platform): suspend (PastedLogin) -> AccountInfo {
        val turn = nextSignIn(platform)
        val confirm = { if (signInTurns.value[platform] != turn) throw CancellationException("a later choice replaced this ${platform.name} sign-in") }
        return { login ->
            when (platform) {
                Platform.NETEASE -> signInNetease(login.cookies, confirm)
                Platform.BILIBILI -> signInBilibili(login.cookies, confirm)
                Platform.YOUTUBE -> signInYouTube(login, confirm)
                else -> throw NeriException(ErrorKind.UNKNOWN, "no login for ${platform.name}")
            }
        }
    }

    private val signInTurns = MutableStateFlow(emptyMap<Platform, Int>())

    private fun nextSignIn(platform: Platform): Int = signInTurns.updateAndGet { it + (platform to (it[platform] ?: 0) + 1) }.getValue(platform)

    /** 关掉登录页以后，还没登录好的就算了。已经登录好的不受影响 */
    fun abandonSignIn(platform: Platform) {
        nextSignIn(platform)
    }

    private suspend fun neteaseProfile(api: NeteaseApi = netease) = api.profile()?.let { AccountInfo(it.userId.toString(), it.nickname, it.avatarUrl, nowMs()) }

    private suspend fun biliProfile(api: BiliApi = bili) = api.profile()?.let { AccountInfo(it.mid.toString(), it.name, it.avatarUrl, nowMs()) }

    private suspend fun youtubeProfile(old: AccountInfo) =
        youtubeAccount.profile()?.let { (name, avatar) -> old.copy(name = name, avatarUrl = avatar ?: old.avatarUrl, savedAtMs = nowMs(), isExpired = false) } ?: old

    private fun nowMs(): Long = Clock.System.now().toEpochMilliseconds()

    /** 问一遍各平台登录还认不认，昵称和头像也跟着更新。断网时保持原样 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun checkAccounts() = guarded {
        withContext(Dispatchers.Default) {
            coroutineScope {
                launch { checkAccount(KEY_NETEASE, { it.netease }, { neteaseProfile() }) { state, info -> state.copy(netease = info) } }
                launch { checkAccount(KEY_BILI, { it.bilibili }, { biliProfile() }) { state, info -> state.copy(bilibili = info) } }
                if (content.usesYouTube) {
                    launch { checkAccount(KEY_YOUTUBE, { it.youtube }, ::youtubeProfile) { state, info -> state.copy(youtube = info) } }
                }
            }
        }
    }

    private suspend fun checkAccount(
        key: String, current: (AccountsState) -> AccountInfo?, ask: suspend (AccountInfo) -> AccountInfo?, put: (AccountsState, AccountInfo) -> AccountsState
    ) {
        val old = current(accounts.value) ?: return
        val info = try {
            ask(old) ?: old.copy(isExpired = true)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: NeriException) {
            if (error.kind == ErrorKind.LOGIN_REQUIRED) old.copy(isExpired = true) else return
        }
        // 问的这段时间里可能已经退出或换了账号
        accountGate.withLock {
            val shown = accounts.updateAndGet { state -> if (current(state) == old) put(state, info) else state }
            if (current(shown) === info) saveProfile(key, info)
        }
    }

    /** 登录和退出排着队换，凭据、账号信息和存下来的总是同一个人的 */
    private val accountGate = Mutex()

    /** 开始换了就换完，不能停在一半 */
    private suspend fun <T> switchAccount(change: suspend () -> T): T = accountGate.withLock { withContext(NonCancellable) { change() } }

    private suspend fun signInNetease(cookies: Map<String, String>, confirm: () -> Unit): AccountInfo {
        if (cookies["MUSIC_U"].isNullOrBlank()) throw NeriException(ErrorKind.BAD_CREDENTIALS, "no netease login cookie")
        // 拿这份凭据单独去问，平台认了才换上。没认、超时或者中途取消，现在的登录都没动过
        val info = neteaseProfile(NeteaseApi(NeteaseTransport(http).also { it.setCookies(cookies) }))
            ?: throw NeriException(ErrorKind.LOGIN_REQUIRED, "netease did not accept the login")
        return switchAccount {
            confirm()
            // 存不进去时什么都还没换
            saveAccount(KEY_NETEASE, cookies, info)
            neteaseTransport.setCookies(cookies)
            forgetShelves(*PERSONAL_SHELVES)
            rememberLogin(info)
            accounts.update { it.copy(netease = info) }
            // 新账号的红心还没读到，先别亮着上一个人的
            runCatching { hearts.refresh() }
            info
        }
    }

    private suspend fun signInBilibili(cookies: Map<String, String>, confirm: () -> Unit): AccountInfo {
        if (cookies["SESSDATA"].isNullOrBlank()) throw NeriException(ErrorKind.BAD_CREDENTIALS, "no bilibili login cookie")
        val info = biliProfile(BiliApi(http).also { it.setCookies(cookies) })
            ?: throw NeriException(ErrorKind.LOGIN_REQUIRED, "bilibili did not accept the login")
        return switchAccount {
            confirm()
            saveAccount(KEY_BILI, cookies, info)
            bili.setCookies(cookies, info.userId)
            accounts.update { it.copy(bilibili = info) }
            info
        }
    }

    private suspend fun signInYouTube(login: PastedLogin, confirm: () -> Unit): AccountInfo {
        val now = Clock.System.now().toEpochMilliseconds()
        val (name, avatar) = youtubeAccount.signIn(YouTubeLogin(login.cookies, login.authUser, login.userAgent, now), confirm)
        // 平台的账号菜单不给编号，用登录时间区分前后两个账号
        val info = AccountInfo(now.toString(), name, avatar, now)
        saveProfile(KEY_YOUTUBE, info)
        forgetShelves(ShelfId.YOUTUBE_PICKS)
        accounts.update { it.copy(youtube = info) }
        return info
    }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun addServer(name: String, address: String, username: String, password: String, form: OpenForm): ServerInfo = guarded {
        val baseUrl = SubsonicApi.normalizeBaseUrl(address)
            ?: throw NeriException(ErrorKind.BAD_CREDENTIALS, "invalid server address")
        val account = ServerAccount(
            // 带横线的写法与安卓相同，同步数据里只认这一种
            id = Uuid.random().toString(),
            name = name.trim().ifEmpty { baseUrl.substringAfter("://") },
            baseUrl = baseUrl,
            username = username.trim(),
            password = password
        )
        subsonic.ping(account)
        switchAccount {
            form.ensureOpen()
            saveServers(readServers() + account)
        }
        account.toInfo()
    }

    /** 改名字或重新登录，[password] 留空则不变。换地址或用户名等于换了一套曲库，要另外添加 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun updateServer(id: String, name: String, password: String, form: OpenForm) = guarded {
        fun known() = readServers().also { list -> if (list.none { it.id == id }) throw NeriException(ErrorKind.UNAVAILABLE, "music server is gone") }
        fun ServerAccount.changed() = copy(name = name.trim().ifEmpty { this.name }, password = password.ifEmpty { this.password })
        val old = known().first { it.id == id }
        if (old.changed().password != old.password) subsonic.ping(old.changed())
        // 等服务器回答的工夫里可能已经移除了它，也可能加了别的
        switchAccount {
            form.ensureOpen()
            saveServers(known().map { if (it.id == id) it.changed() else it })
        }
    }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun removeServer(id: String) = guarded { switchAccount { saveServers(readServers().filter { it.id != id }) } }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun signOut(platform: Platform) = guarded {
        abandonSignIn(platform)
        switchAccount { leave(platform) }
    }

    private suspend fun leave(platform: Platform) {
        when (platform) {
            Platform.NETEASE -> {
                saveAccount(KEY_NETEASE, emptyMap(), null)
                neteaseTransport.setCookies(emptyMap())
                rememberLogin(null)
                forgetShelves(*PERSONAL_SHELVES)
                // 漫游的状态只允许在主线程改
                withContext(mainDispatcher) { roaming.stop() }
                accounts.update { it.copy(netease = null) }
                // 只收藏到网易云时，红心要换回本机的
                hearts.refresh()
            }
            Platform.BILIBILI -> {
                saveAccount(KEY_BILI, emptyMap(), null)
                bili.setCookies(emptyMap())
                accounts.update { it.copy(bilibili = null) }
            }
            Platform.YOUTUBE -> {
                youtubeAccount.signOut()
                saveProfile(KEY_YOUTUBE, null)
                forgetShelves(ShelfId.YOUTUBE_PICKS)
                accounts.update { it.copy(youtube = null) }
            }
            else -> Unit
        }
    }

    /** 登录后平台里的歌单与收藏夹，[serverId] 是哪台服务器或者模组的哪个来源 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun remotePlaylists(platform: Platform, serverId: String?): List<CollectionRef> = guarded {
        val state = accounts.value
        when (platform) {
            Platform.NETEASE -> state.netease?.let { netease.userPlaylists(it.userId.toLong()) }.orEmpty()
            Platform.BILIBILI -> state.bilibili?.let { bili.favoriteFolders(it.userId.toLong()) }.orEmpty()
            Platform.YOUTUBE -> if (state.youtube == null) emptyList() else withContext(Dispatchers.Default) { youtubeCatalog.library() }
            Platform.SUBSONIC -> serverId?.let { subsonic.playlists(it) }.orEmpty()
            Platform.MOD -> serverId?.let { mods.sources.playlists(it) }.orEmpty()
            Platform.LOCAL -> emptyList()
        }
    }

    /** 登录后平台里收藏的专辑；B 站是收藏的合集和别人的收藏夹 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun remoteAlbums(platform: Platform): List<CollectionRef> = guarded {
        val state = accounts.value
        withContext(Dispatchers.Default) {
            when (platform) {
                Platform.NETEASE -> neteaseLogin.value?.let { neteaseLibrary.savedAlbums(it.userId, it.session) }.orEmpty()
                Platform.BILIBILI -> state.bilibili?.let { biliCollections.collected(it.userId.toLong()) }.orEmpty()
                else -> emptyList()
            }
        }
    }

    /** 网易云账号订阅的播客，没登录时为空 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun subscribedPodcasts(): List<CollectionRef> = guarded {
        val login = neteaseLogin.value ?: return@guarded emptyList()
        withContext(Dispatchers.Default) { podcasts.subscriptions(login.session) }
    }

    /** 直接改 [userId] 这个网易云账号里的订阅，界面上显示的就是它的。没登录或者已经换了账号会报错 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun setPodcastSubscribed(ref: CollectionRef, isOn: Boolean, userId: String) = guarded {
        val login = neteaseLogin.value?.takeIf { it.userId.toString() == userId } ?: throw NeriException(ErrorKind.LOGIN_REQUIRED, "not signed in to this netease account")
        withContext(Dispatchers.Default) { podcasts.setSubscribed(ref.id, isOn, login.session) }
    }

    /** 网易云或 YouTube Music 上关注的歌手 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun followedArtists(platform: Platform): List<CollectionRef> = guarded {
        val state = accounts.value
        withContext(Dispatchers.Default) {
            when {
                platform == Platform.NETEASE && state.netease != null -> {
                    // 退出时先清登录，界面上的账号晚一步才没有
                    val login = neteaseLogin.value ?: throw NeriException(ErrorKind.LOGIN_REQUIRED, "netease login needed")
                    neteaseLibrary.followedArtists(login.session)
                }
                platform == Platform.YOUTUBE && state.youtube != null -> youtubeCatalog.followed()
                else -> emptyList()
            }
        }
    }

    /** 把平台上关注的歌手收藏到本机，返回新增几位。登了几个账号就都拉，全都失败才算失败 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun importFollowedArtists(): Int = guarded {
        val state = accounts.value
        val platforms = listOfNotNull(Platform.NETEASE.takeIf { state.netease != null }, Platform.YOUTUBE.takeIf { state.youtube != null })
        if (platforms.isEmpty()) throw NeriException(ErrorKind.LOGIN_REQUIRED, "no account")
        val answers = platforms.map { platform ->
            try {
                Result.success(followedArtists(platform))
            } catch (error: NeriException) {
                Result.failure(error)
            }
        }
        if (answers.all { it.isFailure }) answers.first().getOrThrow()
        val known = collections.saved().mapTo(HashSet()) { it.key }
        val fresh = answers.flatMap { it.getOrNull().orEmpty() }.filter { it.key !in known }
        // 后存的排在前面，倒着存才和平台上的先后一样
        fresh.asReversed().forEach { collections.setSaved(it, true) }
        fresh.size
    }

    private suspend fun saveServers(servers: List<ServerAccount>) {
        // 只改了名字的话歌还是那些，重新抽一批会和首页上摆着的对不上
        val isRenamed = readServers().map { it.copy(name = "") } == servers.map { it.copy(name = "") }
        vault.write(KEY_SERVERS, encodeServers(servers))
        useServers(servers)
        fun show() = accounts.update { state -> state.copy(servers = servers.map { it.toInfo() }) }
        if (isRenamed) show() else forgetShelves(*SERVER_SHELVES) { show() }
    }

    private suspend fun useServers(list: List<ServerAccount>) {
        subsonic.setAccounts(list)
        servers.accounts.set(list)
    }

    private fun readServers(): List<ServerAccount> = decodeServers(vault.read(KEY_SERVERS))

    private fun ServerAccount.toInfo() = ServerInfo(id, name, baseUrl, username)

    private fun readSecret(key: String): Map<String, String> = vault.read(key)?.let { text ->
        runCatching { LenientJson.decodeFromString(cookieSerializer, text) }.getOrNull()
    }.orEmpty()

    private fun readCookies(key: String): Map<String, String> = readSecret(key) - OWNER

    /** 凭据里记着是谁的，和账号信息对不上就当没登录，不能拿一个人的登录去改另一个人的账号。旧版本存的没有记 */
    private suspend fun readAccount(key: String): AccountInfo? {
        val secret = readSecret(key)
        if (secret.isEmpty()) return null
        return readProfile(key)?.takeIf { secret[OWNER] == null || secret[OWNER] == it.userId }
    }

    private suspend fun readProfile(key: String): AccountInfo? = library.value("account_$key")?.let { text ->
        runCatching { LenientJson.decodeFromString(AccountInfo.serializer(), text) }.getOrNull()
    }

    private suspend fun saveAccount(key: String, cookies: Map<String, String>, info: AccountInfo?) =
        vault.replace(key, info?.let { LenientJson.encodeToString(cookieSerializer, cookies + (OWNER to it.userId)) }) { saveProfile(key, info) }

    private suspend fun saveProfile(key: String, info: AccountInfo?) =
        library.setValue("account_$key", info?.let { LenientJson.encodeToString(AccountInfo.serializer(), it) })

    // endregion

    // region 曲库

    /** 本机“我喜欢的音乐”里有哪些歌，不管红心现在按哪边显示 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun localFavoriteKeys(): Set<String> = guarded { library.favoriteKeys() }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun setFavorite(song: Song, favorite: Boolean) = guarded {
        if (song.isBorrowed) throw NeriException(ErrorKind.UNAVAILABLE, "the song lives on another device")
        hearts.set(song, favorite)
    }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun addFavorites(songs: List<Song>): FavoritesAdded = guarded { hearts.addAll(songs.filterNot { it.isBorrowed }) }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun undoFavorites(added: FavoritesAdded) = guarded { hearts.takeBack(added) { history.undo(it, Database.FAVORITES_ID) } }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun playlists(): List<LocalPlaylist> = guarded { library.playlists() }

    /** 按这张歌单记住的排序方式排好 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun playlistSongs(id: Long): List<Song> = guarded { organizer.songs(id) }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun createPlaylist(name: String): Long = guarded { library.createPlaylist(name) }

    /** 把一批歌存成新的本地歌单，返回最后用的名字 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun savePlaylist(name: String, songs: List<Song>): String = guarded { library.savePlaylist(name, songs.filterNot { it.isBorrowed }) }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun renamePlaylist(id: Long, name: String) = guarded { library.renamePlaylist(id, name) }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun deletePlaylists(ids: List<Long>) = guarded { library.deletePlaylists(ids) }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun reorderPlaylists(ids: List<Long>) = guarded { library.reorderPlaylists(ids) }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun addToPlaylist(id: Long, songs: List<Song>): Int = guarded {
        library.addToPlaylist(id, songs.filterNot { it.isBorrowed }).also { hearts.refresh() }
    }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun removeFromPlaylist(id: Long, keys: List<String>) = guarded {
        library.removeFromPlaylist(id, keys)
        hearts.refresh()
    }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun reorderPlaylist(id: Long, keys: List<String>) = guarded { library.reorderPlaylist(id, keys) }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun recentlyPlayed(limit: Int): List<PlayedSong> = guarded { library.recentlyPlayed(limit) }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun mostPlayed(limit: Int): List<PlayedSong> = guarded { library.mostPlayed(limit) }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun clearHistory() = guarded { library.clearHistory() }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun removeFromHistory(keys: List<String>) = guarded { library.removeFromHistory(keys) }

    /** 一段日子的听歌统计，[range] 为空表示全部；榜单各取前 [limit] 名 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun listening(range: ListeningRange?, order: ListeningOrder, limit: Int): ListeningReport = guarded {
        withContext(Dispatchers.Default) { statistics.report(range, limit, order) }
    }

    /** 本周或本月反复听的歌，门槛和安卓一样：一周累计 10 分钟，一月累计 30 分钟 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun hotSongs(monthly: Boolean): List<ListenedSong> = guarded {
        withContext(Dispatchers.Default) {
            if (monthly) statistics.hotSongs(30, 30 * MINUTE_MS) else statistics.hotSongs(7, 10 * MINUTE_MS)
        }
    }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun clearListening() = guarded { statistics.clear() }

    /** 收藏的平台歌单、专辑和歌手 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun savedCollections(): List<CollectionRef> = guarded { collections.saved() }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun setCollectionSaved(ref: CollectionRef, saved: Boolean) = guarded { collections.setSaved(ref, saved) }

    /** 一起收藏或取消，中途失败就一张也不动。[order] 不空时顺便排好，见 [reorderCollections] */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun setCollectionsSaved(refs: List<CollectionRef>, saved: Boolean, order: List<String>) = guarded { collections.setSaved(refs, saved, order) }

    /** 在平台账号里也收藏或取消收藏，返回网易云账号里的歌单有没有变。网易云只管歌单，开关没开、没登录时什么都不做；模组平台没成时由模组那边提示 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun subscribe(ref: CollectionRef, saved: Boolean): Boolean = guarded {
        if (ref.platform == Platform.MOD) {
            mods.deeds.tellSaved(ref, saved)
            return@guarded false
        }
        withContext(Dispatchers.Default) { playlistSubscriptions.set(ref, saved) }
    }

    private val playlistSubscriptions = PlaylistSubscriptions(
        neteaseLibrary, session = { neteaseLogin.value?.session ?: neteaseTransport.pin() }, checkToken = neteaseComments::checkToken,
        isWanted = { ref, saved -> syncsNeteasePlaylists && collections.isSaved(ref) == saved }
    )

    @Throws(NeriException::class, CancellationException::class)
    suspend fun reorderCollections(keys: List<String>) = guarded { collections.reorder(keys) }

    /** 最近打开过的歌单，首页“继续播放”用 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun recentCollections(limit: Int): List<RecentCollection> = guarded { collections.recent(limit) }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun recordOpen(ref: CollectionRef) = guarded { collections.recordOpen(ref) }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun recordOpen(playlist: LocalPlaylist) = guarded { collections.recordOpen(playlist) }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun forgetRecent(item: RecentCollection) = guarded { collections.forgetRecent(item) }

    /** 平台列表里给的是原始信息，换成这台设备上改过的歌名、歌手和封面 */
    fun asSaved(songs: List<Song>): List<Song> = edits.decorate(songs)

    /** 是不是同一个单 P 视频，改过歌名的也认得出 */
    fun isSameVideo(one: Song, other: Song): Boolean = edits.isSameVideo(one, other)

    /** 一张列表的搜索表。改过名的歌，按原来的名字也找得到 */
    @Throws(CancellationException::class)
    suspend fun songIndex(songs: List<Song>): SongIndex = withContext(Dispatchers.Default) { SongIndex(songs, edits::unedited) }

    /** 在本地歌单里找，返回的是第几张。[names] 是界面上显示的名字，和 [ids] 一一对应；里面有歌对得上的也算，排在后面 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun findPlaylists(query: String, ids: List<Long>, names: List<String>): List<Int> = guarded {
        val songs = library.playlistTexts()
        filterGroups(query, ids.mapIndexed { place, id -> SearchGroup(listOf(names[place]), songs[id].orEmpty()) })
    }

    /** 模组改过的歌名、歌手和封面只拿来显示，下载之前换回原来的 */
    fun originals(songs: List<Song>): List<Song> = songs.map(ShownLabels::original)

    /** 喜欢、歌单、本地和下载合在一起，再按歌手、专辑和文件夹归类 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun libraryIndex(): LibraryIndex = guarded { withContext(Dispatchers.Default) { LibraryShelves(library.librarySongs()).index() } }

    /**
     * 资料库里某位歌手的歌，[includesHeard] 时连听过但没收藏的也算上。
     *
     * 平台上有对应主页时，返回的 `ref` 就指向那个主页
     */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun libraryArtist(name: String, includesHeard: Boolean): CollectionDetail = guarded {
        withContext(Dispatchers.Default) {
            val songs = LibraryShelves(knownSongs(includesHeard)).songsBy(name)
            CollectionDetail(songs.platformPage(CollectionKind.ARTIST, name) ?: CollectionRef(Platform.LOCAL, CollectionKind.ARTIST, "", name), songs = songs)
        }
    }

    /** 资料库里的一张专辑，[key] 来自 [libraryIndex]，从别处打开时为空，按名字和歌手找 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun libraryAlbum(key: String, name: String, artist: String, includesHeard: Boolean): LibraryAlbumPage = guarded {
        withContext(Dispatchers.Default) { LibraryShelves(knownSongs(includesHeard)).album(key, name, artist) }
    }

    /** 这些歌在平台上对应的专辑主页 */
    fun albumPage(songs: List<Song>, name: String): CollectionRef? = songs.platformPage(CollectionKind.ALBUM, name)

    /** 文稿目录里的一个文件夹，已经没有歌时返回空 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun libraryFolder(path: String): LibraryFolderPage? = guarded {
        withContext(Dispatchers.Default) { LibraryShelves(library.librarySongs()).folderPage(path) }
    }

    private suspend fun knownSongs(includesHeard: Boolean): List<ShelvedSong> {
        val own = library.librarySongs()
        if (!includesHeard) return own
        val keys = own.mapTo(HashSet()) { it.song.key }
        return own + statistics.heardSongs(null).filter { it.song.key !in keys }.map { ShelvedSong(it.song, 0) }
    }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun localSongs(): List<Song> = guarded { library.localSongs() }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun localFiles(keys: List<String>): Map<String, KnownFile> = guarded { library.localFiles(keys) }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun hiddenFile(key: String): KnownFile? = guarded { library.hiddenFile(key) }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun localFileStamps(): Map<String, String> = guarded { library.localFileStamps() }

    /** 有歌在等的文件已经读出来或者不在了，这时文件没有变化也要对一遍 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun hasSettledFiles(unreadSizes: Set<Long>): Boolean = guarded { library.hasSettledFiles(unreadSizes) }

    /** [unreadSizes] 是这次没读出来的文件各有多大，0 是连大小都不知道 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun syncLocalFiles(changed: List<LocalFile>, existingPaths: Set<String>, unreadSizes: Set<Long>) = guarded {
        if (library.syncLocalFiles(changed, existingPaths, unreadSizes)) edits.loadRenamed()
        hearts.refresh()
    }

    /** 只从“本地文件”里移走，不删文件 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun hideLocalSongs(keys: List<String>): HiddenSongs = guarded { library.hideLocalSongs(keys) }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun unhideLocalSongs(hidden: HiddenSongs) = guarded { library.unhideLocalSongs(hidden) }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun hiddenFileCount(): Int = guarded { library.hiddenFileCount() }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun restoreHiddenFiles() = guarded { library.restoreHiddenFiles() }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun downloads(): List<DownloadRecord> = guarded { library.downloads() }

    /** 只找一首时用。几千首下载全读出来要好一会儿 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun downloadOf(song: Song): DownloadRecord? = guarded { library.download(song) }

    /** 一次查一批，没下载的不在里面 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun downloadsOf(songs: List<Song>): Map<String, DownloadRecord> = guarded { library.downloadsOf(songs) }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun saveDownload(record: DownloadRecord) = guarded { library.saveDownload(record) }

    /** 写进标签和封面后文件变大了 */
    @Throws(NeriException::class, CancellationException::class)
    suspend fun setDownloadSize(song: Song, bytes: Long) = guarded { library.setDownloadSize(song, bytes) }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun removeDownload(key: String) = guarded { library.removeDownload(key) }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun searchHistory(): List<String> = guarded { library.searchHistory() }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun rememberSearch(query: String) = guarded { library.rememberSearch(query) }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun clearSearchHistory() = guarded { library.clearSearchHistory() }

    @Throws(NeriException::class, CancellationException::class)
    suspend fun forgetSearch(query: String) = guarded { library.forgetSearch(query) }

    // endregion

    /** 下载任务要跨应用重启保存歌曲信息 */
    fun encodeSong(song: Song): String = LenientJson.encodeToString(Song.serializer(), song)

    fun decodeSong(text: String): Song? = runCatching { LenientJson.decodeFromString(Song.serializer(), text) }.getOrNull()

    internal companion object {
        const val KEY_NETEASE = "netease_cookies"

        /** 和 Cookie 存在一起的账号编号，不发给平台 */
        const val OWNER = "neri.owner"
        const val KEY_BILI = "bilibili_cookies"
        const val KEY_YOUTUBE = "youtube_login"
        const val KEY_SERVERS = "music_servers"
        const val MINUTE_MS = 60_000L
        const val SAME_RECORDING_MS = 5_000L
        const val SHELF_SONGS = 30
        const val THUMBNAIL_PIXELS = 160
        val SERVER_SHELVES = arrayOf(ShelfId.SERVER_RECENT, ShelfId.SERVER_RANDOM)
        val PERSONAL_SHELVES = arrayOf(ShelfId.DAILY_SONGS, ShelfId.DAILY_PLAYLISTS, ShelfId.PRIVATE_RADAR, ShelfId.RADAR_PLAYLISTS)
        val cookieSerializer = MapSerializer(String.serializer(), String.serializer())
    }
}
