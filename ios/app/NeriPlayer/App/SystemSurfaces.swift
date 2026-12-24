import ActivityKit
import NeriCore
import UIKit
import WidgetKit

/// 应用外面看得到的地方：桌面和锁屏的小组件、控制中心的开关、灵动岛歌词。
///
/// 状态变了才写一次文件并通知系统，平时什么都不做
final class SystemSurfaces {
    private unowned let app: AppModel
    private var writing: Task<Void, Never>?
    private var shown: NowPlayingSnapshot?
    private var coverKey: String?
    private var coverCount = 0
    private var activityId: String?
    /// 一次只发一条更新，免得后面的先到
    private var activityTask: Task<Void, Never>?
    private var activityState: LyricActivityAttributes.ContentState?
    private var line: LyricRow?
    private var nextLine: String?
    /// 封面图换过了，暂停着也要让小组件重画
    private var hasNewCover = false
    /// 桌面上放了歌词小组件，才需要去取歌词
    private var hasLyricWidget = false

    init(app: AppModel) {
        self.app = app
        // 上次被系统结束时留下的，已经没人更新了
        send { await LyricActivities.endAll() }
        app.player.onStateChanged = { [weak self] in self?.changed() }
        app.player.onArtworkChanged = { [weak self] in self?.artworkChanged() }
        refreshWidgets()
        CFNotificationCenterAddObserver(CFNotificationCenterGetDarwinNotifyCenter(), nil, { _, _, _, _, _ in
            Task { @MainActor in AppModel.shared.surfaces?.refreshWidgets() }
        }, NowPlayingSnapshot.needsLyrics as CFString, nil, .deliverImmediately)
    }

    /// 回到前台时看一眼小组件有没有增减
    func refreshWidgets() {
        WidgetCenter.shared.getCurrentConfigurations { result in
            let hasLyrics = (try? result.get())?.contains { $0.kind == NowPlayingSnapshot.lyricWidgetKind } ?? false
            Task { @MainActor in
                guard self.hasLyricWidget != hasLyrics else { return }
                self.hasLyricWidget = hasLyrics
                self.changed()
            }
        }
    }

    /// 连着变的几下合成一次
    func changed() {
        updateActivity()
        guard writing == nil else { return }
        writing = Task {
            try? await Task.sleep(for: .milliseconds(200))
            writing = nil
            write()
        }
    }

    /// 小组件的按钮按下以后，系统会立刻重画，要赶在那之前写好
    func flush() {
        writing?.cancel()
        writing = nil
        write()
    }

    private func artworkChanged() {
        if let song = app.player.song, let artwork = app.player.artwork, let backdrop = NowPlayingSnapshot.backdrop {
            for (side, file) in [(320, NowPlayingSnapshot.cover), (108, NowPlayingSnapshot.smallCover)] {
                guard let file else { continue }
                try? Self.square(artwork, side: side).jpegData(compressionQuality: 0.85)?.write(to: file, options: .atomic)
            }
            try? UIImage(cgImage: app.player.backdrop.base).pngData()?.write(to: backdrop, options: .atomic)
            coverKey = song.key
            coverCount += 1
            hasNewCover = true
        } else { coverKey = nil }
        changed()
    }

    /// 视频封面是横的，裁成中间一块
    private static func square(_ image: UIImage, side: Int) -> UIImage {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        let length = CGFloat(side), scale = length / min(image.size.width, image.size.height)
        let size = CGSize(width: image.size.width * scale, height: image.size.height * scale)
        return UIGraphicsImageRenderer(size: CGSize(width: length, height: length), format: format).image { _ in
            image.draw(in: CGRect(x: (length - size.width) / 2, y: (length - size.height) / 2, width: size.width, height: size.height))
        }
    }

    private func write() {
        if hasLyricWidget { app.lyrics.need() }
        let next = snapshot()
        // 位置每一刻都在变，只看推算出来的对不对得上
        guard hasNewCover || next?.lasting != shown?.lasting || drifted(next) else { return }
        hasNewCover = false
        let toggled = next?.isPlaying != shown?.isPlaying
        shown = next
        NowPlayingSnapshot.save(next)
        WidgetCenter.shared.reloadAllTimelines()
        if toggled { ControlCenter.shared.reloadControls(ofKind: NowPlayingSnapshot.controlKind) }
    }

