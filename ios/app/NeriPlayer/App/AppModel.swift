import Network
import MetricKit
import NeriCore
import Observation
import SwiftUI
import UIKit
import VisionKit

/// 一条短暂的提示
struct Toast: Equatable, Identifiable {
    let id = UUID()
    var text: LocalizedStringResource
    var symbol: String
    var action: Action?
    var detail = Detail()

    /// 模组的提示才有的
    struct Detail {
        var art: ModArt?
        var tint: Color?
        var seconds: Double?
        /// 时间没到就被别的提示盖掉了
        var onReplaced: (() -> Void)?
    }

    /// 提示上的按钮，比如撤销
    struct Action {
        let title: LocalizedStringKey
        let run: () -> Void
    }

    static func == (a: Toast, b: Toast) -> Bool { a.id == b.id }
}

/// 每次打开应用只说一回的提示。没人在看时先欠着，回到前台再说；没看清就被别的提示盖掉的不算说过
struct OnceNotice {
    private var isOwed = false
    private var isDone = false

    mutating func owe() { isOwed = !isDone }

    /// 现在该不该说。`isTrue` 是事情还是不是这样，已经处理好的就不用说了
    mutating func take(isSeen: Bool, isTrue: Bool) -> Bool {
        guard isOwed, isSeen else { return false }
        isOwed = false
        isDone = isTrue
        return isTrue
    }

    mutating func missed() { (isOwed, isDone) = (true, false) }
}

/// 应用的根状态，界面从环境里拿它
@Observable
final class AppModel {
    /// 系统为下载结果在后台拉起应用时没有界面，也要拿得到
    static let shared = AppModel()

    @ObservationIgnored let core: MusicCore
    @ObservationIgnored var wasInBackground = false
    @ObservationIgnored let player: PlayerModel
    @ObservationIgnored let settings: AppSettings
    @ObservationIgnored let downloads: DownloadManager
    @ObservationIgnored let local: LocalLibrary
    @ObservationIgnored let cache: StreamCache
    @ObservationIgnored let insights: InsightRunner
    let aligner: WordAligner
    @ObservationIgnored let lyrics: LyricsModel
    @ObservationIgnored let sound: SoundModel
    @ObservationIgnored let vocals: VocalModel
    @ObservationIgnored let spatial: SpatialModel
    @ObservationIgnored lazy var preparer = SongPreparer(app: self)
    @ObservationIgnored lazy var localRoaming = LocalRoamingModel(app: self)
    @ObservationIgnored let together: TogetherModel
    @ObservationIgnored let lan: LanModel
    @ObservationIgnored let recognition: RecognitionModel
    @ObservationIgnored let mods: ModsModel
    @ObservationIgnored let servers: ServersModel
    @ObservationIgnored let awake: ScreenAwake
    @ObservationIgnored let wakeup: Wakeup
    /// 第一次用到时才建
    @ObservationIgnored lazy var curation = CurationModel(core: core, downloads: downloads) { [weak self] applied, failed in self?.curationFinished(applied, failed) }
    @ObservationIgnored lazy var dataServer = DataServer(core: core.listeningData)
    @ObservationIgnored lazy var completion = CompletionModel(core: core) { [weak self] keys in
        // 正在放的那首换了歌词，歌词页马上换成新的
        if let self, let key = player.song?.key, keys.contains(key) { lyrics.reload() }
    } onFinish: { [weak self] saved, failed in
        self?.show(failed == 0 ? "已补全 \(saved) 首歌曲" : "歌曲信息补全完成：成功 \(saved) 首，失败 \(failed) 首", symbol: "wand.and.sparkles")
    }
    @ObservationIgnored let wallpaper = Wallpaper()
    @ObservationIgnored private(set) var surfaces: SystemSurfaces?
    @ObservationIgnored private let bridge: PlaybackBridge
    @ObservationIgnored private var subscriptions: [NeriCore.Subscription] = []
    @ObservationIgnored private let network = NWPathMonitor()
    @ObservationIgnored private var toastTask: Task<Void, Never>?
    @ObservationIgnored private let toasts = ToastLayer()
    @ObservationIgnored private var starting: Task<Void, Never>?

    private(set) var isReady = false
    private(set) var startupFailure: ErrorKind?
    private(set) var accounts = AccountsState(netease: nil, bilibili: nil, youtube: nil, servers: [])
    private(set) var hearts: Hearts?
    /// 本地歌单，“我喜欢的音乐”在最前
    private(set) var playlists: [LocalPlaylist] = []
    /// 收藏了的平台歌单、专辑和歌手
    private(set) var savedCollections: Set<String> = []
    private(set) var syncConnections: [SyncConnection] = []
    private(set) var roaming = RoamingState(mode: nil, isStarting: false, shortages: 0)
    private(set) var heartbeat = HeartbeatState(isStarting: false, shortages: 0)
    /// 不喜欢名单，最近标记的在前
    private(set) var dislikes: [Dislike] = []
    /// 曲库改动计数，页面用它当刷新标识
    private(set) var libraryRevision: Int64 = 0
    /// 又放了一首歌、又打开了一张歌单的次数
    private var visits: Int64 = 0
    /// 历史、统计和“继续播放”用的刷新标识。只列歌的页面用上面那个，不然每放一首歌都要重新读一遍
    var activityRevision: Int64 { libraryRevision + visits }
    /// 按播放次数、听了多久排的歌单，放过歌以后先后会变
    func revision(for order: LocalPlaylistSortOrder?) -> Int64 { order?.field.usesPlaybackStats == true ? activityRevision : libraryRevision }
    /// 往网易云的歌单里加过几次歌，键是歌单的编号，空的是“我喜欢的音乐”
    private var neteaseEdits: [String: Int] = [:]
    /// 点红心、两边对齐时改过几次账号里的“我喜欢的音乐”
    private var cloudLikeEdits = 0
    /// 收藏和取消收藏过几次网易云的歌单，媒体库里那一列要跟着变
    private var neteaseSubscriptions = 0
    @ObservationIgnored private var knownFavorites: Set<String>?
    @ObservationIgnored private var publicNotice = OnceNotice()
    /// 自动那次没有对成，等有网时再来
    @ObservationIgnored private var needsLikesSync = false
    @ObservationIgnored private var isFavoriting = false
    /// 刚导入设置，还能撤销，红心先不对，也先不自动同步
    @ObservationIgnored lazy var likesHold = LikesHold(store: .standard) { [weak self] in
        self?.servers.holdLikes(true)
        self?.core.sync.hold(on: true)
    } onEnd: { [weak self] in
        guard let self else { return }
        core.sync.hold(on: false)
        servers.holdLikes(false)
        servers.setSyncsLikes(settings.syncsServerLikes)
        await syncLikes()
    }
    let podcasts = PodcastSubscriptions()
    private(set) var isOnCellular = false
    @ObservationIgnored private var isConnected = true
    @ObservationIgnored private var wifiCount = 0
    /// 断网要稳定一会儿才算，切换网络时不闪一下
    private(set) var isOffline = false
    /// 这个网络开着低数据模式
    @ObservationIgnored private var isConstrained = false
    @ObservationIgnored private var offlineCheck: Task<Void, Never>?
    private(set) var toast: Toast?

