import AVKit
import NeriCore
import SwiftUI

/// 播放页底栏能放的按钮。默认的几个和先后跟安卓一样
enum PlayerTool: String, CaseIterable, Identifiable {
    case queue, vocals, output, lyrics, playlist, sleep, share, sound, comments, download, insight, info, together

    var id: String { rawValue }
    static let standard: [PlayerTool] = [.queue, .vocals, .output, .lyrics, .playlist]
    static let limit = 7

    /// 选播放设备的按钮放正中间，其余的先后不变
    static func centered(_ tools: [PlayerTool]) -> [PlayerTool] {
        guard tools.contains(.output), !isCentered(tools) else { return tools }
        var rest = tools.filter { $0 != .output }
        rest.insert(.output, at: tools.count / 2)
        return rest
    }

    static func isCentered(_ tools: [PlayerTool]) -> Bool {
        guard let index = tools.firstIndex(of: .output) else { return false }
        return index == tools.count / 2 || index == (tools.count - 1) / 2
    }

    var title: LocalizedStringResource {
        switch self {
        case .lyrics: "歌词"
        case .sleep: "睡眠定时"
        case .output: "选择播放设备"
        case .queue: "播放列表"
        case .vocals: "卡拉 OK"
        case .sound: "音效与均衡器"
        case .comments: "评论"
        case .playlist: "添加到歌单"
        case .download: "下载歌曲"
        case .insight: "情绪与高潮"
        case .info: "歌曲信息"
        case .together: "一起听"
        case .share: "分享"
        }
    }

    var symbol: String {
        switch self {
        case .lyrics: "quote.bubble"
        case .sleep: "moon"
        case .output: "airplay.audio"
        case .queue: "list.bullet"
        case .vocals: "music.microphone"
        case .sound: "slider.vertical.3"
        case .comments: "text.bubble"
        case .playlist: "text.badge.plus"
        case .download: "arrow.down.circle"
        case .insight: "waveform.path.ecg"
        case .info: "info.circle"
        case .together: "person.2"
        case .share: "square.and.arrow.up"
        }
    }
}

/// 除了歌词和队列这两个切换页面的，其余按钮都在这里
struct PlayerToolButton: View {
    let tool: PlayerTool
    let showSleepTimer: () -> Void
    let showSound: () -> Void
    let showVocals: () -> Void
    @Environment(AppModel.self) private var app
    @Environment(Router.self) private var router

    var body: some View {
        switch tool {
        case .lyrics, .queue: EmptyView()
        case .sleep: sleep
        case .output: RouteButton().frame(width: 44, height: 40).accessibilityLabel("选择播放设备")
        case .vocals:
            // 直播没有可以提前算的内容，分不出人声
            let isStation = app.player.song?.isStation == true
            VocalToolButton(show: showVocals).disabled(isStation).opacity(isStation ? 0.4 : 1)
        case .sound: button(action: showSound)
        case .comments:
            if let song = app.player.song, app.core.comments.isAvailable(song: song) { sheet(.comments) } else {
                button { app.show("这首歌没有评论区", symbol: "bubble") }.opacity(0.4)
            }
        case .playlist: button { if let song = app.player.song { router.addingToPlaylist = AddRequest(songs: [song]) } }.disabled(isBorrowed)
        case .download: download
        case .insight: sheet(.insight).disabled(isBorrowed || app.player.song?.isStation == true)
        case .info: sheet(.info).disabled(isBorrowed)
        case .together: Button { router.showsTogether = true } label: { icon(app.isListeningTogether ? "person.2.fill" : tool.symbol, isOn: app.isListeningTogether) }.accessibilityLabel("一起听")
        case .share:
            if let song = app.player.song, song.canShare {
                SongShareLink(song: song) { icon(tool.symbol) }
            } else {
                button { app.show("本机的歌没有链接可以分享", symbol: "square.and.arrow.up") }.opacity(0.4)
            }
        }
    }

    /// 这首在主控的设备里，这边没有
    private var isBorrowed: Bool { app.player.song?.isBorrowed == true }

    private var sleep: some View {
        Button(action: showSleepTimer) {
            Group {
                if let end = app.player.sleepAt {
                    Text(timerInterval: Date.now...max(.now, end), countsDown: true).font(.footnote.monospacedDigit().weight(.semibold))
                } else {
                    Image(systemName: app.player.hasSleepTimer ? "moon.fill" : "moon").modifier(ToolFont())
                }
            }
            .foregroundStyle(.white.opacity(app.player.hasSleepTimer ? 1 : 0.6))
            .frame(minWidth: 44, minHeight: 40)
            .contentShape(.rect)
        }
        .accessibilityLabel("睡眠定时")
    }

    @ViewBuilder
    private var download: some View {
        if let song = app.player.song {
            let isDone = !song.isBorrowed && (!song.isRemote || app.downloads.isDownloaded(song))
            Button { app.download([song]) } label: { icon(isDone ? "checkmark.circle" : tool.symbol).contentTransition(.symbolEffect(.replace)) }
                .disabled(isDone || song.isBorrowed || song.isStation)
                .accessibilityLabel(isDone ? "已下载" : "下载歌曲")
        }
    }