    private func snapshot() -> NowPlayingSnapshot? {
        let player = app.player
        guard let song = player.song else { return nil }
        return NowPlayingSnapshot(
            key: song.key, title: song.title, artist: song.artist, isPlaying: player.isPlaying, isMoving: player.isAdvancing, isFavorite: app.isFavorite(song),
            position: Double(player.positionMs) / 1000, duration: Double(player.durationMs) / 1000, rate: Double(player.rate), at: .now,
            hasCover: coverKey == song.key, next: player.upcoming.prefix(4).map { .init(title: $0.title, artist: $0.artist) }, lines: hasLyricWidget ? lines : nil
        )
    }

    private var lines: [NowPlayingSnapshot.Line]? {
        switch app.lyrics.state {
        case .loading: return nil
        case .failed: return []
        case .ready(let lyrics):
            guard lyrics.isSynced else { return [] }
            let offset = Double(app.lyrics.offsetMs), translates = app.settings.lyrics.showsTranslation
            return app.lyrics.rows.map { .init(start: (Double($0.startMs) - offset) / 1000, text: $0.isInterlude ? "" : $0.text, translation: translates ? $0.translation : nil) }
        }
    }

    /// 拖过进度或者卡过以后，小组件自己推算的会和实际差开
    private func drifted(_ next: NowPlayingSnapshot?) -> Bool {
        guard let next, let shown else { return false }
        let expected = shown.isMoving ? shown.position + next.at.timeIntervalSince(shown.at) * shown.rate : shown.position
        return abs(expected - next.position) > 1.5
    }

    // MARK: 灵动岛歌词

    func show(line: LyricRow?, next: String?) {
        self.line = line
        nextLine = next
        updateActivity()
    }

    func updateActivity() {
        guard app.settings.lyrics.showsLiveActivity, let song = app.player.song else { return endActivity() }
        let state = LyricActivityAttributes.ContentState(
            title: song.title, artist: song.artist, line: line?.text, translation: app.settings.lyrics.showsTranslation ? line?.translation : nil, next: nextLine,
            isPlaying: app.player.isPlaying, cover: coverCount
        )
        guard state != activityState else { return }
        if let activityId, LyricActivities.isRunning(activityId) {
            activityState = state
            send { await LyricActivities.update(activityId, state) }
        } else if app.player.isPlaying, UIApplication.shared.applicationState == .active, ActivityAuthorizationInfo().areActivitiesEnabled {
            // 系统只允许应用在前台时新开一个
            activityId = LyricActivities.start(state)
            activityState = activityId == nil ? nil : state
        }
    }

    func endActivity() {
        guard activityId != nil else { return }
        activityId = nil
        activityState = nil
        send { await LyricActivities.endAll() }
    }

    /// 应用马上就要退出：等它真的收掉，不然锁屏上会一直停着最后一句
    func endActivityBeforeExit() {
        guard activityId != nil else { return }
        activityId = nil
        let ended = DispatchSemaphore(value: 0)
        Task.detached {
            await LyricActivities.endAll()
            ended.signal()
        }
        _ = ended.wait(timeout: .now() + 2)
    }

    private func send(_ work: @escaping @Sendable () async -> Void) {
        let previous = activityTask
        activityTask = Task {
            await previous?.value
            await work()
        }
    }
}

/// 系统的活动对象不能跨线程传，只按编号找
nonisolated private enum LyricActivities {
    private typealias Item = Activity<LyricActivityAttributes>

    static func isRunning(_ id: String) -> Bool { Item.activities.contains { $0.id == id && ($0.activityState == .active || $0.activityState == .stale) } }

    static func start(_ state: LyricActivityAttributes.ContentState) -> String? {
        try? Item.request(attributes: LyricActivityAttributes(), content: ActivityContent(state: state, staleDate: nil)).id
    }

    @concurrent
    static func update(_ id: String, _ state: LyricActivityAttributes.ContentState) async {
        for item in Item.activities where item.id == id { await item.update(ActivityContent(state: state, staleDate: nil)) }
    }

    @concurrent
    static func endAll() async {
        for item in Item.activities { await item.end(nil, dismissalPolicy: .immediate) }
    }
}

private extension NowPlayingSnapshot {
    /// 去掉每一刻都在变的时间和位置，剩下的不同才算真的变了
    var lasting: NowPlayingSnapshot {
        var copy = self
        copy.at = .distantPast
        copy.position = 0
        return copy
    }
}
