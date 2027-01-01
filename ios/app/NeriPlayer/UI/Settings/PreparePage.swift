import NeriCore
import SwiftUI

/// 设置里的预处理：排着的、充电时自动做的，和空间音频
struct PreparePage: View {
    @Environment(AppModel.self) private var app
    @State private var bytes: Int64 = 0

    var body: some View {
        @Bindable var settings = app.settings
        let preparer = app.preparer
        Form {
            if !preparer.progress.isEmpty { Section { PrepareStatus() } }
            Section {
                Toggle("充电时自动预处理", isOn: $settings.preparing.isAutomatic)
                if preparer.automaticCount > 0 { Text("已自动算好 \(preparer.automaticCount) 首").foregroundStyle(.secondary) }
            } footer: { Text("充电并连接 Wi-Fi 时，自动算好最近听过的、收藏的和歌单里的歌。每天算一部分，不会一次做完。") }
            Section {
                SpatialSwitch()
                if settings.preparing.spreadsSound {
                    if !app.spatial.installer.isInstalled { SpatialModelDownload() }
                    LabeledContent("占用空间", value: bytes.formatted(.byteCount(style: .file, spellsOutZero: false)))
                }
            } footer: {
                VStack(alignment: .leading, spacing: 6) {
                    Text("戴耳机时让人声留在前面，其余的声音铺到四周。只对预处理过的歌有效，别的歌照常播放。不是每个人都觉得更好听，可以开关对比一下。")
                    Text("变调、卡拉 OK 和模组的音效开着时，放原来的声音。")
                }
            }
        }
        .animation(Motion.gentle, value: settings.preparing)
        .animation(Motion.gentle, value: preparer.progress.isEmpty)
        .navigationTitle("预处理")
        .navigationBarTitleDisplayMode(.inline)
        .task(id: preparer.progress.finished) {
            let store = app.spatial.store
            bytes = await Task.detached(priority: .utility) { store.usedBytes }.value
        }
    }
}

/// 空间音频的开关，预处理和音效里都有。拨动后正在放的歌立刻跟着变
struct SpatialSwitch: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        @Bindable var settings = app.settings
        Toggle("空间音频（实验）", isOn: $settings.preparing.spreadsSound)
            .onChange(of: settings.preparing.spreadsSound) { app.spatial.apply() }
        if settings.preparing.spreadsSound {
            if app.spatial.needsAnswer {
                @Bindable var spatial = app.spatial
                Toggle(isOn: $spatial.isHeadphones) {
                    VStack(alignment: .leading, spacing: 3) {
                        Text("现在连的是耳机")
                        Text("蓝牙音箱和车载音响不适合用，请不要打开。").font(.footnote).foregroundStyle(.secondary)
                    }
                }
            } else if !app.spatial.isPlayable {
                Label("接上耳机后才有效果。", systemImage: "headphones").font(.footnote).foregroundStyle(.secondary)
            } else if app.sound.remixesChannels {
                Label("开着单声道、左右声道互换或消除人声，所以现在不会铺开。", systemImage: "info.circle").font(.footnote).foregroundStyle(.secondary)
            }
        }
    }
}

/// 空间音频要先听出人声在哪
private struct SpatialModelDownload: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("需要先下载一个小模型，用来听出人声在哪里。").font(.footnote).foregroundStyle(.secondary)
            ModelDownload(installer: app.spatial.installer, preparing: "正在准备模型，马上就好", tooSlow: "这台设备算不过来，用不了人声分离")
        }
        .padding(.vertical, 4)
    }
}

/// 做到第几首、在等什么，和暂停、清空
private struct PrepareStatus: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        let preparer = app.preparer, progress = preparer.progress
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text(progress.isDone ? "预处理完成" : "正在预处理歌曲 \(progress.finished)/\(progress.total)").font(.headline).monospacedDigit().contentTransition(.numericText())
                Spacer()
                if progress.isDone { Image(systemName: "checkmark.circle.fill").foregroundStyle(.tint) }
            }
            if !progress.isDone { ProgressView(value: Double(progress.finished), total: Double(max(1, progress.total))) }
            if let hold = progress.hold { Text(text(hold)).font(.footnote).foregroundStyle(.secondary) } else if let title = progress.title {
                Text(verbatim: title).font(.footnote).foregroundStyle(.secondary).lineLimit(1)
            }
            if let times = preparer.lastTimes { PrepareTimesRow(times: times) }
            if progress.failed > 0 { Text("读不了：\(progress.failed) 首").font(.footnote).foregroundStyle(.orange) }
            HStack(spacing: 20) {
                if !progress.isDone {
                    Button(progress.isRunning ? "暂停" : "继续") { progress.isRunning ? preparer.pause() : preparer.resume() }
                }
                Button("清空名单", role: .destructive) { preparer.clear() }
            }
            .buttonStyle(.borderless)
            .font(.subheadline)
        }
        .padding(.vertical, 4)
        .animation(Motion.gentle, value: progress)
    }

    private func text(_ hold: SongPreparer.Hold) -> LocalizedStringKey {
        switch hold {
        case .heat: "手机凉下来后继续"
        case .power: "省电模式关闭后继续"
        case .karaoke: "关闭卡拉 OK 后继续"
        case .network: "连上 Wi‑Fi 后继续"
        case .foreground: "回到应用后继续"
        }
    }
}

