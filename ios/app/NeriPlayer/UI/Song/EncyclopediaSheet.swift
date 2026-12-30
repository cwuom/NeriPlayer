import NeriCore
import SwiftUI

/// 音乐百科：曲风、制作团队、获奖、专辑和歌手，都来自平台
struct EncyclopediaSheet: View {
    let song: Song
    @Environment(AppModel.self) private var app
    @Environment(Router.self) private var router
    @Environment(\.dismiss) private var dismiss
    @State private var state = Loadable<SongEncyclopedia?>.loading
    @State private var record: SongRecord?
    @Namespace private var zoom

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 28) {
                    SongHeading(song: song).padding(.horizontal, 20)
                    if let record { SongRecordView(record: record).padding(.horizontal, 20) }
                    switch state {
                    case .loading: ProgressView().frame(maxWidth: .infinity).padding(.top, 40)
                    case .failed(let kind): FailureView(kind: kind) { Task { await load() } }
                    case .ready(let value?): content(value)
                    case .ready(nil): ContentUnavailableView("没有百科资料", systemImage: "book.closed", description: Text("平台还没有收录这首歌"))
                    }
                }
                .padding(.vertical, 20)
            }
            .navigationTitle("歌曲百科")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("完成") { dismiss() } } }
        }
        .task { await load() }
        .presentationDetents([.medium, .large])
    }

    @ViewBuilder
    private func content(_ value: SongEncyclopedia) -> some View {
        let facts = facts(value)
        if !facts.isEmpty || !value.genres.isEmpty || !value.tags.isEmpty {
            section("基本资料") {
                if !value.genres.isEmpty || !value.tags.isEmpty {
                    FlowLayout { ForEach(Array((value.genres + value.tags).enumerated()), id: \.offset) { TagChip(text: $0.element) } }
                }
                rows(facts)
            }
        }
        if !value.credits.isEmpty {
            section("制作团队") { rows(value.credits.map { (Text(verbatim: $0.role), $0.names.joined(separator: "、")) }) }
        }
        if !value.awards.isEmpty || !value.appearances.isEmpty {
            section("获奖与出现过的节目") {
                VStack(alignment: .leading, spacing: 12) {
                    ForEach(Array(value.awards.enumerated()), id: \.offset) { item in
                        note("trophy", item.element.title, item.element.detail)
                    }
                    ForEach(Array(value.appearances.enumerated()), id: \.offset) { item in note("tv", item.element, "") }
                }
            }
        }
        if let album = value.album {
            section("所属专辑") { link(album, details: [value.albumCompany, value.publishedAt > 0 ? date(value.publishedAt) : nil]) }
        }
        if let artist = value.artist {
            section("歌手介绍") {
                link(artist, details: [
                    value.artistSongs > 0 ? String(localized: "\(value.artistSongs) 首歌") : nil,
                    value.artistAlbums > 0 ? String(localized: "\(value.artistAlbums) 张专辑") : nil
                ])
                if !value.artistDescription.isEmpty { ExpandableText(text: value.artistDescription) }
            }
        }
        if !value.similarSongs.isEmpty {
            VStack(alignment: .leading, spacing: 12) {
                SectionTitle("相似歌曲")
                SongPages(songs: value.similarSongs)
            }
        }
        if !value.relatedPlaylists.isEmpty {
            VStack(alignment: .leading, spacing: 12) {
                SectionTitle("收录它的歌单")
                Rail(value.relatedPlaylists, id: \.key, words: { cardWords($0.title) }) { playlist in
                    Button { open(playlist) } label: {
                        VStack(alignment: .leading, spacing: 8) {
                            CoverImage(reference: playlist.coverUrl, size: 130, cornerRadius: 12, symbol: playlist.symbol)
                            Text(playlist.title).font(.footnote.weight(.medium)).lineLimit(2).multilineTextAlignment(.leading)
                        }
                        .frame(width: 130, alignment: .leading)
                        .contentShape(.rect)
                    }
                    .buttonStyle(.pressable(0.95))
                }
            }
        }
        Text("资料来自网易云音乐").font(.footnote).foregroundStyle(.tertiary).padding(.horizontal, 20)
    }

    private func facts(_ value: SongEncyclopedia) -> [(Text, String)] {
        var rows: [(Text, String)] = []
        if let language = value.language { rows.append((Text("演唱语言"), language)) }
        if value.bpm > 0 { rows.append((Text("速度"), String(localized: "每分钟 \(value.bpm) 拍"))) }
        if value.publishedAt > 0 { rows.append((Text("发行时间"), date(value.publishedAt))) }
        return rows
    }

    private func section(_ title: LocalizedStringKey, @ViewBuilder content: () -> some View) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            Text(title).font(.headline).accessibilityAddTraits(.isHeader)
            content()
        }
        .padding(.horizontal, 20)
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func rows(_ items: [(Text, String)]) -> some View {
        Grid(alignment: .topLeading, horizontalSpacing: 18, verticalSpacing: 10) {
            ForEach(Array(items.enumerated()), id: \.offset) { item in
                GridRow {
                    item.element.0.foregroundStyle(.secondary).lineLimit(1)
                    Text(item.element.1).frame(maxWidth: .infinity, alignment: .leading).textSelection(.enabled)
                }
            }
        }
        .font(.subheadline)
    }

    private func note(_ symbol: String, _ title: String, _ detail: String) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 12) {
            Image(systemName: symbol).foregroundStyle(.tint).frame(width: 22)
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                if !detail.isEmpty { Text(detail).foregroundStyle(.secondary) }
            }
        }
        .font(.subheadline)
        .accessibilityElement(children: .combine)
    }

    private func link(_ ref: CollectionRef, details: [String?]) -> some View {
        Button { open(ref) } label: {
            HStack(spacing: 14) {
                CoverImage(reference: ref.coverUrl, size: 56, cornerRadius: ref.kind == .artist ? 28 : 8, symbol: ref.symbol)
                VStack(alignment: .leading, spacing: 3) {
                    Text(ref.title).font(.body.weight(.medium)).lineLimit(1)
                    let line = details.compactMap { $0 }.joined(separator: " · ")
                    if !line.isEmpty { Text(line).font(.subheadline).foregroundStyle(.secondary).lineLimit(1) }
                }
                Spacer(minLength: 0)
                Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(.tertiary)
            }
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
    }

    private func open(_ ref: CollectionRef) {
        dismiss()
        router.open(.collection(ref))
    }

    private func date(_ ms: Int64) -> String {
        Date(timeIntervalSince1970: Double(ms) / 1000).formatted(.dateTime.year().month().day())
    }

    private func load() async {
        record = try? await app.core.details.record(song: song)
        do {
            let value = try await app.core.details.encyclopedia(song: song)
            withAnimation(Motion.gentle) { state = .ready(value) }
        } catch {
            if !error.isCancellation { withAnimation(Motion.gentle) { state = .failed(error.kind) } }
        }
    }
}

