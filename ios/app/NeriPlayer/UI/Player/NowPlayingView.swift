import NeriCore
import SwiftUI

/// 播放页。竖屏在封面、歌词、队列之间切换；横屏和大屏左边封面右边歌词；
/// 折叠屏像小电脑那样立着时，上半屏看封面和歌词，下半屏放按键
struct NowPlayingView: View {
    enum Pane { case cover, lyrics, queue }

    @Environment(AppModel.self) private var app
    @Environment(Router.self) private var router
    @Environment(\.dismiss) private var dismiss
    @State private var pane = Pane.cover
    @State private var showsSleepTimer = false
    @State private var showsSound = false
    @State private var showsVocals = false
    @State private var showsTools = false
    @State private var showsSkips = false
    @State private var picture: PictureRequest?
    @State private var claims = TouchClaims()
    /// 歌词页已经给哪首歌备好了
    @State private var lyricsReadyFor: String?
    @State private var headerHeight = 58.0
    @Namespace private var shared

    var body: some View {
        GeometryReader { proxy in
            let size = proxy.size
            let fold = Fold.find(in: proxy)
            Group {
                if let fold, fold.isBent, !fold.isVertical {
                    standing(size, fold: fold.frame)
                } else if size.width > 640, size.width > size.height * 0.92 {
                    // 折叠屏完全展开接近正方形，照样放得下两栏
                    wide(size, fold: fold?.isVertical == true ? fold?.frame : nil)
                } else {
                    tall(size)
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            // 折叠屏的状态栏在侧边，顶上不留安全区，按键会贴到屏幕边缘
            .padding(.top, proxy.safeAreaInsets.top < 8 && size.height > 520 ? 10 : 0)
            .animation(Motion.cover, value: fold?.isBent)
            .contentShape(.rect)
            .modTouches(.player)
        }
        .environment(\.touchClaims, claims)
        .foregroundStyle(.white)
        .tint(.white)
        .background { PlayerBackground() }
        .environment(\.colorScheme, .dark)
        // 上面那行管不到状态栏，时间和电量会是黑字；这行只作用于播放页这一层
        .preferredColorScheme(.dark)
        .overlay { ModLayers(layers: app.mods.scene.overlay, first: app.mods.scene.backdrop.count).ignoresSafeArea() }
        .sheet(isPresented: $showsSleepTimer) { SleepTimerSheet() }
        .sheet(isPresented: $showsSound) { SoundSheet() }
        .sheet(isPresented: $showsVocals) { VocalSheet() }
        .sheet(isPresented: $showsTools) { PlayerToolsSheet() }
        .sheet(isPresented: $showsSkips) { SkipRangesSheet() }
        .fullScreenCover(item: $picture) { PictureViewer(request: $0) }
        .onAppear { if app.settings.look.keepsPlayerAwake { UIApplication.shared.isIdleTimerDisabled = true } }
        .onDisappear { UIApplication.shared.isIdleTimerDisabled = false }
        .onChange(of: app.player.hasSong) { _, hasSong in if !hasSong { dismiss() } }
        .onChange(of: router.opensLyrics, initial: true) { _, opens in
            guard opens else { return }
            pane = .lyrics
            router.opensLyrics = false
        }
        .onChange(of: router.playerSpot, initial: true) { _, spot in
            guard let spot else { return }
            router.playerSpot = nil
            show(spot)
        }
        .persistentSystemOverlays(pane == .lyrics ? .hidden : .automatic)
    }

    /// 模组要看的地方
    private func show(_ spot: ModPlayerSpot) {
        switch spot {
        case .lyrics: pane = .lyrics
        case .queue: pane = .queue
        case .cover: zoom()
        default: pane = .cover
        }
    }

    private func zoom() { if let cover = app.player.song?.coverUrl { picture = PictureRequest(references: [cover]) } }

    // MARK: 竖屏

    private func tall(_ size: CGSize) -> some View {
        // 封面、标题、进度、按键同宽，读起来是一整块
        // 转场的第一帧尺寸是 0，直接减会得到负数
        // 折叠屏的外屏又矮又宽，封面多占一点高度才能和按键一样宽
        let cover = max(0, min(size.width - 48, size.height * (size.height < 700 ? 0.52 : 0.46), 600))
        let width = size.height < 700 ? max(cover, min(size.width - 48, size.height * 0.6)) : cover
        return VStack(spacing: 0) {
            topBar.frame(width: width)
            ZStack(alignment: .top) {
                if pane == .lyrics || hasLyricsReady {
                    let isShown = pane == .lyrics
                    LyricsView(horizontalPadding: (size.width - width) / 2, scale: width > 480 ? 1.3 : 1, isShown: isShown)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                        .padding(.top, headerHeight)
                        .opacity(isShown ? 1 : 0)
                        .offset(y: isShown ? 0 : 24)
                        .allowsHitTesting(isShown)
                        .accessibilityHidden(!isShown)
                        .transition(.opacity.combined(with: .offset(y: 24)))
                }
                VStack(spacing: 0) {
                    if pane == .cover {
                        Spacer(minLength: 8)
                        self.cover(cover)
                        titleRow.frame(width: width).padding(.top, 24)
                        if app.settings.lyrics.showsOnCover { CoverLyricLine { pane = .lyrics }.frame(width: width).padding(.top, 6) }
                    } else {
                        compactHeader.frame(width: width).padding(.top, 6).onGeometryChange(for: Double.self) { $0.size.height } action: { headerHeight = $0 }
                        if pane == .queue {
                            QueueView(horizontalPadding: (size.width - width) / 2).claimsTouches()
                                .frame(maxWidth: .infinity, maxHeight: .infinity)
                                .transition(.opacity.combined(with: .offset(y: 24)))
                        } else {
                            Spacer(minLength: 0)
                        }
                    }
                }
            }
            .frame(maxHeight: .infinity)
            .task(id: app.player.song?.key) { await prepareLyrics() }
            // 三种页面里按键都停在同一处，来回切换时手指不用跟着挪
            controls(isWide: false).frame(width: width).padding(.top, 14)
        }
        // 手机上按键靠下，拇指够得着；平板竖着放时往中间收一点，上面不空一大块
        .padding(.bottom, size.height > 1000 ? size.height * 0.06 : size.height > 700 ? 30 : 10)
        .animation(Motion.cover, value: pane)
    }

    /// 整页歌词从头搭起来要好几帧，等到点封面时才搭，动画一开始就会顿一下。
    /// 打开播放页或者换歌的动画放完、手上没事时先搭好，点的时候只要显出来
    private func prepareLyrics() async {
        lyricsReadyFor = nil
        try? await Task.sleep(for: .seconds(1.2))
        // 正在收起播放页时不搭，会拖住收起的动画
        if !Task.isCancelled, router.showsPlayer { lyricsReadyFor = app.player.song?.key }
    }

    /// 歌词还没取到就不备：没人看时不为它去取，底下也不用一直转圈
    private var hasLyricsReady: Bool {
        guard let lyricsReadyFor, lyricsReadyFor == app.player.song?.key else { return false }
        return app.lyrics.hasCurrent
    }

    // MARK: 横屏

    /// 有折痕时正好沿着它分成两栏，折起来以后左右各占一面
    private func wide(_ size: CGSize, fold: CGRect?) -> some View {
        // 手机横过来高度很紧，封面和歌名并排才放得下全部按键；平板照常上下排
        let isShort = size.height < 520
        let left = fold?.minX ?? size.width * 0.48
        let width = isShort ? min(max(size.width * 0.38, 280), 360) : max(260, min(size.width * 0.4, left - 48, size.height - 300, 560))
        return HStack(spacing: fold?.width ?? 0) {
            VStack(spacing: 0) {
                topBar.frame(width: width)
                Spacer(minLength: 0)
                if isShort {
                    HStack(spacing: 14) {
                        cover(min(max(size.height - 240, 64), 132))
                        titles(titleFont: .headline, artistFont: .subheadline)
                        Spacer(minLength: 0)
                        FavoriteButton().claimsTouches()
                    }
                    .frame(width: width)
                } else {
                    cover(width)
                    titleRow.frame(width: width).padding(.top, 18)
                }
                controls(isWide: true).frame(width: width).padding(.top, 10)
                Spacer(minLength: 0)
            }
            .frame(width: left)
            panel(horizontalPadding: fold == nil ? 28 : 12, isLarge: size.width > 1000 && !isShort).frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .padding(.bottom, 8)
        .animation(Motion.cover, value: pane)
    }

    // MARK: 半折着立在桌上

    private func standing(_ size: CGSize, fold: CGRect) -> some View {
        let width = max(0, min(size.width - 48, 480)), lower = max(0, size.height - fold.maxY)
        return VStack(spacing: fold.height) {
            VStack(spacing: 0) {
                topBar.frame(width: max(0, size.width - 48))
                if pane == .cover {
                    cover(max(0, min(fold.minY - 36 - 36, width))).frame(maxWidth: .infinity, maxHeight: .infinity)
                } else {
                    panel(horizontalPadding: 32, isLarge: false).transition(.opacity)
                }
            }
            .frame(height: max(0, fold.minY))
            VStack(spacing: 0) {
                titleRow
                controls(isWide: false).padding(.top, 14)
            }
            .frame(width: width, height: lower)
        }
        .animation(Motion.cover, value: pane)
    }

    @ViewBuilder
    private func panel(horizontalPadding: CGFloat, isLarge: Bool) -> some View {
        if pane == .queue {
            QueueView(horizontalPadding: horizontalPadding).claimsTouches()
        } else {
            LyricsView(horizontalPadding: horizontalPadding, scale: isLarge ? 1.3 : 1)
        }
    }

    // MARK: 组成部分

    private var topBar: some View {
        TopBar(showsSleepTimer: $showsSleepTimer, showsSound: $showsSound, showsVocals: $showsVocals, showsTools: $showsTools, showsSkips: $showsSkips)
    }

    private func cover(_ width: CGFloat) -> some View {
        FlyingCover(size: width, space: shared) { CoverPager(size: width) { pane = .lyrics } zoom: { zoom() } }
            // 暂停时缩小，播放时弹回来
            .scaleEffect(app.player.isPlaying ? 1 : 0.88)
            .shadow(color: .black.opacity(app.player.isPlaying ? 0.32 : 0.18), radius: app.player.isPlaying ? 26 : 12, y: app.player.isPlaying ? 14 : 6)
            .animation(Motion.cover, value: app.player.isPlaying)
            .accessibilityHidden(true)
    }

    private var titleRow: some View {
        HStack(alignment: .center, spacing: 12) {
            titles(titleFont: .title3.weight(.semibold), artistFont: .body)
            Spacer(minLength: 0)
            FavoriteButton().claimsTouches()
        }
    }

    private var compactHeader: some View {
        HStack(spacing: 12) {
            FlyingCover(size: 52, space: shared) { ArtworkView(size: 52, cornerRadius: 8) }.onTapGesture { pane = .cover }
            titles(titleFont: .headline, artistFont: .subheadline)
            Spacer(minLength: 0)
            FavoriteButton().claimsTouches()
        }
    }

    private func titles(titleFont: Font, artistFont: Font) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack(spacing: 6) {
                Marquee(text: app.player.song?.title ?? "", isRunning: app.player.isPlaying && app.settings.look.scrollsTitles).font(titleFont)
                if app.player.isPreview { Badge(String(localized: "试听")) }
            }
            Group {
                if let failure = app.player.failure {
                    HStack(spacing: 10) {
                        Text(app.reason(failure, for: app.player.song))
                        if let follow = app.follow(failure, for: app.player.song) {
                            Button { app.mods.core.deeds.run(follow: follow) } label: {
                                Text(follow.label).font(.footnote.weight(.semibold)).foregroundStyle(.white).padding(.horizontal, 12).padding(.vertical, 5).background(.white.opacity(0.18), in: .capsule).contentShape(.rect)
                            }
                            .buttonStyle(.pressable)
                            .layoutPriority(1)
                            .claimsTouches()
                        }
                    }
                } else if app.player.awaitsHost {
                    Text("正在等房主的播放地址")
                } else {
                    Text(app.player.song?.artist ?? "")
                }
            }
            .font(artistFont)
            .foregroundStyle(.white.opacity(0.62))
            .lineLimit(1)
        }
        .contentShape(.rect)
        .contextMenu {
            // 长按由模组接手时，应用自己的菜单让开
            if let song = app.player.song, app.mods.gestures["player"]?.taken.contains(TouchKind.longPress) != true {
                Button("复制歌名", systemImage: "doc.on.doc") { copyText(song.title, app: app) }
                if !song.artist.isEmpty { Button("复制歌手", systemImage: "music.microphone") { copyText(song.artist, app: app) } }
                Button("复制歌名和歌手", systemImage: "text.quote") { copyText([song.title, song.artist].filter { !$0.isEmpty }.joined(separator: " - "), app: app) }
            }
        }
        .matchedGeometryEffect(id: "titles", in: shared, properties: .position, anchor: .leading)
        .id(app.player.song?.key)
        .transition(.blurReplace)
        .animation(Motion.gentle, value: app.player.song?.key)
    }

    private func controls(isWide: Bool) -> some View {
        let look = app.settings.look, scale = (pane == .cover ? look.controlSize : look.lyricControlSize).scale
        return VStack(spacing: 8) {
            ProgressBar().disabled(!app.lan.state.canSeek).overlay(alignment: .bottom) { QualityBadge() }
            Transport(scale: scale)
            tools(isWide: isWide).environment(\.controlScale, scale)
        }
        .claimsTouches()
    }

    /// 两栏时右边总有内容，没选队列就是歌词；`pane` 不动，合上折叠屏还能回到原来那一页
    private func tools(isWide: Bool) -> some View {
        let shown = app.settings.playback.shownTools
        return HStack {
            ForEach(shown) { tool in
                switch tool {
                case .lyrics: paneButton(.lyrics, isWide: isWide, symbol: tool.symbol, label: tool.title)
                case .queue: paneButton(.queue, isWide: isWide, symbol: tool.symbol, label: tool.title)
                default: PlayerToolButton(tool: tool, showSleepTimer: { showsSleepTimer = true }, showSound: { showsSound = true }, showVocals: { showsVocals = true })
                }
                if tool != shown.last { Spacer(minLength: 0) }
            }
        }
        .buttonStyle(.pressable)
        .padding(.horizontal, app.settings.look.docksTools ? 12 : 0)
        .padding(.vertical, app.settings.look.docksTools ? 2 : 0)
        .background { if app.settings.look.docksTools { Capsule().fill(.white.opacity(0.11)) } }
        // 长按按钮之间的空处就能改底栏
        .contentShape(.rect)
        .onLongPressGesture(minimumDuration: 0.5) { showsTools = true }
    }

    private func paneButton(_ target: Pane, isWide: Bool, symbol: String, label: LocalizedStringResource) -> some View {
        let isOn = pane == target || (isWide && target == .lyrics && pane == .cover)
        return Button { pane = isOn ? (isWide ? .lyrics : .cover) : target } label: {
            // 空心和实心各放一个，淡入淡出。同一个图标换颜色、换实心的话，系统每一帧都要用显卡重画它，
            // 主线程还得等上一帧显示出去，点封面的动画一开头就会顿一下
            ZStack {
                Image(systemName: symbol).opacity(isOn ? 0 : 0.6)
                Image(systemName: symbol).symbolVariant(.fill).opacity(isOn ? 1 : 0)
            }
            .modifier(ToolFont())
            .foregroundStyle(.white)
            .frame(width: 44, height: 40)
            .background { Capsule().fill(.white.opacity(isOn ? 0.16 : 0)) }
            .contentShape(.rect)
        }
        .animation(Motion.snappy, value: pane)
        .accessibilityLabel(Text(label))
        .accessibilityAddTraits(isOn ? .isSelected : [])
    }
}

/// 大封面和歌词页上的小封面，切换时一边飞一边缩放成对方的大小。
/// 封面里面是按固定大小排的，只配对位置的话，大的那张会原样滑出屏幕
private struct FlyingCover<Cover: View>: View {
    let size: CGFloat
    let space: Namespace.ID
    @ViewBuilder let cover: Cover

