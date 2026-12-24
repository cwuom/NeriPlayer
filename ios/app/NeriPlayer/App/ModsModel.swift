import NeriCore
import Observation
import SwiftUI

// 对外只有挂起函数和线程安全的状态流
extension Mods: @retroactive @unchecked Sendable {}
extension ModLogins: @retroactive @unchecked Sendable {}
// 数据不可变，或者只在主线程上改
extension ModInfo: @retroactive @unchecked Sendable {}
extension ModSource: @retroactive @unchecked Sendable {}
extension ModSources: @retroactive @unchecked Sendable {}
extension ModAdded: @retroactive @unchecked Sendable {}
extension ModPlaylistGroup: @retroactive @unchecked Sendable {}
extension ModArchive: @retroactive @unchecked Sendable {}
extension ModCandidate: @retroactive @unchecked Sendable {}
extension ModField: @retroactive @unchecked Sendable {}
extension ModQuestion: @retroactive @unchecked Sendable {}
extension ModNotice: @retroactive @unchecked Sendable {}
extension ModHaltNews: @retroactive @unchecked Sendable {}
extension ModDownloadJob: @retroactive @unchecked Sendable {}
extension ModCodeState: @retroactive @unchecked Sendable {}
extension ModMenuEntry: @retroactive @unchecked Sendable {}
extension ModInstallResult: @retroactive @unchecked Sendable {}
extension ModWebPage: @retroactive @unchecked Sendable {}
extension ModVisuals: @retroactive @unchecked Sendable {}
extension ModEffects: @retroactive @unchecked Sendable {}
extension ModEffectStatus: @retroactive @unchecked Sendable {}
extension ModEars: @retroactive @unchecked Sendable {}
extension ModStrips: @retroactive @unchecked Sendable {}
extension ModScene: @retroactive @unchecked Sendable {
    /// 没有模组改外观时的样子
    static var plain: ModScene {
        ModScene(background: nil, tuning: nil, backdrop: [], overlay: [], cover: nil, icons: [], themeColor: nil, themeFollowsCover: false, texts: [:], coverMotion: nil)
    }
}
extension ModLayer: @retroactive @unchecked Sendable {}
extension MetalShader: @retroactive @unchecked Sendable {}
extension ModShape: @retroactive @unchecked Sendable {}
extension ModLook: @retroactive @unchecked Sendable {}
extension HomeFact: @retroactive @unchecked Sendable {}
extension ModSnack: @retroactive @unchecked Sendable {}
extension ModRight: @retroactive @unchecked Sendable {}
extension ModTrouble: @retroactive @unchecked Sendable {}
extension ModPort: @retroactive @unchecked Sendable {}
extension ModPortAddress: @retroactive @unchecked Sendable {}
extension ModOpenPorts: @retroactive @unchecked Sendable {}
extension ModDownloads: @retroactive @unchecked Sendable {}
extension ModLyricLines: @retroactive @unchecked Sendable {}
extension ModListEdits: @retroactive @unchecked Sendable {}
extension ModArranging: @retroactive @unchecked Sendable {}
extension ModBuzzBeat: @retroactive @unchecked Sendable {}
extension ModGestures: @retroactive @unchecked Sendable {}
extension ModGestureArea: @retroactive @unchecked Sendable {}
extension ModPlaces: @retroactive @unchecked Sendable {}
extension ModShownText: @retroactive @unchecked Sendable {}
extension ModDeviceFacts: @retroactive @unchecked Sendable {}
extension ModPlayerSpot: @retroactive @unchecked Sendable {}
extension ModSourceDeeds: @retroactive @unchecked Sendable {}
extension ModQualityChoice: @retroactive @unchecked Sendable {}
extension ModFollow: @retroactive @unchecked Sendable {}
extension ModRadioStation: @retroactive @unchecked Sendable {}
extension ModRadioState: @retroactive @unchecked Sendable {}

