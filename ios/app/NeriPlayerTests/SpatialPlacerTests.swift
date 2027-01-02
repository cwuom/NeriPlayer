import Foundation
import Synchronization
import Testing
@testable import NeriPlayer

/// 边放边算：什么时候算、用哪一份声音、换歌以后停不停，和模型怎么来
@MainActor
@Suite(.serialized)
struct SpatialPlacerTests {
    private struct Broken: Error {}

    /// 一台假的播放器：哪首整首到了本机、有没有 Wi-Fi、算多久，都由测试说了算
    private final class Stand {
        nonisolated final class Work: Sendable {
            /// 按顺序算了哪几首
            let made = Mutex<[String]>([])
            let stopped = Mutex<[String]>([])
            /// 关着时算到一半停在那里
            let isOpen = Mutex(true)
            let trouble = Mutex<SpatialAnalyst.Trouble?>(nil)
        }

        let scratch = Scratch(), work = Work()
        private(set) var wakeup: Wakeup!
        /// 省电、发烫
        var isStrained = false, isHot = false
        let store: SpatialStore, maker: SpatialMaker, installer: ModelInstaller<SpatialNetwork>
        private(set) var placer: SpatialPlacer!
        /// 整首已经在本机的
        var arrived: Set<String> = []
        var wifi = false { didSet { wakeup.ring() } }
        /// 播放器量出来有多长
        var measured: Double? = 8
        var fetched: [String] = [], returned: [String] = [], placed: [String] = []
        var fetchTrouble: (any Error)?

        init(patience: Duration = .seconds(60), isInstalled: Bool = true) throws {
            store = SpatialStore(folder: scratch.folder.appending(path: "maps"))
            maker = SpatialMaker(store: store) { [work, map = SpatialTests.map] source, _, network in
                guard case .file(let file, _) = source else { throw SpatialAnalyst.Trouble.unavailable }
                let name = file.lastPathComponent
                #expect(FileManager.default.fileExists(atPath: network.path))
                work.made.withLock { $0.append(name) }
                do { while !work.isOpen.withLock({ $0 }) { try await Task.sleep(for: .milliseconds(5)) } } catch {
                    work.stopped.withLock { $0.append(name) }
                    throw error
                }
                if let trouble = work.trouble.withLock({ $0 }) { throw trouble }
                return map
            }
            installer = try isInstalled ? SpatialShelf.installed() : SpatialShelf.installer()
            let wakeup = Wakeup { [weak self] in self?.isStrained == true || self?.isHot == true } heat: { [weak self] in self?.isHot == true }
            self.wakeup = wakeup
            installer.onChange = { wakeup.ring() }
            placer = SpatialPlacer(maker: maker, installer: installer, wakeup: wakeup, patience: patience) { [weak self] in self?.wifi == true } onPlaced: { [weak self] in self?.placed.append($0) }
        }

        func track(_ name: String?, listed: Double = 8) -> SpatialPlacer.Track {
            func sound(_ done: @escaping () -> Void = {}) -> WholeSound { WholeSound(source: .file(URL(filePath: "/\(name ?? "")")), seconds: 8, done: done) }
            return .init(recording: name, listed: listed) { [weak self] in self?.measured } whole: { [weak self] in
                guard let self, let name, arrived.contains(name) else { return nil }
                return sound()
            } fetch: { [weak self] in
                self?.fetched.append(name ?? "")
                if let trouble = self?.fetchTrouble { throw trouble }
                return sound { self?.returned.append(name ?? "") }
            }
        }

        func arrive(_ name: String) {
            arrived.insert(name)
            wakeup.ring()
        }

        /// 收掉还在做的和下载来的
        func clear() {
            placer.stop()
            installer.remove()
        }

        var made: [String] { work.made.withLock { $0 } }
        var stopped: [String] { work.stopped.withLock { $0 } }
        func open(_ isOpen: Bool) { work.isOpen.withLock { $0 = isOpen } }
    }

