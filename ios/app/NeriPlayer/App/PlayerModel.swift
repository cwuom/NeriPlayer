import NeriCore
import Observation
import UIKit

/// 播放状态在界面侧的镜像。每个字段只在真的变了时才赋值，界面就只重画用到它的那一小块
@Observable
final class PlayerModel {
    private(set) var song: Song?
    private(set) var queue: [Song] = [] { didSet { knownRows = nil } }
    /// 队列页用的行。标识先取好，免得每画一次都向曲库那边把上千首问一遍
    var queueRows: [QueueRow] {
        let songs = queue
        if let knownRows { return knownRows }
        let rows = songs.enumerated().map { QueueRow(id: $1.key, index: $0, song: $1) }
        knownRows = rows
        return rows
    }
    @ObservationIgnored private var knownRows: [QueueRow]?
    private(set) var queueIndex = -1
    /// 要跳过的歌变过几次。队列没变，前后是哪几首也可能变了
    private(set) var filterChanges: Int32 = 0
    /// 队列是从哪张本地歌单放起来的，0 表示不是
    private(set) var queuePlaylist: Int64 = 0
    /// 队列是从平台上哪一页放起来的
    private(set) var queueSource: CollectionRef?
    private(set) var isPlaying = false
    private(set) var isBuffering = false
    private(set) var failure: ErrorKind?
    private(set) var durationMs: Int64 = 0
    private(set) var repeatMode = RepeatMode.off
    private(set) var isShuffled = false
    private(set) var isHeartbeat = false
    /// 心动模式补进队列的歌
    private(set) var recommended: Set<String> = []
    private(set) var rate: Float = 1
    /// 每跳转一次变一下。暂停时进度条不会自己动，靠它重画
    private(set) var seeks: Int32 = 0
    private(set) var isPreview = false
    /// 一起听里自己放不了，在等房主把播放地址发过来
    private(set) var awaitsHost = false
    private(set) var quality: AudioQuality?
    private(set) var bitrateKbps = 0
    /// 解码器读到的实际格式，刚换歌时还没有
    var details: AudioDetails?
    private(set) var sleepAt: Date?
    private(set) var sleepsAtTrackEnd = false
    private(set) var sleepsAtQueueEnd = false
    private(set) var sleepFinishesSong = false
    /// 原平台放不了时，声音实际来自哪里
    private(set) var replacement: Platform?
    /// 声音真的在走，歌词和进度条据此决定要不要逐帧刷新
    private(set) var isAdvancing = false

    /// 正在播放的歌的高潮和情绪，还没有结论时为空
    var insight: SongInsight?

    private(set) var artwork: UIImage?
    private(set) var backdrop = Backdrop.neutral
    /// 每次换歌加一；同一首歌重放也会变，动画按它触发
    private(set) var songChanges = 0

    @ObservationIgnored let controller: PlayerController
    @ObservationIgnored private var subscription: NeriCore.Subscription?
    @ObservationIgnored private var artworkTask: Task<Void, Never>?
    @ObservationIgnored private let nowPlaying: NowPlayingCenter
    @ObservationIgnored var onSkipped: ((Song, ErrorKind) -> Void)?
    /// 这首放不出来，停在原地了
    @ObservationIgnored var onFailed: ((Song, ErrorKind) -> Void)?
    /// 说过原因的那首。没有网时每隔一会儿自己会再试，不能每次都弹
    @ObservationIgnored private var toldFailure: String?
    @ObservationIgnored var onSegmentSkipped: (() -> Void)?
    /// 要放的歌模组都说放不了，参数是它写的原因
    @ObservationIgnored var onRefused: ((String) -> Void)?
    @ObservationIgnored var onStateChanged: (() -> Void)?
    /// 封面和它的颜色都备好了
    @ObservationIgnored var onArtworkChanged: (() -> Void)?
    @ObservationIgnored private var skippedSegments: Int32 = 0
    /// 换歌、改了歌名、开始出声、时长确定时调用
    @ObservationIgnored var trackObservers: [() -> Void] = []
    /// 停着的时候拖了进度
    @ObservationIgnored var onPausedJump: (() -> Void)?
    /// 锁屏上代替歌名显示的歌词
    @ObservationIgnored var lyric: String? { didSet { nowPlaying.update(controller.current, artwork: artwork, lyric: lyric) } }

    /// 锁屏和控制中心上由模组写的字
    @ObservationIgnored var ownText: ModShownText? {
        didSet {
            nowPlaying.own = ownText
            nowPlaying.update(controller.current, artwork: artwork, lyric: lyric)
        }
    }

    /// 锁屏、控制中心和灵动岛上的收藏键
    @ObservationIgnored var outsideHeart: OutsideHeart? { didSet { nowPlaying.heart = outsideHeart } }

