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
    private let snapshots = SnapshotWriter()
    private var coverKey: String?
    private var coverCount = 0
    private let covers = OutsideCovers()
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
        AppLog.app.notice("widgets read from the \(SharedFiles.place, privacy: .public)")
        // 上次被系统结束时留下的接着用：在灵动岛上按播放，系统会在后台把应用拉起来，那时不许新开一个
        if app.settings.lyrics.showsLiveActivity { activityId = LyricActivities.left() } else { send { await LyricActivities.endAll() } }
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
    func flush() async {
        writing?.cancel()
        writing = nil
        write()
        await snapshots.finish()
    }

    private func artworkChanged() {
        coverKey = nil
        guard SharedFiles.isUsable else { return changed() }
        let song = app.player.song
        covers.put(song == nil ? nil : app.player.artwork.map { ($0, app.player.backdrop.base) }) { [weak self] isKept in
            guard let self else { return }
            coverKey = isKept ? song?.key : nil
            coverCount += 1
            hasNewCover = true
            changed()
        }
    }

    private func write() {
        if hasLyricWidget { app.lyrics.need() }
        snapshots.put(snapshot(), isForced: hasNewCover)
        hasNewCover = false
    }

    func snapshot() -> NowPlayingSnapshot? {
        let player = app.player
        guard let song = player.song else { return nil }
        return NowPlayingSnapshot(
            key: song.key, title: song.title, artist: song.artist, isPlaying: player.isPlaying, isMoving: player.isAdvancing, isFavorite: app.isFavorite(song),
            canFavorite: !song.isBorrowed, position: Double(player.positionMs) / 1000, duration: Double(player.durationMs) / 1000, rate: Double(player.rate), at: .now,
            hasCover: coverKey == song.key, next: player.upcoming(4).map { .init(title: $0.title, artist: $0.artist) }, lines: hasLyricWidget ? lines : nil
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

    // MARK: 灵动岛歌词

    func show(line: LyricRow?, next: String?) {
        self.line = line
        nextLine = next
        updateActivity()
    }

    func updateActivity() {
        guard app.settings.lyrics.showsLiveActivity, app.startupFailure == nil else { return endActivity() }
        guard let song = app.player.song else {
            // 刚启动，上次的队列还没读出来，先不收
            if app.isReady { endActivity() }
            return
        }
        let state = activityState(of: song)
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

    func activityState(of song: Song) -> LyricActivityAttributes.ContentState {
        let player = app.player
        var clock = SongClock(position: Double(player.positionMs) / 1000, duration: Double(player.durationMs) / 1000, rate: Double(player.rate), at: .now, isMoving: player.isAdvancing)
        // 推算得出来的就不算变了，不然每次都要更新一遍
        if let shown = activityState?.clock, shown.agrees(with: clock) { clock = shown }
        return LyricActivityAttributes.ContentState(
            title: song.title, artist: song.artist, line: line?.text, translation: app.settings.lyrics.showsTranslation ? line?.translation : nil, next: nextLine,
            isPlaying: player.isPlaying, cover: coverCount, song: song.isBorrowed ? nil : song.key, isFavorite: app.isFavorite(song), clock: clock
        )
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

/// 把“正在播放”写给小组件和控制中心，写成了再叫系统重画
final class SnapshotWriter {
    /// 返回写成了没有
    typealias Save = @Sendable (NowPlayingSnapshot?) -> Bool
    typealias Redraw = @Sendable (_ changesControls: Bool) -> Void

    private let save: Save
    private let redraw: Redraw
    /// 写文件和通知系统都要等别的进程，换歌时界面正在动，不能占着主线程。排着队写，旧的不会盖掉新的
    private let files = DispatchQueue(label: "moe.ouom.neriplayer.widgets", qos: .userInitiated)
    /// 控制中心的按钮照着画的那一份是不是在放。没写进去的不算，只在上面那个队列里用
    nonisolated(unsafe) private var savedPlaying: Bool?
    private var shown: NowPlayingSnapshot?
    /// 上次没写进去，小组件看到的还是旧的，下次不管变没变都要再写
    private var isUnsaved = false
    /// 交出去写的第几份
    private var count = 0

    init(
        save: @escaping Save = { !SharedFiles.isUsable || NowPlayingSnapshot.save($0) },
        redraw: @escaping Redraw = { changesControls in
            WidgetCenter.shared.reloadAllTimelines()
            if changesControls { ControlCenter.shared.reloadControls(ofKind: NowPlayingSnapshot.controlKind) }
        }
    ) {
        (self.save, self.redraw) = (save, redraw)
    }

    /// 和上次的一样就不写
    func put(_ next: NowPlayingSnapshot?, isForced: Bool = false) {
        // 位置每一刻都在变，只看推算出来的对不对得上
        guard isForced || isUnsaved || next?.lasting != shown?.lasting || drifted(next) else { return }
        shown = next
        isUnsaved = false
        count += 1
        let save = save, redraw = redraw, turn = count
        files.async {
            // 没写进去的话重画出来还是旧的。后面又交了新的一份，成不成就看那一份
            guard save(next) else { return DispatchQueue.main.async { if self.count == turn { self.isUnsaved = true } } }
            let changesControls = self.savedPlaying != next?.isPlaying
            self.savedPlaying = next?.isPlaying
            redraw(changesControls)
        }
    }

    /// 等排着的都写完。一样的那份正在写时 `put` 会跳过，它要是没写进去，在这里再写一次
    func finish() async {
        await drained()
        if isUnsaved { put(shown) }
        // 等的这会儿别处也可能交来新的，不管有没有重写都再等一遍
        await drained()
    }

    /// 写得成不成是在主线程上记的，要等到那以后
    private func drained() async {
        await withCheckedContinuation { done in files.async { DispatchQueue.main.async { done.resume() } } }
    }

    /// 拖过进度或者卡过以后，小组件自己推算的会和实际差开
    private func drifted(_ next: NowPlayingSnapshot?) -> Bool {
        guard let next, let shown else { return false }
        return !shown.clock.agrees(with: next.clock)
    }
}

/// 应用外面用的三张封面图：小组件的大图和底，灵动岛的小图
final class OutsideCovers {
    typealias Picture = (artwork: UIImage, backdrop: CGImage)
    typealias Write = @Sendable (Data?, SharedFiles.Name) -> Bool

    private let write: Write
    /// 一次只写一首的，免得前一首的后写完
    private var writing: Task<Void, Never>?

    init(write: @escaping Write = { SharedFiles.write($0, to: $1) }) { self.write = write }

    /// 换成这一首的，没有封面就传空。写完告诉 `done` 现在有没有，中间又换了就不说
    func put(_ picture: Picture?, done: @escaping (Bool) -> Void) {
        let previous = writing, write = write
        previous?.cancel()
        writing = Task {
            await previous?.value
            guard !Task.isCancelled else { return }
            let isKept = await Self.save(picture, write)
            if !Task.isCancelled { done(isKept) }
        }
    }

    /// 三张要么都是这首歌的，要么都没有：没有封面或者有一张没写进去，就把上一首的删掉。
    /// 压图和写文件要好几毫秒，换歌时界面正在动，不能占着主线程
    @concurrent
    private nonisolated static func save(_ picture: Picture?, _ write: Write) async -> Bool {
        if let (artwork, backdrop) = picture {
            func keep(_ data: Data?, _ name: SharedFiles.Name) -> Bool { data != nil && write(data, name) }
            if keep(jpeg(artwork, side: 320), .cover), keep(jpeg(artwork, side: 108), .smallCover), keep(UIImage(cgImage: backdrop).pngData(), .backdrop) { return true }
        }
        for name in [SharedFiles.Name.cover, .smallCover, .backdrop] { _ = write(nil, name) }
        return false
    }

    /// 视频封面是横的，裁成中间一块
    private nonisolated static func jpeg(_ image: UIImage, side: Int) -> Data? {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        let length = CGFloat(side), scale = length / min(image.size.width, image.size.height)
        let size = CGSize(width: image.size.width * scale, height: image.size.height * scale)
        return UIGraphicsImageRenderer(size: CGSize(width: length, height: length), format: format).image { _ in
            image.draw(in: CGRect(x: (length - size.width) / 2, y: (length - size.height) / 2, width: size.width, height: size.height))
        }.jpegData(compressionQuality: 0.85)
    }
}

/// 系统的活动对象不能跨线程传，只按编号找
nonisolated private enum LyricActivities {
    private typealias Item = Activity<LyricActivityAttributes>

    static func isRunning(_ id: String) -> Bool { Item.activities.contains { $0.id == id && ($0.activityState == .active || $0.activityState == .stale) } }

    /// 上次留下来还开着的那一个
    static func left() -> String? { Item.activities.first { isRunning($0.id) }?.id }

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