    private func wait(_ what: Comment, _ location: SourceLocation = #_sourceLocation, until condition: () -> Bool) async throws {
        for _ in 0..<600 where !condition() { try await Task.sleep(for: .milliseconds(5)) }
        #expect(condition(), what, sourceLocation: location)
    }

    /// 等一会儿，看有没有不该发生的
    private func linger() async throws { try await Task.sleep(for: .milliseconds(150)) }

    private static let ready = SpatialPlacer.Phase.placed(isPlain: false)

    // MARK: 正在放的

    @Test func aSongIsPlacedOnceItIsWhole() async throws {
        let stand = try Stand()
        defer { stand.clear() }
        stand.wifi = true
        #expect(stand.placer.phase == nil)
        stand.placer.follow(stand.track("a"), next: nil)
        #expect(stand.placer.phase == .waiting)
        try await linger()
        // 连着 Wi-Fi 也先等播放器自己下完，不多花流量
        #expect(stand.placer.phase == .waiting && stand.made.isEmpty && stand.fetched.isEmpty)
        stand.open(false)
        stand.arrive("a")
        try await wait("开始算") { stand.placer.phase == .computing }
        for _ in 0..<5 { stand.placer.follow(stand.track("a"), next: nil) }
        stand.open(true)
        try await wait("算好了") { stand.placer.phase == Self.ready }
        #expect(stand.made == ["a"] && stand.placed == ["a"] && stand.fetched.isEmpty && stand.store.contains("a"))
    }

    /// 等久了才另外取，用完就还；移动网络上一直等，接上 Wi-Fi 再取
    @Test func aCopyIsFetchedOnlyOnAFreeNetwork() async throws {
        let stand = try Stand(patience: .milliseconds(300))
        defer { stand.clear() }
        stand.placer.follow(stand.track("a"), next: nil)
        try await Task.sleep(for: .milliseconds(600))
        #expect(stand.fetched.isEmpty && stand.placer.phase == .waiting)
        stand.wifi = true
        try await wait("取来算好了") { stand.placer.phase == Self.ready }
        #expect(stand.fetched == ["a"] && stand.returned == ["a"] && stand.made == ["a"])
        stand.placer.follow(stand.track("b"), next: nil)
        try await linger()
        #expect(stand.fetched == ["a"], "才开始放，先等播放器")
        try await wait("到时间自己去取") { stand.fetched == ["a", "b"] && stand.placer.phase == Self.ready }
    }

    /// 中途断了 Wi-Fi 的过一会儿再取；真取不到的不反复取，等播放器自己下完
    @Test func aFailedFetchWaitsForThePlayer() async throws {
        let stand = try Stand(patience: .milliseconds(100))
        defer { stand.clear() }
        stand.wifi = true
        stand.fetchTrouble = SongAudio.Trouble.metered
        stand.placer.follow(stand.track("a"), next: nil)
        try await wait("又取了一次") { stand.fetched.count >= 2 }
        stand.fetchTrouble = Broken()
        let count = stand.fetched.count
        try await wait("再取一次") { stand.fetched.count > count }
        let last = stand.fetched.count
        try await linger()
        try await linger()
        #expect(stand.fetched.count == last && stand.placer.phase == .waiting)
        stand.arrive("a")
        try await wait("用播放器那一份") { stand.placer.phase == Self.ready }
        #expect(stand.returned.isEmpty)
    }

    @Test func changingTheSongStopsTheWork() async throws {
        let stand = try Stand()
        defer { stand.clear() }
        stand.arrived = ["a", "b"]
        stand.open(false)
        stand.placer.follow(stand.track("a"), next: nil)
        try await wait("开始算") { stand.made == ["a"] }
        stand.placer.follow(stand.track("b"), next: nil)
        try await wait("上一首停下") { stand.stopped == ["a"] && stand.made == ["a", "b"] }
        stand.placer.stop()
        #expect(stand.placer.phase == nil)
        try await wait("关掉也停下") { stand.stopped == ["a", "b"] }
        stand.open(true)
        try await linger()
        #expect(stand.placed.isEmpty && !stand.store.contains("a") && !stand.store.contains("b"))
    }

