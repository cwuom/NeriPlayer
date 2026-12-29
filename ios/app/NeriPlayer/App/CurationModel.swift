import NeriCore
import Observation
import SwiftUI

/// 批量补歌词和封面。在后台进行，关掉面板也不会停
@Observable
final class CurationModel {
    struct Options: Equatable {
        var lyrics = SyncLocalCurationLyricMode.fillMissing
        var covers = SyncLocalCurationCoverMode.fillMissing
        var size = SyncEmbeddedCoverSizePreset.standard
        var usesFolderCover = true
        var usesOnlineCover = true
        var searching = 10
        var writing = 10

        init() {}

        init(_ options: SyncLocalCurationOptions) {
            (lyrics, covers, size) = (options.lyricMode, options.coverMode, options.coverSize)
            (usesFolderCover, usesOnlineCover) = (options.useFolderCover, options.useOnlineCover)
            (searching, writing) = (Int(options.searchParallelism), Int(options.writeParallelism))
        }

        var shared: SyncLocalCurationOptions {
            .init(lyricMode: lyrics, coverMode: covers, coverSize: size, useFolderCover: usesFolderCover, useOnlineCover: usesOnlineCover,
                  searchParallelism: Int32(searching), writeParallelism: Int32(writing))
        }

        var hasWork: Bool { shared.hasWork }
        /// 选了要补封面，却一个来源都不给
        var isUseful: Bool { hasWork && (covers == .skip || usesFolderCover || usesOnlineCover) }
    }

    @ObservationIgnored private let core: MusicCore
    @ObservationIgnored private let downloads: DownloadManager
    @ObservationIgnored private let runner: CurationRunner
    @ObservationIgnored private var watching: NeriCore.Subscription?
    private(set) var state: CurationState?
    private(set) var isStarting = false
    var options = Options()

    init(core: MusicCore, downloads: DownloadManager, onFinish: @escaping @MainActor @Sendable (Int, Int) -> Void) {
        (self.core, self.downloads) = (core, downloads)
        runner = CurationRunner(core: core, local: downloads.local, onFinish: onFinish)
        core.curation.attach(files: runner)
        watching = core.curation.observe { [weak self] state in MainActor.assumeIsolated { self?.state = state } }
    }

    var isRunning: Bool { state.map { $0.stage == .analyzing || $0.stage == .applying } ?? false }

    func loadOptions() async {
        if let saved = try? await core.curation.options() { options = Options(saved) }
    }

    func start(_ songs: [Song]) {
        guard !isStarting, !isRunning else { return }
        isStarting = true
        Task {
            defer { isStarting = false }
            let files = await downloads.files(of: songs)
            runner.use(files)
            _ = core.curation.start(songs: songs.filter { files[$0.key] != nil }, options: options.shared)
        }
    }

    func setLyric(_ row: CurationRow, _ isOn: Bool) { core.curation.setWritesLyric(key: row.key, isOn: isOn) }
    func setCover(_ row: CurationRow, _ isOn: Bool) { core.curation.setWritesCover(key: row.key, isOn: isOn) }
    func choose(_ index: Int, for row: CurationRow) { core.curation.choose(key: row.key, alternative: Int32(index)) }
    func selectAll(_ isOn: Bool) { core.curation.selectAll(isOn: isOn) }
    func apply() { _ = core.curation.apply() }
    func retry() { _ = core.curation.retryFailed() }
    func stop() { core.curation.stop() }
    func close() { core.curation.dismiss() }
}