    /// 红心变了，外面的那颗也要跟着变
    func heartsChanged() { nowPlaying.refreshHeart() }

    init(controller: PlayerController) {
        self.controller = controller
        nowPlaying = NowPlayingCenter(controller: controller)
        subscription = controller.observe { [weak self] state in
            MainActor.assumeIsolated { self?.apply(state) }
        }
    }

    var positionMs: Int64 { controller.positionMs() }
    var hasSong: Bool { song != nil }
    var hasSleepTimer: Bool { sleepAt != nil || sleepsAtTrackEnd || sleepsAtQueueEnd }

    /// 队列里接着会放的几首，要跳过的不算
    func upcoming(_ count: Int) -> [Song] { controller.songsAhead(limit: Int32(count)) }

    func isCurrent(_ other: Song) -> Bool { song?.key == other.key }

    /// 用户最后一次选的是第几次，不管是在界面、锁屏还是小组件上选的。要先联网取歌的，取回来时看看有没有变
    var latestChoice: Int32 { controller.intent }

    @discardableResult
    func choose() -> Int32 { controller.choose() }

    /// 先去取歌，取回来再放。等的时候点了别的、切了歌、清空了队列、按了暂停或者拔了耳机，就不放了，返回 false
    @discardableResult
    func play(isShuffled: Bool = false, playlist: Int64 = 0, _ fetch: () async throws -> [Song]) async rethrows -> Bool {
        let choice = choose(), songs = try await fetch()
        guard choice == latestChoice else { return false }
        if isShuffled { shuffle(songs, playlist: playlist) } else { play(songs, playlist: playlist) }
        return true
    }

    /// 从应用外面按下的，执行时一共让 `latestChoice` 变了多少
    @ObservationIgnored private var obeyed: Int32 = 0

    @ObservationIgnored private var recalling: Task<Void, Never>?

    /// 等启动完，上次的列表当时没读出来的话再读一次。等的时候点了别的、按了暂停或者拔了耳机，返回 false。
    /// 连按几下时排着队等，不然先按播放再按暂停，可能暂停先做完，过一会儿又响起来
    func recallQueue(after start: @escaping () async -> Void) async -> Bool {
        let choice = latestChoice - obeyed, earlier = recalling, controller = controller
        let wait = Task {
            await earlier?.value
            await start()
            if controller.hasUnreadSession { try? await controller.restoreSession() }
        }
        recalling = wait
        await wait.value
        return choice == latestChoice - obeyed
    }

    /// 照应用外面按下的去做。冷启动时连按几下会排着队，前一下不能让后一下过时
    func obey(_ change: () -> Void) {
        let before = latestChoice
        change()
        obeyed += latestChoice - before
    }

    /// 点了哪一首就写上 `index`，它一定从那一首开始。不写是播放整个列表，会避开不喜欢的
    /// `playlist` 是歌所在的本地歌单，只用来给歌单计播放次数
    /// `source` 是平台上的歌单或专辑，队列里点一下能回到那一页
    func play(_ songs: [Song], at index: Int? = nil, playlist: Int64 = 0, from source: CollectionRef? = nil, startMs: Int64 = 0) {
        choose()
        toldFailure = nil
        if let reason = songs.refusal { return onRefused?(reason) ?? () }
        controller.play(songs: songs, startIndex: Int32(index ?? -1), shuffle: false, playlistId: playlist, source: source, positionMs: startMs)
    }

    func shuffle(_ songs: [Song], playlist: Int64 = 0, from source: CollectionRef? = nil) {
        choose()
        toldFailure = nil
        if let reason = songs.refusal { return onRefused?(reason) ?? () }
        controller.play(songs: songs, startIndex: -1, shuffle: true, playlistId: playlist, source: source, positionMs: 0)
    }

    /// 立刻放这一首，原来的队列留着
    func playNow(_ song: Song) {
        choose()
        toldFailure = nil
        if let reason = song.blockedReason { return onRefused?(reason) ?? () }
        controller.playNow(song: song)
    }

    /// 先准备好这一首，再立刻放它。等的时候点了别的、按了暂停或者拔了耳机，就不放了，返回 false
    @discardableResult
    func playNow(_ fetch: () async throws -> Song) async rethrows -> Bool {
        let choice = choose(), song = try await fetch()
        guard choice == latestChoice else { return false }
        playNow(song)
        return true
    }

    func togglePlay() {
        toldFailure = nil
        controller.togglePlay()
    }

    /// 说清楚是要放还是要停的，不看界面上显示的是什么：来电停着的时候按暂停，挂断以后就不该再响
    func set(isPlaying: Bool) {
        toldFailure = nil
        if !isPlaying { controller.pause() } else if !controller.current.wantsToPlay { controller.resume() }
    }

