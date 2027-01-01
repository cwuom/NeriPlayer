import SwiftUI
import WidgetKit

struct NowPlayingWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: NowPlayingSnapshot.widgetKind, provider: NowPlayingProvider()) { entry in
            NowPlayingWidgetView(song: entry.song)
                .widgetURL(URL(string: "neriplayer://page/player"))
                .containerBackground(for: .widget) { Backdrop() }
        }
        .configurationDisplayName("正在播放")
        .description("看看在放什么，直接暂停、切歌和收藏")
        .supportedFamilies([.systemSmall, .systemMedium, .systemLarge, .accessoryRectangular, .accessoryCircular, .accessoryInline])
    }
}

private struct NowPlayingWidgetView: View {
    let song: NowPlayingSnapshot?
    @Environment(\.widgetFamily) private var family

    var body: some View {
        switch family {
        case .accessoryInline: inline
        case .accessoryCircular: circular
        case .accessoryRectangular: rectangular
        case .systemSmall: small.foregroundStyle(.white)
        case .systemLarge: large.foregroundStyle(.white)
        default: medium.foregroundStyle(.white)
        }
    }

    private var small: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(alignment: .top) {
                Cover(song: song, size: 64)
                Spacer(minLength: 0)
                if let song {
                    CommandButton(command: song.isPlaying ? .pause : .play, symbol: song.isPlaying ? "pause.fill" : "play.fill", title: song.isPlaying ? "暂停" : "播放", size: 17, isMain: true).frame(width: 42, height: 42)
                }
            }
            Spacer(minLength: 8)
            titles(lines: 2)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
    }

    @ViewBuilder
    private var medium: some View {
        if let song {
            VStack(spacing: 10) {
                header(song, cover: 54)
                SongProgress(clock: song.clock).tint(.white).background { Capsule().fill(.white.opacity(0.22)).frame(height: 4) }
                Controls(song: song.canFavorite == false ? nil : song.key, isPlaying: song.isPlaying, isFavorite: song.isFavorite).frame(maxHeight: 44)
            }
        } else { empty }
    }

    @ViewBuilder
    private var large: some View {
        if let song {
            VStack(alignment: .leading, spacing: 14) {
                header(song, cover: 84)
                SongProgress(clock: song.clock).tint(.white).background { Capsule().fill(.white.opacity(0.22)).frame(height: 4) }
                Controls(song: song.canFavorite == false ? nil : song.key, isPlaying: song.isPlaying, isFavorite: song.isFavorite).frame(height: 44)
                // 各种机型的高度不一样，放得下几首就写几首
                ViewThatFits(in: .vertical) {
                    upcoming(song, count: 4)
                    upcoming(song, count: 3)
                    upcoming(song, count: 2)
                    upcoming(song, count: 1)
                }
                .frame(maxHeight: .infinity, alignment: .top)
            }
        } else { empty }
    }

    private func upcoming(_ song: NowPlayingSnapshot, count: Int) -> some View {
        VStack(alignment: .leading, spacing: 9) {
            Text(song.next.isEmpty ? "后面没有歌了" : "接下来").font(.caption.weight(.semibold)).foregroundStyle(.white.opacity(0.6))
            ForEach(Array(song.next.prefix(count).enumerated()), id: \.offset) { _, item in
                VStack(alignment: .leading, spacing: 1) {
                    Text(item.title).font(.subheadline.weight(.medium))
                    if !item.artist.isEmpty { Text(item.artist).font(.caption).foregroundStyle(.white.opacity(0.65)) }
                }
                .lineLimit(1)
            }
        }
        .padding(.top, 2)
    }

    private func header(_ song: NowPlayingSnapshot, cover: CGFloat) -> some View {
        HStack(spacing: 12) {
            Cover(song: song, size: cover)
            titles(lines: 1)
            Spacer(minLength: 0)
        }
    }

    private func titles(lines: Int) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(song?.title ?? String(localized: "还没有播放的歌")).font(.headline).lineLimit(lines)
            Text(song?.artist ?? String(localized: "点这里挑一首")).font(.subheadline).foregroundStyle(.white.opacity(0.72)).lineLimit(1)
        }
        .minimumScaleFactor(0.9)
    }

    private var empty: some View {
        HStack(spacing: 14) {
            Cover(song: nil, size: 64)
            titles(lines: 1)
            Spacer(minLength: 0)
        }
    }

    // MARK: 锁屏

    private var inline: some View {
        Label(song.map { [$0.title, $0.artist].filter { !$0.isEmpty }.joined(separator: " - ") } ?? String(localized: "还没有播放的歌"), systemImage: "music.note")
    }

    private var circular: some View {
        ZStack {
            AccessoryWidgetBackground()
            if let song {
                Button(intent: PlaybackCommandIntent(song.isPlaying ? .pause : .play)) {
                    ZStack {
                        SongProgress(clock: song.clock).progressViewStyle(.circular)
                        Image(systemName: song.isPlaying ? "pause.fill" : "play.fill").font(.title3)
                    }
                    .contentShape(.circle)
                }
                .buttonStyle(.plain)
                .accessibilityLabel(song.isPlaying ? "暂停" : "播放")
            } else { Image(systemName: "music.note").font(.title2) }
        }
    }

    private var rectangular: some View {
        VStack(alignment: .leading, spacing: 3) {
            Text(song?.title ?? String(localized: "还没有播放的歌")).font(.headline).widgetAccentable()
            if let song {
                Text(song.artist).foregroundStyle(.secondary)
                SongProgress(clock: song.clock)
            }
        }
        .lineLimit(1)
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}