    /// 同一个数据库只能有一份。安全模式里导出歌单也用它，不用把整个应用建起来
    static let sharedCore: MusicCore = {
        let support = URL.applicationSupportDirectory
        try? FileManager.default.createDirectory(at: support, withIntermediateDirectories: true)
        return MusicCore(
            config: CoreConfig(
                databasePath: support.appending(path: "library.db").path,
                documentsPath: URL.documentsDirectory.path,
                downloadsPath: DownloadManager.folder.path,
                syncPath: support.appending(path: "sync", directoryHint: .isDirectory).path,
                syncCachePath: URL.cachesDirectory.appending(path: "sync", directoryHint: .isDirectory).path,
                deviceName: UIDevice.current.model,
                mods: .app(support: support)
            ),
            vault: KeychainVault()
        )
    }()

    init() {
        settings = AppSettings()
        // 任何连接建立之前
        NetworkRoute.apply(settings.network)
        let wakeup = Wakeup()
        self.wakeup = wakeup
        cache = StreamCache(
            directory: URL.cachesDirectory.appending(path: "streams", directoryHint: .isDirectory),
            limitBytes: settings.cacheLimitBytes
        ) { Task { @MainActor in wakeup.ring() } }
        core = Self.sharedCore
        core.keptAudio.files = CachedAudio(cache)
        // 读歌词和写文件要等同一次扫描登记完路径
        local = LocalLibrary(core: core)
        downloads = DownloadManager(core: core, settings: settings, cache: cache, local: local)
        local.downloaded = { [weak downloads] in await downloads?.file(of: $0) }
        bridge = PlaybackBridge(cache: cache, controller: core.player)
        player = PlayerModel(controller: core.player)
        awake = ScreenAwake { [player] in player.isAdvancing }
        player.trackObservers.append { [awake, wakeup] in
            awake.update()
            wakeup.ring()
        }
        insights = InsightRunner(core: core, player: player, cache: cache, local: local, wakeup: wakeup)
        lyrics = LyricsModel(core: core, player: player, settings: settings, local: local)
        core.content = settings.content.choices
        core.syncsNeteasePlaylists = settings.syncsNeteasePlaylists
        core.sync.historyIntervalMinutes = Int32(settings.historySyncMinutes)
        settings.insight.apply(to: core.insights)
        core.comments.useGuard(guard: CommentGuard())
        aligner = WordAligner(core: core, player: player, settings: settings, lyrics: lyrics, cache: cache, wakeup: wakeup) { [bridge] in bridge.sound(of: $0) }
        sound = SoundModel(core: core, settings: settings, bridge: bridge)
        vocals = VocalModel(settings: settings, bridge: bridge)
        spatial = SpatialModel(settings: settings, bridge: bridge, player: player, cache: cache, wakeup: wakeup)
        together = TogetherModel(core: core.together)
        lan = LanModel(core: core.lan, platform: RoomPlatform(bridge: bridge, cache: cache, local: local), player: player)
        recognition = RecognitionModel(core: core.recognition, bridge: bridge)
        mods = ModsModel(core: core.mods)
        servers = ServersModel(core: core)
        mods.app = self
        servers.app = self
        spatial.isFree = { [weak self] in self?.wifi != nil }
        spatial.fetching = { [weak self] in self?.preparer.sound(of: $0) }
        ModMediaProtocol.start(core.mods)
        wallpaper.load(blur: settings.look.wallpaperBlur)
        mods.onScene = { [sound] scene in sound.modsListen = scene.followsMusic }
        observe()
        player.outsideHeart = OutsideHeart { [weak self] in self?.isFavorite($0) ?? false } set: { [weak self] in self?.setFavoriteFromOutside($0, $1) }
        MXMetricManager.shared.add(CrashReceiver.shared)
        surfaces = SystemSurfaces(app: self)
        lyrics.onLine = { [weak self] line, next in self?.surfaces?.show(line: line, next: next) }
        lyrics.onLoaded = { [weak self] in self?.surfaces?.changed() }
        PlaybackCenter.handler = { [weak self] command, song in await self?.run(command, song: song) }
    }

    /// 启动和“用 NeriPlayer 打开文件”可能同时到，只跑一遍，后来的等着
    func start() async {
        guard !isReady else { return }
        if let starting { return await starting.value }
        let task = Task { await launch() }
        starting = task
        await task.value
        starting = nil
    }

