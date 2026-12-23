import SwiftUI
import WidgetKit

@main
struct NeriPlayerWidgets: WidgetBundle {
    var body: some Widget {
        NowPlayingWidget()
        LyricWidget()
        PlaybackControl()
        LyricLiveActivity()
    }
}

nonisolated struct NowPlayingEntry: TimelineEntry {
    let date: Date
    let song: NowPlayingSnapshot?
    /// 歌词小组件这一刻显示的是第几句
    var line: Int?
}

nonisolated struct NowPlayingProvider: TimelineProvider {
    var followsLyrics = false

    func placeholder(in context: Context) -> NowPlayingEntry { NowPlayingEntry(date: .now, song: .sample, line: 0) }

    func getSnapshot(in context: Context, completion: @escaping (NowPlayingEntry) -> Void) {
        var song = NowPlayingSnapshot.load()
        if context.isPreview, song == nil || followsLyrics && song?.lines?.isEmpty != false { song = .sample }
        completion(NowPlayingEntry(date: .now, song: song, line: 0))
    }

    func getTimeline(in context: Context, completion: @escaping (Timeline<NowPlayingEntry>) -> Void) {
        let song = NowPlayingSnapshot.load(), now = Date.now
        if followsLyrics, !context.isPreview, let song, song.lines == nil {
            CFNotificationCenterPostNotification(CFNotificationCenterGetDarwinNotifyCenter(), CFNotificationName(NowPlayingSnapshot.needsLyrics as CFString), nil, nil, true)
        }
        guard followsLyrics, let song, let lines = song.lines, !lines.isEmpty else { return completion(Timeline(entries: [NowPlayingEntry(date: now, song: song)], policy: .never)) }
        let second = song.isMoving ? song.position + now.timeIntervalSince(song.at) * song.rate : song.position
        let current = lines.lastIndex { $0.start <= second }
        var entries = [NowPlayingEntry(date: now, song: song, line: current)]
        if song.isMoving {
            // 换句的时刻都是已知的，一次排好，系统到点自己换
            entries += lines.indices.filter { $0 > (current ?? -1) }.prefix(150).map { NowPlayingEntry(date: song.date(of: lines[$0].start), song: song, line: $0) }
        }
        completion(Timeline(entries: entries, policy: .never))
    }
}

nonisolated extension NowPlayingSnapshot {
    /// 挑选小组件时显示的样子
    static var sample: NowPlayingSnapshot {
        NowPlayingSnapshot(
            key: "", title: String(localized: "夜空与城市的呼吸"), artist: "NeriPlayer", isPlaying: false, isMoving: false, isFavorite: true, position: 75, duration: 180, rate: 1, at: .now,
            hasCover: false, next: [Upcoming(title: String(localized: "海边的第一盏灯"), artist: "NeriPlayer"), Upcoming(title: String(localized: "晚风路过"), artist: "NeriPlayer")],
            lines: [Line(start: 0, text: String(localized: "风把灯火吹成了海"), translation: nil), Line(start: 5, text: String(localized: "我们慢慢走回来"), translation: nil)]
        )
    }
}

/// 封面颜色糊成的底，和播放页是同一套颜色
struct Backdrop: View {
    var body: some View {
        if let image = NowPlayingSnapshot.backdrop.flatMap({ UIImage(contentsOfFile: $0.path) }) {
            Image(uiImage: image).resizable().overlay(.black.opacity(0.16))
        } else {
            LinearGradient(colors: [Color(red: 0.24, green: 0.30, blue: 0.46), Color(red: 0.13, green: 0.16, blue: 0.26)], startPoint: .topLeading, endPoint: .bottomTrailing)
        }
    }
}

struct Cover: View {
    let song: NowPlayingSnapshot?
    let size: CGFloat

    var body: some View {
        Group {
            if song?.hasCover == true, let image = NowPlayingSnapshot.cover.flatMap({ UIImage(contentsOfFile: $0.path) }) {
                Image(uiImage: image).resizable().widgetAccentedRenderingMode(.fullColor).scaledToFill()
            } else {
                Rectangle().fill(.white.opacity(0.14)).overlay { Image(systemName: "music.note").font(.system(size: size * 0.4, weight: .semibold)).foregroundStyle(.white.opacity(0.6)) }
            }
        }
        .frame(width: size, height: size)
        .clipShape(.rect(cornerRadius: size * 0.17, style: .continuous))
        .accessibilityHidden(true)
    }
}

/// 会自己走的进度条
struct SongProgress: View {
    let song: NowPlayingSnapshot

    var body: some View {
        if let interval = song.interval {
            ProgressView(timerInterval: interval, countsDown: false, label: { EmptyView() }, currentValueLabel: { EmptyView() })
        } else {
            ProgressView(value: song.duration > 0 ? min(1, song.position / song.duration) : 0)
        }
    }
}

struct CommandButton: View {
    let command: PlaybackCommand
    let symbol: String
    let title: LocalizedStringKey
    var size: CGFloat = 18
    var isMain = false

    var body: some View {
        Button(intent: PlaybackCommandIntent(command)) {
            Image(systemName: symbol)
                .font(.system(size: size, weight: .semibold))
                .contentTransition(.symbolEffect(.replace))
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background { if isMain { Circle().fill(.white.opacity(0.18)).frame(width: 42, height: 42) } }
                .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(title)
    }
}

struct Controls: View {
    let song: NowPlayingSnapshot

    var body: some View {
        HStack(spacing: 0) {
            CommandButton(command: .favorite, symbol: song.isFavorite ? "heart.fill" : "heart", title: "喜欢")
            CommandButton(command: .previous, symbol: "backward.fill", title: "上一首")
            CommandButton(command: .toggle, symbol: song.isPlaying ? "pause.fill" : "play.fill", title: song.isPlaying ? "暂停" : "播放", size: 20, isMain: true)
            CommandButton(command: .next, symbol: "forward.fill", title: "下一首")
            Link(destination: URL(string: "neriplayer://page/lyrics")!) {
                Image(systemName: "quote.bubble").font(.system(size: 18, weight: .semibold)).frame(maxWidth: .infinity, maxHeight: .infinity).contentShape(.rect)
            }
            .accessibilityLabel("歌词")
        }
    }
}
