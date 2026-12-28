import SwiftUI

/// 每一类东西占了多少，和安卓的“缓存详情”一样分三组
struct StorageDetailsPage: View {
    @Environment(AppModel.self) private var app
    @State private var usage: StorageUsage?

    var body: some View {
        List {
            Section { summary.redacted(reason: usage == nil ? .placeholder : []) }
            if let usage {
                ForEach(usage.groups) { group in
                    Section {
                        ForEach(group.items) { item in
                            LabeledContent { Text(size(item.bytes)).monospacedDigit() } label: { Label(item.title, systemImage: item.symbol).foregroundStyle(.primary) }
                        }
                    } header: {
                        HStack {
                            Text(group.title)
                            Spacer()
                            Text(size(group.bytes)).monospacedDigit().textCase(nil)
                        }
                    } footer: { Text(group.note) }
                }
            }
        }
        .navigationTitle("存储详情")
        .navigationBarTitleDisplayMode(.inline)
        .refreshable { await measure() }
        .task { await measure() }
    }

    private var summary: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(size(usage?.bytes ?? 0)).font(.system(.largeTitle, weight: .semibold)).monospacedDigit().contentTransition(.numericText())
            GeometryReader { proxy in
                HStack(spacing: 2) {
                    ForEach(usage?.groups ?? []) { group in
                        Rectangle().fill(.tint).opacity(group.shade).frame(width: max(2, (proxy.size.width - 4) * share(group)))
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(.fill.tertiary)
                .clipShape(.capsule)
            }
            .frame(height: 6)
            .accessibilityHidden(true)
        }
        .padding(.vertical, 6)
    }

    private func share(_ group: StorageUsage.Group) -> Double { Double(group.bytes) / Double(max(1, usage?.bytes ?? 1)) }
    private func size(_ bytes: Int64) -> String { bytes.formatted(.byteCount(style: .file, spellsOutZero: false)) }

    private func measure() async {
        var caches: [StorageUsage.Item] = []
        for kind in CacheKind.allCases { caches.append(.init(title: kind.title, symbol: kind.symbol, bytes: await kind.bytes(in: app))) }
        let found = await StorageUsage.measure(caches: caches)
        withAnimation(Motion.gentle) { usage = found }
    }
}

nonisolated struct StorageUsage: Sendable {
    nonisolated struct Item: Identifiable, Sendable {
        let title: LocalizedStringResource
        let symbol: String
        let bytes: Int64
        /// 同一组里每一项的图标都不一样，重新量一遍还是原来那几行
        var id: String { symbol }
    }

    nonisolated struct Group: Identifiable, Sendable {
        let id: Int
        let title: LocalizedStringResource
        let note: LocalizedStringResource
        let items: [Item]
        var bytes: Int64 { items.reduce(0) { $0 + $1.bytes } }
        /// 三组用同一种颜色的深浅区分
        var shade: Double { [1, 0.6, 0.3][id] }
    }

    let groups: [Group]
    var bytes: Int64 { groups.reduce(0) { $0 + $1.bytes } }

    @concurrent static func measure(
        caches: [Item], documents: URL = .documentsDirectory, support: URL = .applicationSupportDirectory, downloads: URL = DownloadManager.folder
    ) async -> StorageUsage {
        func used(_ names: String...) -> Int64 { names.reduce(0) { $0 + bytes(at: support.appending(path: $1)) } }
        let downloaded = bytes(at: downloads), covers = used("covers", "download-covers")
        let library = used("library.db", "library.db-wal", "library.db-shm"), vocal = used("vocal"), align = used("lyric-align")
        let wallpaper = used("wallpaper.jpg"), reports = used("crashes")
        let rest = bytes(at: support) - covers - library - vocal - align - wallpaper - reports
        return StorageUsage(groups: [
            Group(id: 0, title: "可清理缓存", note: "清掉以后需要时会重新下载。", items: caches),
            Group(id: 1, title: "下载内容", note: "清理缓存时不会删除。", items: [
                Item(title: "下载的歌", symbol: "arrow.down.circle", bytes: downloaded),
                Item(title: "本地文件", symbol: "folder", bytes: max(0, bytes(at: documents) - downloaded)),
                Item(title: "歌曲封面", symbol: "photo.on.rectangle", bytes: covers)
            ]),
            Group(id: 2, title: "应用数据", note: "歌单、收藏、设置和下载好的模型。", items: [
                Item(title: "歌单、歌词和统计", symbol: "music.note.list", bytes: library),
                Item(title: "人声分离模型", symbol: "music.microphone", bytes: vocal),
                Item(title: "逐字对齐模型", symbol: "textformat", bytes: align),
                Item(title: "背景图", symbol: "photo.artframe", bytes: wallpaper),
                Item(title: "崩溃日志", symbol: "ladybug", bytes: reports),
                Item(title: "其他", symbol: "ellipsis.circle", bytes: max(0, rest))
            ].filter { $0.bytes > 0 })
        ])
    }

    /// 文件夹算里面全部文件实际占的空间
    static func bytes(at url: URL) -> Int64 {
        let keys: Set<URLResourceKey> = [.totalFileAllocatedSizeKey, .isRegularFileKey]
        func size(_ file: URL) -> Int64 {
            guard let values = try? file.resourceValues(forKeys: keys), values.isRegularFile == true else { return 0 }
            return Int64(values.totalFileAllocatedSize ?? 0)
        }
        guard let files = FileManager.default.enumerator(at: url, includingPropertiesForKeys: Array(keys)) else { return size(url) }
        var total = size(url)
        for case let file as URL in files { total += size(file) }
        return total
    }
}