    private func launch() async {
        let began = ContinuousClock.now
        startupFailure = nil
        let core = core
        await ImagePipeline.shared.setResolver { reference, pixels in
            if let local = LocalLibrary.coverURL(reference) ?? OfflineCovers.file(reference) { return local }
            guard let address = try? await core.imageUrl(reference: reference, pixels: Int32(pixels)) else { return nil }
            return URL(string: address)
        }
        // 接着放还是从头放，要在读上次的列表之前就告诉它
        applyPlayback(reload: false)
        likesHold.resume()
        do {
            try await core.setFavoriteTarget(target: settings.favoriteTarget)
            try await core.start()
        } catch {
            startupFailure = error.kind
            AppLog.app.error("start failed: \(error.localizedDescription, privacy: .public)")
            surfaces?.updateActivity()
            return
        }
        likesHold.settle(with: core.signedIn)
        if !likesHold.isOn { servers.setSyncsLikes(settings.syncsServerLikes) }
        knownFavorites = try? await core.localFavoriteKeys()
        // 要在开始找房间之前读出来，不然上次调好的偏移会被当成零
        await lan.load()
        isReady = true
        surfaces?.updateActivity()
        mods.reserve(port: settings.dataServer.port)
        mods.start(on: bridge)
        AppLog.app.notice("ready in \(Int(began.duration(to: .now) / .milliseconds(1))) ms")
        vocals.installer.resume()
        aligner.onCleared = { [weak self] in self?.preparer.forget(.lyrics) }
        aligner.installer.resume()
        spatial.installer.resume()
        // 上次没做完的接着做
        preparer.resume()
        #if DEBUG
        // 两台模拟器试局域网房间时，其中一台启动时带 -launch.room 地址:端口 就直接进房
        if let address = UserDefaults.standard.string(forKey: "launch.room") { lan.join(address: address, as: "Guest") }
        #endif
        // 小组件和邀请链接在等启动完成，新歌再多也不能让它们等着扫描
        Task {
            await downloads.restore()
            await Task.detached(priority: .utility) { AudioTags.removeLeftovers(under: LocalLibrary.documents) }.value
            _ = try? await local.scan()
        }
        Task { await loadPickerParts() }
    }

    /// 播放页上的投放按钮第一次显示时，系统会现装一批识图用的库，装的时候整个应用都要等，
    /// 播放页刚要升起来就停住四分之一秒。刚启动、还没有东西在动的时候先装好
    private func loadPickerParts() async {
        try? await Task.sleep(for: .milliseconds(800))
        guard UIApplication.shared.applicationState == .active else { return }
        await Task.detached(priority: .userInitiated) { _ = ImageAnalyzer.isSupported }.value
    }

    /// 离开应用的这段时间，用户可能在“文件”或电脑上增删、挪动过歌曲
    func checkFiles() {
        guard isReady, wasInBackground else { return }
        wasInBackground = false
        Task {
            await downloads.refresh()
            _ = try? await local.scan()
        }
    }

    /// 要放校准的声音：正在放的歌先停下，拿到声音的使用权。通话中拿不到
    func quiet() async -> Bool {
        player.set(isPlaying: false)
        return await bridge.claimSession()
    }

    /// 小组件、控制中心、快捷指令和桌面图标下的命令。应用可能是刚被系统在后台拉起来的。
    /// `shown` 是按下时上面显示的歌，正好换了歌的话不能收藏错
    func run(_ command: PlaybackCommand, song shown: String? = nil) async {
        // 上次的列表当时没读出来，先再读一次，免得把它换成别的歌
        let isLatest = await player.recallQueue(after: start)
        // 直接问核心，界面上的状态要晚一点才跟上
        let hasSong = core.player.current.song != nil
        switch command {
        // 等的时候又点了别的，或者按了暂停，这一下就过时了。暂停和收藏照样算
        case _ where !isLatest && ![.pause, .favorite, .like, .unlike].contains(command): break
        // 上次的列表还是读不出来时什么都不做，换成别的歌会把它盖掉
        case .toggle where !hasSong, .play where !hasSong: if !core.player.hasUnreadSession { await shuffleFavorites() }
        case .toggle: player.obey(player.togglePlay)
        case .play: player.obey { player.set(isPlaying: true) }
        case .pause: player.obey { player.set(isPlaying: false) }
        case .next: player.obey(player.next)
        case .previous: player.obey(player.previous)
        case .favorite: if let song = player.song, shown == nil || shown == song.key { try? await setFavorite(song, !isFavorite(song)) }
        case .like, .unlike: if let song = player.song, shown == nil || shown == song.key { try? await settle(song, isLiked: command == .like) }
        case .shuffleFavorites: await shuffleFavorites()
        }
        // 状态经过核心再回来要一小会儿
        try? await Task.sleep(for: .milliseconds(120))
        await surfaces?.flush()
    }

    private func shuffleFavorites() async {
        let choice = player.choose()
        guard let songs = try? await core.playlistSongs(id: LocalPlaylist.favoritesId), !songs.isEmpty else { return show("“我喜欢的音乐”还是空的", symbol: "heart.slash") }
        guard choice == player.latestChoice else { return }
        player.shuffle(songs, playlist: LocalPlaylist.favoritesId)
    }

    /// 切到后台后系统还给一小段时间，用来存好放到了哪里，再把刚改的歌单传上去
    func saveBeforeSuspension() {
        keepRunning("session") { [core] in try? await core.player.persistNow() }
        guard isReady, syncConnections.contains(where: \.isAutomatic) else { return }
        keepRunning("sync") { [core] in try? await core.sync.syncEdits() }
    }

    private func keepRunning(_ name: String, _ work: @escaping () async -> Void) {
        let application = UIApplication.shared
        var task = UIBackgroundTaskIdentifier.invalid
        let end = {
            guard task != .invalid else { return }
            application.endBackgroundTask(task)
            task = .invalid
        }
        task = application.beginBackgroundTask(withName: name) { MainActor.assumeIsolated(end) }
        Task {
            await work()
            end()
        }
    }

