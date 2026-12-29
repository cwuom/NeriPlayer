import SwiftUI
import WidgetKit

/// 桌面上跟着唱的歌词
struct LyricWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: NowPlayingSnapshot.lyricWidgetKind, provider: NowPlayingProvider(followsLyrics: true)) { entry in
            LyricWidgetView(entry: entry)
                .widgetURL(URL(string: "neriplayer://page/lyrics"))
                .containerBackground(for: .widget) { Backdrop() }
        }
        .configurationDisplayName("歌词")
        .description("把正在唱的这几句放到桌面上")
        .supportedFamilies([.systemMedium, .systemLarge])
    }
}

private struct LyricWidgetView: View {
    let entry: NowPlayingEntry
    @Environment(\.widgetFamily) private var family

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 8) {
                Cover(song: entry.song, size: 26)
                Text(entry.song.map { [$0.title, $0.artist].filter { !$0.isEmpty }.joined(separator: " · ") } ?? String(localized: "还没有播放的歌"))
                    .font(.footnote.weight(.medium)).foregroundStyle(.white.opacity(0.75)).lineLimit(1)
                Spacer(minLength: 0)
                if let song = entry.song {
                    CommandButton(command: song.isPlaying ? .pause : .play, symbol: song.isPlaying ? "pause.fill" : "play.fill", title: song.isPlaying ? "暂停" : "播放", size: 14).frame(width: 34, height: 28)
                }
            }
            Spacer(minLength: 0)
            if let lines = entry.song?.lines, !lines.isEmpty {
                let current = entry.line ?? 0
                VStack(alignment: .leading, spacing: family == .systemLarge ? 14 : 6) {
                    ForEach(Array(lines.enumerated())[current..<min(lines.count, current + (family == .systemLarge ? 5 : 2))], id: \.offset) { index, line in
                        let isNow = index == entry.line
                        VStack(alignment: .leading, spacing: 2) {
                            Text(line.text.isEmpty ? "♪" : line.text).font(isNow ? .title3.weight(.bold) : .callout.weight(.semibold)).lineLimit(isNow ? 2 : 1)
                            if isNow, let translation = line.translation { Text(translation).font(.footnote.weight(.medium)).opacity(0.75).lineLimit(1) }
                        }
                        .foregroundStyle(.white.opacity(isNow ? 1 : 0.5))
                        .transition(.push(from: .bottom))
                    }
                }
                .animation(.smooth(duration: 0.45), value: entry.line)
            } else if entry.song?.lines != nil {
                Text("这首歌没有能跟着走的歌词").font(.callout.weight(.medium)).foregroundStyle(.white.opacity(0.7))
            }
            Spacer(minLength: 0)
        }
        .foregroundStyle(.white)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
    }
}