    var body: some View {
        GeometryReader { proxy in cover.scaleEffect(max(0.01, proxy.size.width / max(1, size)), anchor: .topLeading) }
            .matchedGeometryEffect(id: "cover", in: space)
            .frame(width: size, height: size)
    }
}

/// 播放页最上面一行。单独一个视图：切换封面和歌词时它没有变，不用把整个“更多”菜单重算一遍
private struct TopBar: View {
    @Binding var showsSleepTimer: Bool
    @Binding var showsSound: Bool
    @Binding var showsVocals: Bool
    @Binding var showsTools: Bool
    @Binding var showsSkips: Bool
    @Environment(AppModel.self) private var app
    @Environment(Router.self) private var router

    var body: some View {
        HStack {
            Button { router.showsPlayer = false } label: {
                Image(systemName: "chevron.down").font(.system(size: 17, weight: .semibold)).frame(width: 40, height: 36, alignment: .leading)
                    .contentShape(.rect)
            }
            .accessibilityLabel("收起播放页")
            Spacer()
            if let room = app.together.room {
                RoomPill(room: room) { router.showsTogether = true }
            } else if app.lan.isActive {
                LanPill(state: app.lan.state) { router.showsTogether = true }
            } else if let song = app.player.song {
                Group {
                    if let replacement = app.player.replacement {
                        Text("音源来自\(String(localized: replacement.displayName))")
                    } else {
                        Text(verbatim: song.isBorrowed ? String(localized: "在房主的设备上") : app.mods.origin(of: song))
                    }
                }
                .font(.footnote.weight(.medium))
                .foregroundStyle(.white.opacity(0.6))
            }
            Spacer()
            if let song = app.player.song { ModBarButtons(bar: .player, about: app.mods.core.about(song: song), isLoose: true) }
            Menu {
                // 菜单一长，后面的要滑下去才看得到；播放页自己的放在前面，这首歌的跟在后面
                let shown = app.settings.playback.shownTools
                ControlGroup {
                    Button("一起听", systemImage: "person.2") { router.showsTogether = true }
                    Button("定时", systemImage: "moon") { showsSleepTimer = true }
                    Button("音效", systemImage: "slider.vertical.3") { showsSound = true }
                }
                Section {
                    if !shown.contains(.vocals) { Button("卡拉 OK", systemImage: "music.microphone") { showsVocals = true } }
                    ForEach([PlayerTool.queue, .lyrics].filter { !shown.contains($0) }) { tool in
                        Button { router.playerSpot = tool == .queue ? .queue : .lyrics } label: { Label { Text(tool.title) } icon: { Image(systemName: tool.symbol) } }
                    }
                    if let mark = app.player.insight?.chorus.first {
                        Button("跳到高潮", systemImage: "forward.end.alt") { app.player.seek(to: mark.startMs) }
                    }
                    Picker(selection: .init(get: { app.sound.settings.effects.speed }, set: { setSpeed($0) })) {
                        ForEach([0.5, 0.75, 1, 1.25, 1.5, 2] as [Float], id: \.self) { rate in
                            if rate == 1 { Text("正常").tag(rate) } else { Text(verbatim: "\(rate.formatted())×").tag(rate) }
                        }
                    } label: { Label("播放速度", systemImage: "gauge.with.dots.needle.50percent") }
                    .pickerStyle(.menu)
                    if app.player.song?.platform == .bilibili { Button("跳过片段", systemImage: "forward.frame") { showsSkips = true } }
                    Button("自定义底栏", systemImage: "square.grid.3x1.below.line.grid.1x2") { showsTools = true }
                }
                if let song = app.player.song {
                    ModCardLinks(bar: .player, about: app.mods.core.about(song: song))
                    SongMenu(song: song, showsQueueActions: false)
                }
            } label: {
                Image(systemName: "ellipsis").font(.system(size: 17, weight: .semibold)).frame(width: 40, height: 36, alignment: .trailing)
                    .contentShape(.rect)
            }
            .accessibilityLabel("更多操作")
        }
        .buttonStyle(.pressable)
        .claimsTouches()
    }

