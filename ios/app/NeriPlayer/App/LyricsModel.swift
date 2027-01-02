import NeriCore
import Observation
import SwiftUI

/// 正在播放的歌的歌词。歌词页、封面页和锁屏用的是同一份，谁要用谁来催，没人看就不去取
@Observable
final class LyricsModel {
    private(set) var state = Loadable<Lyrics>.loading
    private(set) var rows: [LyricRow] = []
    /// 用户单独给这首歌调的提前量
    private(set) var songOffsetMs: Int64 = 0

    /// 换句时告诉灵动岛，参数是这一句和下一句
    @ObservationIgnored var onLine: ((LyricRow?, String?) -> Void)?
    @ObservationIgnored var onLoaded: (() -> Void)?
    /// 读到一份原来的歌词，按歌声对齐的那边接着处理
    @ObservationIgnored var onOriginal: ((Song, Lyrics) -> Void)?
    /// 用户自己拨了这首歌的提前量
    @ObservationIgnored var onOffsetMoved: (() -> Void)?

    /// 平台给的那份。换上听出来的时间以后还要能换回来
    @ObservationIgnored private var original: Lyrics?
    private(set) var isRetimed = false
    /// 每换一份内容加一，跟随的任务据此重新对一次
    private(set) var version = 0

    @ObservationIgnored private let core: MusicCore
    @ObservationIgnored private let local: LocalLibrary
    @ObservationIgnored private let player: PlayerModel
    @ObservationIgnored private let settings: AppSettings
    @ObservationIgnored private var loadedKey: String?
    /// 上一次是用什么歌名和歌手去找的
    @ObservationIgnored private var askedName: [String] = []
    @ObservationIgnored private var loading: Task<Void, Never>?
    @ObservationIgnored private var systemTask: Task<Void, Never>?
    @ObservationIgnored private var saving: Task<Void, Never>?
    @ObservationIgnored private var savingKey: String?
    /// 有模组想知道正在唱哪一行。没人看歌词时也要为它读
    @ObservationIgnored var tellsMods = false { didSet { if tellsMods { need(); tellMods() } } }

    init(core: MusicCore, player: PlayerModel, settings: AppSettings, local: LocalLibrary) {
        self.core = core
        self.local = local
        self.player = player
        self.settings = settings
        core.lyrics.setPreferences(preferences: settings.lyrics.preferences)
        player.trackObservers.append { [weak self] in
            self?.updateSystemPlayer()
            self?.searchAgainIfRenamed()
            if self?.tellsMods == true { self?.need() }
        }
        player.onPausedJump = { [weak self] in self?.updateSystemPlayer() }
    }

    /// 来源默认的加上单独给这首歌调的，正数提前
    var offsetMs: Int64 { settings.lyrics.offset(state.value?.source) + songOffsetMs }
    var positionMs: Int64 { player.positionMs + offsetMs }

    // MARK: 读取

    func need() {
        if player.song?.key != loadedKey { reload() }
    }

    /// 正在放的这首的歌词已经在手上。没人看歌词时换了歌，留着的还是上一首的
    var hasCurrent: Bool { player.song?.key == loadedKey && state.value?.lines.isEmpty == false }

    func reload() { load(isRecheck: false) }

    /// `isRecheck` 时读到的和手上的一样，或者这次没读成，就什么都不动
    private func load(isRecheck: Bool) {
        loading?.cancel()
        let song = player.song
        // 同一首歌改了歌词时，新的到之前留着旧的
        if song?.key != loadedKey {
            state = .loading
            rows = []
            songOffsetMs = 0
            original = nil
            isRetimed = false
            core.mods.lines.clear()
        }
        loadedKey = song?.key
        guard let song else { return }
        askedName = [song.title, song.artist]
        loading = Task {
            do {
                let lyrics = try await local.withLyrics(of: song) { $0.lines.isEmpty && !$0.isEdited } load: { try await core.lyrics.load(song: song, embedded: $0) }
                guard !Task.isCancelled, !isRecheck || lyrics != original else { return }
                songOffsetMs = lyrics.offsetMs
                original = lyrics
                display(lyrics, isRetimed: false)
                onOriginal?(song, lyrics)
                searchAgainIfRenamed()
            } catch {
                guard !Task.isCancelled, !error.isCancellation, !isRecheck else { return }
                withAnimation(Motion.gentle) { state = .failed(error.kind) }
                onLoaded?()
            }
        }
    }

    /// 视频标题搜不到歌词，模组或用户把歌名改对以后再找一次
    private func searchAgainIfRenamed() {
        guard let song = player.song, song.key == loadedKey, askedName != [song.title, song.artist], state.value?.lines.isEmpty == true else { return }
        reload()
    }

    /// 局域网里房主的歌词到了或者撤走了，或者改歌词的模组换了，看着歌词的人换成新的
    func contentChanged() { if loadedKey != nil { reload() } }

    /// 断网时没读到的、只读到一部分的，联网以后再读一次。已经找全的由缓存直接给，不会联网
    func networkReturned() {
        core.lyrics.networkReturned()
        guard loadedKey != nil, loadedKey == player.song?.key else { return }
        load(isRecheck: state.value.map { !$0.lines.isEmpty || $0.isEdited } ?? false)
    }

    private func tellMods() {
        guard tellsMods, let lyrics = state.value, let song = player.song, song.key == loadedKey else { return }
        core.mods.lines.show(song: song, lyrics: lyrics, offsetMs: offsetMs)
    }