/// 用户装的和自带的模组。脚本在核心里运行，这里只管显示和替它弹窗
@Observable
final class ModsModel {
    @ObservationIgnored let core: Mods
    @ObservationIgnored weak var app: AppModel?
    @ObservationIgnored private var subscriptions: [NeriCore.Subscription] = []
    @ObservationIgnored private var listening: SoundListening?
    @ObservationIgnored private var device: ModDevice?
    @ObservationIgnored private lazy var questions = ModQuestionWindow(model: self)

    private(set) var list: [ModInfo] = []
    private var found: [ModSource] = []
    /// 在应用里改过模组音源的歌单，正在看的列表据此重新取
    private(set) var playlistRevision = 0
    /// 等着用户看过再装的模组
    var candidate: ModCandidate?
    private(set) var isBusy = false
    private(set) var question: ModQuestion?
    /// 模组正在做的一件事，和问话在同一层
    private(set) var work: ModWork?
    /// 一再出错、已经替用户停用了的模组，看过才会清掉
    private(set) var halted: ModHaltNews?
    /// 放在几个页面顶栏上的按钮
    private(set) var bars: [ModBar: [ModBarItem]] = [:]
    /// 放在应用自己页面里的卡片
    private(set) var cards: [ModBar: [ModCardItem]] = [:]
    /// 音源放在首页的几排
    private(set) var homeShelves: [ModHomeShelf] = []
    /// 首页归谁，模组列表还没读出来时为空
    private(set) var homeTurn: ModHomeTurn? { didSet { Self.keepsHome = homeTurn?.owner?.page != nil } }
    /// 上次关掉应用时首页是不是模组的。读出模组列表之前据此先空着，免得自己的首页闪一下
    @ObservationIgnored private static var keepsHome: Bool {
        get { UserDefaults.standard.bool(forKey: "mods.home") }
        set { UserDefaults.standard.set(newValue, forKey: "mods.home") }
    }
    var awaitsHome: Bool { homeTurn == nil && Self.keepsHome }
    var homeBlocks: [HomeBlock] { homeShelves.map { .added(id: $0.key, title: $0.section.title) } }
    /// 播放页上由模组认的手势，按地方分开。没有模组要时是空的
    private(set) var gestures: [String: ModGestureArea] = [:]
    /// 哪个模组开着哪个端口，没有声明端口的不在里面
    private(set) var ports: [String: ModPort] = [:]
    /// 有没有模组要整理歌单和首页，没有时是 0；数字变了要重新问
    private(set) var arranging = ModArranging(playlists: 0, shelves: 0)
    /// 自己分了音质的来源，用户可以给它单独选一档
    private(set) var qualities: [ModQualityChoice] = []
    /// 正在让哪个来源挑歌一直放下去
    private(set) var station = ModRadioState(modId: "", seed: nil, isStarting: false)
    /// 有新日志时加一
    private(set) var logRevision = 0
    /// 用户在询问里打开了模组的某个选项时加一
    private(set) var agreedRevision = 0
    /// 全部模组合起来的外观
    private(set) var scene = ModScene.plain
    @ObservationIgnored var onScene: ((ModScene) -> Void)?
    private var icons: [String: UIImage] = [:]
    /// 模组换了界面文字时加一，界面据此重新查一遍
    private(set) var textChanges = 0

    init(core: Mods) {
        self.core = core
        // 模组要过一会儿才读出来，先用上次的，免得一打开又变一次
        ReplacedTexts.restore()
    }

    /// 脚本归“洛雪音源”管，在它的页面里列出
    var installed: [ModInfo] { list.filter { !$0.isBundled && !$0.isScript } }
    var bundled: [ModInfo] { list.filter(\.isBundled) }
    var scripts: [ModInfo] { list.filter(\.isScript) }

    /// 没有模组能加菜单时，不必为每一首歌都去问一遍
    var hasMenu: Bool { list.contains { $0.isRunning && $0.rights.contains { $0.id == ModRightText.menu.rawValue && $0.isGranted } } }