    func next() { controller.next() }
    func previous() { controller.previous() }

    func seek(to ms: Int64) {
        controller.seekTo(positionMs: ms)
    }

    private func apply(_ state: PlayerState) {
        let current = state.queue.current
        let before = (song?.key, song?.title, song?.artist, isAdvancing, durationMs)
        if song != current {
            let changed = song?.key != current?.key
            // 自己换了封面时歌还是那一首
            let hasNewCover = !changed && song?.coverUrl != current?.coverUrl
            song = current
            if hasNewCover { loadArtwork(for: current) }
            if changed {
                songChanges += 1
                insight = nil
                lyric = nil
                details = nil
                loadArtwork(for: current)
            }
        }
        // 队列对象没换就不用重新桥接整张列表
        if lastQueue !== state.queue {
            // 多数时候只是换到下一首，歌还是那些
            if lastQueue?.hasSameSongs(other: state.queue) != true { queue = state.queue.songs.map { $0 } }
            lastQueue = state.queue
            set(\.queueIndex, Int(state.queue.index))
            set(\.queuePlaylist, state.queue.playlistId)
            set(\.queueSource, state.queue.source)
            set(\.repeatMode, state.queue.repeat)
            set(\.isShuffled, state.queue.shuffled)
            set(\.isHeartbeat, state.queue.heartbeat)
            set(\.recommended, state.queue.recommended)
        }
        set(\.filterChanges, state.filterChanges)
        set(\.isPlaying, state.wantsToPlay)
        set(\.isBuffering, state.status == .loading || state.status == .buffering)
        set(\.isAdvancing, state.status == .playing)
        set(\.failure, state.error)
        set(\.awaitsHost, state.awaitsRoomStream)
        set(\.durationMs, state.durationMs)
        set(\.rate, state.rate)
        let hasJumped = seeks != state.seeks
        set(\.seeks, state.seeks)
        set(\.isPreview, state.stream?.isPreview ?? false)
        set(\.quality, state.stream?.quality)
        set(\.bitrateKbps, Int(state.stream?.bitrateKbps ?? 0))
        set(\.sleepAt, state.sleepAtMs > 0 ? Date(timeIntervalSince1970: Double(state.sleepAtMs) / 1000) : nil)
        set(\.sleepsAtTrackEnd, state.sleepAtTrackEnd)
        set(\.sleepsAtQueueEnd, state.sleepAtQueueEnd)
        set(\.sleepFinishesSong, state.sleepFinishesSong)
        set(\.replacement, state.stream?.replacement)
        nowPlaying.update(state, artwork: artwork, lyric: lyric)
        if before != (song?.key, song?.title, song?.artist, isAdvancing, durationMs) { trackObservers.forEach { $0() } }
        if hasJumped, !isAdvancing { onPausedJump?() }
        onStateChanged?()
        if state.status == .playing { toldFailure = nil }
        if let failure = state.error, let current, toldFailure != current.key {
            toldFailure = current.key
            onFailed?(current, failure)
        }
        if state.skippedSegments > skippedSegments { onSegmentSkipped?() }
        skippedSegments = state.skippedSegments
        if let skipped = state.skippedSong, let reason = state.skippedReason {
            onSkipped?(skipped, reason)
            controller.consumeSkipNotice()
        }
    }

    @ObservationIgnored private var lastQueue: PlayQueue?

    private func set<Value: Equatable>(_ path: ReferenceWritableKeyPath<PlayerModel, Value>, _ value: Value) {
        if self[keyPath: path] != value { self[keyPath: path] = value }
    }

    private func loadArtwork(for song: Song?) {
        artworkTask?.cancel()
        guard let song, let reference = song.coverUrl else {
            artwork = nil
            backdrop = .neutral
            onArtworkChanged?()
            return
        }
        // 新封面到之前留着旧的，避免闪一下空白
        artworkTask = Task {
            let image = await ImagePipeline.shared.image(reference, pixels: 1080)
            guard !Task.isCancelled else { return }
            artwork = image
            nowPlaying.update(controller.current, artwork: image, lyric: lyric)
            let next = if let cover = image?.cgImage { await Backdrop.make(from: cover) } else { Backdrop.neutral }
            guard !Task.isCancelled else { return }
            backdrop = next
            onArtworkChanged?()
        }
    }
}

extension [Song] {
    /// 模组说一首都放不了时的原因，只要有一首能放就是空
    var refusal: String? { allSatisfy { $0.blockedReason != nil } ? first?.blockedReason : nil }
}

struct QueueRow: Identifiable {
    let id: String
    let index: Int
    let song: Song
}
