import Foundation
import NeriCore
import Testing
@testable import NeriPlayer

/// 预处理的名单和记录：退出应用以后还在，同一首不重复做
struct PrepareTests {
    private func song(_ id: Int) -> Song {
        Song(
            platform: .netease, id: "\(id)", title: "Song \(id)", artist: "", album: "", durationMs: 1000, coverUrl: nil, artists: [], albumId: nil,
            partId: 0, relativePath: nil, subtitle: nil, requiresMembership: false, albumPosition: 0, badges: [], blockedReason: nil
        )
    }

    private func task(_ key: String, _ items: [PrepareItem] = [.mood]) -> PrepareQueue.Task { .init(song: "{\(key)}", key: key, items: items) }

    @Test func theListSurvivesARestart() {
        let scratch = Scratch()
        defer { withExtendedLifetime(scratch) {} }
        var queue = PrepareQueue(folder: scratch.folder)
        #expect(queue.isDone && queue.total == 0)
        queue.add([task("a"), task("b"), task("c")])
        queue.finish(.ready)
        queue.finish(.failed)
        queue = PrepareQueue(folder: scratch.folder)
        #expect(queue.next?.key == "c" && queue.finished == 2 && queue.failed == 1 && queue.total == 3)
        queue.finish(.ready)
        #expect(PrepareQueue(folder: scratch.folder).isDone)
    }

    @Test func aSongIsListedOnceWithEverythingAskedFor() {
        let scratch = Scratch()
        defer { withExtendedLifetime(scratch) {} }
        var queue = PrepareQueue(folder: scratch.folder)
        queue.add([task("a"), task("b"), task("c")])
        queue.finish(.ready)
        queue.add([task("b", [.mood, .spatial]), task("a"), task("d")])
        #expect(queue.next == task("b", [.mood, .spatial]))
        // 做过一首，剩下 b、c，新来 a、d
        #expect(queue.total == 5 && queue.finished == 1)
        #expect(queue.add((0..<3_000).map { task("\($0)") }) == PrepareQueue.limit - 4)
        #expect(queue.total == PrepareQueue.limit + 1)
        // 满了以后只有本来就在里面的算数
        #expect(queue.add([task("a"), task("x")]) == 1 && queue.add([task("x")]) == 0)
    }

    @Test func songsWithoutANetworkComeBackLater() {
        let scratch = Scratch()
        defer { withExtendedLifetime(scratch) {} }
        var queue = PrepareQueue(folder: scratch.folder)
        queue.add([task("a"), task("b")])
        queue.finish(.needsNetwork)
        queue.finish(.ready)
        #expect(queue.next == nil && !queue.isDone && queue.waiting == 1 && queue.finished == 1)
        queue = PrepareQueue(folder: scratch.folder)
        queue.retryDeferred()
        #expect(queue.next?.key == "a" && queue.waiting == 0 && queue.finished == 1 && queue.total == 2)
        queue.clear()
        #expect(PrepareQueue(folder: scratch.folder).total == 0)
    }

    /// 算着这一首时要先去取的是下一首
    @Test func theSongAfterThisOneIsKnown() {
        let scratch = Scratch()
        defer { withExtendedLifetime(scratch) {} }
        var queue = PrepareQueue(folder: scratch.folder)
        #expect(queue.following == nil)
        queue.add([task("a"), task("b")])
        #expect(queue.following?.key == "b")
        queue.finish(.ready)
        #expect(queue.next?.key == "b" && queue.following == nil)
    }

    /// 查好地址以后才断开 Wi-Fi 的，要由系统拦住
    @Test func preparingNeverUsesPaidNetworks() {
        let queue = DispatchQueue(label: "test.network"), careful = StreamNetwork(queue: queue, isWifiOnly: true).makeConfiguration(), player = StreamNetwork(queue: queue).makeConfiguration()
        #expect(!careful.allowsCellularAccess && !careful.allowsExpensiveNetworkAccess)
        #expect(player.allowsCellularAccess && player.allowsExpensiveNetworkAccess)
    }

    @MainActor @Test func waitingForOthersIsNotCounted() async throws {
        let watch = Stopwatch(), start = ContinuousClock.now
        try await watch.waiting { try await Task.sleep(for: .milliseconds(200)) }
        #expect(start.duration(to: .now) - watch.elapsed >= .milliseconds(200))
    }