    /// 存着的马上就用，不重新算。长度对不上的是另一个版本，按正在放的重算；算完还对不上就是不能拆
    @Test func aStoredMapIsUsedAtOnce() async throws {
        let stand = try Stand()
        defer { stand.clear() }
        stand.arrived = ["a", "b"]
        try stand.store.write("a", SpatialTests.map)
        stand.measured = nil
        stand.placer.follow(stand.track("a"), next: nil)
        try await wait("播放器没打开也先说有") { stand.placer.phase == Self.ready }
        stand.measured = 8
        stand.wakeup.ring()
        try await linger()
        #expect(stand.made.isEmpty && stand.placer.phase == Self.ready)
        try stand.store.write("b", SpatialTests.map(frames: 3 * SpatialTests.rate))
        stand.placer.follow(stand.track("b"), next: nil)
        try await wait("重新算过") { stand.placer.phase == Self.ready && stand.made == ["b"] }
        stand.measured = 60
        stand.placer.follow(stand.track("a"), next: nil)
        try await wait("怎么算都对不上") { stand.placer.phase == .impossible }
    }

    /// 直播、试听、太长的不算；算不出来的记着，再放到也不重新试
    @Test func songsThatCannotBeSplitSaySo() async throws {
        let stand = try Stand()
        defer { stand.clear() }
        stand.arrived = ["a", "long", "b"]
        stand.placer.follow(stand.track(nil), next: stand.track("b"))
        try await wait("认不出来的") { stand.placer.phase == .impossible }
        try await wait("下一首照样备好") { stand.placed == ["b"] }
        #expect(stand.fetched.isEmpty)
        stand.store.forget("b")
        stand.placer.follow(stand.track("long", listed: 30 * 60), next: nil)
        try await wait("太长的") { stand.placer.phase == .impossible }
        #expect(stand.made == ["b"])
        stand.work.trouble.withLock { $0 = .silent }
        stand.placer.follow(stand.track("a"), next: nil)
        try await wait("没有声音的") { stand.placer.phase == .impossible }
        stand.work.trouble.withLock { $0 = nil }
        stand.placer.follow(stand.track("b"), next: nil)
        try await wait("别的歌照算") { stand.placer.phase == Self.ready }
        stand.placer.follow(stand.track("a"), next: nil)
        try await wait("不再试") { stand.placer.phase == .impossible }
        #expect(stand.made == ["b", "a", "b"])
    }

    /// 发烫时等它凉下来。只是省电的话，正在放的照算，下一首等轮到它再算
    @Test func aHotPhoneCoolsDownFirst() async throws {
        let stand = try Stand()
        defer { stand.clear() }
        (stand.arrived, stand.isHot) = (["a", "b"], true)
        stand.placer.follow(stand.track("a"), next: stand.track("b"))
        try await linger()
        #expect(stand.made.isEmpty && stand.placer.phase == .waiting)
        (stand.isHot, stand.isStrained) = (false, true)
        stand.wakeup.ring()
        try await wait("凉了就算") { stand.placer.phase == Self.ready }
        try await linger()
        #expect(stand.made == ["a"])
        stand.placer.follow(stand.track("b"), next: nil)
        try await wait("轮到它了") { stand.placer.phase == Self.ready }
        #expect(stand.made == ["a", "b"])
    }

    /// 等缓冲的时候预处理把这首算好了：直接用，不再取声音
    @Test func aSongPreparedMeanwhileIsNotFetched() async throws {
        let stand = try Stand(patience: .milliseconds(200)), network = try #require(stand.installer.model)
        defer { stand.clear() }
        stand.placer.follow(stand.track("a"), next: nil)
        try await linger()
        _ = try await stand.maker.make("a", from: .file(URL(filePath: "/a")), seconds: 8, network: network, isUrgent: false)
        stand.wifi = true
        try await wait("用上了") { stand.placer.phase == Self.ready }
        try await Task.sleep(for: .milliseconds(300))
        #expect(stand.fetched.isEmpty && stand.made == ["a"])
    }