    private func setSpeed(_ value: Float) {
        app.sound.settings.effects.speedEnabled = true
        app.sound.settings.effects.storedSpeed = value
    }
}

/// 上一首、播放、下一首和两边的开关
private struct Transport: View {
    let scale: CGFloat
    @Environment(AppModel.self) private var app

    var body: some View {
        let player = app.player
        return HStack(spacing: 0) {
            toggle(player.isHeartbeat ? "bolt.heart" : "shuffle", scale: scale, on: player.isHeartbeat || player.isShuffled, label: player.isHeartbeat ? "心动模式" : "随机播放") { app.cycleOrder() }
                .symbolEffect(.pulse, isActive: app.heartbeat.isStarting)
            Spacer()
            Button { player.previous() } label: {
                TransportGlyph(symbol: "backward.fill", scale: scale)
            }
            .accessibilityLabel("上一首")
            Spacer()
            Button { player.togglePlay() } label: {
                PlayGlyph(isPlaying: player.isPlaying, isBuffering: player.isBuffering, size: 36 * scale).frame(width: 64 * scale, height: 60 * scale).contentShape(.rect)
            }
            .disabled(!app.lan.state.canPlayPause)
            .accessibilityLabel(player.isPlaying ? "暂停" : "播放")
            .haptic(.impact(weight: .light), trigger: player.isPlaying)
            Spacer()
            Button { player.next() } label: {
                TransportGlyph(symbol: "forward.fill", scale: scale)
            }
            .accessibilityLabel("下一首")
            Spacer()
            toggle(player.repeatMode == .one ? "repeat.1" : "repeat", scale: scale, on: player.repeatMode != .off, label: repeatLabel) { player.controller.cycleRepeat() }
        }
        .buttonStyle(.pressable(0.84))
    }