    @Test func aDamagedListStartsEmpty() throws {
        let scratch = Scratch()
        defer { withExtendedLifetime(scratch) {} }
        try Data("{".utf8).write(to: scratch.folder.appending(path: "songs.json"))
        #expect(PrepareQueue(folder: scratch.folder).isDone)
    }

    @Test func automaticWorkIsNotRepeatedUntilSomethingChanges() {
        let scratch = Scratch()
        defer { withExtendedLifetime(scratch) {} }
        let file = scratch.folder.appending(path: "log/automatic.json"), wanted: [PrepareItem: String] = [.mood: "1", .lyrics: "m1"]
        var log = PrepareLog(file: file)
        #expect(log.missing("a", wanted: wanted, today: 10) == [.mood, .lyrics])
        log.remember("a", items: wanted, today: 10, failed: false)
        log = PrepareLog(file: file)
        #expect(log.missing("a", wanted: wanted, today: 400).isEmpty && log.prepared == 1 && log.handled(on: 10) == 1)
        // 换了模型，只重做那一项；后来又打开了空间音频
        #expect(log.missing("a", wanted: [.mood: "1", .lyrics: "m2"], today: 10) == [.lyrics])
        log.remember("a", items: [.spatial: "1"], today: 11, failed: false)
        #expect(log.missing("a", wanted: [.mood: "1", .spatial: "1"], today: 11).isEmpty)
    }

    @Test func resultsThatWereDeletedAreMadeAgain() {
        let scratch = Scratch()
        defer { withExtendedLifetime(scratch) {} }
        let file = scratch.folder.appending(path: "automatic.json"), wanted: [PrepareItem: String] = [.mood: "1", .lyrics: "m1"]
        var log = PrepareLog(file: file)
        log.remember("a", items: wanted, today: 10, failed: false)
        log.remember("b", items: [.mood: "1"], today: 10, failed: false)
        log.forget(.lyrics)
        log = PrepareLog(file: file)
        #expect(log.missing("a", wanted: wanted, today: 10) == [.lyrics] && log.missing("b", wanted: [.mood: "1"], today: 10).isEmpty)
    }

    @Test func placementsThatAreGoneAreMadeAgain() throws {
        let scratch = Scratch()
        defer { withExtendedLifetime(scratch) {} }
        let file = scratch.folder.appending(path: "automatic.json"), store = SpatialStore(folder: scratch.folder.appending(path: "maps"))
        let both: [PrepareItem: String] = [.mood: "1", .spatial: "1"]
        func log() -> PrepareLog { PrepareLog(file: file) { store.holds($0) } }
        #expect(store.name("a") == nil)
        for name in ["a", "b"] { try store.write(name, Data(count: 9)) }

        var first = log()
        first.remember("a", items: both, placement: store.name("a"), today: 10, failed: false)
        first.remember("b", items: both, placement: store.name("b"), today: 10, failed: false)
        // 太长的歌本来就没有摆法，不能每天都重来一遍
        first.remember("long", items: both, placement: store.name("long"), today: 10, failed: false)
        #expect(["a", "b", "long"].allSatisfy { log().missing($0, wanted: both, today: 10).isEmpty })

        store.forget("a")
        #expect(log().missing("a", wanted: both, today: 10) == [.spatial] && log().missing("a", wanted: [.mood: "1"], today: 10).isEmpty)
        #expect(["b", "long"].allSatisfy { log().missing($0, wanted: both, today: 10).isEmpty })

        // 后来只做了别的一项，摆法存在哪里还记着
        var later = log()
        later.remember("b", items: [.mood: "2"], today: 11, failed: false)
        store.forget("b")
        #expect(log().missing("b", wanted: [.mood: "2", .spatial: "1"], today: 11) == [.spatial])
    }

    /// 以前的版本写的记录没有摆法的位置，当作还在
    @Test func aLogFromBeforePlacementsWereKeptStillCounts() throws {
        let scratch = Scratch()
        defer { withExtendedLifetime(scratch) {} }
        let file = scratch.folder.appending(path: "automatic.json")
        var log = PrepareLog(file: file)
        log.remember("a", items: [.spatial: "1"], today: 10, failed: false)
        #expect(try !String(contentsOf: file, encoding: .utf8).contains("placement"))
        #expect(PrepareLog(file: file) { _ in false }.missing("a", wanted: [.spatial: "1"], today: 11).isEmpty)
    }