    // MARK: 下一首

    @Test func theNextSongIsReadyBeforeItsTurn() async throws {
        let stand = try Stand()
        defer { stand.clear() }
        stand.arrived = ["a", "b"]
        stand.open(false)
        stand.placer.follow(stand.track("a"), next: stand.track("b"))
        try await wait("先算正在放的") { stand.placer.phase == .computing }
        try await linger()
        #expect(stand.made == ["a"])
        stand.open(true)
        try await wait("再算下一首") { stand.placed == ["a", "b"] }
        #expect(stand.placer.phase == Self.ready)
        stand.placer.follow(nil, next: nil)
        stand.placer.follow(stand.track("b"), next: nil)
        try await wait("轮到它时已经有了") { stand.placer.phase == Self.ready }
        #expect(stand.made == ["a", "b"])
    }

    /// 算到一半正好轮到它：接着算，不从头来。正在打开的那一会儿也不能停
    @Test func theNextSongKeepsGoingWhenItsTurnComes() async throws {
        let stand = try Stand()
        defer { stand.clear() }
        stand.arrived = ["a", "b"]
        try stand.store.write("a", SpatialTests.map)
        stand.open(false)
        stand.placer.follow(stand.track("a"), next: stand.track("b"))
        try await wait("开始算下一首") { stand.made == ["b"] }
        stand.placer.follow(nil, next: nil)
        #expect(stand.placer.phase == nil)
        stand.placer.follow(stand.track("b"), next: stand.track("a"))
        #expect(stand.placer.phase == .computing)
        stand.open(true)
        try await wait("算好了") { stand.placer.phase == Self.ready }
        #expect(stand.made == ["b"] && stand.placed == ["b"] && stand.stopped.isEmpty)
    }

    /// 移动网络上只用本机有的。换了别的下一首，前一首就不算了
    @Test func theNextSongIsNotFetchedOnAPaidNetwork() async throws {
        let stand = try Stand()
        defer { stand.clear() }
        stand.arrived = ["a"]
        stand.placer.follow(stand.track("a"), next: stand.track("b"))
        try await wait("正在放的好了") { stand.placer.phase == Self.ready }
        try await linger()
        #expect(stand.fetched.isEmpty && stand.made == ["a"])
        stand.open(false)
        stand.wifi = true
        try await wait("有 Wi-Fi 马上取") { stand.fetched == ["b"] && stand.made == ["a", "b"] }
        stand.arrive("c")
        stand.placer.follow(stand.track("a"), next: stand.track("c"))
        try await wait("改算新的下一首") { stand.stopped == ["b"] && stand.made == ["a", "b", "c"] }
        #expect(stand.returned == ["b"], "不要了的也要还")
    }

    /// 后面没有歌了，提前算着的就停下
    @Test func theNextSongIsDroppedWhenNothingFollows() async throws {
        let stand = try Stand()
        defer { stand.clear() }
        stand.arrived = ["a", "b"]
        try stand.store.write("a", SpatialTests.map)
        stand.open(false)
        stand.placer.follow(stand.track("a"), next: stand.track("b"))
        try await wait("开始算下一首") { stand.made == ["b"] }
        stand.placer.follow(stand.track("a"), next: nil)
        try await wait("停下了") { stand.stopped == ["b"] }
        #expect(stand.placer.phase == Self.ready && stand.placed.isEmpty)
    }

    // MARK: 一次一首

