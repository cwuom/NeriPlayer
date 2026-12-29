import NeriCore
import SwiftUI

/// 能单独清掉的几类缓存
enum CacheKind: CaseIterable, Identifiable {
    case audio, images, lyrics, vocals

    var id: Self { self }

    var title: LocalizedStringResource {
        switch self {
        case .audio: "听过的在线歌曲"
        case .images: "封面和图片"
        case .lyrics: "歌词"
        case .vocals: "分离好的人声"
        }
    }

    var symbol: String {
        switch self {
        case .audio: "music.note"
        case .images: "photo"
        case .lyrics: "quote.bubble"
        case .vocals: "music.microphone"
        }
    }

    func bytes(in app: AppModel) async -> Int64 {
        switch self {
        case .audio: await app.cache.usedBytes()
        case .images: await ImagePipeline.shared.diskBytes
        case .lyrics: (try? await app.core.lyrics.cachedBytes().int64Value) ?? 0
        case .vocals: await app.vocals.resultBytes()
        }
    }

    func clear(in app: AppModel, keeping songs: Int) async throws {
        switch self {
        case .audio: await app.cache.clear(keeping: songs)
        case .images: await ImagePipeline.shared.clearDisk()
        case .lyrics: try await app.core.lyrics.clearCache()
        case .vocals: await app.vocals.clearResults()
        }
    }

    static func total(in app: AppModel) async -> Int64 {
        var sum: Int64 = 0
        for kind in allCases { sum += await kind.bytes(in: app) }
        return sum
    }
}

/// 挑着清理缓存：清哪几类、留下最近听的几首
struct CacheCleanupPage: View {
    @Environment(AppModel.self) private var app
    @State private var sizes: [CacheKind: Int64] = [:]
    @State private var chosen = Set(CacheKind.allCases)
    @State private var kept = 0.0
    /// 留下最近几首以后，在线歌曲能清掉的部分
    @State private var clearableAudio: Int64 = 0
    @State private var isMeasured = false
    @State private var isClearing = false

    private static let keepLimit = 1000.0
    private static let keepStep = 50.0

    private func clearable(_ kind: CacheKind) -> Int64 { kind == .audio ? clearableAudio : sizes[kind] ?? 0 }
    private var total: Int64 { sizes.values.reduce(0, +) }
    private var selected: Int64 { chosen.reduce(0) { $0 + clearable($1) } }
    private var isAllChosen: Bool { chosen.count == CacheKind.allCases.count }

    var body: some View {
        Form {
            Section { summary }
            Section {
                ForEach(CacheKind.allCases) { kind in row(kind) }
            } header: {
                HStack {
                    Text("清理哪些")
                    Spacer()
                    Button(isAllChosen ? "全不选" : "全选") { withAnimation(Motion.snappy) { chosen = isAllChosen ? [] : Set(CacheKind.allCases) } }.font(.footnote).textCase(nil)
                }
            }
            // 清的是点下去那一刻选的，清完之前改了也不算数
            .disabled(isClearing)
            Section {
                VStack(alignment: .leading, spacing: 8) {
                    LabeledContent("留下最近听的") { Text("\(Int(kept)) 首").monospacedDigit().contentTransition(.numericText(value: kept)) }
                    Slider(value: $kept, in: 0...Self.keepLimit, step: Self.keepStep) { Text("留下最近听的") }
                }
                .animation(Motion.snappy, value: kept)
                .haptic(.selection, trigger: kept)
                .disabled(isClearing || !chosen.contains(.audio))
            } footer: { Text("只对在线歌曲起作用。正在放的这首总会留着。清理不影响下载的歌，也不影响你自己选过或改过的歌词。") }
        }
        .safeAreaInset(edge: .bottom) {
            Button(action: clear) {
                Group { if isClearing { ProgressView() } else { Text("清理") } }.frame(maxWidth: .infinity).frame(height: 24)
            }
            .buttonStyle(.borderedProminent)
            .controlSize(.large)
            .disabled(selected == 0 || isClearing)
            .padding(.horizontal, 20)
            .padding(.vertical, 10)
        }
        .navigationTitle("清理缓存")
        .navigationBarTitleDisplayMode(.inline)
        .task { await measure() }
        .task(id: kept) { await measureAudio() }
    }

    private var summary: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(size(total)).font(.system(.largeTitle, weight: .semibold)).monospacedDigit().contentTransition(.numericText(value: Double(total)))
            GeometryReader { proxy in
                Capsule().fill(.fill.tertiary)
                    .overlay(alignment: .leading) { Capsule().fill(.tint).frame(width: total > 0 ? proxy.size.width * Double(selected) / Double(total) : 0) }
                    .clipShape(.capsule)
            }
            .frame(height: 6)
            .accessibilityHidden(true)
            Text("已选 \(size(selected))").font(.subheadline).foregroundStyle(.secondary).monospacedDigit().contentTransition(.numericText(value: Double(selected)))
        }
        .padding(.vertical, 6)
        .redacted(reason: isMeasured ? [] : .placeholder)
        .animation(Motion.gentle, value: selected)
        .animation(Motion.gentle, value: total)
    }

    private func row(_ kind: CacheKind) -> some View {
        let isOn = chosen.contains(kind)
        return Button {
            withAnimation(Motion.snappy) { if isOn { chosen.remove(kind) } else { chosen.insert(kind) } }
        } label: {
            HStack {
                Label(kind.title, systemImage: kind.symbol).foregroundStyle(.primary)
                Spacer()
                Text(size(sizes[kind] ?? 0)).foregroundStyle(.secondary).monospacedDigit()
                Image(systemName: isOn ? "checkmark.circle.fill" : "circle")
                    .foregroundStyle(isOn ? AnyShapeStyle(.tint) : AnyShapeStyle(.tertiary))
                    .contentTransition(.symbolEffect(.replace))
            }
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(isOn ? .isSelected : [])
    }

    private func size(_ bytes: Int64) -> String { bytes.formatted(.byteCount(style: .file, spellsOutZero: false)) }

    private func measure() async {
        var found: [CacheKind: Int64] = [:]
        for kind in CacheKind.allCases { found[kind] = await kind.bytes(in: app) }
        await measureAudio()
        withAnimation(Motion.gentle) { (sizes, isMeasured) = (found, true) }
    }

    private func measureAudio() async {
        let bytes = await app.cache.clearableBytes(keeping: Int(kept))
        if !Task.isCancelled { clearableAudio = bytes }
    }

    private func clear() {
        isClearing = true
        let kinds = chosen, songs = Int(kept)
        app.perform {
            defer { isClearing = false }
            for kind in CacheKind.allCases where kinds.contains(kind) { try await kind.clear(in: app, keeping: songs) }
            await measure()
            app.show("缓存已清除")
        }
    }
}
