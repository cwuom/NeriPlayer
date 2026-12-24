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
                DynamicIslandExpandedRegion(.leading) { ActivityCover(size: 44).padding(.leading, 6).padding(.top, 4) }
                DynamicIslandExpandedRegion(.trailing) {
                    Button(intent: PlaybackCommandIntent(.toggle)) { Image(systemName: context.state.isPlaying ? "pause.fill" : "play.fill").font(.title3).frame(width: 44, height: 44).contentShape(.rect) }
                        .buttonStyle(.plain)
                        .padding(.top, 4)
                        .accessibilityLabel(context.state.isPlaying ? "暂停" : "播放")
                }
                DynamicIslandExpandedRegion(.center) {
                    VStack(alignment: .leading, spacing: 1) {
                        Text(context.state.title).font(.subheadline.weight(.semibold))
                        Text(context.state.artist).font(.caption).foregroundStyle(.secondary)
                    }
                    .lineLimit(1)
                    .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                    .padding(.top, 4)
                }
                DynamicIslandExpandedRegion(.bottom) { LyricLines(state: context.state).padding(.horizontal, 6).padding(.top, 2) }
            } compactLeading: {
                ActivityCover(size: 22)
            } compactTrailing: {
                CompactLine(text: context.state.line)
            } minimal: { ActivityCover(size: 22) }
            .widgetURL(URL(string: "neriplayer://page/lyrics"))
        }
    }
}

private struct ActivityCover: View {
    let size: CGFloat

    var body: some View {
        Group {
            if let image = NowPlayingSnapshot.smallCover.flatMap({ UIImage(contentsOfFile: $0.path) }) { Image(uiImage: image).resizable().scaledToFill() } else {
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
    let text: String?

    var body: some View {
        ViewThatFits(in: .horizontal) {
            if let text { Text(text).font(.caption2.weight(.semibold)).lineLimit(1) }
            if let text, text.count > 5 { Text(text).font(.caption2.weight(.semibold)).lineLimit(1).frame(width: 64) }
            Image(systemName: "quote.bubble.fill").font(.caption)
        }
        .frame(maxWidth: 76)
    }
}

private struct LyricLines: View {
    let state: LyricActivityAttributes.ContentState

    var body: some View {
        VStack(alignment: .leading, spacing: 3) {
            Text(state.line ?? "♪").font(.headline).lineLimit(2).id(state.line).transition(.push(from: .bottom))
            if let second = state.translation ?? state.next { Text(second).font(.subheadline).opacity(0.6).lineLimit(1) }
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
