import Foundation
import Observation
import SwiftUI

/// 卡拉 OK 的偏好。开关本身不保存，免得下次打开应用时人声莫名没了
struct VocalSettings: Codable, Equatable {
    static let range: ClosedRange<Float> = 0...1.5

    var vocal: Float = 0
    var accompaniment: Float = 1
    /// 算好的人声留着，重播同一首时直接用
    var keeps = true
    /// 已经知道长按按钮能调响度
    var hintSeen = false

    /// 两路都是原来的响度，和原曲一样，不用分离
    var isOriginal: Bool { vocal == 1 && accompaniment == 1 }
}

enum VocalPreset: CaseIterable, Identifiable {
    case accompaniment, guide, vocals, original
    var id: Self { self }

    var levels: (vocal: Float, accompaniment: Float) {
        switch self {
        case .accompaniment: (0, 1)
        case .guide: (0.3, 1)
        case .vocals: (1, 0)
        case .original: (1, 1)
        }
    }

    var title: LocalizedStringKey {
        switch self {
        case .accompaniment: "纯伴奏"
        case .guide: "跟唱"
        case .vocals: "只听人声"
        case .original: "原曲"
        }
    }
}

/// 卡拉 OK：把人声和伴奏分开，各调各的响度。全部在本机算
@Observable
final class VocalModel {
    let installer: ModelInstaller<VocalWorker.Model>
    private(set) var report = VocalWorker.Report()
    private(set) var isOn = false
    @ObservationIgnored private let store: AppSettings
    @ObservationIgnored private let bridge: PlaybackBridge
    @ObservationIgnored private var worker: VocalWorker!
    private nonisolated static let folder = URL.cachesDirectory.appending(path: "vocals", directoryHint: .isDirectory)

    init(settings: AppSettings, bridge: PlaybackBridge) {
        store = settings
        self.bridge = bridge
        installer = .vocal()
        worker = VocalWorker(folder: Self.folder) { [weak self] report in DispatchQueue.main.async { self?.received(report) } }
        bridge.attach(vocals: worker)
        installer.onChange = { [weak self] in self?.installChanged() }
        apply()
    }

    var settings: VocalSettings {
        get { store.vocals }
        set {
            guard newValue != store.vocals else { return }
            store.vocals = newValue
            apply()
        }
    }

    /// 设置从别处改了
    func reload() { apply() }

    /// 返回假表示还没有模型，要先去下载
    @discardableResult
    func toggle() -> Bool {
        guard installer.model != nil else { return false }
        isOn.toggle()
        apply()
        return true
    }

    func set(isOn: Bool) { if isOn != self.isOn { toggle() } }

    func choose(_ preset: VocalPreset) { (settings.vocal, settings.accompaniment) = preset.levels }

    var preset: VocalPreset? { VocalPreset.allCases.first { $0.levels == (settings.vocal, settings.accompaniment) } }

    var isBlocked: Bool { if case .blocked = report.phase { true } else { false } }

    func sceneChanged(_ phase: ScenePhase) { worker.set(isForeground: phase != .background) }

    func resultBytes() async -> Int64 {
        let folder = Self.folder
        return await Task.detached(priority: .utility) { VocalStore.usedBytes(in: folder) }.value
    }

    /// 正在放的那首还在用，文件拿掉以后它照样能放完
    func clearResults() async {
        let folder = Self.folder
        await Task.detached(priority: .utility) { VocalStore.trim(folder, to: 0, keeping: []) }.value
    }

    private func installChanged() {
        if installer.model == nil { isOn = false }
        apply()
    }

    private func received(_ next: VocalWorker.Report) {
        let couldWait = report.phase.allowsWaiting
        withAnimation(Motion.gentle) { report = next }
        if report.phase.allowsWaiting != couldWait { applyGains() }
    }

    private func apply() {
        let settings = settings
        if !settings.keeps { Task { await clearResults() } }
        worker.set(isOn: isOn && !settings.isOriginal, model: installer.model, keeps: settings.keeps)
        applyGains()
    }

    private func applyGains() {
        let settings = settings, isOn = isOn && installer.model != nil
        bridge.apply(vocals: .init(enabled: isOn, vocal: settings.vocal, accompaniment: settings.accompaniment), waits: isOn && !settings.isOriginal && report.phase.allowsWaiting)
    }
}