    private var repeatLabel: LocalizedStringKey {
        switch app.player.repeatMode {
        case .one: "单曲循环"
        case .all: "列表循环"
        default: "不循环"
        }
    }

    private func toggle(_ symbol: String, scale: CGFloat, on: Bool, label: LocalizedStringKey, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: symbol)
                .font(.system(size: 16 * scale, weight: .semibold))
                .contentTransition(.symbolEffect(.replace))
                .foregroundStyle(.white.opacity(on ? 1 : 0.45))
                .frame(width: 40, height: 44 * max(1, scale))
                .overlay(alignment: .bottom) {
                    Circle().frame(width: 4, height: 4).opacity(on ? 1 : 0).scaleEffect(on ? 1 : 0.2).offset(y: -3)
                }
                .contentShape(.rect)
        }
        .animation(Motion.snappy, value: on)
        .haptic(.selection, trigger: symbol + "\(on)")
        .accessibilityLabel(label)
        .accessibilityAddTraits(on ? .isSelected : [])
    }
}

/// 上一首和下一首
struct TransportGlyph: View {
    let symbol: String
    let scale: CGFloat

    var body: some View {
        Image(systemName: symbol).font(.system(size: 24 * scale)).frame(width: 52 * scale, height: 52 * scale).contentShape(.rect)
    }
}

