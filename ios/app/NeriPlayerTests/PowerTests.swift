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
}
