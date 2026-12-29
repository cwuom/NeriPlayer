import NeriCore
import SwiftUI

/// 到各家搜同一首歌的歌词，看一眼内容再决定用不用
struct LyricSearchPage: View {
    let song: Song
    let finish: () -> Void
    @Environment(AppModel.self) private var app
    @Environment(\.onAccent) private var onAccent
    @State private var keyword = ""
    @State private var state = Loadable<[LyricMatch]>.loading
    @State private var filter: LyricSource?
    @State private var attempt = 0
    /// 已经有结果的是第几次搜。看完预览退回来时不再搜一遍，筛选和看到的位置都还在
    @State private var searched: Int?

    var body: some View {
        List {
            switch state {
            case .loading: SkeletonRows(count: 6)
            case .failed(let kind): FailureView(kind: kind) { attempt += 1 }.listRowSeparator(.hidden)
            case .ready(let found) where found.isEmpty:
                ContentUnavailableView("没有找到歌词", systemImage: "quote.bubble", description: Text("换个写法再搜，只留歌名试试")).listRowSeparator(.hidden)
            case .ready(let found):
                let shown = found.enumerated().filter { filter == nil || $0.element.source == filter }
                ForEach(shown, id: \.offset) { _, match in
                    NavigationLink { LyricPreviewPage(song: song, match: match, finish: finish) } label: { LyricMatchRow(match: match, durationMs: song.durationMs) }
                }
            }
        }
        .listStyle(.plain)
        .safeAreaInset(edge: .top, spacing: 0) { sources }
        .searchable(text: $keyword, placement: .navigationBarDrawer(displayMode: .always), prompt: "歌名、歌手")
        .onSubmit(of: .search) { attempt += 1 }
        .navigationTitle("换一份歌词")
        .navigationBarTitleDisplayMode(.inline)
        .task(id: attempt) { await search() }
    }

    @ViewBuilder
    private var sources: some View {
        if let found = state.value {
            let available = LyricSource.selectable.filter { source in found.contains { $0.source == source } }
            if available.count > 1 {
                ScrollView(.horizontal) {
                    HStack(spacing: 8) {
                        chip("全部来源", nil)
                        ForEach(available, id: \.name) { source in chip(LocalizedStringKey(String(localized: source.displayName)), source) }
                    }
                    .padding(.horizontal, 16)
                    .padding(.vertical, 8)
                }
                .scrollIndicators(.hidden)
                .background(.bar)
            }
        }
    }

    private func chip(_ title: LocalizedStringKey, _ source: LyricSource?) -> some View {
        let isOn = filter == source
        return Button { withAnimation(Motion.snappy) { filter = source } } label: {
            Text(title).font(.subheadline.weight(.medium)).padding(.horizontal, 14).padding(.vertical, 7)
                .foregroundStyle(isOn ? AnyShapeStyle(onAccent) : AnyShapeStyle(.primary))
                .background(isOn ? AnyShapeStyle(.tint) : AnyShapeStyle(.fill.tertiary), in: .capsule)
        }
        .buttonStyle(.pressable)
        .accessibilityAddTraits(isOn ? .isSelected : [])
    }

    private func search() async {
        guard searched != attempt else { return }
        if keyword.isEmpty { keyword = [song.title, song.artist].filter { !$0.isEmpty }.joined(separator: " ") }
        let text = keyword.trimmed
        guard !text.isEmpty else { return state = .ready([]) }
        state = .loading
        filter = nil
        do {
            let found = try await app.core.lyrics.search(song: song, keyword: text, sources: Set(LyricSource.selectable))
            guard !Task.isCancelled else { return }
            state = .ready(found)
            searched = attempt
        } catch {
            if !Task.isCancelled, !error.isCancellation { state = .failed(error.kind) }
        }
    }
}

private struct LyricMatchRow: View {
    let match: LyricMatch
    let durationMs: Int64

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(verbatim: match.title).font(.body.weight(.medium)).lineLimit(1)
            Text(verbatim: [match.artist, match.album].filter { !$0.isEmpty }.joined(separator: " · ")).font(.subheadline).foregroundStyle(.secondary).lineLimit(1)
            HStack(spacing: 6) {
                Text(match.source.displayName)
                if match.durationMs > 0 {
                    Text(verbatim: clock(match.durationMs))
                        // 时长差得多的多半是另一个版本
                        .foregroundStyle(durationMs > 0 && abs(match.durationMs - durationMs) > 3_000 ? AnyShapeStyle(.orange) : AnyShapeStyle(.secondary))
                }
                if match.preview.hasWordTiming { Badge(String(localized: "逐字")) }
                if match.preview.hasTranslation { Badge(String(localized: "有翻译")) }
                if !match.preview.isSynced { Badge(String(localized: "没有时间")) }
            }
            .font(.caption)
            .foregroundStyle(.secondary)
        }
        .padding(.vertical, 2)
        .accessibilityElement(children: .combine)
    }
}

private struct LyricPreviewPage: View {
    let song: Song
    let match: LyricMatch
    let finish: () -> Void
    @Environment(AppModel.self) private var app

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 14) {
                ForEach(Array(match.preview.lines.enumerated()), id: \.offset) { _, line in
                    HStack(alignment: .firstTextBaseline, spacing: 12) {
                        if match.preview.isSynced {
                            Text(verbatim: clock(line.startMs)).font(.caption.monospacedDigit()).foregroundStyle(.tertiary).frame(width: 40, alignment: .trailing)
                        }
                        VStack(alignment: .leading, spacing: 2) {
                            Text(verbatim: line.text)
                            if let translation = line.translation { Text(verbatim: translation).font(.subheadline).foregroundStyle(.secondary) }
                        }
                    }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(20)
        }
        .navigationTitle(match.title)
        .navigationBarTitleDisplayMode(.inline)
        .safeAreaInset(edge: .bottom) {
            Button {
                app.perform {
                    try await app.core.lyrics.use(song: song, match: match)
                    app.lyrics.reload()
                    app.show("已换成\(String(localized: match.source.displayName))的歌词")
                    finish()
                }
            } label: { Text("用这一份").font(.headline).frame(maxWidth: .infinity).padding(.vertical, 6) }
            .buttonStyle(.borderedProminent).buttonBorderShape(.capsule).padding(.horizontal, 24).padding(.bottom, 8)
        }
    }
}