    /// 做着做着存满了，剩下的歌就不做这一项，不能把听过的挤掉。没做的不算做过
    @MainActor @Test func aStoreThatFillsUpEndsThatItemForTheRound() async {
        let scratch = Scratch()
        defer { withExtendedLifetime(scratch) {} }
        let both: [PrepareItem: String] = [.mood: "1", .lyrics: "m1"], songs = (0..<5).map(song)
        var log = PrepareLog(file: scratch.folder.appending(path: "automatic.json")), stored = 1, made: [Set<PrepareItem>] = []
        func round() -> AutomaticRound {
            AutomaticRound(today: 10) { log } remember: { log.remember($0, items: $1, today: 10, failed: $2) } wanted: {
                stored < 3 ? both : [.mood: "1"]
            } mayStart: { true } prepare: { _, items in
                made.append(items)
                if items.contains(.lyrics) { stored += 1 }
                return .ready
            }
        }
        #expect(await round().run { songs })
        #expect(stored == 3 && made == [[.mood, .lyrics], [.mood, .lyrics], [.mood], [.mood], [.mood]])
        #expect(log.missing(songs[4].key, wanted: both, today: 10) == [.lyrics] && log.missing(songs[1].key, wanted: both, today: 10).isEmpty)

        // 腾出位置以后只补没做的
        (stored, made) = (0, [])
        #expect(await round().run { songs })
        #expect(made == [[.lyrics], [.lyrics], [.lyrics]])
    }

    /// 做到一半关掉开关，后面的歌就不开始了
    @MainActor @Test func turningItOffEndsTheRound() async {
        let app = AppModel.shared, before = (app.settings.preparing.isAutomatic, app.settings.insight.findsMood)
        defer { (app.settings.preparing.isAutomatic, app.settings.insight.findsMood) = before }
        (app.settings.preparing.isAutomatic, app.settings.insight.findsMood) = (true, true)
        let scratch = Scratch()
        defer { withExtendedLifetime(scratch) {} }
        var log = PrepareLog(file: scratch.folder.appending(path: "automatic.json")), made: [String] = []
        let songs = (0..<4).map(song)
        let round = AutomaticRound(today: 10) { log } remember: { log.remember($0, items: $1, today: 10, failed: $2) } wanted: {
            await app.preparer.automaticItems()
        } mayStart: { true } prepare: { song, _ in
            made.append(song.id)
            if made.count == 2 { app.settings.preparing.isAutomatic = false }
            return .ready
        }
        #expect(await round.run { songs })
        #expect(made == ["0", "1"])
    }

    /// 没有网络、条件变了的那首不记，下次从它接着做；别的歌不受影响
    @MainActor @Test func aRoundStopsAtTheSongThatHasToWait() async {
        let scratch = Scratch()
        defer { withExtendedLifetime(scratch) {} }
        var log = PrepareLog(file: scratch.folder.appending(path: "automatic.json")), outcomes: [PrepareOutcome?] = [.ready, .failed, .needsNetwork], made: [String] = []
        let songs = (0..<4).map(song) + [song(0)]
        let round = AutomaticRound(today: 10) { log } remember: { log.remember($0, items: $1, today: 10, failed: $2) } wanted: { [.mood: "1"] } mayStart: { made.count < 6 } prepare: { song, _ in
            made.append(song.id)
            return outcomes.isEmpty ? .ready : outcomes.removeFirst()
        }
        #expect(await !round.run { songs })
        #expect(made == ["0", "1", "2"] && log.entries.count == 2)
        outcomes = [nil]
        #expect(await !round.run { songs })
        #expect(await round.run { songs })
        #expect(made == ["0", "1", "2", "2", "2", "3"] && log.entries.count == 4)
        #expect(await round.run { songs + [song(9)] } == false, "条件不够时一首都不开始")
        #expect(made.count == 6)
    }

    /// Wi-Fi 断一下又连上，不能当成这首歌做不了：那样一周以后才会再试
    @MainActor @Test func aMomentWithoutWifiIsNotTheSongsFault() async throws {
        struct Failure: Error {}
        var wifi: Int? = 1
        func fail(after change: () -> Void) async -> SongAudio.Trouble? {
            do { return try await SongAudio.reading(over: { wifi }) { change(); throw Failure() } } catch { return error as? SongAudio.Trouble }
        }
        #expect(await fail {} == nil)
        #expect(await fail { wifi = 2 } == .metered)
        #expect(await fail { wifi = nil } == .metered)
        #expect(await fail { wifi = 3 } == .metered)
        let kept = try await SongAudio.reading(over: { wifi }) { wifi = 4; return 7 }
        #expect(kept == 7)
        wifi = nil
        await #expect(throws: CancellationError.self) { try await SongAudio.reading(over: { wifi }) { throw CancellationError() } }
    }