private extension PrepareItem {
    var title: LocalizedStringKey {
        switch self {
        case .mood: "情绪和高潮"
        case .lyrics: "自动对齐逐字歌词"
        case .spatial: "空间音频（实验）"
        }
    }
}

/// 刚做完的那首慢在哪
private struct PrepareTimesRow: View {
    let times: PrepareTimes

    var body: some View {
        DisclosureGroup("上一首用了 \(text(times.total))") {
            if let download = times.download { LabeledContent("下载歌曲", value: text(download)) }
            ForEach(PrepareItem.allCases) { item in
                if let time = times.items[item] { LabeledContent(item.title, value: text(time)) }
            }
        }
        .font(.footnote)
        .monospacedDigit()
        .foregroundStyle(.secondary)
    }

    private func text(_ time: Duration) -> String {
        time.formatted(.units(allowed: [.minutes, .seconds], width: .abbreviated, fractionalPart: time < .seconds(10) ? .show(length: 1) : .hide))
    }
}

struct PrepareRequest: Identifiable {
    let id = UUID()
    let songs: [Song]
    /// 真的排进去了才调用，取消时不调用
    var onStarted: () -> Void = {}
}

/// 选要提前做哪几项
struct PrepareSheet: View {
    let songs: [Song]
    var onStarted: () -> Void = {}
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    @State private var chosen: Set<PrepareItem> = []

    private var usable: Set<PrepareItem> { chosen.filter(app.preparer.isAvailable) }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    ForEach(PrepareItem.allCases) { row($0) }
                } header: { songs.count == 1 ? Text(verbatim: songs[0].title) : Text("\(songs.count) 首") } footer: { Text("现在先算好，播放时直接能用。只保存结果，不会多存一份歌曲。没有下载的歌用最低音质来算，不会使用移动流量。") }
                if usable.contains(.spatial), !app.settings.preparing.spreadsSound {
                    Section { Text("设置里没有开启空间音频，开启后才能听到效果。").font(.footnote).foregroundStyle(.secondary) }
                }
                if songs.count > PrepareQueue.limit { Section { Text("一次最多添加前 \(PrepareQueue.limit) 首").font(.footnote).foregroundStyle(.secondary) } }
            }
            .animation(Motion.gentle, value: chosen)
            .navigationTitle("预处理")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) { Button("开始") { start() }.disabled(usable.isEmpty) }
            }
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
        .onAppear { chosen = Set(app.settings.preparing.chosen) }
    }

    private func row(_ item: PrepareItem) -> some View {
        let isAvailable = app.preparer.isAvailable(item)
        return Toggle(isOn: .init(get: { chosen.contains(item) && isAvailable }, set: { isOn in
            if isOn { chosen.insert(item) } else { chosen.remove(item) }
        })) {
            VStack(alignment: .leading, spacing: 3) {
                Text(item.title)
                Text(isAvailable ? detail(item) : missing(item)).font(.footnote).foregroundStyle(.secondary)
            }
        }
        .disabled(!isAvailable)
    }

    private func detail(_ item: PrepareItem) -> LocalizedStringKey {
        switch item {
        case .mood: "找出歌曲的情绪和高潮位置"
        case .lyrics: "让每个字跟上歌声"
        case .spatial: "算出人声和乐器该放在哪里，几项里最花时间"
        }
    }

    private func missing(_ item: PrepareItem) -> LocalizedStringKey {
        item == .lyrics ? "先在歌词设置里下载模型。" : "先在设置的预处理里下载模型。"
    }

    private func start() {
        app.settings.preparing.chosen = PrepareItem.allCases.filter(chosen.contains)
        let (added, refused) = app.preparer.start(songs, items: usable)
        dismiss()
        // 没排上的还选着，等做完一些可以接着排
        guard refused == 0 else {
            return added > 0 ? app.show("名单满了，只排上 \(added) 首", symbol: "exclamationmark.triangle") : app.show("名单满了，等做完一些再来", symbol: "exclamationmark.triangle")
        }
        guard added > 0 else { return }
        app.show("开始预处理 \(added) 首歌曲", symbol: "clock.badge.checkmark")
        onStarted()
    }
}
