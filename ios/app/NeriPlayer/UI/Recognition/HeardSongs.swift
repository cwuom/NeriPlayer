import NeriCore
import SwiftUI

/// 封面下面的内容：把握最大的那一首放大来说，其余的排在后面
struct HeardSongs: View {
    let songs: [SongGuess]
    @Environment(AppModel.self) private var app
    @State private var hasArrived = false

    var body: some View {
        VStack(spacing: 0) {
            if let best = songs.first {
                VStack(spacing: 6) {
                    HeardTitle(title: best.song.title)
                    Text(verbatim: best.song.artistLine).font(.body).foregroundStyle(.secondary).lineLimit(1)
                }
                .multilineTextAlignment(.center)
                .padding(.horizontal, 28)
                .accessibilityElement(children: .combine)
                .modifier(Arriving(order: 0, hasArrived: hasArrived))
                HStack(spacing: 8) {
                    CurationTrust(level: best.certainty.name)
                    Text(best.song.platform.displayName).font(.caption.weight(.medium)).foregroundStyle(.secondary)
                }
                .padding(.top, 12)
                .modifier(Arriving(order: 1, hasArrived: hasArrived))
                HeroActions(heard: best).padding(.top, 20).modifier(Arriving(order: 2, hasArrived: hasArrived))
            }
            if songs.count > 1 {
                Text("也可能是")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.top, 22)
                    .padding(.bottom, 8)
                    .padding(.horizontal, 20)
                    .accessibilityAddTraits(.isHeader)
                    .modifier(Arriving(order: 3, hasArrived: hasArrived))
                ForEach(Array(songs.dropFirst().enumerated()), id: \.element.song.key) { index, heard in
                    SongRow(song: heard.song, note: "\(String(localized: heard.certainty.words)) · \(String(localized: heard.song.platform.displayName))") { app.play(heard) }
                        .environment(\.settledSong, { try await app.recognition.adopt(heard) })
                        .padding(.vertical, 7)
                        .padding(.leading, 20)
                        .padding(.trailing, 10)
                        .modifier(Arriving(order: 4 + index, hasArrived: hasArrived))
                }
            }
        }
        .frame(maxWidth: 640)
        .onAppear {
            hasArrived = true
            if let best = songs.first { AccessibilityNotification.Announcement("\(best.song.title), \(best.song.artistLine)").post() }
        }
    }
}

/// 最多两行
struct HeardTitle: View {
    let title: String

    var body: some View {
        let words = Text(verbatim: title).font(.title2.bold())
        BalancedText {
            words.lineLimit(2)
            words.hidden()
        }
    }
}

private extension HearingCertainty {
    /// 和整理歌曲信息那几页用同样的说法
    var words: LocalizedStringResource {
        switch self {
        case .high: "很可靠"
        case .medium: "比较可靠"
        default: "不太确定，请核对"
        }
    }
}

/// 一个接一个升上来
private struct Arriving: ViewModifier {
    let order: Int
    let hasArrived: Bool
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func body(content: Content) -> some View {
        content
            .opacity(hasArrived ? 1 : 0)
            .offset(y: hasArrived || reduceMotion ? 0 : 26)
            // 列表很长时，后面的几行一起上来
            .animation(Motion.gentle.delay(0.1 + 0.055 * Double(min(order, 7))), value: hasArrived)
    }
}

struct HeroActions: View {
    let heard: SongGuess
    @Environment(AppModel.self) private var app
    @Environment(\.onAccent) private var onAccent
    @ScaledMetric(relativeTo: .headline) private var height = 50.0

    var body: some View {
        // 两边只有图标，字调到最大时也不用跟着长那么大，把宽度让给中间的字
        let song = heard.song, liked = app.isFavorite(song), side = min(height, 64)
        HStack(spacing: 12) {
            Button { app.perform { app.toggleFavorite(try await app.recognition.adopt(heard)) } } label: {
                Image(systemName: liked ? "heart.fill" : "heart")
                    .foregroundStyle(liked ? AnyShapeStyle(.tint) : AnyShapeStyle(.secondary))
                    .contentTransition(.symbolEffect(.replace))
                    .modifier(SideAction(size: side))
            }
            .accessibilityLabel(liked ? "取消喜欢" : "喜欢")
            Button { app.play(heard) } label: {
                Label("播放", systemImage: "play.fill")
                    .font(.headline)
                    .foregroundStyle(onAccent)
                    .oneLine()
                    .padding(.horizontal, 26)
                    .frame(minWidth: 160, minHeight: side)
                    .background(.tint, in: .capsule)
            }
            Menu { SongMenu(song: song) } label: { Image(systemName: "ellipsis").foregroundStyle(.secondary).modifier(SideAction(size: side)) }
                .environment(\.settledSong, { try await app.recognition.adopt(heard) })
                .accessibilityLabel("更多操作")
        }
        .buttonStyle(.pressable(0.94))
        .haptic(.selection, trigger: liked)
    }
}

/// 主按钮两边的小圆钮，比主按钮安静一级
private struct SideAction: ViewModifier {
    let size: CGFloat

    func body(content: Content) -> some View {
        content.font(.system(size: size * 0.38, weight: .medium)).frame(width: size, height: size).background(Color(.tertiarySystemFill), in: .circle).contentShape(.circle)
    }
}