    private func observe() {
        subscriptions = [
            core.observeAccounts { [weak self] state in MainActor.assumeIsolated { self?.accountsChanged(state) } },
            core.observeFavorites { [weak self] hearts in MainActor.assumeIsolated { self?.heartsChanged(hearts) } },
            core.observeCloudLikes { [weak self] count in MainActor.assumeIsolated { self?.cloudLikeEdits = Int(count.intValue) } },
            core.observeLibrary { [weak self] revision in
                MainActor.assumeIsolated { self?.libraryChanged(revision.int64Value) }
            },
            core.observeVisits { [weak self] count in MainActor.assumeIsolated { self?.visited(count.int64Value) } },
            core.sync.observe { [weak self] list in MainActor.assumeIsolated { self?.syncChanged(list) } },
            core.roaming.observe { [weak self] state in MainActor.assumeIsolated { self?.roamingChanged(state) } },
            core.dislikes.observe { [weak self] list in MainActor.assumeIsolated { self?.dislikes = list } },
            core.dislikes.observeReleases { [weak self] songs in MainActor.assumeIsolated { self?.dislikesReleased(songs) } },
            core.heartbeat.observe { [weak self] state in MainActor.assumeIsolated { self?.heartbeatChanged(state) } }
        ]
        player.onSegmentSkipped = { [weak self] in self?.show("已跳过这段", symbol: "forward") }
        player.onFailed = { [weak self] song, kind in
            // 播放页的歌名下面已经写着原因
            guard let self, !Router.shared.showsPlayer else { return }
            show(modReason(kind, song) ?? kind.text, symbol: kind.symbol, action: follow(kind, for: song).map(mods.action))
        }
        player.onRefused = { [weak self] in self?.refuse($0) }
        player.onSkipped = { [weak self] song, reason in
            if reason == .unknown {
                self?.show("已跳过《\(song.title)》，这首暂时放不了", symbol: "forward.end")
            } else {
                self?.show("已跳过《\(song.title)》：\(self?.reason(reason, for: song) ?? "")", symbol: "forward.end")
            }
        }
        bridge.onDetails = { [weak self] details in
            guard let self else { return }
            player.details = details
            wakeup.ring()
            if let song = player.song { core.mods.device.soundRead(song: song, codec: details.codec, sampleRateHz: Int32(details.sampleRate), bitDepth: Int32(details.bits)) }
        }
        bridge.onBlocked = { [weak self] in
            self?.show("现在不能出声，可能正在通话", symbol: "speaker.slash")
        }
        together.onNotice = { [weak self] text, symbol in self?.show(text, symbol: symbol) }
        lan.onNotice = { [weak self] text, symbol in self?.show(text, symbol: symbol) }
        lan.onLyricsChanged = { [weak self] in self?.lyrics.contentChanged() }
        downloads.onFailures = { [weak self] failures in
            if failures.count == 1, let only = failures.first {
                self?.show("《\(only.song.title)》没下成：\(self?.downloadReason(only.kind, for: only.song) ?? "")", symbol: "exclamationmark.triangle")
            } else {
                self?.show("\(failures.count) 首没下成，在下载页能看到原因", symbol: "exclamationmark.triangle")
            }
        }
        network.pathUpdateHandler = { [weak self] path in
            let cellular = path.usesInterfaceType(.cellular) || path.isExpensive
            let online = path.status == .satisfied, isConstrained = path.isConstrained, isMetered = path.isExpensive || isConstrained
            DispatchQueue.main.async {
                self?.isConstrained = isConstrained
                self?.networkChanged(online: online, cellular: cellular)
                self?.core.mods.device.networkChanged(isOnline: online, isCellular: cellular, isMetered: isMetered)
            }
        }
        network.start(queue: DispatchQueue(label: "moe.ouom.neriplayer.network", qos: .utility))
        NotificationCenter.default.addObserver(forName: .NSProcessInfoPowerStateDidChange, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated {
                self?.syncPaceChanged()
                self?.applyPlayback(reload: false)
            }
        }
        syncPaceChanged()
    }

    private func accountsChanged(_ state: AccountsState) {
        // 换了人要读，登录失效以后重新登录的同一个人也要读，不然红心一直是灭的
        let isNewBilibili = state.bilibili != nil && state.bilibili?.userId != accounts.bilibili?.userId
        let isNewLogin = state.netease != nil && state.netease?.isExpired == false && (state.netease?.userId != accounts.netease?.userId || accounts.netease?.isExpired == true || needsLikesSync)
        accounts = state
        // 启动时账号还没读出来，不能当成都退出了
        if isReady { likesHold.settle(with: core.signedIn) }
        // 登录以后才读得到视频自己的字幕
        if isNewBilibili, player.song?.platform == .bilibili { lyrics.contentChanged() }
        if isNewLogin { Task { await syncLikes() } }
    }

    private func libraryChanged(_ revision: Int64) {
        libraryRevision = revision
        if isReady { Task { await downloadNewFavorites() } }
        Task {
            if let saved = try? await core.savedCollections() {
                let keys = Set(saved.map(\.key))
                if keys != savedCollections { savedCollections = keys }
            }
            await readPlaylists()
        }
    }

    private func visited(_ count: Int64) {
        guard count != visits else { return }
        visits = count
        // 歌单上写着放过多少次
        Task { await readPlaylists() }
    }

    private func readPlaylists() async {
        guard let lists = try? await core.playlists(), lists != playlists else { return }
        withAnimation(Motion.gentle) { playlists = lists }
    }