    func info(_ id: String) -> ModInfo? { list.first { $0.id == id } }

    /// 歌来自哪里。模组的歌写模组自己的名字，它已经卸载时只写“模组”
    func origin(of song: Song) -> String {
        if let mod = song.modId.flatMap(info) { return mod.name }
        return String(localized: song.platform.displayName)
    }

    func start(on bridge: PlaybackBridge) {
        guard subscriptions.isEmpty else { return }
        core.effects.attach(player: bridge, engineLayout: neri_chain_layout())
        listening = SoundListening(ears: core.ears, bridge: bridge)
        device = ModDevice(facts: core.device, bridge: bridge)
        subscriptions = [
            core.observe { [weak self] list in MainActor.assumeIsolated { withAnimation(Motion.gentle) { self?.list = list } } },
            core.sources.observe { [weak self] list in MainActor.assumeIsolated { withAnimation(Motion.gentle) { self?.found = list } } },
            core.deeds.observeQualities { [weak self] list in MainActor.assumeIsolated { withAnimation(Motion.gentle) { self?.qualities = list } } },
            core.radio.observe { [weak self] state in MainActor.assumeIsolated { self?.station = state } },
            core.lists.observe { [weak self] now in MainActor.assumeIsolated { self?.arranging = now } },
            core.visuals.observe { [weak self] scene in MainActor.assumeIsolated { self?.sceneChanged(scene) } },
            core.observeLogs { [weak self] in MainActor.assumeIsolated { self?.logRevision += 1 } },
            core.observeHalts { [weak self] news in MainActor.assumeIsolated { self?.halted = news; self?.showHalted() } },
            core.observeAgreed { [weak self] _ in MainActor.assumeIsolated { self?.agreedRevision += 1 } },
            core.ports.observe { [weak self] ports in MainActor.assumeIsolated { withAnimation(Motion.gentle) { self?.ports = ports } } },
            core.lines.observeWanted { [weak self] wanted in MainActor.assumeIsolated { self?.app?.lyrics.tellsMods = wanted.boolValue } },
            core.sources.observeHome { [weak self] shelves in MainActor.assumeIsolated { withAnimation(Motion.gentle) { self?.homeShelves = shelves } } },
            core.homes.observe { [weak self] turn in MainActor.assumeIsolated { withAnimation(self?.homeTurn == nil ? nil : Motion.gentle) { self?.homeTurn = turn } } },
            core.gestures.observe { [weak self] areas in
                MainActor.assumeIsolated { self?.gestures = Dictionary(uniqueKeysWithValues: areas.filter { !$0.wanted.isEmpty }.map { ($0.area, $0) }) }
            },
            core.observeShownText { [weak self] text in MainActor.assumeIsolated { self?.app?.player.ownText = text } },
            core.observeLyricEditors { [weak self] in MainActor.assumeIsolated { self?.app?.lyrics.contentChanged() } }
        ]
        for bar in ModBar.entries {
            subscriptions.append(core.places.observe(bar: bar) { [weak self] items in MainActor.assumeIsolated { withAnimation(Motion.snappy) { self?.bars[bar] = items } } })
            subscriptions.append(core.places.observeCards(bar: bar) { [weak self] items in MainActor.assumeIsolated { withAnimation(Motion.gentle) { self?.cards[bar] = items } } })
        }
        core.start(surface: self)
        // 启动时场景的变化可能早就通知过了
        core.visibilityChanged(isShown: UIApplication.shared.applicationState != .background)
    }

    /// 应用还没到前台时弹不出来，回来以后再说
    func showHalted() { if halted != nil { questions.update() } }

    func haltedSeen(_ news: ModHaltNews) {
        core.haltsSeen(news: news)
        halted = nil
        questions.update()
    }

    // MARK: 音源

