import NeriCore
import SwiftUI

/// 一首歌的情绪、标签、速度和高潮
struct InsightSheet: View {
    let song: Song
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    @State private var state = Loadable<SongInsight?>.loading

    private var isCurrent: Bool { app.player.isCurrent(song) }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 26) {
                    HStack(spacing: 14) {
                        CoverImage(reference: song.coverUrl, size: 58, cornerRadius: 9)
                        VStack(alignment: .leading, spacing: 3) {
                            Text(song.title).font(.headline)
                            Text(song.artist).font(.subheadline).foregroundStyle(.secondary)
                        }
                        .lineLimit(1)
                    }
                    switch state {
                    case .loading: ProgressView().frame(maxWidth: .infinity).padding(.top, 40)
                    case .failed(let kind): FailureView(kind: kind) { Task { await load() } }
                    case .ready(let value?): content(value)
                    case .ready(nil):
                        ContentUnavailableView(
                            "还没有结论", systemImage: "waveform.path.ecg",
                            description: Text("平台没有标注这首歌。播放它，等整首缓存好，这台设备会自己听一遍再给出结果")
                        )
                    }
                }
                .padding(20)
            }
            .navigationTitle("情绪与高潮")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("完成") { dismiss() } } }
        }
        .task { await load() }
        // 播放中分析好了，不用关掉重开就能看到
        .onChange(of: app.player.insight) { _, value in
            if isCurrent, let value { withAnimation(Motion.gentle) { state = .ready(value) } }
        }
        .presentationDetents([.medium, .large])
    }

    @ViewBuilder
    private func content(_ value: SongInsight) -> some View {
        let moods = value.moods.compactMap { item in Mood(rawValue: item.mood).map { (mood: $0, share: Double(item.weight)) } }
        if !moods.isEmpty {
            VStack(alignment: .leading, spacing: 14) {
                Text("情绪").font(.headline)
                MoodSpectrum(parts: moods, rest: 0, selection: .constant(nil)).allowsHitTesting(false)
                ForEach(moods, id: \.mood) { item in
                    HStack(spacing: 10) {
                        MoodGlyph(mood: item.mood)
                        Text(item.mood.title)
                        Spacer()
                        Text(item.share, format: .percent.precision(.fractionLength(0))).monospacedDigit().foregroundStyle(.secondary)
                    }
                    .accessibilityElement(children: .combine)
                }
            }
        }
        if !value.tags.isEmpty || value.bpm > 0 {
            VStack(alignment: .leading, spacing: 12) {
                Text("标签").font(.headline)
                FlowLayout {
                    if value.bpm > 0 { TagChip(text: String(localized: "每分钟 \(value.bpm) 拍")) }
                    ForEach(value.tags, id: \.self) { TagChip(text: $0) }
                }
            }
        }
        if !value.chorus.isEmpty {
            VStack(alignment: .leading, spacing: 12) {
                Text("高潮").font(.headline)
                ForEach(Array(value.chorus.enumerated()), id: \.offset) { index, mark in
                    HStack {
                        Text(verbatim: "\(clock(mark.startMs)) – \(clock(mark.endMs))").monospacedDigit().oneLine()
                        if index == 0 { Text(value.isChorusTentative ? "大概位置" : "主要的一段").font(.footnote).foregroundStyle(.secondary) }
                        Spacer()
                        Button("从这里听", systemImage: "play.fill") { listen(from: mark.startMs) }
                            .font(.footnote.weight(.semibold))
                            .buttonStyle(.bordered)
                            .buttonBorderShape(.capsule)
                            .oneLine()
                    }
                }
            }
        }
        Text(source(value)).font(.footnote).foregroundStyle(.tertiary)
    }

    private func source(_ value: SongInsight) -> LocalizedStringKey {
        switch (value.usesPlatform, value.usesAnalysis) {
        case (true, true): "来自网易云音乐的标注和本机分析"
        case (true, false): "来自网易云音乐的标注"
        default: "来自本机分析"
        }
    }

    private func listen(from ms: Int64) {
        if !isCurrent {
            app.player.playNow(song)
            // 一起听时可能不让放这首，那就不能去拖大家正在听的那首
            guard app.core.player.current.song?.key == song.key else { return }
        }
        app.player.seek(to: ms)
        // 界面上的状态要晚一点才跟上，直接看播放器自己的
        if !app.core.player.current.wantsToPlay { app.core.player.resume() }
    }

    private func load() async {
        let durationMs = isCurrent && app.player.durationMs > 0 ? app.player.durationMs : song.durationMs
        do {
            // 本机还没有结论时接着等平台的，不先说没有
            if let known = try await app.core.insights.stored(song: song, durationMs: durationMs) { state = .ready(known) } else { state = .loading }
            state = .ready(try await app.core.insights.lookUp(song: song, durationMs: durationMs))
        } catch {
            guard !error.isCancellation else { return }
            // 高潮和情绪是分开问的，可能只有一项没答上来。有的那些照样显示
            if let known = try? await app.core.insights.stored(song: song, durationMs: durationMs) { state = .ready(known) } else { state = .failed(error.kind) }
        }
    }
}

/// 某种情绪在这段时间里听得最多的歌
struct MoodPage: View {
    let mood: String
    let range: ListeningRange?

    var body: some View {
        let title = Mood(rawValue: mood)?.title
        FixedSongsPage(title: title.map { String(localized: $0) } ?? mood, symbol: "waveform.path.ecg", followsPlays: true) { core in
            try await core.insights.report(range: range).moods.first { $0.mood == mood }?.songs.map(\.song) ?? []
        }
    }
}
