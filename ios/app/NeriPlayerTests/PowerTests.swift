import AVFoundation
import NeriCore
import SwiftUI
import Synchronization
import Testing
@testable import NeriPlayer

/// 没有人在听、在看的时候不费电
@MainActor @Suite(.serialized) struct PowerTests {
    private let scratch = Scratch()

    @Observable final class Stage { var phase = ScenePhase.active }

    private struct Staged<Content: View>: View {
        let stage: Stage
        @ViewBuilder let content: Content
        var body: some View { content.environment(\.scenePhase, stage.phase) }
    }

    private func show(_ view: some View, on stage: Stage = Stage()) throws -> UIWindow {
        let window = UIWindow(windowScene: try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first))
        let page = Staged(stage: stage) { view }.background(.black).environment(AppModel.shared).environment(Router.shared)
        window.rootViewController = UIHostingController(rootView: page)
        window.isHidden = false
        return window
    }

    private func picture(_ window: UIWindow) -> Data? {
        UIGraphicsImageRenderer(bounds: window.bounds).image { _ in window.drawHierarchy(in: window.bounds, afterScreenUpdates: true) }.pngData()
    }

    /// 第一块能滚的地方
    private func scroller(_ view: UIView) -> UIScrollView? { (view as? UIScrollView) ?? view.subviews.lazy.compactMap(scroller).first }

    /// 等到条件成立，最多十秒
    private func wait(_ what: Comment, until condition: () -> Bool) async throws {
        for _ in 0..<1000 where !condition() { try await Task.sleep(for: .milliseconds(10)) }
        try #require(condition(), what)
    }

    /// 一首有歌词的歌，每 0.4 秒一句
    private func songWithLyrics() async throws -> Song {
        let name = "power-\(UUID().uuidString)", url = scratch.folder.appending(path: "\(name).wav"), frames = 8_000 * 60
        let file = try AVAudioFile(forWriting: url, settings: [AVFormatIDKey: kAudioFormatLinearPCM, AVSampleRateKey: 8_000, AVNumberOfChannelsKey: 1, AVLinearPCMBitDepthKey: 16])
        let buffer = AVAudioPCMBuffer(pcmFormat: file.processingFormat, frameCapacity: AVAudioFrameCount(frames))!
        buffer.frameLength = buffer.frameCapacity
        try file.write(from: buffer)
        file.close()
        let lyrics = (1..<150).map { String(format: "[%02d:%05.2f]第 %d 句", $0 * 2 / 5 / 60, (Double($0) * 0.4).truncatingRemainder(dividingBy: 60), $0) }
        try lyrics.joined(separator: "\n").write(to: url.deletingPathExtension().appendingPathExtension("lrc"), atomically: true, encoding: .utf8)
        return try #require(try await AppModel.shared.local.importFiles([url]).songs.first)
    }

    /// 没在放歌时停在歌词页，屏幕照常自己灭
    @Test func readingLyricsWithoutMusicLetsTheScreenSleep() async throws {
        let app = AppModel.shared
        #expect(app.settings.keepScreenOn && !app.player.isAdvancing)
        let window = try show(LyricsView(horizontalPadding: 20))
        defer { window.isHidden = true }
        try await Task.sleep(for: .milliseconds(500))
        #expect(!UIApplication.shared.isIdleTimerDisabled)
    }

    /// 换歌时停一下不闪；真的停了、放完了、到点睡觉了，过一会儿就让屏幕自己灭
    @Test func theScreenOnlyStaysOnWhileMusicPlays() async throws {
        var isPlaying = false, changes: [Bool] = []
        let awake = ScreenAwake(grace: .milliseconds(200)) { isPlaying } apply: { changes.append($0) }
        // 分栏时歌词和播放页一起在
        let lyrics = UUID(), player = UUID()
        awake.set(lyrics, true)
        awake.set(player, true)
        #expect(changes.isEmpty)
        isPlaying = true
        awake.update()
        isPlaying = false
        awake.update()
        try await Task.sleep(for: .milliseconds(50))
        isPlaying = true
        awake.update()
        try await Task.sleep(for: .milliseconds(400))
        #expect(changes == [true])
        isPlaying = false
        awake.update()
        try await Task.sleep(for: .milliseconds(600))
        #expect(changes == [true, false])
        isPlaying = true
        awake.update()
        awake.set(lyrics, false)
        #expect(changes == [true, false, true])
        awake.set(player, false)
        #expect(changes == [true, false, true, false])
    }

    /// 锁着屏时歌词不跟着动，回来的第一眼就是正在唱的那句，不滚过去
    @Test(arguments: [false, true]) func unseenLyricsStandStillAndAreRightOnReturn(isCover: Bool) async throws {
        let app = AppModel.shared
        await app.start()
        let song = try await songWithLyrics()
        app.player.play([song], at: 0)
        try await wait("放起来") { app.player.isAdvancing && app.player.song?.key == song.key }
        let stage = Stage()
        let window = isCover ? try show(CoverLyricLine {}, on: stage) : try show(LyricsView(horizontalPadding: 20), on: stage)
        defer { window.isHidden = true }
        try await wait("读到歌词") { app.lyrics.hasCurrent }
        // 歌词页的边缘有淡出，截图里画不出来，看它滚到了哪里
        func sight() throws -> AnyHashable { isCover ? AnyHashable(picture(window)) : AnyHashable(try #require(scroller(window)).contentOffset.y) }
        try await Task.sleep(for: .seconds(2))
        stage.phase = .background
        // 锁屏前最后一句的动画放完
        try await Task.sleep(for: .milliseconds(1_200))
        let left = try sight()
        try await Task.sleep(for: .seconds(2))
        #expect(try sight() == left)
        app.player.set(isPlaying: false)
        try await wait("停下") { !app.player.isAdvancing }
        try await Task.sleep(for: .milliseconds(700))
        stage.phase = .inactive
        var first = left
        for _ in 0..<100 where first == left {
            try await Task.sleep(for: .milliseconds(10))
            first = try sight()
        }
        #expect(first != left)
        try await Task.sleep(for: .milliseconds(1_500))
        #expect(try sight() == first)
        app.player.controller.clear()
        try await app.local.delete([song], seen: app.core.localFileStamps())
    }

    /// 联网以后重读歌词：和手上的一样就不动画面，补全了才换上
    @Test func lyricsAreReplacedAfterAReconnectOnlyWhenTheyGrew() async throws {
        let app = AppModel.shared
        await app.start()
        let song = try await songWithLyrics()
        app.player.play([song], at: 0)
        try await wait("放起来") { app.player.isAdvancing && app.player.song?.key == song.key }
        app.lyrics.need()
        try await wait("读到歌词") { app.lyrics.hasCurrent }
        let version = app.lyrics.version, count = app.lyrics.rows.count
        app.lyrics.networkReturned()
        try await Task.sleep(for: .milliseconds(500))
        #expect(app.lyrics.version == version)
        let url = try #require(try await app.local.registeredFile(for: song)).deletingPathExtension().appendingPathExtension("lrc")
        try (String(contentsOf: url, encoding: .utf8) + "\n[00:59.90]后来补上的一句").write(to: url, atomically: true, encoding: .utf8)
        app.lyrics.networkReturned()
        try await wait("换上补全的") { app.lyrics.version != version }
        #expect(app.lyrics.rows.count == count + 1)
        app.player.controller.clear()
        try await app.local.delete([song], seen: app.core.localFileStamps())
    }

    /// 停在流量统计页锁屏，不用一直刷新，回来时数字是新的
    @Test func trafficIsNotRefreshedWhileLocked() async throws {
        let stage = Stage(), window = try show(NavigationStack { TrafficPage() }, on: stage)
        defer { window.isHidden = true }
        try await Task.sleep(for: .seconds(3))
        stage.phase = .background
        try await Task.sleep(for: .milliseconds(500))
        let left = picture(window)
        TrafficMeter.shared.add(123 << 20, .playback)
        try await Task.sleep(for: .seconds(3))
        #expect(picture(window) == left)
        stage.phase = .active
        try await Task.sleep(for: .milliseconds(1_500))
        #expect(picture(window) != left)
    }

    /// 显卡每帧要画 [cost] 秒，60 Hz 下照实际的样子一下一下地走
    private func judge(cost: Double, isHalfRate: Bool = false) -> [ModFrameGuard.Verdict] {
        var guardian = ModFrameGuard(patience: 2), verdicts: [ModFrameGuard.Verdict] = []
        var doneAt = 0.0, isPending = false, skips = false
        for tick in 0..<400 {
            let now = Double(tick) / 60, isBusy = isPending && now < doneAt
            let gpu = isPending && !isBusy ? cost : 0
            if !isBusy { isPending = false }
            skips = isHalfRate && !skips
            verdicts.append(guardian.next(gap: tick == 0 ? 0 : 1 / 60, expected: 1 / 60, gpu: gpu, isLate: skips ? nil : isBusy))
            if !skips, !isBusy { (doneAt, isPending) = (now + cost, true) }
        }
        return verdicts.filter { $0 != .running }
    }

    /// 刷新回调准时来，不代表画面跟得上：显卡忙不过来时跳过的帧也算慢
    @Test func framesTheGraphicsChipMissesCountAsSlow() {
        #expect(judge(cost: 0.04).first == .slowDown && judge(cost: 0.04).contains(.stop))
        #expect(judge(cost: 0.04, isHalfRate: true).first == .slowDown)
        #expect(Set(judge(cost: 0.006)) == [.smooth])
        // 降到一半帧率以后跟得上，主动不画的那几下不算
        #expect(Set(judge(cost: 0.012, isHalfRate: true)) == [.smooth])
    }

    /// 等的人只在有动静时醒，取消了马上走
    @Test func waitingWakesOnlyWhenSomethingChanged() async throws {
        var isStrained = true, checks = 0
        let wakeup = Wakeup { isStrained }
        let waiting = Task { try await wakeup.until { checks += 1; return !wakeup.isStrained } }
        try await Task.sleep(for: .milliseconds(300))
        #expect(checks == 1)
        wakeup.ring()
        try await Task.sleep(for: .milliseconds(100))
        #expect(checks == 2)
        isStrained = false
        NotificationCenter.default.post(name: .NSProcessInfoPowerStateDidChange, object: nil)
        try await waiting.value
        #expect(checks == 3)
        let stopped = Task { try await wakeup.next() }
        try await Task.sleep(for: .milliseconds(50))
        stopped.cancel()
        await #expect(throws: CancellationError.self) { try await stopped.value }
    }

    /// 省电和发热时逐字先等着，自己点的马上听
    @Test func heavyWorkWaitsForACoolPhoneUnlessAskedFor() async throws {
        var isStrained = true, waits = 0
        let wakeup = Wakeup { isStrained }
        try await wakeup.untilCalm(isAsked: true) { waits += 1 }
        #expect(waits == 0)
        var isDone = false
        let waiting = Task {
            try await wakeup.untilCalm(isAsked: false) { waits += 1 }
            isDone = true
        }
        try await Task.sleep(for: .milliseconds(100))
        #expect(waits == 1 && !isDone)
        isStrained = false
        NotificationCenter.default.post(name: ProcessInfo.thermalStateDidChangeNotification, object: nil)
        try await waiting.value
        try await wakeup.untilCalm(isAsked: false) { waits += 1 }
        #expect(waits == 1)
    }

    /// 等歌下完的时候手机开始省电，下完了也先不听；缓过来以后要用的东西再确认一遍
    @Test func heavyWorkLooksAtThePhoneAfterItsSoundIsReady() async throws {
        var isStrained = false, isReady = false, steps: [String] = []
        let wakeup = Wakeup { isStrained }
        let waiting = Task {
            try await wakeup.untilCalm(isAsked: false) {
                try await wakeup.until { isReady }
                steps.append("ready")
            } onWait: { steps.append("rest") }
            steps.append("work")
        }
        try await Task.sleep(for: .milliseconds(50))
        isStrained = true
        isReady = true
        wakeup.ring()
        try await Task.sleep(for: .milliseconds(100))
        #expect(steps == ["ready", "rest"])
        isStrained = false
        wakeup.ring()
        try await waiting.value
        #expect(steps == ["ready", "rest", "ready", "work"])
    }

    /// 一首在线播放的歌收全时说一声，等着分析的不用隔一会儿来看
    @Test func aSongThatArrivedWholeIsAnnouncedOnce() throws {
        let count = Mutex(0), cache = StreamCache(directory: scratch.folder.appending(path: "cache"), limitBytes: 1 << 20) { count.withLock { $0 += 1 } }
        try cache.queue.sync {
            let entry = cache.acquire(StreamSource(key: "song", url: URL(filePath: "/song.mp3"), fileExtension: "mp3"))
            entry.describe(length: 300, mimeType: nil)
            try entry.write(Data(count: 100), at: 0)
            try entry.prepareHead(length: 100)
            #expect(count.withLock { $0 } == 0)
            try entry.write(Data(count: 200), at: 100)
            try entry.write(Data(count: 200), at: 100)
            cache.release(entry)
        }
        #expect(count.withLock { $0 } == 1 && cache.completeFile(key: "song") != nil)
    }

    /// 有模组在听，暂停以后也不用一直来看有没有新的声音
    @Test func syncWaitsForWifiOnlyWhenAskedTo() {
        #expect(AppModel.syncPace(wifiOnly: true, hasWifi: false, savesPower: false) == .paused)
        #expect(AppModel.syncPace(wifiOnly: true, hasWifi: true, savesPower: false) == .full)
        #expect(AppModel.syncPace(wifiOnly: false, hasWifi: false, savesPower: false) == .full)
        #expect(AppModel.syncPace(wifiOnly: false, hasWifi: false, savesPower: true) == .sparing)
    }

    @Test func theEarRestsWhilePaused() {
        let app = AppModel.shared
        var isPlaying = false
        let folder = scratch.folder
        let core = MusicCore(
            config: CoreConfig(
                databasePath: folder.appending(path: "library.db").path, documentsPath: folder.path, downloadsPath: folder.path,
                syncPath: folder.path, syncCachePath: folder.path, deviceName: "test", mods: .app(support: folder)
            ),
            vault: KeychainVault()
        )
        let listening = SoundListening(ears: core.mods.ears, bridge: PlaybackBridge(cache: app.cache, controller: core.player)) { isPlaying }
        listening.set(true)
        #expect(!listening.isRunning)
        isPlaying = true
        listening.update()
        #expect(listening.isRunning)
        isPlaying = false
        listening.update()
        #expect(!listening.isRunning)
        isPlaying = true
        listening.set(false)
        #expect(!listening.isRunning)
    }
}