    /// 能浏览的来源。用户排过的在前面，后来安装的接在末尾
    var sources: [ModSource] {
        guard let order = app?.settings.content.modOrder, !order.isEmpty else { return found }
        return order.compactMap { id in found.first { $0.id == id } } + found.filter { !order.contains($0.id) }
    }
    var searchSources: [ModSource] { sources.filter { $0.canSearch || $0.canExplore || $0.explorePage != nil } }
    var librarySources: [ModSource] { sources.filter { $0.page != nil || $0.libraryPage != nil || $0.hasPlaylists || $0.hasAlbums || $0.hasArtists || $0.hasRadio } }

    func source(_ id: String) -> ModSource? { found.first { $0.id == id } }

    /// 音源要画得出这一页才打得开，别的平台都可以
    func opens(_ page: CollectionRef) -> Bool {
        guard let id = page.modSource else { return true }
        return page.kind == .album ? source(id)?.opensAlbums == true : source(id)?.opensArtists == true
    }

    func createPlaylist(in source: ModSource, name: String) async throws -> CollectionRef {
        let made = try await core.sources.create(sourceId: source.id, title: name)
        playlistRevision += 1
        return made
    }

    /// 没有选歌单时按 `name` 先建一张
    func add(_ songs: [Song], to playlist: CollectionRef?, or name: String, in source: ModSource) {
        app?.perform {
            let target = if let playlist { playlist } else { try await self.createPlaylist(in: source, name: name) }
            let result = try await self.core.sources.add(ref: target, songs: songs)
            self.playlistRevision += 1
            if result.added == 0 {
                self.app?.show("这个音源里没有找到同一首歌", symbol: "exclamationmark.triangle")
            } else if result.missing == 0 {
                self.app?.show("已添加 \(Int(result.added)) 首到「\(target.title)」")
            } else {
                self.app?.show("已添加 \(Int(result.added)) 首，还有 \(Int(result.missing)) 首没有找到", symbol: "info.circle")
            }
        }
    }

    func remove(_ songs: [Song], from playlist: CollectionRef) async throws {
        try await core.sources.remove(ref: playlist, songs: songs)
        playlistRevision += 1
        app?.show("已移出 \(songs.count) 首")
    }

    // MARK: 外观

    private func sceneChanged(_ next: ModScene) {
        if next.icons != scene.icons { icons = drawIcons(next.icons) }
        if ReplacedTexts.set(next.texts) { textChanges += 1 }
        scene = next
        onScene?(next)
    }

    /// 画不出来的图标直接跳过，应用自己的图标还在
    private func drawIcons(_ looks: [ModIconLook]) -> [String: UIImage] {
        var drawn: [String: UIImage] = [:]
        for look in looks {
            guard let art = ModArt(look.shapes), let selected = look.selected.isEmpty ? art : ModArt(look.selected) else {
                core.visuals.reportIcon(icon: look)
                continue
            }
            (drawn[look.slot], drawn[look.slot + Self.selected]) = (art.image(size: 25), selected.image(size: 25))
        }
        return drawn
    }

    func icon(_ slot: String, isSelected: Bool = false) -> UIImage? { icons[isSelected ? slot + Self.selected : slot] }

    var accentColor: Color? {
        guard let own = scene.themeColor?.uint32Value else { return nil }
        if scene.themeFollowsCover, let cover = app?.player.backdrop.accent { return cover }
        let pair = AccentShade.pair(own)
        return Color(light: pair.light, dark: pair.dark)
    }

    private static let selected = "/selected"

    // MARK: 分享

    /// 附带的文字先让模组看过，它没有改就照原来的样子。模组平台的歌要问它要链接，要不到就只分享歌名
    func share(_ song: Song) {
        Task { questions.share(await words(for: song)) }
    }

    func share(_ collection: CollectionRef) {
        Task {
            let link = try? await core.deeds.link(collection: collection)
            questions.share([collection.title, link].compactMap { $0 }.joined(separator: "\n"))
        }
    }