    func setSaved(_ ref: CollectionRef, _ wanted: Bool) {
        perform {
            try await self.core.setCollectionSaved(ref: ref, saved: wanted)
            self.show(wanted ? "已收藏，在媒体库的“收藏”里" : "已取消收藏", symbol: wanted ? "star.fill" : "star.slash")
            do {
                // 没开同步时账号里什么都没变，不用重新去取
                if try await self.core.subscribe(ref: ref, saved: wanted).boolValue { self.neteaseSubscriptions += 1 }
            } catch {
                guard !error.isCancellation else { return }
                self.show("本地收藏已更新，未能确认网易云歌单同步结果。", symbol: "exclamationmark.triangle")
            }
        }
    }

    /// 不进去就直接放；很长的列表先放第一页，并且说一声。第一页全都放不了时往后找几页
    func play(_ ref: CollectionRef) {
        let choice = player.choose()
        perform {
            let detail = try await self.core.catalog.detail(ref: ref)
            var songs = detail.songs, next = detail.next, page = 0
            while songs.allSatisfy({ $0.blockedReason != nil }), let cursor = next, page < 5 {
                let more = try await self.core.catalog.more(ref: detail.ref, cursor: cursor)
                (songs, next, page) = (more.songs, more.cursor, page + 1)
            }
            guard choice == self.player.latestChoice else { return }
            guard !songs.isEmpty else { return self.show("这里没有能放的歌", symbol: "music.note") }
            self.player.play(songs, from: detail.ref)
            // 歌手页本来就只放热门的几首
            let count = Set(songs.lazy.filter { $0.blockedReason == nil }.map(\.key)).count
            if next != nil, count > 0, ref.kind != .artist { self.show("先放前 \(count) 首", symbol: "play") }
        }
    }

    private func heartsChanged(_ shown: Hearts) {
        hearts = shown
        player.heartsChanged()
        surfaces?.changed()
    }

    /// 看的是本机的歌单而不是界面上的红心：换收藏位置、读到账号里的收藏时，红心会整批变，那些不是新加的
    private func downloadNewFavorites() async {
        guard let keys = try? await core.localFavoriteKeys() else { return }
        let added = knownFavorites.map { keys.subtracting($0) } ?? []
        knownFavorites = keys
        guard settings.download.autoFavorites, !added.isEmpty, let songs = try? await core.playlistSongs(id: LocalPlaylist.favoritesId) else { return }
        downloads.addAutomatically(songs.filter { added.contains($0.key) })
    }

    private func setFavorite(_ song: Song, _ wanted: Bool) async throws {
        try await core.setFavorite(song: song, favorite: wanted)
        // 只收藏到网易云的不进本机歌单，在这里接着下。播客单集总是存在本机，不归这里管
        if wanted, settings.download.autoFavorites, settings.favoriteTarget == .netease, song.fitsNeteasePlaylist, accounts.netease != nil {
            downloads.addAutomatically([song])
        }
    }

    /// 已经是这样就不动，再存一次会把它挪到歌单最前面。刚启动还没收到名单时不知道是不是，照样存
    private func settle(_ song: Song, isLiked: Bool) async throws { if hearts == nil || isFavorite(song) != isLiked { try await setFavorite(song, isLiked) } }

    /// 在锁屏、控制中心或灵动岛上按的。暂停着的时候系统随时会把应用停住，要多留一会儿等它存好
    private func setFavoriteFromOutside(_ song: Song, _ wanted: Bool) {
        keepRunning("favorite") { [weak self] in
            do { try await self?.setFavorite(song, wanted) } catch { self?.report(error) }
        }
    }

    private func syncChanged(_ list: [SyncConnection]) {
        for item in list where !item.isRunning {
            guard syncConnections.first(where: { $0.target == item.target })?.isRunning == true else { continue }
            if let trouble = item.trouble {
                if trouble == .publicRepository { publicNotice.owe() }
                AppLog.app.error("sync with \(item.target.name, privacy: .public) failed: \(trouble.name, privacy: .public)")
            } else { AppLog.app.notice("synced with \(item.target.name, privacy: .public)") }
        }
        syncConnections = list
        if isReady { likesHold.settle(with: core.signedIn) }
        askAboutPublicRepository(isSeen: UIApplication.shared.applicationState == .active)
    }

    /// 恢复来的仓库是公开的，要用户答应了才开始同步，同步页上一直写着。在后台同步时才发现的，等回到前台再说
    func askAboutPublicRepository(isSeen: Bool) {
        guard publicNotice.take(isSeen: isSeen, isTrue: syncConnections.contains { $0.trouble == .publicRepository }) else { return }
        show(
            "GitHub 仓库是公开的，同步先停着", symbol: "exclamationmark.triangle",
            action: .init(title: "查看") { [weak self] in
                self?.dismissToast()
                Router.shared.reveal(.sync)
            },
            detail: .init(onReplaced: { [weak self] in self?.publicNotice.missed() })
        )
    }

    private func networkChanged(online: Bool, cellular: Bool) {
        #if DEBUG
        // 模拟器没有飞行模式，启动时带 -launch.offline YES 就当没有网
        let online = online && !UserDefaults.standard.bool(forKey: "launch.offline")
        #endif
        AppLog.app.notice("network: \(online ? (cellular ? "cellular" : "wifi") : "offline", privacy: .public)")
        // 之前收到的记在旧的网络上
        saveTraffic()
        TrafficMeter.shared.isOnCellular = cellular
        if wifi != nil, !online || cellular { wifiCount += 1 }
        isOnCellular = cellular
        isConnected = online
        offlineCheck?.cancel()
        if online {
            if isOffline { withAnimation(Motion.gentle) { isOffline = false } }
        } else if !isOffline {
            offlineCheck = Task { [weak self] in
                try? await Task.sleep(for: .seconds(1.5))
                guard !Task.isCancelled else { return }
                withAnimation(Motion.gentle) { self?.isOffline = true }
            }
        }
        applyPlayback(reload: false)
        syncPaceChanged()
        aligner.set(isOnCellular: cellular)
        wakeup.ring()
        downloads.networkChanged(online: online, cellular: cellular)
        if online {
            core.player.onNetworkAvailable()
            lyrics.networkReturned()
            if needsLikesSync { Task { await syncLikes() } }
        }
        together.networkChanged(online: online)
    }