    /// 预处理正在算的那首放了出来：等它算完直接用，不算第二遍
    @Test func aSongBeingPreparedIsNotAnalysedTwice() async throws {
        let stand = try Stand(), network = try #require(stand.installer.model)
        defer { stand.clear() }
        stand.arrived = ["a"]
        stand.open(false)
        let preparing = Task { try await stand.maker.make("a", from: .file(URL(filePath: "/a")), seconds: 8, network: network, isUrgent: false) }
        try await wait("预处理开始算") { stand.made == ["a"] }
        stand.placer.follow(stand.track("a"), next: nil)
        // 反过来也一样：预处理轮到正在算的这首，等它算完再看存着的有没有
        var isSettled = false
        let settling = Task {
            try await stand.maker.settle("b")
            try await stand.maker.settle("a")
            isSettled = true
        }
        try await linger()
        #expect(stand.made == ["a"] && !isSettled)
        stand.open(true)
        try await settling.value
        #expect(stand.store.contains("a"))
        try await wait("一起有了结果") { stand.placer.phase == Self.ready }
        #expect(try await preparing.value.isPlain == false)
        #expect(stand.made == ["a"] && stand.placed == ["a"])
    }

    /// 正在放的插到预处理前面；等的时候不要了的，不能一直拦着后面的
    @Test func whatIsPlayingGoesFirst() async throws {
        let stand = try Stand(), network = try #require(stand.installer.model), maker = stand.maker
        defer { stand.clear() }
        func make(_ name: String, isUrgent: Bool) -> Task<SpatialFacts, any Error> {
            Task { try await maker.make(name, from: .file(URL(filePath: "/\(name)")), seconds: 8, network: network, isUrgent: isUrgent) }
        }
        stand.open(false)
        let first = make("x", isUrgent: false)
        try await wait("占着") { stand.made == ["x"] }
        let later = make("y", isUrgent: false)
        try await linger()
        let playing = make("z", isUrgent: true), dropped = make("w", isUrgent: true)
        try await linger()
        dropped.cancel()
        stand.open(true)
        for task in [first, later, playing] { _ = try await task.value }
        await #expect(throws: CancellationError.self) { try await dropped.value }
        #expect(stand.made == ["x", "z", "y"])
    }

    // MARK: 模型

    /// 放的时候没有模型就去下载，下好了接着算
    @Test func theModelIsDownloadedWhenItIsNeeded() async throws {
        SpatialShelf.manner.withLock { $0 = .silent }
        let stand = try Stand(isInstalled: false)
        defer { stand.clear() }
        stand.arrived = ["a"]
        stand.placer.follow(stand.track("a"), next: nil)
        try await wait("在下载") { stand.installer.state.isBusy }
        #expect(stand.placer.phase == .waiting && stand.made.isEmpty)
        stand.installer.cancel()
        let real = try Data(contentsOf: SpatialTests.network)
        SpatialShelf.manner.withLock { $0 = .gives(real) }
        stand.installer.install()
        try await wait("下好了接着算") { stand.placer.phase == Self.ready }
        #expect(stand.made == ["a"] && SpatialShelf.asked.withLock { $0.last?.absoluteString } == "https://github.com/cwuom/NeriPlayer/releases/download/spatial-audio-v1/nsa-stems-v1.bin")
        let file = try #require(stand.installer.model?.file)
        #expect(try Data(contentsOf: file) == real)
        #expect(SpatialShelf.installer(folder: file.deletingLastPathComponent().lastPathComponent).isInstalled, "重新打开应用以后还在")
    }

    /// 没下成的说出来，换一首新歌或者点重试再试；坏的不能用
    @Test func aFailedDownloadIsTriedAgainWithTheNextSong() async throws {
        SpatialShelf.manner.withLock { $0 = .missing }
        let stand = try Stand(isInstalled: false)
        defer { stand.clear() }
        stand.arrived = ["a", "b"]
        stand.placer.follow(stand.track("a"), next: nil)
        try await wait("没下成") { stand.installer.state == .failed(.network) }
        let asked = SpatialShelf.asked.withLock { $0.count }
        stand.placer.follow(stand.track("a"), next: nil)
        try await linger()
        #expect(SpatialShelf.asked.withLock { $0.count } == asked && stand.placer.phase == .waiting, "同一首不反复试")
        SpatialShelf.manner.withLock { $0 = .gives(Data(count: Int(SpatialPackage.network.size))) }
        stand.placer.follow(stand.track("b"), next: nil)
        try await wait("坏的") { stand.installer.state == .failed(.damaged) }
        #expect(stand.installer.model == nil && stand.made.isEmpty)
        let real = try Data(contentsOf: SpatialTests.network)
        SpatialShelf.manner.withLock { $0 = .gives(real) }
        // 界面上的重试
        stand.installer.install()
        try await wait("重试以后接着算") { stand.placer.phase == Self.ready }
        #expect(stand.made == ["b"])
    }