/// 太长先收起来，点一下展开
struct ExpandableText: View {
    let text: String
    var limit = 4
    @State private var isExpanded = false

    var body: some View {
        Text(text)
            .font(.subheadline)
            .foregroundStyle(.secondary)
            .lineLimit(isExpanded ? nil : limit)
            .contentShape(.rect)
            .onTapGesture { withAnimation(Motion.gentle) { isExpanded.toggle() } }
            .accessibilityAddTraits(.isButton)
    }
}

/// 自己听这首歌的记录
struct SongRecordView: View {
    let record: SongRecord
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        // 字很大时一格放不下完整的日期，一行一格
        EvenGrid(minimum: typeSize.isAccessibilitySize ? 220 : 130) {
            tile("播放次数", Text("\(record.playCount) 次"))
            tile("一共听了", Text(Duration.milliseconds(record.heardMs), format: .units(allowed: [.hours, .minutes], width: .abbreviated)))
            if record.firstPlayedAt > 0 { tile("第一次听", day(record.firstPlayedAt)) }
            tile("最近一次", day(record.lastPlayedAt))
        }
    }

    private func day(_ ms: Int64) -> Text {
        Text(Date(timeIntervalSince1970: Double(ms) / 1000), format: .dateTime.year().month().day())
    }

    private func tile(_ title: LocalizedStringKey, _ value: Text) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(title).font(.caption).foregroundStyle(.secondary)
            value.font(.headline.monospacedDigit()).lineLimit(1).minimumScaleFactor(0.7)
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(.fill.quaternary, in: .rect(cornerRadius: 14, style: .continuous))
        .accessibilityElement(children: .combine)
    }
}
