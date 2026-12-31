import Foundation
import Testing
@testable import NeriPlayer

/// 预处理的名单和记录：退出应用以后还在，同一首不重复做
struct PrepareTests {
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