    /// 发布页上的就是核心仓库里的那份；安装包里不再带
    @Test func theModelIsTheOneFromTheCore() throws {
        try SpatialPackage.network.verify(SpatialTests.network)
        #expect(Bundle.main.url(forResource: "shares", withExtension: "bin", subdirectory: "spatial") == nil)
    }

    // MARK: 滑块能不能调

    @Test func slidersMoveOnlyWhenTheSongIsSplit() {
        typealias Phase = SpatialPlacer.Phase
        func parts(_ way: SpatialTaste.Way, _ phase: Phase?, _ model: ModelInstallState = .ready, isInEffect: Bool = true) -> SpatialModel.Parts {
            SpatialModel.parts(way: way, phase: phase, model: model, isInEffect: isInEffect)
        }
        #expect(parts(.placed, .placed(isPlain: false)) == .ready && parts(.auto, .placed(isPlain: false)) == .ready)
        // 宽的歌自动时不拆，选了六轨就照样拆
        #expect(parts(.placed, .placed(isPlain: true)) == .ready && parts(.auto, .placed(isPlain: true)) == .plain)
        for phase in [nil, Phase.waiting, .computing, .placed(isPlain: false), .impossible] { #expect(parts(.plain, phase) == .plain) }
        for way in [SpatialTaste.Way.placed, .auto] {
            #expect(parts(way, nil) == .silent && parts(way, nil, isInEffect: false) == .inactive)
            #expect(parts(way, .waiting) == .waiting && parts(way, .computing) == .computing && parts(way, .impossible) == .impossible)
            #expect(parts(way, .waiting, .downloading(received: 0, total: 1)) == .downloading && parts(way, .waiting, .preparing) == .downloading)
            // 没在放歌时也要能看到没下成，才点得到重试
            #expect(parts(way, .waiting, .failed(.network)) == .failed && parts(way, nil, .failed(.network), isInEffect: false) == .failed)
        }
    }
}

/// 顶替发布页，测试不联网：好好给、说没有，或者一直不出声
nonisolated final class SpatialShelf: URLProtocol {
    enum Manner { case gives(Data), missing, silent }

    static let manner = Mutex(Manner.missing)
    static let asked = Mutex<[URL]>([])

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}

    override func startLoading() {
        guard let url = request.url else { return }
        Self.asked.withLock { $0.append(url) }
        let (status, data): (Int, Data)
        switch Self.manner.withLock({ $0 }) {
        case .gives(let found): (status, data) = (200, found)
        case .missing: (status, data) = (404, Data())
        case .silent: return
        }
        guard let response = HTTPURLResponse(url: url, statusCode: status, httpVersion: "HTTP/1.1", headerFields: ["Content-Length": "\(data.count)"]) else { return }
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: data)
        client?.urlProtocolDidFinishLoading(self)
    }

    /// 还没下载的
    @MainActor static func installer(folder: String = "test-spatial-\(UUID().uuidString)") -> ModelInstaller<SpatialNetwork> {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [SpatialShelf.self]
        return .spatial(folder: folder, transfer: ModelTransfer(configuration))
    }

    /// 已经装好的
    @MainActor static func installed() throws -> ModelInstaller<SpatialNetwork> {
        let name = "test-spatial-\(UUID().uuidString)", folder = URL.applicationSupportDirectory.appending(path: name)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        try FileManager.default.copyItem(at: SpatialTests.network, to: SpatialPackage.place(in: folder))
        return installer(folder: name)
    }
}