    /// 分享歌词图片时，模组想附带的文字。没有模组要改就只发图片
    func note(for song: Song) async -> String? {
        guard core.changesSharedText, song.canShare else { return nil }
        return await words(for: song)
    }

    private func words(for song: Song) async -> String {
        var link = song.shareURL?.absoluteString
        if link == nil { link = try? await core.deeds.link(song: song) }
        let text = [[song.title, song.artist].filter { !$0.isEmpty }.joined(separator: " - "), link].compactMap { $0 }.joined(separator: "\n")
        guard core.changesSharedText else { return text }
        return (try? await core.sharedText(song: song, text: text, url: link)) ?? text
    }

    // MARK: 端口

    /// 听歌统计的端口是应用自己要用的，模组占不了
    func reserve(port: Int) { core.ports.reserve(port: Int32(port)) }

    /// 切到后台时系统可能已经收走端口，回来重新开
    func reopenPorts() {
        guard !ports.isEmpty else { return }
        Task { try? await core.ports.reopen() }
    }

    // MARK: 安装

    func read(file url: URL) {
        load {
            let scoped = url.startAccessingSecurityScopedResource()
            defer { if scoped { url.stopAccessingSecurityScopedResource() } }
            return try await self.core.readFile(path: url.path)
        }
    }

    func read(link: String) { load { try await self.core.readLink(address: link) } }

    func checkUpdate(_ mod: ModInfo) {
        load {
            let found = try await self.core.checkUpdate(id: mod.id)
            if found == nil { self.app?.show("已经是最新版本") }
            return found
        }
    }

    private func load(_ read: @escaping () async throws -> ModCandidate?) {
        busy { if let found = try await read() { self.candidate = found } }
    }

    func install(_ candidate: ModCandidate, granted: Set<String>) {
        busy {
            let result = try await self.core.install(candidate: candidate, granted: granted)
            if result.failedToRun {
                self.app?.show("「\(result.name)」已安装，但运行时出错，可以在日志里查看原因", symbol: "exclamationmark.triangle")
            } else {
                self.app?.show("「\(result.name)」已安装")
            }
        }
    }

    /// 写成一个文件再交给系统的分享面板，也能从那里存进“文件”
    func export(_ mod: ModInfo, forEditor: Bool = false) {
        busy {
            let made = try await self.core.export(id: mod.id, forEditor: forEditor)
            self.questions.share(try await ModExports.write(made.data, named: made.fileName))
        }
    }

    func uninstall(_ mod: ModInfo) { busy { try await self.core.uninstall(id: mod.id) } }

    func restore(_ mod: ModInfo) {
        busy {
            try await self.core.restore(id: mod.id)
            self.app?.show("「\(self.info(mod.id)?.name ?? mod.name)」已恢复原版")
        }
    }

    /// 同一时间只做一件会改动模组文件的事
    private func busy(_ work: @escaping () async throws -> Void) {
        guard !isBusy else { return }
        isBusy = true
        Task {
            defer { isBusy = false }
            do { try await work() } catch { app?.report(error) }
        }
    }

    // MARK: 来源给的按钮

    func action(for follow: ModFollow) -> Toast.Action {
        .init(title: follow.label) { [weak self] in
            self?.core.deeds.run(follow: follow)
            self?.app?.dismissToast()
        }
    }

    // MARK: 开关

    func setOn(_ mod: ModInfo, _ isOn: Bool) { app?.perform { try await self.core.setOn(id: mod.id, isOn: isOn) } }

    func setGranted(_ mod: ModInfo, _ right: String, _ granted: Bool) {
        app?.perform { try await self.core.setGranted(id: mod.id, right: right, granted: granted) }
    }

    func turnOffAll() {
        app?.perform {
            let count = try await self.core.turnOffAll().intValue
            self.app?.show("已停用 \(count) 个模组")
        }
    }
}

