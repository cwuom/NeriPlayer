import AVFoundation
import NeriCore
import Observation
import SwiftUI

/// 听歌识曲在界面侧的状态。怎么听、怎么认、怎么排序都在核心里
@Observable
final class RecognitionModel {
    /// 从哪里听。苹果不让应用录别的应用的声音，所以比安卓少一种
    enum Source: Hashable, CaseIterable { case microphone, file }

    private(set) var state: HearingState
    private(set) var source = Source.microphone
    /// 听出来的那首歌封面的颜色
    private(set) var accent: Color?

    @ObservationIgnored private let core: SongRecognition
    @ObservationIgnored private let ear: SongEar
    @ObservationIgnored private var subscription: NeriCore.Subscription?
    /// 问权限时离开了页面，回答以后就不听了
    @ObservationIgnored private var isShown = false

    var ring: HearingRing { core.ring }
    var best: SongGuess? { state.songs.first }

    init(core: SongRecognition, bridge: PlaybackBridge) {
        (self.core, ear) = (core, SongEar(bridge: bridge))
        state = core.current
        core.attach(device: ear)
        subscription = core.observe { [weak self] state in MainActor.assumeIsolated { self?.changed(state) } }
    }

    private func changed(_ next: HearingState) {
        let before = best?.song.coverUrl
        state = next
        guard best?.song.coverUrl != before else { return }
        guard let cover = best?.song.coverUrl else { return withAnimation(Motion.gentle) { accent = nil } }
        Task {
            guard let image = await ImagePipeline.shared.image(cover, pixels: 160), let found = await Self.accent(of: image), best?.song.coverUrl == cover else { return }
            withAnimation(Motion.gentle) { accent = found }
        }
    }

    @concurrent
    private nonisolated static func accent(of image: UIImage) async -> Color? { image.cgImage.flatMap { ColorCut($0) }.map(CoverAccent.color) }

    // MARK: 听

    func appeared() { isShown = true }

    /// 看不到页面了就不听了，也不留着麦克风；已经在等的答复回来还能看到
    func disappeared() {
        isShown = false
        core.stopHearing()
        // 没听出来的提示看过就行，下次打开不用再看到
        if state.trouble != nil { core.clear() }
    }

    func listen() {
        Task {
            guard await AVAudioApplication.requestRecordPermission() else { return core.reportNoPermission() }
            if isShown { core.listen() }
        }
    }

    func read(_ url: URL) {
        ear.picked = url
        core.readFile(path: url.path)
    }

    func stop() { core.stop() }

    /// 页面被盖住，或者应用到了后台：麦克风要关掉，已经在等答复的让它等完
    func covered() { core.stopHearing() }

    func choose(_ next: Source) {
        guard next != source, !state.isRunning else { return }
        source = next
        core.clear()
    }

    // MARK: 用听出来的歌

    /// 要放、要收藏之前先记下正经的歌名和封面，B 站视频的标题往往很乱
    func adopt(_ heard: SongGuess) async throws -> Song { try await core.adopt(heard: heard) }
}