/// 底栏图标跟着按键大小走，点击范围不变
struct ToolFont: ViewModifier {
    @Environment(\.controlScale) private var scale
    func body(content: Content) -> some View { content.font(.system(size: 17 * scale, weight: .medium)) }
}

extension EnvironmentValues {
    @Entry var controlScale: CGFloat = 1
}

/// 顶上写着几个人在一起听，点开是房间
private struct RoomPill: View {
    let room: TogetherState
    let open: () -> Void

    var body: some View {
        Button(action: open) {
            HStack(spacing: 6) {
                Image(systemName: room.connection == .online ? "person.2.fill" : "wifi.exclamationmark").contentTransition(.symbolEffect(.replace))
                if room.connection == .online { Text("\(room.members.count) 人在听").contentTransition(.numericText()) } else { Text("正在重连") }
            }
            .font(.footnote.weight(.semibold))
            .padding(.horizontal, 12)
            .frame(height: 30)
            .background(.white.opacity(0.16), in: .capsule)
            .contentShape(.capsule)
        }
        .animation(Motion.gentle, value: room.members.count)
        .accessibilityHint("打开一起听")
    }
}

/// 折叠屏中间的折痕。正折着的时候内容不能跨过去，摊平时只用来对齐分栏
nonisolated struct Fold: Equatable {
    var frame: CGRect
    var isBent: Bool
    var isVertical: Bool { frame.height > frame.width }

    static func find(in proxy: GeometryProxy) -> Fold? {
        guard #available(iOS 27.1, *) else { return nil }
        return proxy.reservedRegions(kind: .division, options: .includeInactive).first.map { region in
            // 系统建议的留白也算进来，文字和按键就不会贴着折痕
            let frame = region.frame, margins = region.margins
            return Fold(frame: CGRect(
                x: frame.minX - margins.leading, y: frame.minY - margins.top,
                width: frame.width + margins.leading + margins.trailing, height: frame.height + margins.top + margins.bottom
            ), isBent: region.isActive)
        }
    }
}

