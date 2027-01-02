import NeriCore
import SwiftUI

/// 设置里的预处理：排着的、充电时自动做的
struct PreparePage: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        @Bindable var settings = app.settings
        let preparer = app.preparer
        Form {
            Section { if preparer.progress.isEmpty { PrepareIdle() } else { PrepareStatus() } } header: { Text("队列") }
            Section {
                Toggle("充电时自动预处理", isOn: $settings.preparing.isAutomatic)
                if preparer.automaticCount > 0 { Text("已处理 \(preparer.automaticCount) 首").foregroundStyle(.secondary) }
            } footer: { Text("充电并连上 Wi-Fi 时进行，每天一部分。") }
            Section {
                NavigationLink { SpatialPage() } label: { LabeledContent("空间音频") { Text(settings.preparing.spreadsSound ? "已打开" : "已关闭") } }
            }
        }
        .animation(Motion.gentle, value: preparer.progress.isEmpty)
        .navigationTitle("预处理")
        .navigationBarTitleDisplayMode(.inline)
    }
}

/// 没有人排队时说一声，充电时自己在做的那首也写出来
private struct PrepareIdle: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        Group { if let title = app.preparer.automaticTitle { Text("正在自动处理：\(title)") } else { Text("没有在排队的歌") } }
            .foregroundStyle(.secondary)
    }
}

/// 做到第几首、在等什么，和暂停、清空
private struct PrepareStatus: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        let preparer = app.preparer, progress = preparer.progress
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text(progress.isDone ? "预处理完成" : "预处理 \(progress.finished)/\(progress.total)").font(.headline).monospacedDigit().contentTransition(.numericText())
                Spacer()
                if progress.isDone { Image(systemName: "checkmark.circle.fill").foregroundStyle(.tint) }
            }
            if !progress.isDone { ProgressView(value: Double(progress.finished), total: Double(max(1, progress.total))) }
            if let hold = progress.hold {
                HStack {
                    Text(text(hold)).foregroundStyle(.secondary)
                    if hold == .model, !app.spatial.installer.state.isBusy {
                        Spacer()
                        Button("重试") { app.spatial.installer.install() }.buttonStyle(.borderless)
                    }
                }
                .font(.footnote)
            } else if let title = progress.title {
                Text(verbatim: title).font(.footnote).foregroundStyle(.secondary).lineLimit(1)
            }
            if !preparer.upcoming.isEmpty {
                Text("接下来：\(preparer.upcoming.joined(separator: " · "))").font(.footnote).foregroundStyle(.secondary).lineLimit(2)
            }
            if let times = preparer.lastTimes { PrepareTimesRow(times: times) }
            if progress.failed > 0 { Text("读取失败：\(progress.failed) 首").font(.footnote).foregroundStyle(.orange) }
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
        case .heat: "手机降温后继续"
        case .power: "省电模式关闭后继续"
        case .network: "连上 Wi‑Fi 后继续"
        case .model: app.spatial.installer.state.isBusy ? "正在下载模型…" : "模型没下载成功"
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
    /// 少了就没用的几项，上次没选也先勾上
    var needs: Set<PrepareItem> = []
    /// 真的排进去了才调用，取消时不调用
    var onStarted: () -> Void = {}
}

/// 选要提前做哪几项
struct PrepareSheet: View {
    let songs: [Song]
    var needs: Set<PrepareItem> = []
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
                } header: { songs.count == 1 ? Text(verbatim: songs[0].title) : Text("\(songs.count) 首") } footer: { Text("只保存结果，不占多少空间。没下载的歌用最低音质，只走 Wi-Fi。") }
                if usable.contains(.spatial), !app.settings.preparing.spreadsSound {
                    Section { Text("空间音频未开启，开启后生效").font(.footnote).foregroundStyle(.secondary) }
                }
                if songs.count > PrepareQueue.limit { Section { Text("最多添加前 \(PrepareQueue.limit) 首").font(.footnote).foregroundStyle(.secondary) } }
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
        .onAppear { chosen = needs.union(app.settings.preparing.chosen) }
    }

    private func row(_ item: PrepareItem) -> some View {
        let isAvailable = app.preparer.isAvailable(item)
        return Toggle(isOn: .init(get: { chosen.contains(item) && isAvailable }, set: { isOn in
            if isOn { chosen.insert(item) } else { chosen.remove(item) }
        })) {
            VStack(alignment: .leading, spacing: 3) {
                Text(item.title)
                Text(isAvailable ? detail(item) : "需要先在歌词设置里下载模型").font(.footnote).foregroundStyle(.secondary)
            }
        }
        .disabled(!isAvailable)
    }

    private func detail(_ item: PrepareItem) -> LocalizedStringKey {
        switch item {
        case .mood: "识别情绪和副歌位置"
        case .lyrics: "补上逐字时间"
        case .spatial: "计算声音的位置，一首约几秒"
        }
    }

    private func start() {
        app.settings.preparing.chosen = PrepareItem.allCases.filter(chosen.contains)
        let (added, refused) = app.preparer.start(songs, items: usable)
        dismiss()
        // 没排上的还选着，等做完一些可以接着排
        guard refused == 0 else {
            return added > 0 ? app.show("名单已满，只加了 \(added) 首", symbol: "exclamationmark.triangle") : app.show("名单已满，稍后再加", symbol: "exclamationmark.triangle")
        }
        guard added > 0 else { return }
        app.show("开始预处理 \(added) 首歌曲", symbol: "clock.badge.checkmark")
        onStarted()
    }
}