    /// 现在连着的是第几次连上的 Wi-Fi，没有连着时是空的。前后不一样就是断过，哪怕只断了一下
    var wifi: Int? { isConnected && !isOnCellular ? wifiCount : nil }

    func saveTraffic() {
        let used = core.takeTraffic()
        TrafficMeter.shared.add(used.content, .content)
        TrafficMeter.shared.add(used.sync, .sync)
        TrafficMeter.shared.add(used.mods, .mods)
        TrafficMeter.shared.add(used.rooms, .rooms)
        TrafficMeter.shared.save()
    }

    /// 现在能不能自己去同步
    func syncPaceChanged() {
        core.sync.changePace(value: Self.syncPace(wifiOnly: settings.syncsOnWifiOnly, hasWifi: wifi != nil, savesPower: ProcessInfo.processInfo.isLowPowerModeEnabled))
    }

    /// 断着网时也算不能同步，不然白试一次，等 Wi-Fi 真的回来就不再补传了
    nonisolated static func syncPace(wifiOnly: Bool, hasWifi: Bool, savesPower: Bool) -> SyncPace {
        if wifiOnly && !hasWifi { .paused } else if savesPower { .sparing } else { .full }
    }

    /// 从备份里恢复了设置以后，让各处照新的来
    func settingsRestored() {
        core.content = settings.content.choices
        core.syncsNeteasePlaylists = settings.syncsNeteasePlaylists
        core.sync.historyIntervalMinutes = Int32(settings.historySyncMinutes)
        syncPaceChanged()
        if !likesHold.isOn { servers.setSyncsLikes(settings.syncsServerLikes) }
        NetworkRoute.apply(settings.network)
        Task {
            try? await core.setFavoriteTarget(target: settings.favoriteTarget)
            await syncLikes()
        }
        insightSettingsChanged()
        cache.setLimit(settings.cacheLimitBytes)
        applyPlayback(reload: true)
        lyrics.preferencesChanged()
        aligner.settingChanged()
        sound.reload()
        vocals.reload()
        spatial.apply()
        wallpaper.render(blur: settings.look.wallpaperBlur)
        downloads.cellularAllowanceChanged()
    }

    func insightSettingsChanged() {
        settings.insight.apply(to: core.insights)
        insights.settingsChanged()
    }

    /// 换网络只影响之后的歌；用户在设置里改音质时当前歌立刻换
    func applyPlayback(reload: Bool) {
        let savesData = isOnCellular && (isConstrained || ProcessInfo.processInfo.isLowPowerModeEnabled)
        core.player.changeOptions(value: settings.playback.options(onCellular: isOnCellular, savesData: savesData), reloadCurrent: reload)
    }

    // MARK: 播放顺序

    /// 顺序播放 → 随机 → 心动 → 顺序播放。没登录网易云，或者这首不能当起点时跳过心动
    func cycleOrder() {
        if player.isHeartbeat {
            core.heartbeat.stop()
        } else if !player.isShuffled {
            core.player.toggleShuffle()
        } else if accounts.netease != nil, !isListeningTogether, core.heartbeat.canStartFrom(song: player.song) {
            Task {
                do {
                    try await core.heartbeat.start()
                } catch {
                    if !error.isCancellation { showHeartbeatShortage() }
                }
            }
        } else {
            core.player.toggleShuffle()
        }
    }

    private func heartbeatChanged(_ state: HeartbeatState) {
        let ranShort = state.shortages > heartbeat.shortages
        heartbeat = state
        if ranShort { showHeartbeatShortage() }
    }

    private func roamingChanged(_ state: RoamingState) {
        let ranShort = state.shortages > roaming.shortages
        roaming = state
        if ranShort { show(ErrorKind.disliked.text, symbol: ErrorKind.disliked.symbol) }
    }

    /// 屏蔽次数用完、刚放回来的歌
    private func dislikesReleased(_ songs: [DislikeRelease]) {
        guard let release = songs.last else { return }
        if let artist = release.artist {
            show("\(artist) 的歌已跳过 \(release.skipped) 次，这次照常播放「\(release.song.title)」", symbol: "hand.thumbsdown")
        } else {
            show("「\(release.song.title)」已跳过 \(release.skipped) 次，这次照常播放", symbol: "hand.thumbsdown")
        }
        core.dislikes.consumeReleases()
    }

    private func showHeartbeatShortage() {
        show("心动模式暂时拿不到推荐，按原队列继续播放", symbol: "bolt.heart")
    }

    private func curationFinished(_ applied: Int, _ failed: Int) {
        guard applied + failed > 0 else { return }
        show(failed == 0 ? "歌词和封面写好了，共 \(applied) 首" : "歌词和封面写好 \(applied) 首，失败 \(failed) 首")
        Task {
            _ = try? await local.scan()
            // 同一个文件换了封面，名字没变，内存里还是旧图
            await ImagePipeline.shared.clearMemory()
            surfaces?.changed()
        }
    }

    func toggleDislike(_ song: Song) {
        perform {
            let marked = try await self.core.dislikes.toggle(song: song).boolValue
            self.show(marked ? "已标记不喜欢" : "已移出不喜欢名单", symbol: marked ? "hand.thumbsdown" : "checkmark")
        }
    }

    /// 这首歌为什么放不了。模组的歌要问模组，分类只说得出是它的问题
    func reason(_ kind: ErrorKind, for song: Song?) -> String { String(localized: modReason(kind, song) ?? kind.text) }
    func downloadReason(_ kind: ErrorKind, for song: Song) -> String { String(localized: modReason(kind, song) ?? kind.downloadText) }
    private func modReason(_ kind: ErrorKind, _ song: Song?) -> LocalizedStringResource? {
        guard kind == .mod, let song else { return nil }
        return core.mods.trouble(song: song)?.text
    }

