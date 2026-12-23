import NeriCore
import Observation
import SwiftUI

/// 批量给在线歌曲补歌名、歌手、封面和歌词。在后台进行，关掉面板也不会停；存进曲库之前都要用户点头
@Observable
final class CompletionModel {
    struct Options: Equatable {
        /// 只处理哔哩哔哩的，还是全部在线歌曲
        var scope = SyncSongCompletionScope.bilibili
        var parts: Set<SyncSongCompletionPart> = [.names, .cover, .lyrics]
        /// 已经有的也重新找
        var redo = false
        var parallelism = 6

        init() {}

        init(_ options: SyncSongCompletionOptions) {
            (scope, parts, redo, parallelism) = (options.scope, options.parts, options.redo, Int(options.parallelism))
        }

        var shared: SyncSongCompletionOptions {
            .init(scope: scope, parts: parts, timeWords: false, redo: redo, parallelism: Int32(parallelism))
        }
    }

    @ObservationIgnored private let completer: SongCompleter
    @ObservationIgnored private var watching: NeriCore.Subscription?
    private(set) var state: CompletionState?
    var options = Options()
    /// 面板开着时结果就在眼前，不用再弹提示
    @ObservationIgnored var isShown = false

    init(core: MusicCore, onLyrics: @escaping @MainActor @Sendable (Set<String>) -> Void, onFinish: @escaping @MainActor @Sendable (Int, Int) -> Void) {
        completer = core.completion
        completer.attach { keys in
            MainActor.assumeIsolated { onLyrics(keys) }
        } onFinish: { [weak self] saved, failed in
            MainActor.assumeIsolated { if self?.isShown != true { onFinish(Int(truncating: saved), Int(truncating: failed)) } }
        }
        watching = completer.observe { [weak self] state in MainActor.assumeIsolated { self?.take(state) } }
    }

    var isRunning: Bool { state?.isBusy == true }

    /// 歌少时进进出出都滑动着换，几百首一起动会卡
    private func take(_ next: CompletionState?) {
        let isSmall = max(next?.rows.count ?? 0, state?.rows.count ?? 0) <= 150
        withAnimation(isSmall ? Motion.gentle : nil) { state = next }
    }

    func loadOptions() async {
        if let saved = try? await completer.options() { options = Options(saved) }
    }

    func sort(_ songs: [Song]) -> CompletionSongs { completer.sort(songs: songs) }

    /// 没有哔哩哔哩的歌时不用选处理哪些
    func fit(_ songs: CompletionSongs) { options = Options(songs.fitting(options: options.shared)) }

    func start(_ songs: CompletionSongs) { _ = completer.start(songs: songs, options: options.shared) }
    func show(_ filter: SyncSongCompletionFilter) { completer.show(filter: filter) }
    func setParallelism(_ count: Int) { completer.setParallelism(songs: Int32(count)) }
    func select(_ row: CompletionRow, _ isOn: Bool) { completer.select(key: row.key, isOn: isOn) }
    func select(_ row: CompletionRow, _ part: SyncSongCompletionPart, _ isOn: Bool) { completer.select(key: row.key, part: part, isOn: isOn) }
    func selectAll(_ isOn: Bool) { completer.selectAll(isOn: isOn) }
    func chooseTrack(_ index: Int, for row: CompletionRow) { completer.chooseTrack(key: row.key, index: Int32(index)) }
    func chooseLyric(_ index: Int, for row: CompletionRow) { completer.chooseLyric(key: row.key, index: Int32(index)) }
    func save() { _ = completer.save() }
    func retry() { _ = completer.retryFailed() }
    func stop() { completer.stop() }
    func close() { completer.dismiss() }
}