// 除了震动，都由核心在主线程上调用
extension ModsModel: ModSurface {
    nonisolated func say(notice: ModNotice) {
        MainActor.assumeIsolated {
            guard UIApplication.shared.applicationState == .active, let text = notice.words else { return }
            app?.show(text, symbol: notice.symbol, action: notice.follow.map(action))
        }
    }

    nonisolated func show(question: ModQuestion?) {
        MainActor.assumeIsolated {
            self.question = question
            questions.update()
        }
    }

    nonisolated func show(snack: ModSnack) {
        MainActor.assumeIsolated {
            guard let app, UIApplication.shared.applicationState == .active else { return snack.dismiss() }
            let look = snack.tone.look
            app.show("\(snack.modName)：\(snack.text)", symbol: snack.tone == .info ? "puzzlepiece.extension" : look.symbol, action: snack.action.map { title in
                .init(title: "\(title)") {
                    snack.press()
                    app.dismissToast()
                }
            }, detail: .init(art: ModArt(snack.shapes), tint: snack.tone == .info ? nil : look.color, seconds: snack.seconds) { snack.dismiss() })
        }
    }

    nonisolated func doCopy(text: String) { MainActor.assumeIsolated { UIPasteboard.general.string = text } }

    nonisolated func open(url: String) {
        MainActor.assumeIsolated {
            guard let url = URL(string: url), ["http", "https"].contains(url.scheme?.lowercased()) else { return }
            UIApplication.shared.open(url)
        }
    }

    nonisolated func canVibrate() -> Bool { ModTouch.isAvailable }

    nonisolated func vibrate(beats: [ModBuzzBeat]) -> Bool {
        guard ModTouch.isAvailable, !beats.isEmpty else { return false }
        Task { @MainActor in ModTouch.play(beats) }
        return true
    }

    nonisolated func playSound(sound: Data, volume: Float) -> String? { ModChime.play(sound, volume: volume) }

    nonisolated func showWork(work: ModWork?) {
        MainActor.assumeIsolated {
            self.work = work
            questions.update()
        }
    }

    nonisolated func signIn(modId: String) {
        MainActor.assumeIsolated { if info(modId)?.login != nil { Router.shared.signingIn = .init(id: modId) } }
    }

    nonisolated func open(page: ModPageLink) {
        MainActor.assumeIsolated {
            // 指的是它自己音源里的歌单、专辑或者歌手时，直接开应用自己的那种页面
            if page.isCollection {
                if let list = core.places.collection(link: page) { Router.shared.open(.collection(list)) }
            } else {
                Router.shared.open(.modPage(page))
            }
        }
    }

    nonisolated func homeFacts() -> [HomeFact] {
        MainActor.assumeIsolated {
            guard let settings = app?.settings else { return [] }
            return settings.home.blocks(isInternational: settings.content.isInternational, added: homeBlocks).map {
                HomeFact(id: $0.id, title: String(localized: $0.title), isVisible: !settings.home.hidden.contains($0.id))
            }
        }
    }

    nonisolated func open(spot: ModPlayerSpot) { MainActor.assumeIsolated { Router.shared.openPlayer(at: spot) } }

    nonisolated func share(text: String) { MainActor.assumeIsolated { questions.share(text) } }

    nonisolated func startDownloads(job: ModDownloadJob) { MainActor.assumeIsolated { hand(job) { await $0.start($1) } } }

    nonisolated func deleteDownloads(job: ModDownloadJob) { MainActor.assumeIsolated { hand(job) { await $0.delete($1) } } }

    private func hand(_ job: ModDownloadJob, _ work: @escaping (DownloadManager, [Song]) async -> Int) {
        Task {
            var count = 0
            if let app { count = await work(app.downloads, job.songs) }
            job.finish(count: Int32(count))
        }
    }
}

