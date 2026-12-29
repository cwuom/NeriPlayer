import NeriCore
import SwiftUI

/// 自己给视频划几段，每次放到就自动跳过去。和安卓互相同步
struct SkipRangesSheet: View {
    @Environment(AppModel.self) private var app
    @Environment(\.dismiss) private var dismiss
    @State private var ranges: [SkipRange] = []
    @State private var start: Int64 = 0
    @State private var end: Int64 = 0
    @State private var failure: ErrorKind?
    /// 已经读到划过哪些的那个视频。换歌以后要重新读，不能把新的写到旧的头上
    @State private var song: Song?

    var body: some View {
        NavigationStack {
            List {
                Section {
                    TimelineView(.periodic(from: .now, by: 0.5)) { _ in SkipStrip(ranges: ranges, draft: end > start ? start...end : nil, position: app.player.positionMs, duration: app.player.durationMs) }
                    TimeRow(title: "从这里开始跳", value: $start, limit: app.player.durationMs)
                    TimeRow(title: "跳到这里", value: $end, limit: app.player.durationMs)
                    Button("添加这一段", systemImage: "plus") { save(ranges + [SkipRange(startMs: start, endMs: end)]) }.disabled(end <= start || song == nil)
                } footer: { Text("放到要跳的地方点一下时间旁边的按钮，差一点可以再加减几秒。") }
                Section {
                    ForEach(ranges, id: \.startMs) { range in
                        Button { app.player.seek(to: max(0, range.startMs - 3000)) } label: {
                            HStack {
                                Text(verbatim: "\(clock(range.startMs)) – \(clock(range.endMs))").monospacedDigit()
                                Spacer()
                                Text("\((range.endMs - range.startMs + 500) / 1000) 秒").foregroundStyle(.secondary).monospacedDigit()
                            }
                            .contentShape(.rect)
                        }
                        .tint(.primary)
                    }
                    .onDelete { offsets in
                        var next = ranges
                        next.remove(atOffsets: offsets)
                        save(next)
                    }
                    if let failure {
                        FailureView(kind: failure) { Task { await load() } }
                    } else if song == nil {
                        ProgressView().frame(maxWidth: .infinity)
                    } else if ranges.isEmpty {
                        Text("还没有划过片段").foregroundStyle(.secondary)
                    }
                } header: { Text("会跳过的片段") } footer: { if !ranges.isEmpty { Text("点一段会从它前面三秒开始放，听听接得顺不顺。往左滑可以删除。") } }
            }
            .animation(Motion.gentle, value: ranges.map(\.startMs))
            .navigationTitle("跳过片段")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("完成") { dismiss() } } }
        }
        .presentationDetents([.medium, .large])
        .task(id: app.player.song?.key) { await load() }
    }

    private func load() async {
        (ranges, start, end, song, failure) = ([], 0, 0, nil, nil)
        guard let playing = app.player.song, playing.platform == .bilibili else { return dismiss() }
        do {
            let saved = try await app.core.videoSkips.saved(song: playing)
            guard !Task.isCancelled, app.player.song?.key == playing.key else { return }
            (ranges, song) = (saved, playing)
        } catch {
            if !error.isCancellation { failure = error.kind }
        }
    }

    private func save(_ next: [SkipRange]) {
        guard let song else { return }
        app.perform {
            let saved = try await app.core.videoSkips.save(song: song, ranges: next)
            guard self.song?.key == song.key else { return }
            ranges = saved
            (start, end) = (0, 0)
        }
    }
}

/// 一行时间：点一下用现在放到的位置，也能一秒一秒地挪
private struct TimeRow: View {
    let title: LocalizedStringKey
    @Binding var value: Int64
    let limit: Int64
    @Environment(AppModel.self) private var app
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        Group {
            if typeSize.isAccessibilitySize {
                // 字很大时和时间挤在一行里看不清，按钮另起一行，一排放不下就换行
                VStack(alignment: .leading, spacing: 8) {
                    VStack(alignment: .leading, spacing: 2) { label; time }
                    FlowLayout(spacing: 2) { buttons }
                }
            } else {
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 2) {
                        VStack(alignment: .leading, spacing: 2) { label.lineLimit(1); time }
                        Spacer()
                        buttons
                    }
                    // 小屏幕或者词长的语言，说明单独占一行
                    VStack(alignment: .leading, spacing: 0) {
                        label
                        HStack(spacing: 2) { time.minimumScaleFactor(0.7); Spacer(); buttons }
                    }
                }
            }
        }
        .buttonStyle(.borderless)
        .animation(Motion.snappy, value: value)
    }

    private var label: some View { Text(title).font(.footnote).foregroundStyle(.secondary) }

    private var time: some View {
        Text(verbatim: clock(value)).font(.title3.weight(.semibold).monospacedDigit()).lineLimit(1).contentTransition(.numericText(value: Double(value)))
    }

    private var buttons: some View {
        Group {
            ForEach([-5, -1, 1, 5], id: \.self) { step in
                Button { set(value + Int64(step) * 1000) } label: {
                    Text(step, format: .number.sign(strategy: .always())).font(.footnote.weight(.medium).monospacedDigit()).lineLimit(1).fixedSize().padding(.horizontal, 6).frame(minWidth: 34, minHeight: 32).background(.fill.tertiary, in: .capsule).padding(.horizontal, 4).frame(minHeight: 44).contentShape(.rect)
                }
                .accessibilityLabel(step < 0 ? Text("往前 \(-step) 秒") : Text("往后 \(step) 秒"))
            }
            Button { set(app.player.positionMs / 1000 * 1000) } label: {
                Image(systemName: "scope").font(.body.weight(.medium)).padding(.horizontal, 6).frame(minWidth: 36, minHeight: 32).background(.tint.opacity(0.16), in: .capsule).padding(.horizontal, 4).frame(minHeight: 44).contentShape(.rect)
            }
            .accessibilityLabel("用现在放到的位置")
        }
    }

    private func set(_ time: Int64) { value = min(max(0, time), max(0, limit)) }
}

/// 整个视频的一条线，标出已经划的、正在划的和现在放到哪
private struct SkipStrip: View {
    let ranges: [SkipRange]
    let draft: ClosedRange<Int64>?
    let position: Int64
    let duration: Int64

    var body: some View {
        Canvas { context, size in
            let bar = CGRect(x: 0, y: size.height / 2 - 4, width: size.width, height: 8)
            context.clip(to: Path(CGRect(x: 0, y: 0, width: size.width, height: size.height)))
            context.fill(Path(roundedRect: bar, cornerRadius: 4), with: .style(.fill.secondary))
            guard duration > 0 else { return }
            func x(_ time: Int64) -> CGFloat { size.width * min(1, max(0, CGFloat(time) / CGFloat(duration))) }
            func piece(_ from: Int64, _ to: Int64) -> Path { Path(roundedRect: CGRect(x: x(from), y: bar.minY, width: max(3, x(to) - x(from)), height: 8), cornerRadius: 3) }
            for range in ranges { context.fill(piece(range.startMs, range.endMs), with: .style(.tint)) }
            if let draft { context.fill(piece(draft.lowerBound, draft.upperBound), with: .style(.tint.opacity(0.45))) }
            context.fill(Path(roundedRect: CGRect(x: min(size.width - 3, x(position)), y: 0, width: 3, height: size.height), cornerRadius: 1.5), with: .style(.primary))
        }
        .frame(height: 22)
        .accessibilityHidden(true)
    }
}