    func toggleDislike(_ artist: ArtistRef, song: Song) {
        perform {
            let marked = try await self.core.dislikes.toggleArtist(artist: artist, song: song).boolValue
            self.show(marked ? "已标记不喜欢该歌手" : "已移出不喜欢名单", symbol: marked ? "hand.thumbsdown" : "checkmark")
        }
    }

    /// 模组换了主题色时用它的，停用就恢复成封面的颜色或者用户选的
    var accentColor: Color { mods.accentColor ?? coverAccent ?? settings.accentColor }

    /// 引导里还没有歌在放，用示例的封面看效果
    private var coverAccent: Color? {
        guard settings.look.followsCover else { return nil }
        return settings.hasOnboarded || player.hasSong ? player.backdrop.accent : PlayerSample.accent
    }

    // MARK: 提示

    func show(_ text: LocalizedStringResource, symbol: String = "checkmark", action: Toast.Action? = nil, detail: Toast.Detail = .init()) {
        toastTask?.cancel()
        toast?.detail.onReplaced?()
        toasts.raise(for: self)
        withAnimation(Motion.snappy) { toast = Toast(text: text, symbol: symbol, action: action, detail: detail) }
        AccessibilityNotification.Announcement(String(localized: text)).post()
        // 有按钮的多留一会儿，来得及点
        lowerToast(after: detail.seconds ?? (action == nil ? 2.6 : 6))
    }

    /// 用户点过上面的按钮，不必再留着
    func dismissToast() {
        toastTask?.cancel()
        lowerToast(after: 0)
    }

    private func lowerToast(after seconds: Double) {
        toastTask = Task {
            try? await Task.sleep(for: .seconds(seconds))
            guard !Task.isCancelled else { return }
            withAnimation(Motion.gentle) { toast = nil }
            try? await Task.sleep(for: .seconds(1))
            if !Task.isCancelled { toasts.lower() }
        }
    }

    /// 只移出媒体库，文件留在原处，可以马上撤销
    func removeFromLibrary(_ songs: [Song], done: @escaping () -> Void = {}) {
        let keys = songs.filter { $0.relativePath != nil }.map(\.key)
        perform {
            let hidden = try await self.core.hideLocalSongs(keys: keys)
            guard hidden.count > 0 else { return self.show("这些歌曲来自其他歌单，请到对应的歌单里移除", symbol: "info.circle") }
            done()
            self.show("已从本地库移除 \(Int(hidden.count)) 首歌曲", action: .init(title: "撤销") {
                self.perform {
                    try await self.core.unhideLocalSongs(hidden: hidden)
                    self.show("已撤销", symbol: "arrow.uturn.backward")
                }
            })
        }
    }

    func report(_ error: any Error) {
        guard !error.isCancellation else { return }
        AppLog.app.error("shown to the user: \(error.kind.name, privacy: .public) \(error.localizedDescription, privacy: .public)")
        show(error.words, symbol: error.kind.symbol)
    }

    /// 执行一个会失败的操作，失败就提示
    func perform(_ work: @escaping () async throws -> Void) {
        Task {
            do { try await work() } catch { report(error) }
        }
    }

    /// 从“文件”等应用选择用 NeriPlayer 打开：拷进来并直接播放
    func open(file url: URL) {
        guard url.isFileURL else { return }
        perform {
            await self.start()
            let choice = self.player.choose()
            let songs = try await self.local.importFiles([url]).songs
            if !songs.isEmpty, choice == self.player.latestChoice { self.player.play(songs, at: 0) }
        }
    }

    // MARK: 歌曲操作

    /// 在云端或局域网的房间里
    var isListeningTogether: Bool { together.isActive || lan.isActive }

    func isFavorite(_ song: Song) -> Bool { hearts?.contains(song: song) ?? false }

    func toggleFavorite(_ song: Song) {
        let wanted = !isFavorite(song)
        perform { try await self.setFavorite(song, wanted) }
    }

    /// 一首都没加进去时返回 false，选好的歌要留着
    @discardableResult
    func playNext(_ songs: [Song]) -> Bool {
        queue(songs) { core.player.playNext(songs: $0) } said: { show("接下来播放", symbol: "text.line.first.and.arrowtriangle.forward") }
    }

    @discardableResult
    func enqueue(_ songs: [Song]) -> Bool {
        queue(songs) { core.player.enqueue(songs: $0) } said: { show("已加入播放列表", symbol: "text.append") }
    }

    /// `add` 返回局域网房间没收的有几首
    private func queue(_ songs: [Song], add: ([Song]) -> Int32, said: () -> Void) -> Bool {
        if let reason = songs.refusal {
            refuse(reason)
            return false
        }
        let playable = songs.filter { $0.blockedReason == nil }, mayQueue = core.player.canQueue
        let refused = Int(add(playable))
        guard mayQueue else { return false }
        if refused > 0 { show("有 \(refused) 首歌没能放进房间", symbol: "exclamationmark.triangle") } else { said() }
        return refused < playable.count
    }

    /// 一次收藏选中的歌，可以整次撤销。有没收下的就不调用 `done`，还能再试一次
    func favorite(_ songs: [Song], done: @escaping () -> Void) {
        guard !isFavoriting else { return }
        isFavoriting = true
        perform {
            defer { self.isFavoriting = false }
            let result = try await self.core.addFavorites(songs: songs)
            // 只收藏到网易云的不进本机歌单，在这里接着下
            if self.settings.download.autoFavorites, !result.cloudOnly.isEmpty { self.downloads.addAutomatically(result.cloudOnly) }
            if result.failed > 0 {
                self.showRefused(added: result.added, failed: result.failed, reason: result.reason)
            } else {
                done()
                if result.added == 0 { self.show("选中的歌都已经收藏过了", symbol: "info.circle") } else {
                    self.show("已收藏 \(Int(result.added)) 首歌", symbol: "heart.fill", action: .init(title: "撤销") { self.undo(result) })
                }
            }
            if self.settings.favoriteTarget == .both { Task { await self.syncLikes() } }
        }
    }

