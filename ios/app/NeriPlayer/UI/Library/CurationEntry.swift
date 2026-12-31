import NeriCore
import SwiftUI

/// 一张列表里能整理的歌。存在本机的文件把歌词封面写进文件里，在线的歌改应用里保存的信息，是两件事
struct CurableSongs {
    enum Kind { case files, online }

    private(set) var files: [Song] = []
    private(set) var online: [Song] = []

    init(files: [Song] = []) { self.files = files }

    /// 在线歌曲的信息只在本地歌单里一次补全，和安卓一样
    init(_ songs: [Song], inPlaylist: Bool) {
        for song in songs {
            switch song.platform {
            case .netease, .bilibili, .youtube: if inPlaylist { online.append(song) }
            // 从别的设备同步来的本地歌曲，文件不在这里；音乐服务器上的歌由服务器管
            case .local: if !song.id.hasPrefix("sync-") { files.append(song) }
            default: break
            }
        }
    }

    var isEmpty: Bool { files.isEmpty && online.isEmpty }

    /// 两种都有时为空，要问用户处理哪一种
    var onlyKind: Kind? { online.isEmpty ? .files : files.isEmpty ? .online : nil }
}

/// 每张歌曲列表右上角共用的入口，没有能处理的歌时不显示
struct CurationEntry: ViewModifier {
    let songs: CurableSongs
    /// 多选时顶栏要让给选择的按钮
    let isHidden: Bool
    @Environment(AppModel.self) private var app
    @State private var opened: Opened?

    private struct Opened: Identifiable {
        let id = UUID()
        let kind: CurableSongs.Kind?
    }

    func body(content: Content) -> some View {
        content
            .toolbar {
                if !isHidden, !songs.isEmpty {
                    ToolbarItem(placement: .topBarTrailing) {
                        CurationButton(title: songs.online.isEmpty ? "补全歌词和封面" : "补全歌曲信息", progress: progress, awaitsReview: awaitsReview) {
                            opened = Opened(kind: songs.onlyKind ?? running)
                        }
                    }
                }
            }
            // 面板挂在页面上，歌整理完、按钮不在了也不会跟着关掉
            .sheet(item: $opened) { CurationEntrySheet(songs: songs, kind: $0.kind) }
    }

    private var running: CurableSongs.Kind? { app.completion.isRunning ? .online : app.curation.isRunning ? .files : nil }

    /// 只说这张列表点进去看得到的那一种，不然圈在转，点开却是空的设置页
    private var progress: Double? {
        if !songs.online.isEmpty, let state = app.completion.state, state.isBusy { return Double(state.progress) }
        return !songs.files.isEmpty && app.curation.isRunning ? app.curation.state?.fraction : nil
    }

    /// 另一种歌等着核对时，从这张列表点进去看不到，不提示
    private var awaitsReview: Bool {
        !songs.online.isEmpty && app.completion.state?.stage == .review || !songs.files.isEmpty && app.curation.state?.stage == .review
    }
}

private struct CurationEntrySheet: View {
    let songs: CurableSongs
    @State var kind: CurableSongs.Kind?

    var body: some View {
        switch kind {
        case .files: CurationSheet(songs: songs.files)
        case .online: CompletionSheet(songs: songs.online)
        case nil: CurationChooser(songs: songs) { picked in withAnimation(Motion.gentle) { kind = picked } }
        }
    }
}

/// 列表里两种歌都有时，先选做哪一件
private struct CurationChooser: View {
    let songs: CurableSongs
    let choose: (CurableSongs.Kind) -> Void
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 12) {
                    card("cloud", Text("补全歌曲信息") + Text(verbatim: " · \(songs.online.count)"), "换上正式的歌名、歌手、封面和歌词") { choose(.online) }
                    card("iphone", Text("补全歌词和封面") + Text(verbatim: " · \(songs.files.count)"), "把歌词和封面写进歌曲文件") { choose(.files) }
                }
                .padding(20)
            }
            .navigationTitle("整理歌曲信息")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("关闭") { dismiss() } } }
        }
        .presentationDetents([.medium])
    }

    private func card(_ symbol: String, _ title: Text, _ note: LocalizedStringKey, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 16) {
                Image(systemName: symbol).font(.title2).foregroundStyle(.tint).frame(width: 34)
                VStack(alignment: .leading, spacing: 4) {
                    title.font(.headline).monospacedDigit()
                    Text(note).font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.leading)
                }
                Spacer(minLength: 0)
                Image(systemName: "chevron.forward").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary)
            }
            .padding(18)
            .background(.fill.quaternary, in: .rect(cornerRadius: 20, style: .continuous))
            .contentShape(.rect)
        }
        .buttonStyle(.pressable(0.97))
    }
}