    @Test func failuresAreTriedAgainAfterAWeek() {
        let scratch = Scratch()
        defer { withExtendedLifetime(scratch) {} }
        var log = PrepareLog(file: scratch.folder.appending(path: "automatic.json"))
        log.remember("a", items: [.mood: "1"], today: 10, failed: true)
        #expect(log.missing("a", wanted: [.mood: "1"], today: 16).isEmpty && log.prepared == 0)
        #expect(log.missing("a", wanted: [.mood: "1"], today: 17) == [.mood])
        // 手机的日期被调回去过
        #expect(log.missing("a", wanted: [.mood: "1"], today: 3) == [.mood])
    }

    @Test func settingsFromOlderVersionsKeepTheirDefaults() throws {
        #expect(PrepareSettings() == PrepareSettings(spreadsSound: false, isAutomatic: false, chosen: PrepareItem.allCases))
        let saved = try JSONEncoder().encode(PrepareSettings(spreadsSound: true, isAutomatic: true, chosen: [.mood]))
        #expect(try JSONDecoder().decode(PrepareSettings.self, from: saved).chosen == [.mood])
        // 后来才加的几项，以前存的里面没有；没有的、这一版不认识的摆法都当成六轨
        for way in ["", #""way":"somewhere","#, #""way":null,"#, #""way":3,"#] {
            let old = SettingsCoder.decode(Data(#"{"spreadsSound":true,"isAutomatic":false,"chosen":["mood"],"taste":{\#(way)"voice":2}}"#.utf8), fallback: PrepareSettings())
            #expect(old == PrepareSettings(spreadsSound: true, rendersInApp: false, taste: SpatialTaste(way: .placed, voice: 2), isAutomatic: false, chosen: [.mood]))
        }
    }

    /// 上一版存下来的整份设置，没有房间感和头部大小。自己调过的都要留着
    @Test func theTasteFromTheLastVersionIsKept() {
        func saved(_ way: String) -> Data {
            Data(#"{"spreadsSound":true,"rendersInApp":true,"taste":{"way":"\#(way)","calibrates":false,"voice":-3,"drums":1.5,"bass":0,"others":0.5,"low":2,"high":-1,"centre":0.8,"behind":1.4,"drumsBehind":0.3,"open":0.6,"tone":0.9,"balance":-0.5},"isAutomatic":true,"chosen":["mood","spatial"]}"#.utf8)
        }
        for way in SpatialTaste.Way.allCases {
            let old = SettingsCoder.decode(saved(way.rawValue), fallback: PrepareSettings())
            #expect(old.taste == SpatialTaste(
                way: way, calibrates: false, voice: -3, drums: 1.5, bass: 0, others: 0.5, low: 2, high: -1, centre: 0.8, behind: 1.4, drumsBehind: 0.3, open: 0.6, tone: 0.9, balance: -0.5, room: 1, head: 1
            ))
            #expect(old.spreadsSound && old.rendersInApp && old.isAutomatic && old.chosen == [.mood, .spatial])
        }
        #expect(SpatialTaste().way == .placed && SpatialTaste.Way.allCases == [.placed, .auto, .plain] && SpatialTaste().native.room == 1 && SpatialTaste().native.head == 1)
    }

    /// 每副耳机各记一套，没单独调过的用大家共用的；以后再多一项，存过的也不会丢
    @Test func everyPairOfHeadphonesKeepsItsOwnTaste() throws {
        var settings = PrepareSettings(taste: SpatialTaste(voice: 1))
        #expect(settings.taste(for: "pods") == SpatialTaste(voice: 1))
        settings.set(SpatialTaste(voice: 1, high: -2), for: "pods")
        settings.set(SpatialTaste(low: 3), for: nil)
        #expect(settings.taste(for: "pods").high == -2 && settings.taste(for: "wired") == SpatialTaste(low: 3) && settings.taste(for: nil) == SpatialTaste(low: 3))
        #expect(SettingsCoder.decode(try JSONEncoder().encode(settings), fallback: PrepareSettings()) == settings)

        let partial = SettingsCoder.decode(Data(#"{"spreadsSound":true,"ownTastes":{"pods":{"way":"auto","high":-2,"drums":"loud"}}}"#.utf8), fallback: PrepareSettings())
        #expect(partial.spreadsSound && partial.ownTastes == ["pods": SpatialTaste(way: .auto, high: -2)])
        #expect(EarRoute.none.key == nil && EarRoute.headphones.key == "wired" && EarRoute.bluetooth(id: "pods", isSpatial: false).key == "pods")
    }

    /// 头只有一个：量好了每副耳机都用上，各自的其他调整不动
    @Test func theHeadIsTheSameForEveryPair() throws {
        var settings = PrepareSettings(taste: SpatialTaste(voice: 1), ownTastes: ["pods": SpatialTaste(high: -2), "other": SpatialTaste(head: 0.9)])
        settings.set(head: 1.08)
        #expect(settings.taste == SpatialTaste(voice: 1, head: 1.08) && settings.ownTastes == ["pods": SpatialTaste(high: -2, head: 1.08), "other": SpatialTaste(head: 1.08)])
        #expect(settings.taste(for: "pods").native.head == 1.08)
        #expect(SettingsCoder.decode(try JSONEncoder().encode(settings), fallback: PrepareSettings()) == settings)
    }

    /// 没有模型的和没有 Wi-Fi 的一样，先跳过去，以后再来
    @Test func songsWithoutAModelComeBackLater() {
        let scratch = Scratch()
        defer { withExtendedLifetime(scratch) {} }
        var queue = PrepareQueue(folder: scratch.folder)
        queue.add([task("a", [.spatial]), task("b"), task("c", [.spatial])])
        for outcome in [PrepareOutcome.needsModel, .ready, .needsNetwork] { queue.finish(outcome) }
        #expect(queue.deferred == ["a", "c"] && queue.finished == 1 && queue.failed == 0)
        queue.retryDeferred()
        #expect(queue.next?.key == "a" && queue.deferred.isEmpty)
    }

    /// 模型有了、Wi-Fi 却断了：只差模型的先做，差 Wi-Fi 的接着等，进度不乱
    @Test func songsThatOnlyLackedTheModelDoNotWaitForWifi() {
        let scratch = Scratch()
        defer { withExtendedLifetime(scratch) {} }
        var queue = PrepareQueue(folder: scratch.folder)
        queue.add([task("a", [.spatial]), task("b"), task("c"), task("d")])
        for outcome in [PrepareOutcome.needsModel, .needsNetwork, .ready] { queue.finish(outcome) }
        queue.retryDeferred(only: ["x"])
        #expect(queue.next?.key == "d" && queue.deferred == ["a", "b"])
        queue.retryDeferred(only: ["a"])
        #expect(queue.next?.key == "d" && queue.following?.key == "a" && queue.deferred == ["b"])
        #expect(queue.total == 4 && queue.finished == 1)
        #expect(PrepareQueue(folder: scratch.folder).deferred == ["b"], "重新打开也一样")
        for _ in 0..<2 { queue.finish(.ready) }
        #expect(queue.next == nil && !queue.isDone && queue.finished == 3)
        queue.retryDeferred()
        #expect(queue.next?.key == "b" && queue.deferred.isEmpty)
        queue.finish(.ready)
        #expect(queue.isDone && queue.finished == 4 && queue.total == 4)
    }

    /// 假的模型，要的时候变成什么由测试说了算
    @MainActor private final class Model: InstallableModel {
        let wakeup = Wakeup()
        var state = ModelInstallState.none { didSet { wakeup.ring() } }
        var isInstalled: Bool { state == .ready }
        let downloadBytes: Int64 = 1, bytes: Int64 = 1, isDownloaded = false
        var asked = 0
        /// 每次要的时候变成什么，过一会儿又变成什么
        var answer = (now: ModelInstallState.failed(.network), later: ModelInstallState?.none)

        static let downloading = ModelInstallState.downloading(received: 0, total: 1)

        func install() {
            asked += 1
            state = answer.now
            guard let later = answer.later else { return }
            Task {
                try? await Task.sleep(for: .milliseconds(100))
                state = later
            }
        }
        func cancel() { if state.isBusy { state = .none } }
        func remove() {}
    }

    /// 正在下的等它一会儿，没下成的隔一阵才再要一次，不是每首歌都去要。用户点了重试的马上就用上
    @MainActor @Test func theModelIsAskedForOnceInAWhile() async {
        let model = Model(), errand = ModelErrand(model, wakeup: model.wakeup, patience: .seconds(5), pause: .milliseconds(400)) { true }
        for _ in 0..<3 { #expect(await !errand.run()) }
        #expect(model.asked == 1)
        try? await Task.sleep(for: .milliseconds(450))
        model.answer = (Model.downloading, .ready)
        #expect(await errand.run() && model.asked == 2)
        #expect(await errand.run() && model.asked == 2)
        let slow = ModelErrand(model, wakeup: model.wakeup) { true }
        (model.state, model.answer) = (.none, (.failed(.network), nil))
        for _ in 0..<3 { #expect(await !slow.run()) }
        #expect(model.asked == 3)
        model.answer = (.ready, nil)
        model.install()
        #expect(await slow.run() && model.asked == 4)
    }

    /// 下到一半离开了 Wi-Fi 就停下，接上以后马上接着下。用户自己在下的不拦
    @MainActor @Test func theModelIsNotFinishedOnAPaidNetwork() async {
        let model = Model()
        var mayDownload = true
        let errand = ModelErrand(model, wakeup: model.wakeup, patience: .milliseconds(300), pause: .seconds(300)) { mayDownload }
        model.answer = (Model.downloading, nil)
        #expect(await !errand.run() && model.state.isBusy)
        mayDownload = false
        model.wakeup.ring()
        for _ in 0..<100 where model.state.isBusy { try? await Task.sleep(for: .milliseconds(5)) }
        #expect(model.state == .none && model.asked == 1)
        for _ in 0..<3 { #expect(await !errand.run()) }
        #expect(model.asked == 1, "不让下的时候一次也不去要")
        (mayDownload, model.answer) = (true, (Model.downloading, .ready))
        #expect(await errand.run() && model.asked == 2)

        (model.state, mayDownload) = (Model.downloading, false)
        let other = ModelErrand(model, wakeup: model.wakeup, patience: .milliseconds(100)) { mayDownload }
        #expect(await !other.run())
        model.wakeup.ring()
        try? await Task.sleep(for: .milliseconds(50))
        #expect(model.state.isBusy && model.asked == 2)
    }

    /// 一直下不完的不能拦着别的几项
    @MainActor @Test func aSlowModelDoesNotHoldUpTheRest() async {
        let model = Model(), errand = ModelErrand(model, wakeup: model.wakeup, patience: .milliseconds(300), pause: .seconds(60)) { true }, began = ContinuousClock.now
        model.answer = (Model.downloading, nil)
        for _ in 0..<5 { #expect(await !errand.run()) }
        #expect(began.duration(to: .now) < .seconds(1.5))
    }

    /// 应用和系统同时铺开会发虚；系统的没开时，交给它六声道会被折回两个
    @Test func onlyOneSideRendersSpatialAudio() {
        #expect(PrepareSettings(spreadsSound: true).renderer(hasHeadphones: true, isSystemOn: true) == .system)
        #expect(PrepareSettings(spreadsSound: true).renderer(hasHeadphones: true, isSystemOn: false) == .none)
        for isSystemOn in [true, false] {
            #expect(PrepareSettings(spreadsSound: true, rendersInApp: true).renderer(hasHeadphones: true, isSystemOn: isSystemOn) == .app)
            for isInApp in [true, false] {
                #expect(PrepareSettings(spreadsSound: true, rendersInApp: isInApp).renderer(hasHeadphones: false, isSystemOn: isSystemOn) == .none)
                #expect(PrepareSettings(spreadsSound: false, rendersInApp: isInApp).renderer(hasHeadphones: true, isSystemOn: isSystemOn) == .none)
            }
        }
    }

    /// 名单里接下来是哪几首，正在做的那首不算
    @Test func theNextFewSongsCanBeLookedAt() {
        let scratch = Scratch()
        defer { withExtendedLifetime(scratch) {} }
        var queue = PrepareQueue(folder: scratch.folder)
        #expect(queue.upcoming(3).isEmpty)
        queue.add(["a", "b", "c", "d", "e"].map { .init(song: $0, key: $0, items: [.mood]) })
        #expect(queue.upcoming(3).map(\.key) == ["b", "c", "d"])
        for _ in 0..<3 { queue.finish(.ready) }
        #expect(queue.upcoming(3).map(\.key) == ["e"])
    }
}
