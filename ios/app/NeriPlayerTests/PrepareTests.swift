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
        for name in ["a", "b"] { try store.write(name, .map(Data(count: 9))) }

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
            } mayStart: { _ in true } prepare: { _, items in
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
        } mayStart: { _ in true } prepare: { song, _ in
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
        let round = AutomaticRound(today: 10) { log } remember: { log.remember($0, items: $1, today: 10, failed: $2) } wanted: { [.mood: "1"] } mayStart: { _ in made.count < 6 } prepare: { song, _ in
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
    }
}