/// 等着别的应用来读的文件。对方可能读得很慢，所以隔一会儿、下次再分享时才删
nonisolated private enum ModExports {
    @concurrent static func write(_ data: Data, named name: String) async throws -> URL {
        let files = FileManager.default, folder = files.temporaryDirectory.appending(path: "mod-exports", directoryHint: .isDirectory)
        for old in (try? files.contentsOfDirectory(at: folder, includingPropertiesForKeys: [.creationDateKey])) ?? [] {
            let made = (try? old.resourceValues(forKeys: [.creationDateKey]).creationDate) ?? .distantPast
            if made.timeIntervalSinceNow < -3600 { try? files.removeItem(at: old) }
        }
        // 每次单独一个文件夹，对方看到的文件名就不用带编号
        let own = folder.appending(path: UUID().uuidString, directoryHint: .isDirectory)
        try files.createDirectory(at: own, withIntermediateDirectories: true)
        let file = own.appending(path: name)
        try data.write(to: file)
        return file
    }
}

/// 模组的弹窗放在单独一层，播放页、歌词页或别的面板开着时也看得到、答得了
final class ModQuestionWindow {
    private unowned let model: ModsModel
    private var window: UIWindow?
    private weak var below: UIWindow?
    private var isSharing = false

    init(model: ModsModel) { self.model = model }

    func update() {
        if model.question == nil, model.work == nil, model.halted == nil { return close() }
        // 已经开着时它自己会跟着换，重新装一遍就看不到过渡了
        if window == nil || isSharing { host(AnyView(ModQuestionHost(model: model))) }
    }

    /// 一段文字，或者一个文件的位置
    func share(_ item: Any) {
        host(AnyView(Color.clear))
        isSharing = true
        guard let root = window?.rootViewController else { return }
        let sheet = UIActivityViewController(activityItems: [item], applicationActivities: nil)
        sheet.popoverPresentationController?.sourceView = root.view
        sheet.popoverPresentationController?.sourceRect = CGRect(x: root.view.bounds.midX, y: root.view.bounds.maxY - 40, width: 1, height: 1)
        sheet.completionWithItemsHandler = { [weak self] _, _, _, _ in self?.close() }
        root.present(sheet, animated: true)
    }

    private func host(_ content: AnyView) {
        guard let app = model.app, let scene = UIApplication.shared.windowScenes.first(where: { $0.activationState == .foregroundActive }) else {
            model.question?.dismiss()
            model.work?.cancel()
            return
        }
        isSharing = false
        if window == nil { below = scene.keyWindow }
        let window = window ?? UIWindow(windowScene: scene)
        // 自己建的窗口里 scenePhase 一直是后台，弹窗里的页面会以为没人在看，不去载入
        let controller = UIHostingController(rootView: content.environment(app).environment(\.scenePhase, .active).tint(app.accentColor))
        controller.view.backgroundColor = .clear
        window.rootViewController = controller
        window.windowLevel = .normal + 1
        window.makeKeyAndVisible()
        self.window = window
    }

    /// 等面板收好再拿掉这一层，不然会一下子消失
    private func close() {
        guard let window else { return }
        self.window = nil
        isSharing = false
        window.rootViewController?.dismiss(animated: true)
        Task {
            try? await Task.sleep(for: .seconds(0.4))
            window.isHidden = true
            if self.window == nil { below?.makeKey() }
        }
    }
}

extension ModsConfig {
    /// 脚本、设置和模组自己存的数据都在这下面
    nonisolated static func home(in support: URL) -> String { support.appending(path: "mods-home", directoryHint: .isDirectory).path }

    static func app(support: URL) -> ModsConfig {
        let bundle = Bundle.main
        let built = bundle.executableURL.flatMap { try? $0.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate }
        let version = bundle.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? ""
        return ModsConfig(
            homePath: home(in: support),
            assetsPath: bundle.bundleURL.appending(path: "mod", directoryHint: .isDirectory).path,
            appVersion: version, installStamp: "\(version)-\(Int(built?.timeIntervalSince1970 ?? 0))",
            language: bundle.preferredLocalizations.first ?? "zh-Hans",
            textsPath: bundle.path(forResource: "mod-texts", ofType: "json") ?? ""
        )
    }
}