    private func sheet(_ kind: SongSheetRequest.Kind) -> some View {
        button { if let song = app.player.song { router.songSheet = SongSheetRequest(kind: kind, song: song) } }
    }

    private func button(action: @escaping () -> Void) -> some View {
        Button(action: action) { icon(tool.symbol) }.accessibilityLabel(Text(tool.title))
    }

    private func icon(_ symbol: String, isOn: Bool = false) -> some View {
        Image(systemName: symbol).modifier(ToolFont()).foregroundStyle(.white.opacity(isOn ? 1 : 0.6)).frame(width: 44, height: 40).contentShape(.rect)
    }
}

/// 系统的隔空播放按钮
private struct RouteButton: UIViewRepresentable {
    @Environment(AppModel.self) private var app

    final class Listener: NSObject, AVRoutePickerViewDelegate {
        var app: AppModel?

        func routePickerViewWillBeginPresentingRoutes(_ view: AVRoutePickerView) {
            #if targetEnvironment(simulator)
            // 模拟器里系统会说列表打开了，但什么都不画，不说一声就像按钮坏了
            let reason = "模拟器里弹不出播放设备列表，真机上点这里可以选"
            app?.show("\(reason)", symbol: "airplay.audio")
            #endif
        }
    }

    func makeCoordinator() -> Listener { Listener() }

    func makeUIView(context: Context) -> AVRoutePickerView {
        let view = AVRoutePickerView()
        view.delegate = context.coordinator
        view.tintColor = UIColor.white.withAlphaComponent(0.6)
        view.activeTintColor = .white
        view.prioritizesVideoDevices = false
        return view
    }

    func updateUIView(_ view: AVRoutePickerView, context: Context) { context.coordinator.app = app }
}

/// 播放页里直接打开的底栏设置
struct PlayerToolsSheet: View {
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            PlayerToolsPage().toolbar { ToolbarItem(placement: .confirmationAction) { Button("完成") { dismiss() } } }
        }
        .presentationDetents([.medium, .large])
    }
}

/// 挑按钮、排先后。最上面照着播放页的样子摆一排，改了立刻看得到
struct PlayerToolsPage: View {
    @Environment(AppModel.self) private var app
    @State private var editing = EditMode.active

    var body: some View {
        let shown = app.settings.playback.shownTools
        List {
            Section {
                HStack(spacing: 0) {
                    ForEach(shown) { tool in
                        Image(systemName: tool.symbol).font(.system(size: 18, weight: .medium)).frame(maxWidth: .infinity).transition(.blurReplace)
                    }
                }
                .frame(height: 52)
                .animation(Motion.snappy, value: shown)
                .accessibilityHidden(true)
            }
            Section {
                ForEach(shown) { tool in
                    HStack(spacing: 12) {
                        Button("移除", systemImage: "minus.circle.fill") { withAnimation(Motion.snappy) { app.settings.playback.removeTool(tool) } }
                            .labelStyle(.iconOnly)
                            .buttonStyle(.borderless)
                            .foregroundStyle(shown.count > 1 ? AnyShapeStyle(.red) : AnyShapeStyle(.tertiary))
                            .disabled(shown.count == 1)
                            .accessibilityLabel("移除\(Text(tool.title))")
                        Label { Text(tool.title) } icon: { Image(systemName: tool.symbol) }
                    }
                }
                .onMove { app.settings.playback.moveTools(from: $0, to: $1) }
            } header: { Text("显示的按钮") } footer: { Text("拖右边的把手换位置，最多 \(PlayerTool.limit) 个。没放在这里的都能在右上角的菜单里找到，播放设备也可以在控制中心里选。") }
            Section("可以添加") {
                ForEach(PlayerTool.allCases.filter { !shown.contains($0) }) { tool in
                    Button { withAnimation(Motion.snappy) { app.settings.playback.addTool(tool) } } label: {
                        HStack(spacing: 12) {
                            Image(systemName: "plus.circle.fill").foregroundStyle(shown.count < PlayerTool.limit ? AnyShapeStyle(.green) : AnyShapeStyle(.tertiary))
                            Label { Text(tool.title) } icon: { Image(systemName: tool.symbol) }
                        }
                        .foregroundStyle(Color.primary)
                    }
                    .disabled(shown.count >= PlayerTool.limit)
                }
            }
            Section { Button("恢复默认") { withAnimation(Motion.gentle) { app.settings.playback.resetTools() } }.disabled(shown == PlayerTool.standard) }
        }
        .environment(\.editMode, $editing)
        // 系统给编辑状态下新插进来的行漏掉拖动把手，重新进一次编辑状态才会补上
        .onChange(of: shown.count) { old, new in
            guard new > old else { return }
            Task {
                try? await Task.sleep(for: .milliseconds(320))
                editing = .inactive
                try? await Task.sleep(for: .milliseconds(20))
                withAnimation(Motion.snappy) { editing = .active }
            }
        }
        .navigationTitle("播放页底栏")
        .navigationBarTitleDisplayMode(.inline)
    }
}
