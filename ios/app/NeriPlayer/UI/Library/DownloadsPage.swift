import NeriCore
import SwiftUI

/// 正在下的和下好的歌
struct DownloadsPage: View {
    @Environment(AppModel.self) private var app
    @Environment(Router.self) private var router
    @State private var records = Loadable<DownloadedTracks>.loading
    @State private var deleting: [Song]?
    @State private var clearsAll = false

    var body: some View {
        let list = records.value
        let isBusy = app.downloads.hasPending
        TrackListPage(
            header: .init(title: String(localized: "下载"), subtitle: list?.summary ?? "", covers: list?.covers ?? [], symbol: "arrow.down.circle"),
            content: records.map(\.songs), emptyText: isBusy ? nil : "在歌曲菜单里选“下载”，没网也能听",
            emptyAction: .init(title: "去找歌", symbol: "magnifyingglass") { router.findSongs() }, details: list?.details ?? [:], listsFiles: true,
            retry: { Task { await load() } },
            editing: .init(removeTitle: "删除下载", remove: { deleting = $0 })
        ) {
            if let folder = filesLink { Link(destination: folder) { Label("在“文件”里查看", systemImage: "folder") } }
        } extra: {
            if isBusy { PendingSection(cancelAll: { clearsAll = true }) }
        }
        .alert("删除下载的歌？", isPresented: .init(get: { deleting != nil }, set: { if !$0 { deleting = nil } }), presenting: deleting) { songs in
            Button("删除 \(songs.count) 首", role: .destructive) {
                app.perform { for song in songs { try await app.downloads.delete(song) } }
            }
            Button("取消", role: .cancel) {}
        } message: { _ in Text("文件会从这台设备上删掉，歌单里的歌不受影响。") }
        .alert("取消全部下载？", isPresented: $clearsAll) {
            Button("全部取消", role: .destructive) { app.downloads.cancelAll() }
            Button("取消", role: .cancel) {}
        } message: { Text("排队和正在下的都会取消，已经下好的不会删。") }
        .task(id: app.libraryRevision) { await load() }
    }

    /// 直接打开“文件”应用里的那个文件夹
    private var filesLink: URL? { URL(string: "shareddocuments://\(DownloadManager.folder.path(percentEncoded: true))") }

    private func load() async {
        do {
            let list = DownloadedTracks(try await app.core.downloads())
            withAnimation(Motion.gentle) { records = .ready(list) }
        } catch { if !error.isCancellation { records = .failed(error.kind) } }
    }
}

struct DownloadedTracks {
    let songs: [Song]
    let covers: [String]
    let summary: String
    let details: [String: String]

    init(_ records: some Sequence<DownloadRecord>) {
        var songs: [Song] = [], details: [String: String] = [:]
        var bytes: Int64 = 0
        for record in records {
            songs.append(record.song)
            bytes += record.sizeBytes
            if details[record.song.key] == nil { details[record.song.key] = Self.detail(record) }
        }
        self.songs = songs
        self.details = details
        covers = distinctCovers(songs)
        summary = songs.isEmpty ? "" : bytes.formatted(.byteCount(style: .file))
    }

    private static func detail(_ record: DownloadRecord) -> String {
        let quality = record.quality.map { String(localized: AudioQuality.named($0).title(on: record.song.platform)) }
        return [record.song.artist, quality ?? "", record.sizeBytes.formatted(.byteCount(style: .file))].filter { !$0.isEmpty }.joined(separator: " · ")
    }
}

/// 还没下好的：总进度、每首的进度，没下成的写明原因
private struct PendingSection: View {
    let cancelAll: () -> Void
    @Environment(AppModel.self) private var app

    var body: some View {
        let downloads = app.downloads
        let failed = downloads.pending.count(where: \.state.isFailed)
        Group {
            VStack(alignment: .leading, spacing: 10) {
                HStack {
                    if downloads.round.total > 0 {
                        Text("正在下载 \(min(downloads.round.done + 1, downloads.round.total)) / \(downloads.round.total)").font(.headline).monospacedDigit()
                    } else {
                        Text("\(failed) 首没下成").font(.headline)
                    }
                    Spacer()
                    Menu {
                        if failed > 0 {
                            Button("重试没下成的", systemImage: "arrow.clockwise") { downloads.retryFailed() }
                            Button("清除没下成的", systemImage: "xmark.circle") { withAnimation(Motion.snappy) { downloads.clearFailed() } }
                        }
                        if downloads.pending.count > failed { Button("全部取消", systemImage: "trash", role: .destructive, action: cancelAll) }
                    } label: { Image(systemName: "ellipsis").frame(width: 44, height: 44).contentShape(.rect) }.padding(.vertical, -7)
                        .accessibilityLabel("更多操作")
                }
                if downloads.round.total > 0 {
                    let progress = downloads.progress
                    ProgressView(value: progress).animation(.linear(duration: 0.3), value: progress)
                }
                if downloads.hold == .wifiOnly {
                    Button("用移动网络继续下载", systemImage: "antenna.radiowaves.left.and.right") {
                        app.settings.download.overCellular = true
                        downloads.cellularAllowanceChanged()
                    }
                    .font(.subheadline)
                }
            }
            .listRowInsets(.init(top: 12, leading: 20, bottom: 10, trailing: 16))
            ForEach(downloads.pending) { PendingRow(entry: $0) }
        }
        .buttonStyle(.borderless)
        .listRowSeparator(.hidden)
        .selectionDisabled()
        .moveDisabled(true)
        .deleteDisabled(true)
    }
}

/// 图标不大，点得到的范围要够大
private struct RoomyIcon: ViewModifier {
    func body(content: Content) -> some View { content.labelStyle(RoomyLabel()) }

    private struct RoomyLabel: LabelStyle {
        func makeBody(configuration: Configuration) -> some View { Label(configuration).labelStyle(.iconOnly).frame(width: 44, height: 44).contentShape(.rect) }
    }
}

private struct PendingRow: View {
    let entry: DownloadManager.Entry
    @Environment(AppModel.self) private var app

    var body: some View {
        HStack(spacing: 12) {
            CoverImage(reference: entry.song.coverUrl, size: 44, cornerRadius: 7)
            VStack(alignment: .leading, spacing: 5) {
                Text(entry.song.title).lineLimit(1)
                switch entry.state {
                case .waiting: Text(waiting).font(.footnote).foregroundStyle(.secondary)
                case .running(let fraction): ProgressView(value: fraction).animation(.linear(duration: 0.3), value: fraction)
                case .failed(let kind): Text(app.downloadReason(kind, for: entry.song)).font(.footnote).foregroundStyle(.orange).lineLimit(2)
                }
            }
            Spacer(minLength: 0)
            HStack(spacing: 0) {
                if entry.state.isFailed { Button("重试", systemImage: "arrow.clockwise") { app.downloads.add([entry.song]) }.modifier(RoomyIcon()) }
                Button("取消", systemImage: "xmark") { withAnimation(Motion.snappy) { app.downloads.cancel([entry.id]) } }.modifier(RoomyIcon())
            }
            .padding(.trailing, -12)
        }
        .listRowInsets(.init(top: 7, leading: 20, bottom: 7, trailing: 16))
    }

    private var waiting: LocalizedStringKey {
        switch app.downloads.hold(for: entry) {
        case .offline: "等待网络"
        case .wifiOnly: "等待 Wi‑Fi"
        case nil: "等待中"
        }
    }
}