    /// 设置里改了来源默认的提前量
    func offsetsChanged() { tellMods() }

    /// 换上按歌声定的时间
    func show(_ retimed: Lyrics) { display(retimed, isRetimed: true) }

    func showOriginal() {
        if isRetimed, let original { display(original, isRetimed: false) }
    }

    private func display(_ lyrics: Lyrics, isRetimed: Bool) {
        self.isRetimed = isRetimed
        rows = LyricRow.make(lyrics)
        withAnimation(Motion.gentle) {
            state = .ready(lyrics)
            // 要和上面一起变：先变的话，跟随的任务会抢在歌词就绪前跑完，之后再没人叫它
            version += 1
        }
        tellMods()
        updateSystemPlayer()
        onLoaded?()
    }

    /// 设置里换了来源以后重新找
    func preferencesChanged() {
        core.lyrics.setPreferences(preferences: settings.lyrics.preferences)
        if loadedKey != nil { reload() }
    }

    /// 界面立刻跟着动，停手以后才写进曲库
    func setSongOffset(_ ms: Int64, byHand: Bool = true) {
        guard ms != songOffsetMs, let song = player.song else { return }
        songOffsetMs = ms
        if byHand { onOffsetMoved?() }
        // 刚调完就切了歌时，上一首的还没写进去，不能一起取消
        if savingKey == song.key { saving?.cancel() }
        savingKey = song.key
        saving = Task {
            try? await Task.sleep(for: .milliseconds(500))
            guard !Task.isCancelled else { return }
            try? await core.lyrics.setOffset(song: song, offsetMs: ms)
            tellMods()
            updateSystemPlayer()
            onLoaded?()
        }
    }

    // MARK: 跟随

    func row(at moment: Int64) -> Int? {
        var low = 0, high = rows.count
        while low < high {
            let middle = (low + high) / 2
            if rows[middle].startMs <= moment { low = middle + 1 } else { high = middle }
        }
        return low > 0 ? low - 1 : nil
    }

    /// 每到换句时告诉一次。直接睡到下一句开始，不做定时轮询
    func follow(lead: Int64 = 0, _ apply: (Int?) -> Void) async {
        guard state.value?.isSynced == true, !rows.isEmpty else { return }
        while !Task.isCancelled {
            let moment = positionMs + lead
            let index = row(at: moment)
            apply(index)
            guard player.isAdvancing else { return }
            let next = index.map { $0 + 1 } ?? 0
            let wait = next < rows.count ? Double(rows[next].startMs - moment) / Double(max(0.25, player.rate)) : 1000
            // 上限一秒：拖动进度后最多这么久就会重新对上
            try? await Task.sleep(for: .milliseconds(min(1000, max(16, wait))))
        }
    }

    /// 界面上跟随的任务用它当标识，任何一项变了就重新对一次
    var followKey: some Hashable {
        FollowKey(song: loadedKey, version: version, advancing: player.isAdvancing, rate: player.rate, seeks: player.seeks, offset: offsetMs)
    }

    private struct FollowKey: Hashable { var song: String?; var version: Int; var advancing: Bool; var rate: Float; var seeks: Int32; var offset: Int64 }

    // MARK: 锁屏

    func updateSystemPlayer() {
        systemTask?.cancel()
        let replacesTitle = settings.lyrics.showsInSystemPlayer
        if !replacesTitle { player.lyric = nil }
        guard replacesTitle || settings.lyrics.showsLiveActivity else { return }
        // 停着的时候不去取歌词。已经有的照样对一次，不然拖了进度、换了歌还留着原来那句
        if player.isAdvancing { need() }
        guard loadedKey == player.song?.key, state.value?.isSynced == true else {
            player.lyric = nil
            onLine?(nil, nil)
            return
        }
        systemTask = Task {
            await follow { index in
                let row = index.flatMap { rows[$0].isInterlude ? nil : rows[$0] }
                if replacesTitle, player.lyric != row?.text { player.lyric = row?.text }
                let next = rows[((index ?? -1) + 1)...].first { !$0.isInterlude }
                onLine?(row, next?.text)
            }
        }
    }
}

/// 展示用的一行：一句歌词，或者一段超过五秒的间奏
struct LyricRow: Identifiable {
    struct Word {
        var text: String
        var start: Double
        var end: Double
        /// 拖长音时才有
        var held: HeldWord?
    }

    let id: Int
    let text: String
    let translation: String?
    let romanized: String?
    let words: [Word]
    let startMs: Int64
    let endMs: Int64
    var isInterlude = false

    static func make(_ lyrics: Lyrics) -> [LyricRow] {
        var rows: [LyricRow] = []
        var previousEnd: Int64 = 0
        for line in lyrics.lines {
            let start = line.startMs
            if lyrics.isSynced, start - previousEnd >= 5_000 {
                rows.append(LyricRow(id: rows.count, text: "", translation: nil, romanized: nil, words: [], startMs: previousEnd, endMs: start, isInterlude: true))
            }
            var words = line.words.map { Word(text: $0.text, start: Double($0.startMs), end: Double($0.endMs)) }
            for (index, held) in HeldWord.find(in: words).enumerated() { words[index].held = held }
            rows.append(LyricRow(id: rows.count, text: line.text, translation: line.translation, romanized: line.romanized, words: words, startMs: start, endMs: line.endMs))
            // 没有逐字时间时，结束时间往往就是下一句开头，不能拿来判断间奏
            previousEnd = max(previousEnd, words.last.map { Int64($0.end) } ?? line.endMs)
        }
        return rows
    }
}