    private func undo(_ favorites: FavoritesAdded) {
        perform {
            try await self.core.undoFavorites(added: favorites)
            self.show("已撤销", symbol: "arrow.uturn.backward")
            if self.settings.favoriteTarget == .both { await self.syncLikes() }
        }
    }

    private func showRefused(added: Int32, failed: Int32, reason: String) {
        show(reason.isEmpty ? "新增 \(added) 首，还有 \(failed) 首没加上，请稍后再试" : "网易云拒绝添加 \(failed) 首：\(reason)", symbol: "exclamationmark.triangle")
    }

    /// 模组说放不了，照它写的原因告诉用户
    func refuse(_ reason: String) { show("\(reason)", symbol: "exclamationmark.circle") }

    func download(_ songs: [Song]) {
        let remote = songs.filter { $0.canDownload && !downloads.isDownloaded($0) }
        guard !remote.isEmpty else { return show("已经下载过了") }
        downloads.add(remote)
        switch downloads.hold(for: remote) {
        case .wifiOnly: show("已加入下载，连上 Wi‑Fi 后开始", symbol: "wifi")
        case .offline: show("已加入下载，联网后开始", symbol: "wifi.slash")
        case .space, nil: show("开始下载 \(remote.count) 首", symbol: "arrow.down")
        }
    }

    func roam(_ mode: NeteaseRoamingMode) {
        guard !isListeningTogether else { return show("一起听的时候不能开漫游", symbol: "person.2") }
        player.choose()
        perform { try await self.core.roaming.start(mode: mode) }
    }

    /// 把平台上的歌单、专辑存成一张本地歌单，以后断网或退出登录也还在
    func saveAsPlaylist(_ songs: [Song], name: String) {
        perform {
            let title = try await self.core.savePlaylist(name: name, songs: songs)
            self.show("已存为本地歌单「\(title)」")
        }
    }

    /// 歌单在这里改过几次，开着的那一页跟着重新取
    func edits(of playlist: CollectionRef) -> Int {
        guard playlist.platform == .netease else { return servers.edits(of: playlist) }
        // 歌手页和专辑不会因为收藏了歌就变，重新取反而会丢掉已经翻到的几页
        guard playlist.kind == .playlist else { return 0 }
        // 加进“我喜欢的音乐”时不知道它是哪一张，开着的都重新取一次
        return neteaseEdits[playlist.id, default: 0] + neteaseEdits["", default: 0] + cloudLikeEdits
    }

    /// 加过几次歌，媒体库里那几行写着的歌曲数量也要跟着变
    var neteaseEditCount: Int { neteaseEdits.values.reduce(0, +) + cloudLikeEdits + neteaseSubscriptions }

    /// `target` 为空时加进网易云的“我喜欢的音乐”
    func copyToNetease(_ songs: [Song], target: CollectionRef?, done: @escaping () -> Void = {}) {
        let name = target?.title ?? String(localized: "我喜欢的音乐")
        show("正在收藏到「\(name)」", symbol: "icloud.and.arrow.up")
        perform {
            let report = try await self.core.likes.addSongs(songs: songs, playlistId: target?.id ?? "")
            if report.added > 0 { self.neteaseEdits[target?.id ?? "", default: 0] += 1 }
            if report.failed > 0 { return self.showRefused(added: report.added, failed: report.failed, reason: report.reason) }
            if report.added + report.existing > 0 { done() }
            if report.added == 0 {
                self.show(report.existing > 0 ? "已同步到网易云，无需重复同步" : "没有可同步的歌曲", symbol: "info.circle")
            } else {
                self.show("已收藏到「\(name)」，新增 \(report.added) 首")
            }
        }
    }

    /// 撤销导入时有的账号没能换回来，自己点的同步也先不做，会对到别人那里
    func refusesSync() -> Bool {
        guard likesHold.isStuck else { return false }
        // 把不是自己的那个退出就好了，账号都列在设置的第一页
        show("有的账号没能换回来，自动同步先停着", symbol: "exclamationmark.triangle", action: .init(title: "查看") {
            (Router.shared.tab, Router.shared.settingsPath) = (.settings, [])
        })
        return true
    }

    /// 本机的喜欢和网易云红心互相对齐。启动和换账号时自动跑一次，那时不打扰人
    func syncLikes(isManual: Bool = false) async {
        // 自己点的不用等“撤销”过去，但正在换账号时不知道会对到谁那里
        if isManual {
            await likesHold.settled()
            if refusesSync() { return }
        }
        guard settings.favoriteTarget != .local, let account = accounts.netease, isManual || (!account.isExpired && !likesHold.isOn) else { return }
        needsLikesSync = false
        do {
            if settings.favoriteTarget == .netease {
                try await core.likes.loadCloud()
                if isManual { show("收藏已同步") }
                return
            }
            let report = try await core.likes.sync(retrySkipped: isManual)
            guard isManual else { return }
            if report.skipped + report.pending > 0 {
                if report.reason.isEmpty { show("收藏已同步，有 \(report.skipped + report.pending) 首没有成功", symbol: "info.circle") } else { show("网易云返回：\(report.reason)", symbol: "info.circle") }
            } else {
                show("收藏已同步")
            }
        } catch {
            needsLikesSync = !error.isCancellation
            if isManual { report(error) }
        }
    }

    func add(_ songs: [Song], to playlist: LocalPlaylist, done: @escaping () -> Void = {}) {
        perform {
            let added = try await self.core.addToPlaylist(id: playlist.id, songs: songs)
            self.show(added.intValue > 0 ? "已添加到「\(playlist.name)」" : "这些歌已经在「\(playlist.name)」里了")
            done()
        }
    }
}
