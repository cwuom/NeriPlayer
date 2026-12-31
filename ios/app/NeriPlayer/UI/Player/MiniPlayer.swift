import SwiftUI

/// 标签栏上方的迷你播放器，点开或往上划展开成整页，左右轻扫切歌
struct MiniPlayer: View {
    /// 标签栏收起后只剩很窄一条，让位给歌名
    var isCompact = false
    /// iPad 上单独浮着的那条地方宽，多放一个上一首
    var hasPrevious = false
    @Environment(AppModel.self) private var app
    @Environment(Router.self) private var router
    @GestureState(resetTransaction: Transaction(animation: Motion.cover)) private var offset: CGFloat = 0

    var body: some View {
        let player = app.player
        HStack(spacing: 10) {
            Button { router.showsPlayer = true } label: {
                HStack(spacing: 10) {
                    CoverImage(reference: player.song?.coverUrl, size: 34, cornerRadius: 7, symbol: player.song?.symbol ?? "music.note")
                    VStack(alignment: .leading, spacing: 1) {
                        Text(player.song?.title ?? String(localized: "还没有播放的歌"))
                            .font(.subheadline.weight(.semibold))
                        if let failure = player.failure {
                            Text(app.reason(failure, for: player.song)).font(.caption).foregroundStyle(.secondary)
                        } else if let artist = player.song?.artist, !artist.isEmpty {
                            HStack(spacing: 4) {
                                if app.isListeningTogether { Image(systemName: "person.2.fill").accessibilityLabel("一起听") }
                                Text(artist)
                            }
                            .font(.caption)
                            .foregroundStyle(.secondary)
                        }
                    }
                    .lineLimit(1)
                    .id(player.song?.key)
                    .transition(.blurReplace)
                    Spacer(minLength: 0)
                }
                .contentShape(.rect)
                .offset(x: offset)
            }
            .buttonStyle(.plain)
            .accessibilityHint("打开播放页")
            .highPriorityGesture(swipe)

            if hasPrevious { StepButton("上一首", symbol: "backward.fill") { player.previous() } }
            Button { player.togglePlay() } label: {
                PlayGlyph(isPlaying: player.isPlaying, isBuffering: player.isBuffering, size: 19)
                    .frame(width: 36, height: 40)
                    // 按钮看着小，手指点在边上也算
                    .contentShape(.rect.inset(by: -5))
            }
            .buttonStyle(.pressable)
            .disabled(!app.lan.state.canPlayPause)
            .accessibilityLabel(player.isPlaying ? "暂停" : "播放")
            if !isCompact { StepButton("下一首", symbol: "forward.fill") { player.next() } }
        }
        .padding(.leading, 10)
        .padding(.trailing, 8)
        .animation(Motion.gentle, value: player.song?.key)
        .disabled(!player.hasSong)
    }

    private var swipe: some Gesture {
        DragGesture(minimumDistance: 18)
            .updating($offset) { value, offset, _ in
                guard MiniSwipe.isSideways(value.translation) else { return }
                offset = value.translation.width * 0.35
            }
            .onEnded { value in
                switch MiniSwipe(value.translation, heading: value.predictedEndTranslation) {
                case .open: router.showsPlayer = true
                case .next: app.player.next()
                case .previous: app.player.controller.stepBack()
                case nil: break
                }
            }
    }
}

/// 迷你播放器上的上一首和下一首
private struct StepButton: View {
    private let title: LocalizedStringKey
    private let symbol: String
    private let step: () -> Void
    @Environment(AppModel.self) private var app

    init(_ title: LocalizedStringKey, symbol: String, step: @escaping () -> Void) { (self.title, self.symbol, self.step) = (title, symbol, step) }

    var body: some View {
        Button(action: step) {
            Image(systemName: symbol)
                .font(.system(size: 16))
                .symbolEffect(.bounce.down, value: app.player.songChanges)
                .frame(width: 36, height: 40)
                .contentShape(.rect.inset(by: -5))
        }
        .buttonStyle(.pressable)
        .accessibilityLabel(title)
    }
}

/// 在迷你播放器上划的这一下算什么。斜着划只看偏得多的那个方向，往上划的时候歪一点不会切歌
enum MiniSwipe {
    case open, next, previous

    static func isSideways(_ move: CGSize) -> Bool { abs(move.width) > abs(move.height) }

    /// `heading` 是照松手时的速度会滑到哪里，轻轻一甩也算
    init?(_ move: CGSize, heading: CGSize) {
        if Self.isSideways(move) {
            guard abs(heading.width) > 90 else { return nil }
            self = heading.width < 0 ? .next : .previous
        } else {
            guard heading.height < -60 else { return nil }
            self = .open
        }
    }
}

/// 放在标签栏附件里的迷你播放器，跟着标签栏收放换样子
@available(iOS 26, *)
struct AccessoryMiniPlayer: View {
    @Environment(\.tabViewBottomAccessoryPlacement) private var placement

    var body: some View {
        // 系统给的这一条高度固定，和标签栏的字一样不再跟着放大
        MiniPlayer(isCompact: placement == .inline).dynamicTypeSize(...DynamicTypeSize.xLarge)
    }
}

/// 播放与暂停图标，缓冲时在原位换成转圈
struct PlayGlyph: View {
    let isPlaying: Bool
    let isBuffering: Bool
    let size: CGFloat
    /// 短暂的缓冲不值得闪一下转圈
    @State private var showsSpinner = false

    var body: some View {
        ZStack {
            Image(systemName: isPlaying ? "pause.fill" : "play.fill")
                .font(.system(size: size, weight: .semibold))
                .contentTransition(.symbolEffect(.replace.downUp))
                .opacity(showsSpinner ? 0 : 1)
            if showsSpinner { ProgressView().tint(.primary) }
        }
        .animation(Motion.snappy, value: isPlaying)
        .task(id: isBuffering && isPlaying) {
            guard isBuffering, isPlaying else {
                withAnimation(Motion.snappy) { showsSpinner = false }
                return
            }
            try? await Task.sleep(for: .milliseconds(450))
            if !Task.isCancelled { withAnimation(Motion.snappy) { showsSpinner = true } }
        }
    }
}
