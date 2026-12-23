import NeriCore
import SwiftUI

/// 逐字对齐的开关、进展和模型，歌词设置页和播放页共用
struct WordAlignSection: View {
    /// 正在放的歌的进展只在播放页里说
    var showsProgress = false
    @Environment(AppModel.self) private var app
    @State private var confirmsRemoval = false

    var body: some View {
        @Bindable var settings = app.settings
        let aligner = app.aligner, installer = aligner.installer
        Section {
            Toggle(isOn: $settings.lyrics.alignsWords) {
                VStack(alignment: .leading, spacing: 3) {
                    Text("自动对齐逐字歌词")
                    Text(note).font(.footnote).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true).contentTransition(.opacity)
                }
            }
            .onChange(of: settings.lyrics.alignsWords) { aligner.settingChanged() }
            if case .listening(let part) = aligner.phase, showsProgress { ProgressView(value: part) }
            if settings.lyrics.alignsWords, !installer.isInstalled {
                ModelDownload(installer: installer, preparing: "正在准备模型，马上就好", tooSlow: "这台设备算不过来，用不了逐字对齐").padding(.vertical, 4)
            }
            if showsProgress, settings.lyrics.alignsWords, installer.isInstalled {
                if aligner.isCalibrated { Button("换回原来的", systemImage: "arrow.uturn.backward") { aligner.restore() } }
                if aligner.phase == .skipped(.hasWords) { Button("按歌声重新校准", systemImage: "waveform.badge.magnifyingglass") { aligner.recalibrate() } }
            }
            if !showsProgress, installer.isInstalled {
                LabeledContent("歌词对齐模型", value: installer.bytes.formatted(.byteCount(style: .file, spellsOutZero: false)))
                Button("删除模型", role: .destructive) { confirmsRemoval = true }
                    .confirmationDialog("删除歌词对齐模型？", isPresented: $confirmsRemoval, titleVisibility: .visible) {
                        Button("删除", role: .destructive) { installer.remove() }
                    } message: { Text("已经对好的歌词会一起清掉。") }
            }
        } header: { if !showsProgress { Text("逐字对齐") } } footer: {
            if !showsProgress { Text("全程在本机听，不出声也不上传。支持中文、粤语、英文和日文。模型按 CC BY-NC-SA 4.0 提供，只能用于非商业用途。") }
        }
    }

    private var note: LocalizedStringKey {
        let aligner = app.aligner
        guard aligner.isOn else { return "播放时在本机听歌，给没有逐字时间的歌词补上" }
        guard aligner.installer.isInstalled else { return "第一次要先下载模型" }
        guard showsProgress else { return "播放没有逐字时间的歌时自动处理" }
        return switch aligner.phase {
        case .idle: "播放没有逐字时间的歌时自动处理"
        case .waiting: "等歌曲加载好后开始"
        case .loading: "正在加载歌曲"
        case .listening(let part): "正在听这首歌 \(Int(part * 100))%"
        case .done(let lines, let total, false): "\(total) 行里有 \(lines) 行已对上"
        case .done(let lines, let total, true): "已按歌声校准，\(total) 行里换了 \(lines) 行"
        case .skipped(.noLyrics): "这首歌没有歌词"
        case .skipped(.hasWords): "这份歌词自带逐字时间"
        case .skipped(.language): "只支持中文、英文和日文歌词"
        case .skipped(.mismatch): "歌词和这首歌对不上，保持原样"
        case .skipped(.audio): "这首歌的音频读取失败，保持原样"
        }
    }
}

/// 听一遍，把整首歌词的提前量调到和歌声同步
struct CalibrateRow: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        let aligner = app.aligner
        if aligner.canCalibrate {
            Button { aligner.calibrate() } label: {
                HStack(spacing: 12) {
                    Image(systemName: aligner.sync == .synced ? "checkmark.circle.fill" : "waveform")
                        .contentTransition(.symbolEffect(.replace))
                        .frame(width: 24)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("自动校准").fontWeight(.medium)
                        Text(note).font(.footnote).foregroundStyle(.secondary).contentTransition(.opacity)
                    }
                    Spacer(minLength: 0)
                    if case .listening(let part) = aligner.sync { ProgressView(value: part).progressViewStyle(.circular).controlSize(.small) }
                }
                .contentShape(.rect)
            }
            .disabled(isBusy || !aligner.installer.isInstalled)
            .animation(Motion.gentle, value: aligner.sync)
        }
    }

    private var isBusy: Bool { if case .listening = app.aligner.sync { true } else { false } }

    private var note: LocalizedStringKey {
        guard app.aligner.installer.isInstalled else { return "要先下载听歌用的模型" }
        return switch app.aligner.sync {
        case .idle: "听一遍这首歌，让歌词和歌声同步"
        case .listening(let part): "正在听这首歌 \(Int(part * 100))%"
        case .synced: "已和歌声同步"
        case .uneven: "前后错开得不一样，一个偏移对不齐。可以用逐字对齐"
        case .mismatch: "歌词和这首歌对不上，没有改动"
        case .audio: "这首歌的音频读取失败，没有改动"
        }
    }
}