/// 进度条下面正中的音质标记，点开能换
private struct QualityBadge: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        let player = app.player
        if let song = player.song, let text = shown(for: song) {
            Menu {
                if song.isRemote, !app.downloads.isDownloaded(song), song.platform != .subsonic {
                    @Bindable var settings = app.settings
                    let source = player.replacement ?? song.platform
                    let selection = app.isOnCellular ? $settings.playback.cellular[source] : $settings.playback.wifi[source]
                    Section(app.isOnCellular ? "移动网络下" : "Wi‑Fi 下") {
                        QualityPicker(platform: source, quality: selection) { Text("播放音质") }
                    }
                    .onChange(of: selection.wrappedValue) { app.applyPlayback(reload: true) }
                }
                if let details = player.details { Text(verbatim: details.text) }
                if player.bitrateKbps > 0 { Text(verbatim: "\(player.bitrateKbps) kbps") }
            } label: {
                Text(verbatim: text)
                    .font(.caption2.weight(.semibold))
                    .foregroundStyle(.white.opacity(0.7))
                    .padding(.horizontal, 8)
                    .padding(.vertical, 2.5)
                    .background(.white.opacity(0.12), in: .capsule)
                    .contentShape(.capsule.inset(by: -8))
            }
            .transition(.opacity)
            .animation(Motion.gentle, value: text)
            .accessibilityLabel("播放音质")
            .accessibilityValue(text)
        }
    }

    private func shown(for song: Song) -> String? {
        guard app.settings.look.showsAudioDetails, let details = app.player.details else { return text(for: song) }
        // 本地歌的标记本来就是格式，不用写两遍
        return [song.platform == .local ? nil : text(for: song), details.text].compactMap(\.self).joined(separator: " · ")
    }

    private func text(for song: Song) -> String? {
        if song.platform == .local { return song.relativePath.map { ($0 as NSString).pathExtension.uppercased() } }
        if let quality = app.player.quality { return String(localized: quality.title(on: app.player.replacement ?? song.platform)) }
        return app.player.bitrateKbps > 0 ? "\(app.player.bitrateKbps) kbps" : nil
    }
}

private struct FavoriteButton: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        if let song = app.player.song {
            let liked = app.isFavorite(song)
            Button { app.toggleFavorite(song) } label: {
                Image(systemName: liked ? "heart.fill" : "heart")
                    .font(.system(size: 21, weight: .medium))
                    .foregroundStyle(liked ? Color(red: 1, green: 0.36, blue: 0.45) : .white.opacity(0.8))
                    .contentTransition(.symbolEffect(.replace))
                    .symbolEffect(.bounce, value: liked)
                    .frame(width: 44, height: 44)
                    .contentShape(.rect)
            }
            .buttonStyle(.pressable(0.8))
            .disabled(song.isBorrowed)
            .haptic(.impact(weight: .medium), trigger: liked)
            .accessibilityLabel(liked ? "取消喜欢" : "喜欢")
        }
    }
}
