import ActivityKit
import SwiftUI
import WidgetKit

struct LyricLiveActivity: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: LyricActivityAttributes.self) { context in
            LockScreenLyrics(state: context.state)
                .activityBackgroundTint(.black.opacity(0.45))
                .activitySystemActionForegroundColor(.white)
                .widgetURL(URL(string: "neriplayer://page/lyrics"))
        } dynamicIsland: { context in
            DynamicIsland {
                // 展开以后最高 160 点，多出来的会被切掉，最先没的就是按键。中间这块又从摄像头下面才开始，所以歌名只占一行
                DynamicIslandExpandedRegion(.leading) { ActivityCover(size: 40).padding(.leading, 6) }
                DynamicIslandExpandedRegion(.center) {
                    Text("\(Text(verbatim: context.state.title).fontWeight(.semibold))\(Text(verbatim: context.state.artist.isEmpty ? "" : "  \(context.state.artist)").foregroundStyle(.secondary))")
                        .font(.footnote)
                        .lineLimit(1)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
                DynamicIslandExpandedRegion(.bottom) {
                    VStack(spacing: 5) {
                        LyricLines(state: context.state, isTight: true)
                        if let clock = context.state.clock { SongProgress(clock: clock).tint(.white).background { Capsule().fill(.white.opacity(0.22)).frame(height: 4) } }
                        Controls(song: context.state.song, isPlaying: context.state.isPlaying, isFavorite: context.state.isFavorite == true, isTight: true).frame(height: 32)
                    }
                    .padding(.horizontal, 6)
                }
            } compactLeading: {
                ActivityCover(size: 22)
            } compactTrailing: {
                CompactLine(state: context.state)
            } minimal: { ActivityCover(size: 22) }
            .widgetURL(URL(string: "neriplayer://page/lyrics"))
        }
    }
}

private struct ActivityCover: View {
    let size: CGFloat

    var body: some View {
        Group {
            if let image = SharedFiles.read(.smallCover).flatMap(UIImage.init(data:)) { Image(uiImage: image).resizable().scaledToFill() } else {
                Image(systemName: "music.note").font(.system(size: size * 0.55))
            }
        }
        .frame(width: size, height: size)
        .clipShape(.rect(cornerRadius: size * 0.2, style: .continuous))
        .accessibilityHidden(true)
    }
}

/// 灵动岛两侧很窄，放得下才写歌词。系统的播放器也占着时只剩一个图标的宽度
private struct CompactLine: View {
    let state: LyricActivityAttributes.ContentState

    var body: some View {
        let text = state.isPlaying ? state.line : nil
        ViewThatFits(in: .horizontal) {
            if let text { Text(text).font(.caption2.weight(.semibold)).lineLimit(1) }
            if let text, text.count > 5 { Text(text).font(.caption2.weight(.semibold)).lineLimit(1).frame(width: 64) }
            Image(systemName: state.isPlaying ? "quote.bubble.fill" : "pause.fill").font(.caption)
        }
        .frame(maxWidth: 76)
    }
}

private struct LyricLines: View {
    let state: LyricActivityAttributes.ContentState
    /// 灵动岛最高只有这么高，下面还要放进度和按键，一句只占一行
    var isTight = false

    var body: some View {
        VStack(alignment: .leading, spacing: isTight ? 1 : 3) {
            Text(state.line ?? "♪").font(isTight ? .subheadline.weight(.semibold) : .headline).lineLimit(isTight ? 1 : 2).id(state.line).transition(.push(from: .bottom))
            if let second = state.translation ?? state.next { Text(second).font(isTight ? .caption : .subheadline).opacity(0.6).lineLimit(1) }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

private struct LockScreenLyrics: View {
    let state: LyricActivityAttributes.ContentState

    var body: some View {
        HStack(spacing: 12) {
            ActivityCover(size: 50)
            LyricLines(state: state)
        }
        .foregroundStyle(.white)
        .padding(14)
    }
}
